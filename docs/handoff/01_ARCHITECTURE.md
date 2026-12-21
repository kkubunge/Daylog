# 01. Daylog 시스템 아키텍처

## 1. 프로젝트 개요
- **목적**: 사진 EXIF GPS·통화/녹음(ixio·T전화)·SMS/MMS/삼성 RCS 결제·구글 달력·SNS 알림·실시간 위치 추적을 하루 단위로 통합 수집하고, Google Gemini AI(일일 브리핑·통화 요약·자연어 검색·사진 읽기·장소 POI 추정)와 Compose 네이티브 OSM 동선 지도를 제공하는 라이프로그 Android 앱.
- **패키지 / Application ID**: `com.aiutil.daylog` (Debug: `com.aiutil.daylog.debug`)
- **GitHub 저장소**: `https://github.com/kkubunge/Daylog.git` (기본 브랜치: `master`, 릴리스 APK: `Daylog-debug.apk`)

## 2. 실행 및 빌드 환경

| 항목 | 사양 / 버전 |
| :--- | :--- |
| Kotlin / Compose / Serialization | `2.0.21` |
| AGP / Gradle | `8.7.3` / `8.9` (`gradlew` 미포함, 시스템 Gradle 8.9 또는 CI) |
| Java / JVM Target | `JDK 17` |
| Android SDK | `minSdk = 24`, `compileSdk = 35`, `targetSdk = 35` |
| Compose BOM | `2024.12.01` (Material 3, `material-icons-extended`) |
| 핵심 라이브러리 | `work-runtime-ktx:2.10.0`, `okhttp:4.12.0`, `exifinterface:1.3.7`, `kotlinx-coroutines-android:1.9.0`, `kotlinx-serialization-json:1.7.3` |
| 테스트 | `junit:4.13.2`, `kotlinx-coroutines-test:1.9.0` (12파일 47건) |
| 의존성 관리 | 수동 전역 싱글턴 (`App.companion` `lateinit var`) + `StateFlow` |

### 권한 요약 (`AndroidManifest.xml`, 총 19개)
- **네트워크/업데이트**: `INTERNET`, `ACCESS_NETWORK_STATE`, `REQUEST_INSTALL_PACKAGES`
- **사진/오디오/EXIF**: `READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_MEDIA_AUDIO`, `ACCESS_MEDIA_LOCATION`, `READ_EXTERNAL_STORAGE`(<=32)
- **기록/달력**: `READ_CALL_LOG`, `READ_CONTACTS`, `READ_SMS`, `READ_CALENDAR`
- **위치/백그라운드/알림**: `ACCESS_FINE/COARSE/BACKGROUND_LOCATION`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `SCHEDULE_EXACT_ALARM`, `BIND_NOTIFICATION_LISTENER_SERVICE`

### CI/CD (`.github/workflows/android-build.yml`)
- 트리거: `master` `push`/`pull_request`, `workflow_dispatch`.
- 고정 `app/debug.keystore`, `VERSION_CODE = 100 + GITHUB_RUN_NUMBER`, `VERSION_NAME = 2.0.${GITHUB_RUN_NUMBER}`, `BUILD_ID = short sha`.
- 성공 시 `app-debug-apk`(30일) + `latest` 릴리스(`Daylog-debug.apk` + `version.json`). 실패 시 `ci-logs/last-build-errors.md` 자동 커밋(`[skip ci]`).

## 3. 디렉터리 트리
```text
Daylog/
├── .github/workflows/android-build.yml
├── ci-logs/last-build-errors.md
├── gradle/wrapper/gradle-wrapper.properties   # (※ gradlew 미포함)
└── app/
    ├── build.gradle.kts / debug.keystore / proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   └── java/com/aiutil/daylog/
        │       ├── App.kt
        │       ├── model/Models.kt
        │       ├── ai/GeminiClient.kt
        │       ├── collector/ (DataIngestCoordinator, DaylogNotificationListener, PhoneDataCollector,
        │       │               ScheduledScanPlanner, ScheduledScanReceiver, ScheduledScanScheduler,
        │       │               ScheduledScanWorker, SmsSpamFilter)
        │       ├── data/ (AppErrorLogStore, DaylogStore, LocationVisitStore,
        │       │          ScanHistoryStore, SettingsStore, SnsCaptureStore)
        │       ├── location/ (GeocodingHelper, GeoUtils, LocationTrackerService,
        │       │              PlaceClassifier, PlaceVisitEngine)
        │       ├── update/AppUpdater.kt
        │       ├── util/DateUtils.kt
        │       └── ui/
        │           ├── MainActivity.kt / AppRoot.kt
        │           ├── calendar/CalendarScreen.kt
        │           ├── feed/FeedScreen.kt
        │           ├── places/PlacesScreen.kt
        │           ├── editor/DayDetailSheet.kt
        │           ├── components/ (CallRecordingPlayer, DaylogComponents, PlacesMapOverlay, UpdateComponents)
        │           ├── settings/ (SettingsSheet, SettingsErrorLogComponents, SettingsScheduleComponents)
        │           └── theme/Theme.kt
        └── test/java/com/aiutil/daylog/ (12개 테스트 파일)
```

## 4. 핵심 데이터 흐름

```mermaid
flowchart TD
  SRC1["MediaStore 사진+EXIF / CallLog+4경로 녹음 / SMS·MMS·RCS / 구글 달력"] --> COL["PhoneDataCollector.collectBatch()"]
  SRC2["NotificationListener (결제·SNS)"] --> SNS["SnsCaptureStore"]
  SRC3["LocationTrackerService (FUSED/GPS, 3분·80m)"] --> GPS["LocationVisitStore"]
  COL --> SPAM["SmsSpamFilter (스팸 차단 / 결제 분리 / RBM JSON)"]
  SPAM --> COORD["DataIngestCoordinator (Mutex + 예산 + Wi-Fi)"]
  SNS --> COORD
  GPS --> PLACE["PlaceVisitEngine + PlaceClassifier + GeocodingHelper"]
  PLACE --> COORD
  COORD --> STORE["DaylogStore (daylog_records_v2.json)"]
  COORD --> GEM["GeminiClient (인라인/Files API + 429 65초 쿨다운)"]
  GEM --> CHAIN["잔여 통화 시 ScheduledScanWorker 30초 지연 체이닝 (최대 8라운드)"]
  STORE --> UI["AppRoot -> CalendarScreen / FeedScreen / PlacesScreen / DayDetailSheet"]
```

## 5. 핵심 파일 · 클래스 · 함수 1줄 매핑표

| 패키지 | 파일 | 핵심 심볼 1줄 역할 |
| :--- | :--- | :--- |
| 루트 | `App.kt` | 전역 스토어·로거·수집기·AI·코디네이터·업데이터 초기화 및 알람 동기화 |
| `ai` | `GeminiClient.kt` | 일일 브리핑·AI 검색·사진 읽기·POI 추정·통화 요약(인라인/Files API)·429 쿨다운 |
| `collector` | `PhoneDataCollector.kt` | 사진 EXIF, 통화+4경로 녹음 1:1 매칭, SMS/MMS/RCS, 구글 달력 통합 조회 |
| `collector` | `DataIngestCoordinator.kt` | `ContentObserver`(8초 디바운스), 배치 예산·청크(10일)·이어하기 체이닝 조율 |
| `collector` | `SmsSpamFilter.kt` | 스팸 차단, 정상 결제 분리, RCS RBM JSON 텍스트 추출, 잔액/누적 회피 금액 파싱 |
| `collector` | `DaylogNotificationListener.kt` | 실시간 금융/결제 푸시 및 SNS 알림 분류·수집 |
| `collector` | `ScheduledScanPlanner.kt` / `Scheduler` / `Receiver` / `Worker` | AlarmManager 일일 예약(최대 30일) + WorkManager `dataSync` 포그라운드·체이닝 |
| `data` | `DaylogStore.kt` / `SettingsStore` / `LocationVisitStore` / `SnsCaptureStore` / `ScanHistoryStore` / `AppErrorLogStore` | JSON 로컬 저장소 5종 + SharedPreferences 설정 + 크래시 핸들러/오류 로그(250건 원자적) |
| `location` | `LocationTrackerService.kt` / `PlaceVisitEngine` / `PlaceClassifier` / `GeocodingHelper` | 저전력 GPS 추적, 150m 체류 누적, 9개 카테고리·심야 상가 억제, 3단 역지오코딩 |
| `ui` | `CallRecordingPlayer.kt` / `PlacesMapOverlay.kt` / `FeedScreen.kt` | 인앱 녹음 재생기(AudioFocus+폴백), Compose 네이티브 OSM 지도, 카테고리 스코프 검색 |
| `update` | `AppUpdater.kt` | GitHub `latest` `version.json` 기반 원터치 인앱 업데이터 |
