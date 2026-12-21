# 03. Daylog 의사결정 기록(ADR) 및 함정/제약 (Do Not Touch)

## 1. 핵심 기술적 의사결정 (ADR)

### ADR-1. "페이지 열람 시 지연 요약" 폐기 → "수집·저장 시점 선제 요약 & 전체 검색 인덱싱" 전환
- **배경**: 초기에는 특정 날짜 화면을 열 때 UI 코루틴에서 통화 녹음 요약을 비동기로 호출해, 사용자가 일일이 열어보지 않은 과거 날짜의 통화 내용은 `전체 기록(FeedScreen)`에서 검색되지 않았고 화면 전환 시 요약이 중단되었다.
- **결정**: 앱 전역 스코프(`SupervisorJob + Dispatchers.IO`)의 `DataIngestCoordinator`를 도입해 ① 예약/수동 데이터 수집·저장 시점, ② `CallLog`·`MediaStore.Audio` `ContentObserver` 실시간 통화 종료 감지 시점(8초 디바운스), ③ 앱 시작·API 키 등록 보충 시점에 통화 요약을 미리 저장하고, `FeedScreen`과 `GeminiClient.askAboutRecords` 검색 인덱스에 `aiCallSummary`를 포함시켰다.

### ADR-2. `Recordings/ixio` · `TPhoneCallRecords` 4단 탐색 및 파일명 타임스탬프 우선 1:1 매칭
- **배경**: ① `MediaStore`의 `BUCKET_DISPLAY_NAME`은 직속 폴더명(`ixio`)만 반환하고 LG U+ 익시오 녹음 파일명에는 `통화/녹음` 키워드가 없어 기존 필터에서 100% 누락됨. ② 스마트 스위치·백업 복원 시 파일의 `DATE_MODIFIED`가 복원 시각으로 변경되어 과거 기간 `BETWEEN` 쿼리에서 탈락함. ③ 인접 시간대 연속 통화에서 단순 `firstOrNull` 시간 근접 매칭을 쓰면 다른 상대방 녹음이 오매칭됨.
- **결정**: `DATE_MODIFIED` DB WHERE 절을 제거하고 `MediaStore.Audio` → `MediaStore.Files` → 표준 9개 폴더(`Recordings/ixio`, `Recordings/TPhoneCallRecords` 등 `priority = 2` 최우선) → SAF 트리 4단 스캔을 수행한다. 파일명 속 4종 날짜 패턴을 파싱해 복원 파일을 매칭하고, 타임스탬프 숫자를 제거한 뒤 번호를 대조(타인 전화번호 명시 시 `-1` 즉시 배제)하여 점수 내림차순 1:1 그리디 배정을 적용했다.

### ADR-3. 무료 API 할당량 보호 & 모바일 데이터 절약 게이트
- **배경**: 앱 실행·날짜 터치마다 전체 스캔과 AI 요약이 무조건 돌거나 100~180일치를 한 번에 스캔하면 모바일 데이터 과다 소모 및 무료 API 키 429 할당량 고갈이 발생했다.
- **결정**: `autoLoadOnLaunch = false`, `autoLoadOnDateSelect = false`, `autoAiOnDataLoad = false`, `autoAiWifiOnly = true`를 기본값으로 두고(예약 스캔은 `autoScanAiSummary = true` + Wi-Fi 조건), 1회 스캔/예약 일수 상한을 **최대 30일(`MAX_AUTO_SCAN_CHUNK_DAYS = 30`)**로 하드 클램핑했다.

### ADR-4. HTTP 429 분당(RPM/TPM) vs 일일(RPD) 할당량 구분 및 65초 쿨다운 + 60건 체이닝
- **배경**: 3~4초 짧은 재시도로는 Gemini의 1분 슬라이딩 윈도우 할당량이 해제되지 않아 연쇄 실패했고, 반대로 일일 한도(RPD) 소진 시 대기 재시도는 무의미했다. 또한 1회 배치 예산(60건) 초과 시 잔여 통화가 미요약 상태로 남았다.
- **결정**: `parseRateLimitHint`로 일일 한도(`PerDay`/`daily`)는 즉시 중단·이월하고, 분당 한도는 서버 안내 시간+2초 버퍼(미추출 시 기본 **65초**) 대기 후 최대 2회 재시도한다. 정상 예산 도달 후 미요약 통화가 남으면 `WorkManager` 30초 지연 이어하기(`MAX_CONTINUATION_ROUNDS = 8`)로 자동 연쇄 처리한다.

### ADR-5. 대용량 통화 녹음(`> 12MB`) Gemini Files API 32KB 스트리밍 업로드 전환
- **배경**: 장시간 고음질 통화 녹음을 Base64 `inlineData`로 읽으면 메모리 크기가 33% 이상 팽창해 모바일 힙 OOM 또는 20MB 요청 제한 오류가 발생했다.
- **결정**: `<= 12MB`는 `inlineData`, `> 12MB ~ 500MB`는 키 접두사 무관하게 Files API Resumable 32KB 청크 스트리밍 업로드 후 `ACTIVE` 폴링·추론을 수행하고 `finally`에서 원격 파일을 즉시 `DELETE`한다(실패 시 `<= 15MB`에 한해 인라인 1회 폴백).

### ADR-6. Scoped Storage 대응 `MediaStore.Audio` URI 폴백 및 인앱 녹음 플레이어
- **배경**: `file://` 또는 `MediaStore.Files` 기반 URI는 Android 13+ Scoped Storage 정책상 요약 읽기나 재생 시 `SecurityException`이 발생할 수 있었다.
- **결정**: `GeminiClient`와 인앱 `CallRecordingPlayerCard`(AudioFocus 제어, 배속 `1x~2x`, `±10초` 탐색) 양쪽에 `DISPLAY_NAME` 기반 `MediaStore.Audio` 역조회 폴백을 공통 적용했다.

### ADR-7. `FeedScreen` 카테고리별 검색 스코프 엄격 격리 및 빈 상태 3단 분기
- **배경**: `문자` 필터를 켜고 `"택배"`를 검색했는데 통화 요약에 `"택배"`가 들어 있는 날이 노출되거나, 검색어 불일치 시 `"일괄 스캔을 실행하세요"`라는 오해 유발 안내가 표시되었다.
- **결정**: 필터가 `ALL`이 아닐 때는 선택된 카테고리 데이터 필드 내부에서만 검색어 일치를 판정(`matchesFeedRecordFilterAndQuery`)하고 일치 스니펫만 카드에 노출하며, 빈 화면은 `NO_STORED_RECORDS` / `NO_FILTER_MATCH` / `NO_SEARCH_RESULTS`로 정확히 분기했다.

### ADR-8. 오프라인 크래시·진단 로거 (`AppLogger`) & 무서버 인앱 업데이터 (`AppUpdater`)
- **배경**: 실기기 백그라운드 스캔·API 오류를 PC ADB 연결 없이 즉시 확인하고, GitHub 새 빌드 배포 시 브라우저 다운로드 번거로움 없이 기존 데이터를 유지한 채 업데이트해야 했다.
- **결정**: `UncaughtExceptionHandler`와 원자적 `.tmp` 저장(`AppErrorLogStore`, 250건) 기반 인앱 로그 뷰어를 탑재하고, 고정 `app/debug.keystore` + GitHub `latest` `version.json` 기반 원터치 인앱 업데이터를 구축했다.

---

## 2. 건드리면 안 되는 제약 (Do Not Touch)

1. **`Google Search Grounding`과 `responseMimeType: "application/json"` 동시 전송 절대 금지**:
   - `GeminiClient.buildTextRequestBody`의 `if (jsonMime && !useGoogleSearch)` 가드를 제거하면 Gemini API가 즉시 HTTP 400 오류로 거부한다.
2. **`AIza*` 키의 `aiplatform.googleapis.com` 호출 차단(`selectEndpointsForApiKey`) 유지**:
   - 해제 시 `generativelanguage`에서 발생한 실제 `429` 할당량 오류가 `aiplatform`의 `403 Permission Denied`에 가려져 65초 쿨다운과 진단 로그가 무력화된다.
3. **진단 로그 기록 시 API 키 쿼리 제거(`url.substringBefore("?")`) 및 Files API `finally` 원격 파일 삭제 유지 (보안 필수)**:
   - 전체 요청 URL을 그대로 `AppLogger`에 남기면 사용자가 디버그 로그를 복사·공유할 때 실제 `geminiApiKey`가 평문 유출된다. 또한 `deleteUploadedFile`을 빼면 통화 녹음이 원격 서버에 남는다.
4. **`AndroidManifest.xml`의 `SystemForegroundService` `foregroundServiceType="dataSync"` 병합 및 비-suspend 진행 알림 갱신 유지**:
   - 매니페스트 병합 선언을 지우면 Android 14+(SDK 34+)에서 `MissingForegroundServiceTypeException` 크래시가 나며, `ScheduledScanWorker`의 일반 콜백(`onProgressText`) 안에서 `suspend fun setForeground()`를 호출하면 컴파일이 실패한다(`NotificationManager.notify` 사용 유지).
5. **순수 JVM 단위 테스트 대상 헬퍼 함수 내 Android 프레임워크 정적 호출 금지 & 중첩 클래스 위치 유지**:
   - `app/src/test`는 Robolectric이 없으므로 `internal` 테스트 대상 순수 함수 안에 `Uri.parse`, `Log.d`, `Environment` 등을 넣으면 CI `testDebugUnitTest`가 즉시 실패한다. 또한 `PhoneDataCollector.AudioRecordingInfo` 및 `CallMatchCandidate`를 `companion object` 내부로 옮기면 테스트 참조가 깨진다.
6. **`MAX_AUTO_SCAN_CHUNK_DAYS = 30` 및 `SettingsStore.clampSettings` 유지**:
   - 기존 저장된 설정 JSON에 `100`일 등이 남아 있어도 로드 시 `30`일로 클램핑되어야 무료 API 키 쿼터 폭발을 막는다.
7. **사진 EXIF GPS 추출 시 `MediaStore.setRequireOriginal(uri)`(Android 10+) 및 심야 상가 오탐 억제 규칙 유지**:
   - `setRequireOriginal`을 빼면 Android가 위·경도를 `0.0`으로 마스킹해 과거 사진 기반 장소 복원이 전부 실패하며, `PlaceClassifier` / `GeocodingHelper`의 심야·장기 체류 상가 억제 로직을 완화하면 아파트·자택이 1층 편의점/카페로 오분류된다.
8. **고정 `app/debug.keystore` 교체·삭제 금지 및 직렬화 모델 기존 필드명 변경 금지**:
   - 키스토어가 바뀌면 서명 불일치로 인앱 업데이트가 실패해 기기 내 라이프로그를 삭제 후 재설치해야 하며, `@Serializable` 모델에 새 필드를 추가할 때는 반드시 기본값(`= ...`)을 부여해 하위 호환성을 유지해야 한다.
9. **백업 JSON(`shareBackupJson`)에 설정·API 키 혼입 금지 및 `allowBackup="true"` 보안 주의**:
   - `shareBackupJson()`은 `DaylogStore.exportJson()`만 직렬화해야 하며, 향후 백업/복원 기능을 확장할 때도 `DaylogSettings.geminiApiKey`가 백업 파일에 평문으로 포함되지 않도록 유지해야 한다. 또한 `AndroidManifest.xml`의 `android:allowBackup="true"`로 인해 OS 자동 백업에 `daylog_v2_settings`가 포함될 수 있으므로 백업 규칙 변경 시 제외 대상을 반드시 점검해야 한다.

---

## 3. 해결된 주요 트러블슈팅 이력

| 커밋 | 증상 / 문제 | 근본 원인 | 해결 방법 |
| :--- | :--- | :--- | :--- |
| `6d8fdf2` | `Recordings/ixio` 녹음 매칭 0건 & 백업 복원 과거 녹음 매칭 실패 | `BUCKET_DISPLAY_NAME` 직속 폴더명(`ixio`)이 기존 키워드 필터에서 탈락하고 `DATE_MODIFIED BETWEEN` 쿼리가 복원 파일을 배제 | 4단 경로 통합 탐색(`ixio`·`TPhoneCallRecords` 최우선), `DATE_MODIFIED` DB 조건 제거 후 파일명 4종 타임스탬프 파싱 및 타인 번호 배제 1:1 매칭 적용 |
| `6425288` | CI `:app:compileDebugUnitTestKotlin` 컴파일 실패 | `AudioRecordingInfo`, `CallMatchCandidate`를 `companion object` 안에 선언해 `PhoneDataCollector.AudioRecordingInfo` 참조 불가 | 두 데이터 클래스를 `PhoneDataCollector` 클래스 직속 중첩 레벨로 이동 |
| `9ca0330` | 열람하지 않은 과거 날짜의 통화 내용이 전체 기록에서 검색되지 않음 | 날짜 화면 진입 시점에만 UI 스코프에서 요약이 실행되고 `FeedScreen` 검색 조건에 `aiCallSummary`가 누락됨 | `DataIngestCoordinator`(수집·저장 시 선제 요약 + 실시간 `ContentObserver`) 도입 및 `FeedScreen`/`askAboutRecords`에 `aiCallSummary` 인덱싱 추가 |
| `df1b771` | `ScheduledScanWorker.kt` 코루틴 컴파일 오류 | 일반 콜백(`(String) -> Unit`) 내부에서 `suspend fun setForeground()` 직접 호출 | 워커 시작 시 1회만 `setForeground()`를 호출하고 진행률 콜백은 비-suspend `updateProgressNotification()`(`mgr.notify`)으로 분리 |
| `83e9ff7` / `5f9ff44` | 대용량 통화 녹음 요약 OOM/실패 및 `AIza*` 키 429 원인 은폐 | Base64 인라인 메모리 팽창, `AQ.*` 키 Files API 미적용, `aiplatform` 폴백 403이 `generativelanguage` 429 오류를 덮어씀 | `>12MB` 전체 키 Files API 32KB 스트리밍 업로드 전환, `AIza*` 키 `aiplatform` 차단 및 `generativelanguage` 오류 우선순위(`priority = 6`) 부여 |
| `66f4d29` | 배치 예산 초과로 시도조차 안 된 통화가 같은 세션에서 영구 스킵됨 | `candidates` 전체 중 미요약 항목을 일괄 `failedCallIdsInSession`에 추가 | 실제 API 호출 후 비-429 실패 건에만 `onAttemptFailed(call.id)` 콜백을 호출하도록 분리 |
| `40ae4d6` / `81ca55a` | 60건 상한 이후 잔여 통화 방치 및 429 분당 한도 시 4초 재시도 연속 실패 | 단일 워커 종료 후 후속 체이닝 부재, 1분 RPM 윈도우보다 짧은 재시도 간격 | 잔여 통화 존재 시 30초 지연 `WorkManager` 자동 체이닝(최대 8라운드) 및 서버 `retryDelay` 기반 기본 65초 쿨다운 재시도(일일 한도는 즉시 이월) 구현 |
| `e5ac04b` / `9d3dfc1` | 카테고리 필터 검색 시 타 카테고리 항목 매칭 및 빈 검색 결과에 스캔 유도 문구 노출 | 필터와 검색어가 독립 OR처럼 동작하고 빈 화면 사유를 구분하지 않음 | `matchesFeedRecordFilterAndQuery` 카테고리 스코프 격리, 일치 스니펫 카드 미리보기, 빈 상태 3단 분기 UI 적용 |
