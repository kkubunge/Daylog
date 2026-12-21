# 01. Daylog 시스템 아키텍처

## 1. 프로젝트 개요
- **목적**: 사진 EXIF GPS · 통화 및 통화 녹음(`Recordings/ixio` · `TPhoneCallRecords` · `Call` 등 4경로 통합) · SMS/MMS/삼성 RCS 결제 · 구글 달력 · SNS 알림 · 실시간 백그라운드 위치 추적을 일자(`yyyy-MM-dd`) 단위로 통합 수집하고, Google Gemini AI(통화 녹음 요약 · 일일 데이터 브리핑 · 자연어 기록 검색 · 사진/영수증 읽기 · 장소 POI 추정), 인앱 통화 녹음 재생기, Compose 네이티브 OSM 동선 지도를 제공하는 오프라인 우선(Local-First) 라이프로그 Android 앱.
- **패키지 / Application ID**: `com.aiutil.daylog` (Debug 빌드: `com.aiutil.daylog.debug`)
- **GitHub 저장소**: `https://github.com/kkubunge/Daylog.git` (기본 브랜치: `master`, 배포 아티팩트: `Daylog-debug.apk` + `version.json`)

## 2. 실행 및 빌드 환경

| 항목 | 사양 / 버전 |
| :--- | :--- |
| Kotlin / Compose Plugin / Serialization | `2.0.21` |
| AGP / Gradle | `8.7.3` / `8.9` (`gradlew` 스크립트 미포함 — CI `gradle/actions/setup-gradle@v4` 또는 로컬 Gradle 8.9 사용) |
| Java / JVM Target | `JDK 17` |
| Android SDK | `minSdk = 24`, `compileSdk = 35`, `targetSdk = 35` |
| Compose BOM | `2024.12.01` (Material 3, `material-icons-extended`) |
| 핵심 라이브러리 | `androidx.work:work-runtime-ktx:2.10.0`, `com.squareup.okhttp3:okhttp:4.12.0`, `androidx.exifinterface:exifinterface:1.3.7`, `kotlinx-coroutines-android:1.9.0`, `kotlinx-serialization-json:1.7.3` |
| 단위 테스트 | `junit:junit:4.13.2`, `kotlinx-coroutines-test:1.9.0` (순수 JVM 테스트 12개 파일, 총 **47건** `@Test`, Robolectric 미사용) |
| 상태 및 의존성 관리 | `App.onCreate()` 수동 전역 싱글턴(`App.companion` `lateinit var`) + `StateFlow` 단방향 반응형 UI |

### 권한 및 매니페스트 컴포넌트 (`AndroidManifest.xml`, `<uses-permission>` 21개 + 서비스 권한 1개)
- **네트워크 / 인앱 업데이트**: `INTERNET`, `ACCESS_NETWORK_STATE`, `REQUEST_INSTALL_PACKAGES`
- **사진 / 통화 녹음 오디오 / EXIF 원본 위치**: `READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_MEDIA_AUDIO`, `ACCESS_MEDIA_LOCATION`, `READ_EXTERNAL_STORAGE`(`maxSdkVersion="32"`)
- **통화 / 연락처 / 문자 / 달력**: `READ_CALL_LOG`, `READ_CONTACTS`, `READ_SMS`, `READ_CALENDAR`
- **위치 / 백그라운드 작업 / 알림**: `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `SCHEDULE_EXACT_ALARM`, `BIND_NOTIFICATION_LISTENER_SERVICE`(서비스 선언)
- **주요 컴포넌트**:
  - `ui.MainActivity`: `singleTask` 런처 + 외부 앱 공유(`ACTION_SEND` `text/plain`·`image/*`, `ACTION_SEND_MULTIPLE` `image/*`) 수신
  - `collector.DaylogNotificationListener`: 실시간 금융/간편결제 푸시 및 13종 SNS/메신저 알림 포착 서비스
  - `location.LocationTrackerService`: `foregroundServiceType="location"` 백그라운드 저전력 GPS 수집 서비스
  - `androidx.work.impl.foreground.SystemForegroundService`: `foregroundServiceType="dataSync"` (`tools:node="merge"`, Android 14+ 예약 스캔/요약 포그라운드 실행 필수 선언)
  - `collector.ScheduledScanReceiver`: `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `ACTION_RUN_SCHEDULED_SCAN` 수신 후 다음 알람 재등록 및 `ScheduledScanWorker` 실행
  - `androidx.core.content.FileProvider`: `${applicationId}.fileprovider` (JSON 백업 공유 및 인앱 업데이트 APK 설치 URI 발급)

### CI/CD 파이프라인 (`.github/workflows/android-build.yml`)
- **트리거**: `master` 브랜치 `push` / `pull_request`, 수동 `workflow_dispatch` (문서 전용 커밋은 `[skip ci]`로 제외).
- **버전 규칙**: `VERSION_CODE = 100 + GITHUB_RUN_NUMBER`, `VERSION_NAME = 2.0.${GITHUB_RUN_NUMBER}`, `BUILD_ID = git short sha(7자)`.
- **서명 및 배포**: 저장소의 고정 `app/debug.keystore`로 서명하여 설치 시 기존 앱 데이터를 유지한 덮어쓰기가 가능하며, 빌드 성공 시 `app-debug-apk` 아티팩트(30일) 업로드 및 GitHub Releases `latest` 태그에 `Daylog-debug.apk`와 인앱 업데이트 메타데이터 `version.json`을 자동 게시한다.
- **실패 진단 자동화**: 빌드/테스트 실패 시 컴파일 에러와 마지막 400줄 로그를 `ci-logs/last-build-errors.md`에 자동 커밋(`[skip ci]`)한다.

## 3. 디렉터리 트리
```text
Daylog/
├── .github/workflows/android-build.yml
├── AGENTS.md                                      # 에이전트 필수 선독 규칙 및 Do Not Touch 요약
├── README.md
├── ci-logs/last-build-errors.md                   # CI 실패 시 자동 기록되는 진단 로그
├── docs/handoff/                                  # LLM/개발자 인수인계 4종 문서
│   ├── 01_ARCHITECTURE.md
│   ├── 02_INTERFACE_SPEC.md
│   ├── 03_DECISIONS_AND_GOTCHAS.md
│   └── 04_HANDOFF_STATUS.md
├── gradle/wrapper/gradle-wrapper.properties       # (※ gradlew/gradlew.bat 미포함)
└── app/
    ├── build.gradle.kts / debug.keystore / proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── res/xml/file_paths.xml             # FileProvider 공유 경로(cacheDir updates/백업 등)
        │   └── java/com/aiutil/daylog/
        │       ├── App.kt                         # 크래시 핸들러·스토어·수집기·AI·코디네이터·업데이터 초기화
        │       ├── model/Models.kt                # 직렬화 도메인 모델, 설정, 스캔/오류 로그 데이터 클래스
        │       ├── ai/GeminiClient.kt             # Gemini 5대 기능, Files API 스트리밍, 429 쿨다운/키 분기
        │       ├── collector/
        │       │   ├── DataIngestCoordinator.kt   # 수집·저장 시점 통화요약 파이프라인, 실시간 옵저버, 체이닝 조율
        │       │   ├── PhoneDataCollector.kt      # 사진 EXIF, 통화+4경로 녹음 1:1 매칭, SMS/MMS/RCS, 구글 달력
        │       │   ├── SmsSpamFilter.kt           # 스팸 차단, 결제 분리, RCS RBM JSON 추출, 잔액 회피 파서
        │       │   ├── DaylogNotificationListener.kt
        │       │   ├── ScheduledScanPlanner.kt    # 30일 상한 스캔 윈도우·커서·알람 시각·통계 로그 계산
        │       │   ├── ScheduledScanScheduler.kt  # AlarmManager 예약 + WorkManager 즉시/30초 지연 이어하기 큐잉
        │       │   ├── ScheduledScanReceiver.kt
        │       │   └── ScheduledScanWorker.kt     # 10일 청크 백그라운드 수집·요약 및 최대 8라운드 연속 이어하기
        │       ├── data/
        │       │   ├── AppErrorLogStore.kt        # AppErrorLogStore(250건 원자적 저장) + 전역 AppLogger/크래시 핸들러
        │       │   ├── DaylogStore.kt             # 일자별 DayRecord 영구 저장소
        │       │   ├── LocationVisitStore.kt      # GPS 체류 샘플(5,000건) 및 장소 별칭 저장소
        │       │   ├── ScanHistoryStore.kt        # 날짜별 스캔/통화요약 현황(730일) 및 예약 실행 로그(20건)
        │       │   ├── SettingsStore.kt           # SharedPreferences 설정 저장소 (30일 상한 자동 클램핑)
        │       │   └── SnsCaptureStore.kt         # 실시간 결제·SNS 알림 버퍼 저장소 (3,000건)
        │       ├── location/
        │       │   ├── LocationTrackerService.kt
        │       │   ├── PlaceVisitEngine.kt        # GPS 150m 체류 병합 및 사진 EXIF 클러스터 통합
        │       │   ├── PlaceClassifier.kt         # 9개 장소 카테고리 추론 및 심야/장기체류 상가 오탐 억제
        │       │   ├── GeocodingHelper.kt         # Geocoder → Overpass(90m) → Nominatim 3단 역지오코딩·캐시
        │       │   └── GeoUtils.kt
        │       ├── update/AppUpdater.kt           # GitHub latest version.json 조회·APK 스트리밍 다운로드·설치
        │       ├── util/DateUtils.kt
        │       └── ui/
        │           ├── MainActivity.kt / AppRoot.kt
        │           ├── calendar/CalendarScreen.kt
        │           ├── feed/FeedScreen.kt         # 카테고리 스코프 격리 검색 및 일치 스니펫/통화요약 미리보기
        │           ├── places/PlacesScreen.kt
        │           ├── editor/DayDetailSheet.kt
        │           ├── components/ (CallRecordingPlayer, DaylogComponents, PlacesMapOverlay, UpdateComponents)
        │           ├── settings/ (SettingsSheet, SettingsScheduleComponents, SettingsErrorLogComponents)
        │           └── theme/Theme.kt
        └── test/java/com/aiutil/daylog/           # 12개 단위 테스트 스위트 (총 47건)
```

## 4. 핵심 데이터 흐름 (수집 · 저장 시점 선제 요약 & 검색 아키텍처)

> [!IMPORTANT]
> 통화 녹음 AI 요약은 사용자가 특정 날짜 화면을 열어볼 때 뒤늦게 생성하는 방식이 아니라, **데이터 수집·불러오기·저장 파이프라인(`DataIngestCoordinator`) 및 실시간 통화 종료 감지 시점에 선제적으로 생성·저장**하여 언제든 `전체 기록(FeedScreen)`에서 통화 내용으로 즉시 검색할 수 있도록 설계되어 있습니다. (단, 모바일 데이터 및 무료 API 쿼터 보호를 위해 `autoAiOnDataLoad` / `autoScanAiSummary` 및 `autoAiWifiOnly` 게이트를 따릅니다.)

```mermaid
flowchart TD
  SRC1["MediaStore 사진+EXIF / CallLog+4경로 녹음(ixio·T전화·Call·SAF) / SMS·MMS·RCS / 구글 달력"] --> COL["PhoneDataCollector.collectBatch()"]
  OBS["CallLog & MediaStore.Audio ContentObserver (통화 종료 8초 디바운스)"] --> COORD
  SRC2["DaylogNotificationListener (금융 결제·13종 SNS)"] --> SNS["SnsCaptureStore"]
  SRC3["LocationTrackerService (FUSED/GPS, 기본 3분·80m)"] --> GPS["LocationVisitStore"]
  COL --> SPAM["SmsSpamFilter (스팸 차단 / 결제 분리 / RBM JSON 추출)"]
  SPAM --> COORD["DataIngestCoordinator (앱 전역 IO 스코프 + Mutex + Wi-Fi/쿼터 예산)"]
  SNS --> COORD
  GPS --> PLACE["PlaceVisitEngine + PlaceClassifier + GeocodingHelper"]
  PLACE --> COORD
  COORD --> STORE["DaylogStore (daylog_records_v2.json)"]
  COORD --> GEM["GeminiClient (<=12MB 인라인 / >12MB Files API + 429 65초 쿨다운)"]
  GEM -->|aiCallSummary & aiSummary 즉시 반영| STORE
  COORD --> HIST["ScanHistoryStore (날짜별 통화·녹음·요약 건수 이력)"]
  GEM --> CHAIN["미요약 통화 잔여 시 ScheduledScanWorker 30초 지연 체이닝 (최대 8라운드)"]
  STORE --> UI["CalendarScreen / DayDetailSheet (인앱 녹음 재생) / FeedScreen (카테고리 스코프 검색) / PlacesScreen"]
```

## 5. 핵심 파일 · 클래스 · 함수 매핑표

| 패키지 | 파일 | 핵심 클래스 / 함수 및 역할 |
| :--- | :--- | :--- |
| 루트 | `App.kt` | `AppLogger.installUncaughtExceptionHandler()` 최우선 설치 후 6개 스토어, `GeocodingHelper`, `PhoneDataCollector`, `GeminiClient`, `DataIngestCoordinator`(실시간 옵저버 등록 + 미요약 보충), `AppUpdater`, `ScheduledScanScheduler` 초기화 |
| `ai` | `GeminiClient.kt` | `summarizeDayFacts`, `askAboutRecords`(`aiCallSummary` 우선순위 포함), `analyzePhoto`, `inferPlaceCategoryAndPoi`(Search Grounding→JSON 폴백), `summarizeCallRecordingWithDiagnostic`(인라인/Files API + `MediaStore.Audio` 폴백), `parseRateLimitHint`(RPM 65초 대기 vs RPD 즉시 중단) |
| `collector` | `PhoneDataCollector.kt` | `collectBatch`(고속 배치 조회), `queryCallRecordings`(4단 녹음 탐색), `classifyRecordingSource`(`ixio`·`TPhoneCallRecords` 최우선 `2`), `parseRecordingTimestampMs`(4종 날짜 파싱), `matchCallsToRecordings`(타인 번호 배제 + 점수 내림차순 1:1 매칭), `queryRcsLogs`, `collectCalendarMonth` |
| `collector` | `DataIngestCoordinator.kt` | `ensureRealtimeObserversRegistered`(8초 디바운스 최근 2일 자동 수집), `ingestSingleDate`, `ingestDateKeysSuspend`(10일 청크 수집·통화요약·브리핑), `launchBatchIngestInAppScope`, `runScheduledSummaryContinuationSuspend`, `launchCatchUpForSavedRecords` |
| `collector` | `SmsSpamFilter.kt` | `isSpamOrNoiseSms`, `isPaymentOrBankSms`, `extractReadableMessageText`(삼성 RCS RBM JSON 재귀 추출), `parsePaymentDetail`(`잔액`/`누적` 회피 결제 금액 추출) |
| `collector` | `ScheduledScanPlanner.kt` / `Scheduler` / `Receiver` / `Worker` | `MAX_AUTO_SCAN_CHUNK_DAYS = 30` 윈도우·커서 계산, `AlarmManager` 정확한 시각 예약, `WorkManager` `dataSync` 포그라운드 실행 및 `enqueueSummaryContinuation`(30초 지연, 최대 8라운드 이어하기) |
| `data` | `AppErrorLogStore.kt` / `DaylogStore.kt` / `SettingsStore.kt` / `ScanHistoryStore.kt` / `LocationVisitStore.kt` / `SnsCaptureStore.kt` | 전역 오류/진단 로거(`AppLogger`, 250건 `.tmp` 원자적 저장), 날짜별 기록 CRUD, 설정(`autoScanChunkDays` 1~30 자동 클램핑), 스캔/통화요약 현황 달력 데이터, GPS 방문·별칭, 실시간 알림 캡처 영속화 |
| `location` | `LocationTrackerService.kt` / `PlaceVisitEngine.kt` / `PlaceClassifier.kt` / `GeocodingHelper.kt` | 포그라운드 위치 추적, 150m 체류 병합 및 사진 위치 통합, 9개 카테고리 추론·심야 1층 상가 억제, `Geocoder`→`Overpass`→`Nominatim` 역지오코딩(캐시 400건) |
| `ui` | `AppRoot.kt` / `CalendarScreen.kt` / `FeedScreen.kt` / `SettingsSheet.kt` / `CallRecordingPlayer.kt` / `PlacesMapOverlay.kt` | 5그룹 계층형 설정(2모드 통합 불러오기 + 요약 현황 달력 + 디버그 로그 뷰어 + 업데이트), 카테고리별 스코프 격리 검색(`matchesFeedRecordFilterAndQuery` + 일치 스니펫), 인앱 오디오 플레이어(`AudioFocus` + 배속 + ±10초), 타일 기반 동선 지도 |
| `update` | `AppUpdater.kt` / `UpdateComponents.kt` | GitHub `latest` `version.json`(실패 시 Releases API 폴백) 버전 비교(`versionCode` + `buildId`), `.apk.part` 스트리밍 다운로드, `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 복귀 시 자동 설치 재개 |
