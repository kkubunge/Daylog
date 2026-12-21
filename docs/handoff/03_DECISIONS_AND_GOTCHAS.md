# 03. Daylog 의사결정 기록(ADR) 및 함정/제약 (Do Not Touch)

## 1. 기술적 의사결정 (ADR)

### ADR-1. 무료 API 할당량 방어 & 데이터 절약 기본값
- `autoLoadOnLaunch=false`, `autoLoadOnDateSelect=false`, `autoAiOnDataLoad=false`, `autoAiWifiOnly=true`, 1회 스캔 상한 **30일** 하드 클램핑.

### ADR-2. 429 분당(RPM/TPM) vs 일일(RPD) 구분 및 65초 쿨다운
- 4초 재시도로는 분당 윈도우가 풀리지 않으므로, 일일 한도는 즉시 중단·이월하고 분당 한도는 서버 안내+2초(기본 65초) 대기 후 최대 2회 재시도.

### ADR-3. 대용량 통화 녹음(`> 12MB`) Files API 스트리밍 전환
- Base64 `inlineData`의 33% 팽창 및 모바일 OOM을 방지하기 위해 `>12MB`는 키 접두사 무관하게 Files API 32KB 스트리밍 업로드 후 `finally`에서 삭제.

### ADR-4. Scoped Storage 대응 `MediaStore.Audio` URI 폴백
- `GeminiClient`와 `CallRecordingPlayer` 모두 `DISPLAY_NAME` 기반 `MediaStore.Audio` 폴백 조회 공통 적용.

### ADR-5. Wi-Fi 배치 예산 확장 및 미시도 항목 스킵 방지
- 실제 호출 후 비-429 실패 건만 `failedCallIdsInSession`에 추가(`onAttemptFailed` 콜백 분리).

### ADR-6. `FeedScreen` 카테고리별 검색 스코프 엄격 격리
- `ALL`이 아닐 때는 선택 카테고리 필드 내부에서만 검색어 일치를 판정(`matchesFeedRecordFilterAndQuery`).

### ADR-7. 전역 크래시 로거 (`AppLogger`) & Compose 네이티브 OSM 지도
- PC 없이 실기기 오류 추적을 위한 `UncaughtExceptionHandler` + 인앱 로그 뷰어. 유료 Google Maps SDK 대신 Wikimedia `@2x`/OSM 타일 Canvas 지도 구현.

## 2. 건드리면 안 되는 제약 (Do Not Touch)

1. **`Google Search Grounding` + `responseMimeType` 동시 전송 금지**: `buildTextRequestBody`의 `if (jsonMime && !useGoogleSearch)` 가드 유지.
2. **`AIza*` 키의 `aiplatform.googleapis.com` 호출 차단 유지**: 실제 429 오류가 `aiplatform` 403에 가려지는 현상 방지.
3. **`app/debug.keystore` 교체·삭제 금지**.
4. **`AndroidManifest.xml`의 `SystemForegroundService` `foregroundServiceType="dataSync"` 병합 유지**: Android 14+ `MissingForegroundServiceTypeException` 크래시 방지.
5. **`MAX_AUTO_SCAN_CHUNK_DAYS = 30` 및 `SettingsStore.clampSettings` 유지**.
6. **사진 EXIF GPS 읽기 시 `MediaStore.setRequireOriginal(uri)` 유지**: 누락 시 Android가 GPS 태그를 0으로 마스킹.
7. **심야/장기 체류 1층 상가 오탐 억제 규칙 유지** (`PlaceClassifier`, `GeocodingHelper.parseNearestOverpassPoi`).
8. **JSON 직렬화 기존 필드명 유지 & `ignoreUnknownKeys = true`**: 신규 필드 추가 시 반드시 기본값 부여.

## 3. 해결된 트러블슈팅 이력

| 증상 | 원인 | 해결책 |
| :--- | :--- | :--- |
| `ci-logs/last-build-errors.md` (`9ca03305`) 컴파일 오류 | `ScheduledScanWorker` 비-suspend 콜백 내부 `setForeground()` 호출 | 시작 시 1회만 `setForeground()`, 콜백은 일반 `updateProgressNotification()` 호출로 수정 완료 |
| 문자 필터 + "택배" 검색 시 통화 기록 노출 (`9d3dfc1`) | 전체 필드 검색 | 카테고리별 검색 스코프 격리 및 일치 스니펫 추출 적용 |
| 결과 없음 시 오해 유발 일괄 스캔 안내 (`e5ac04b`) | 빈 상태 사유 미분기 | `NO_SEARCH_RESULTS` / `NO_FILTER_MATCH` / `NO_STORED_RECORDS` 분기 |
| 미시도 통화 스킵 버그 (`66f4d29`) | 예산 초과 항목이 실패 목록 혼입 | `onAttemptFailed` 콜백 분리 |
