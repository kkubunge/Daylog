# 04. Daylog 작업 인계서 (기준일: 2026-12-21)

## 1. 완료된 기능 범위

1. **월간 달력 & 일자별 라이프로그 타임라인 (`CalendarScreen`, `DayDetailSheet`)**
   - 모노톤 월간 달력(좌우 스와이프 월 전환), 타임라인 좌우 스와이프 날짜 이동, 요약 건수 스트립(장소·사진·결제·통화·문자·SNS), 상단 고정 메모 및 구글 달력(`gcal_`) 종일/다일 일정 통합 표시, 전체화면 스와이프 사진 라이트박스.
2. **다중 소스 수집 & 통화 녹음 4단 매칭·인앱 재생 (`PhoneDataCollector`, `SmsSpamFilter`, `CallRecordingPlayerCard`)**
   - 사진 EXIF 원본 GPS 추출(`setRequireOriginal`), `Recordings/ixio` · `TPhoneCallRecords` · `Call` · SAF 4단 탐색 및 파일명 타임스탬프 기반 1:1 통화 녹음 매칭, 인앱 녹음 재생기(재생/일시정지, 슬라이더, `±10초`, `1x~2x` 배속, AudioFocus 제어).
   - SMS · LMS/MMS · 삼성 채팅+(RCS RBM JSON) 스팸 차단 및 카드/은행 승인 금액 분리(`잔액`/`누적` 오탐 회피), 실시간 금융 결제 푸시 및 13종 SNS 알림 리스너(플랫폼별 온/오프·제외 키워드), 외부 앱 텍스트/이미지 공유 수신.
3. **이동·체류 위치 엔진 & 네이티브 동선 지도 (`LocationTrackerService`, `PlaceVisitEngine`, `PlaceClassifier`, `PlacesMapOverlay`)**
   - 백그라운드 GPS 수집, 150m 체류 병합 및 사진 위치 클러스터 통합, `Geocoder`→`Overpass(90m)`→`Nominatim` 3단 역지오코딩(캐시 400건), 9개 장소 카테고리 분류 및 심야·장기 체류 1층 상가 오탐 억제, 장소 별칭(반경 설정)·단건 수동 수정, 외부 유료 SDK 없는 Compose 네이티브 OSM 타일 동선 지도.
4. **수집·저장 시점 AI 요약 파이프라인 & 대용량/할당량 방어 (`DataIngestCoordinator`, `GeminiClient`, `ScheduledScanWorker`)**
   - Gemini AI 5대 기능: ① 통화 녹음 요약(`<=12MB` 인라인 / `>12MB~500MB` Files API 32KB 스트리밍 업로드 후 원격 즉시 삭제), ② 일일 데이터 브리핑, ③ 자연어 기록 검색, ④ 사진/영수증 내용 읽기, ⑤ Google Search Grounding 주변 상호 추정.
   - 수집·불러오기·저장 시점 및 실시간 통화 종료(`ContentObserver` 8초 디바운스) 시 선제 요약 저장, 데이터 절약/Wi-Fi 전용 게이트, 1회 최대 30일 상한, 429 분당(65초 쿨다운 재시도) vs 일일(즉시 이월) 분리, 60건 이후 `WorkManager` 30초 지연 자동 이어하기(최대 8라운드), 설정 내 스캔·통화요약 완료/대기 현황 달력.
5. **카테고리 스코프 검색, 오프라인 디버그 로거 & 원터치 인앱 업데이트 (`FeedScreen`, `AppErrorLogStore`, `AppUpdater`)**
   - `aiCallSummary` 포함 전체 키워드 검색, 카테고리별 검색 스코프 엄격 격리 및 일치 스니펫 미리보기, 검색 결과 없음 3단 분기 UI.
   - 전역 `UncaughtExceptionHandler` 크래시 포착 + 250건 원자적 저장 디버그 로그 뷰어(필터·복사·공유, API 키 쿼리 마스킹), 전체 기록 JSON 백업 내보내기, GitHub `latest` `version.json` 기반 원터치 인앱 OTA 업데이트.

---

## 2. 주요 개발 마일스톤 요약
- `2026-11-17 ~ 11-23`: 심야 상가 POI 오탐 억제, 구글 달력 연동, SNS 플랫폼/제외 키워드 설정, 예약 백그라운드 스캔 도입.
- `2026-11-30 ~ 12-01`: `Recordings/ixio`·`TPhoneCallRecords` 4단 녹음 매칭, 수집·저장 시점 즉시 통화 요약(`DataIngestCoordinator` + 실시간 `ContentObserver`), 원터치 인앱 업데이터, Files API 스트리밍 업로드, 전역 디버그 로그 뷰어 및 데이터 절약 토글 추가.
- `2026-12-03`: Wi-Fi/모바일 배치 예산 세분화, `AQ.*`/`AIza*` 엔드포인트 정제(`gemini-3.8` 반영), 429 65초 쿨다운/일일 한도 구분, 60건 이후 `WorkManager` 자동 이어하기(8라운드), 스캔 달력 통화 요약 현황 표시, 무료 키 기준 1회 30일 상한 적용.
- `2026-12-11 ~ 12-15`: 통화 상세 인앱 녹음 플레이어(`CallRecordingPlayerCard`) 추가, `FeedScreen` 카테고리별 검색 스코프 일치 및 일치 항목 미리보기·빈 결과 UI 개선.

---

## 3. 보안 점검 현황 및 알려진 한계 (Security & Known Limitations)

### 3.1 현재 적용된 보안 조치
- 저장소 내 하드코딩된 API 키·토큰·개인정보 **0건** (`.gitignore` 및 코드 전수 확인).
- `GeminiClient` 진단 로깅 시 URL의 `?key=` 파라미터를 제거하고 키 접두사 유형(`AIza*`/`AQ.*`)만 기록하여 디버그 로그 공유 시 API 키 평문 노출 차단.
- Files API 업로드 오디오는 `finally` 블록에서 즉시 원격 삭제 처리하며, 모든 라이프로그 데이터는 외부 서버 전송 없이 기기 내부 저장소(`filesDir`)에만 보관.

### 3.2 미완성 / 알려진 한계 (향후 보완 대상)
- 코드 내 `TODO` / `FIXME` / `HACK` 주석 **0건**.
- **백업 JSON 가져오기(Import/복원) 미구현**: 현재는 JSON 내보내기(`shareBackupJson`)만 구현되어 있어 기기 초기화·변경 시 앱 내 복원 메뉴가 필요함.
- **`geminiApiKey` 로컬 평문 저장 및 자동 백업·쿼리 전달 주의**: 앱 내부 전용 `SharedPreferences("daylog_v2_settings", MODE_PRIVATE)`에 저장되어 일반 앱은 접근할 수 없으나, `AndroidManifest.xml`의 `android:allowBackup="true"`에 대한 `dataExtractionRules`/`fullBackupContent` 제외 규칙이 없어 OS 클라우드 자동 백업 노출 리스크가 있고, `resolveGeminiEndpoints`가 `?key=` URL 쿼리를 `x-goog-api-key` 헤더와 중복 전달하고 있음(루팅 대비 Android Keystore 암호화 및 헤더 전용 전환 권장).
- **원자적 파일 쓰기 일부 미적용**: `AppErrorLogStore`는 `.tmp` → `renameTo` 원자적 교체를 사용하나, `DaylogStore` · `LocationVisitStore` · `SnsCaptureStore` · `ScanHistoryStore` 4종은 직접 `writeText`를 사용 중임.
- **로컬 Gradle Wrapper 스크립트(`gradlew`, `gradlew.bat`, `gradle-wrapper.jar`) 미포함**: CI(`gradle/actions/setup-gradle@v4`) 또는 로컬 설치 Gradle 8.9에 의존.
- **Gemini 모델 목록 하드코딩 & 계측 테스트 부재**: 모델 우선순위가 `GeminiClient.kt` 상수로 고정되어 있으며, `app/src/androidTest` UI/계측 테스트는 아직 없음.
- **과거 CI 실패 로그 파일 잔존**: `ci-logs/last-build-errors.md`에 과거 커밋(`9ca03305`)의 빌드 실패 로그가 남아 있으나, 최신 기능 커밋(`9d3dfc1`) 기준 CI 빌드는 정상 통과 상태임.

---

## 4. 테스트 및 빌드 검증 방법

```bash
cd d:\99_MyPJT\GoogleAI_PJT\Daylog
gradle testDebugUnitTest assembleDebug --stacktrace --no-daemon
```

- **단위 테스트 스위트 12종 (총 47건 `@Test` — 실측 일치)**:
  1. `ai/GeminiClientTest.kt` (9건) — 엔드포인트 우선순위, `AIza*`/`AQ.*` 키 분기, 자연어 검색 JSON 파싱, 컨텍스트 생성, 오디오 매직바이트/MIME 정규화, 429 RPM/RPD 대기 시간 파싱
  2. `collector/PhoneDataCollectorHelperTest.kt` (6건) — 스크린샷 판별, 구글 달력 종일/다일 확장, SNS 플랫폼/키워드 필터, `ixio`·`TPhoneCallRecords` 최우선 인식, 파일명 타임스탬프 파싱 및 백업 복원 파일 1:1 매칭, 통화 요약 키워드 검색
  3. `location/PlaceVisitEngineTest.kt` (5건) — GPS 150m 체류 누적, 사진 클러스터링, 별칭 매칭, 주소 폴백 정제
  4. `ui/components/CallRecordingPlaybackHelperTest.kt` (5건) — 재생 시간 포맷, 탐색 위치 클램핑, 배속 순환, URI 파일명 추출, 재생 오류 분류
  5. `collector/ScheduledScanPlannerTest.kt` (4건) — 30일 상한 클램핑 및 일일 역방향 커서 계산, 알람 시각 계산, 스캔 로그 통화/녹음/요약 건수 집계
  6. `location/PlaceClassifierTest.kt` (4건) — 카테고리 추론 및 심야·장기 체류 1층 상가 오탐 억제
  7. `collector/SmsSpamFilterTest.kt` (3건) — 스팸 차단, 결제 문자 금액(`잔액`/`누적` 회피) 파싱, RCS RBM JSON 추출
  8. `ui/feed/FeedSearchTest.kt` (3건) — 카테고리 스코프 격리 검색, 일치 스니펫 추출, 빈 상태 사유 분기
  9. `update/AppUpdaterTest.kt` (3건) — `versionCode` 및 `buildId` 기반 신규 버전 판별
  10. `collector/DataIngestBudgetTest.kt` (2건) — Wi-Fi/모바일·예약/수동 배치 예산 및 이어하기 체이닝 조건 검증
  11. `data/AppErrorLogStoreTest.kt` (2건) — 로그 저장·재로딩 최신순/상한·초기화 및 공유 텍스트 포맷팅 검증
  12. `util/DateUtilsTest.kt` (1건) — 날짜 키 및 기간 계산 검증
- **기대 결과**: `47 tests completed, 0 failed` 및 `app/build/outputs/apk/debug/app-debug.apk` 생성.

---

## 5. 다음 개발 시작점 (Next Steps)
1. **백업 JSON 가져오기(Import / 병합·덮어쓰기 복원)** 기능을 `DaylogStore`와 `SettingsSheet > 백업 및 초기화`에 추가(선택적 암호화 백업 검토).
2. `DaylogStore`, `LocationVisitStore`, `SnsCaptureStore`, `ScanHistoryStore` 4개 저장소에 `.tmp` → `renameTo` 원자적 저장 패턴을 공통 적용하고, `geminiApiKey`의 Android Keystore 기반 암호화, `dataExtractionRules`/`fullBackupContent`에서의 `daylog_v2_settings` 백업 제외, `x-goog-api-key` 헤더 전용 인증 전환을 검토.
3. 저장소에 `gradlew` / `gradlew.bat` 래퍼를 포함해 로컬 단독 빌드 편의성을 높이고, 설정 화면에서 우선 호출할 Gemini 모델명을 선택/수정할 수 있도록 외부화.
4. 수년 치 라이프로그 누적 시 메모리·I/O 최적화를 위한 연·월별 JSON 샤딩 또는 Room(SQLite FTS 전문 검색) 마이그레이션 검토.
