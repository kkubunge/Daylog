# 02. Daylog 인터페이스 및 프로토콜 명세

## 1. `GeminiClient` 호출 규격 (`ai/GeminiClient.kt`)
- **OkHttp 타임아웃 3종**:
  - `httpClient`(일반): connect `15s` / read `75s` / write `60s`
  - `uploadClient`(Files API): connect `15s` / read `120s` / write `300s`
  - `audioGenerateClient`(통화 추론): connect `15s` / read `240s` / write `180s`
- **엔드포인트 우선순위 (`resolveGeminiEndpoints`)**:
  1. `generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite`
  2. `generativelanguage.googleapis.com/v1beta/models/gemini-4-hydrogen`
  3. `generativelanguage.googleapis.com/v1beta/models/gemini-3.8`
  4. `aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.5-flash-lite`
  5. `aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.8`
- **키 접두사 분기 (`selectEndpointsForApiKey`)**:
  - `AIza*` 키: 1~3번(`generativelanguage`)만 호출 (`aiplatform` 불필요 403 차단).
  - `AQ.*` 키 및 기타: 1~3번 우선 → 실패 시 4~5번 폴백.
  - 쿼리 `?key=`와 헤더 `x-goog-api-key` 동시 전달.
- **통화 녹음 오디오 전송 (`summarizeCallRecordingWithDiagnostic`)**:
  - `<= 12MB`: Base64 `inlineData`.
  - `> 12MB ~ 500MB`: **Gemini Files API Resumable 스트리밍 업로드** (`POST /upload/v1beta/files` start → 32KB 청크 finalize → `ACTIVE` 최대 15회×1.5초 폴링 → `fileData` 추론 → `finally` `DELETE`). 실패 시 `<= 15MB`이면 `inlineData` 1회 폴백.
  - `resolveGeminiAudioMimeType`: 선두 64바이트 매직바이트 우선 판별(`amr`/`3gpp`/`mp4`/`wav`/`ogg`/`flac`/`mpeg`/`aac`).
- **429 RPM/TPM vs RPD(일일) 쿨다운 (`parseRateLimitHint`)**:
  - `"PerDay"`/`"per day"`/`"RequestsPerDay"`/`"daily"` → `isDailyQuota = true` (즉시 중단·이월).
  - 대기 시간: 본문 `retry in Xs`/`retryDelay` → `Retry-After` + 2초 버퍼(`5..90s`), 미추출 시 기본 **`65초`**.
  - 배치(`summarizePendingCalls`): 분당 한도 시 최대 2회 `15..75s` 쿨다운 재시도, 정상 건간 `1.2초` 딜레이.

## 2. 수집 · 필터 · 위치 · 예산 규격
- **통화 녹음 4단 탐색 & 1:1 매칭 (`PhoneDataCollector`)**: `MediaStore.Audio` → `MediaStore.Files` → 표준 9개 폴더(`ixio`, `TPhoneCallRecords` 최우선) → SAF 트리. 번호/이름 일치 시 `±15분`, 미일치 시 `±3분`. 점수 내림차순 1:1 그리디 배정.
- **스팸·결제 판별 (`SmsSpamFilter`)**: 하드 노이즈(`(광고)`, `인증번호`, `대출`, `당첨`) 즉시 차단 → 결제 동사+금액 통과 → RCS RBM JSON 재귀 텍스트 추출 → `extractPrimaryWonAmount`(직전 8자 `"잔액"`/`"누적"` 회피).
- **체류·분류·역지오코딩 (`PlaceVisitEngine`, `PlaceClassifier`, `GeocodingHelper`)**:
  - GPS `150m` 체류 누적, 사진 `180m`/`240분` 클러스터, GPS-사진 `250m`/`±30분` 중복 제거.
  - 심야/장기 체류(`>=180분` 또는 `22~05시 && >=45분`) 시 오프라인 결제 없는 1층 상가/카페/식당 오탐 억제.
  - 역지오코딩: `Geocoder`(2.5s) → Overpass 90m(2.8s, 주거지 bounds 우선/상가 페널티) → Nominatim(2.2s), 캐시 400건.
- **수집 예산 & 60건 체이닝 (`DataIngestCoordinator`)**:
  - 1회 예약/일괄 상한 **`30일`** (`ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS = 30`), 청크 10일.
  - 배치 통화 요약 예산: 예약+Wi-Fi **60건** / 예약+모바일 **15건** / 수동+Wi-Fi **40건** / 수동+모바일 **10건**.
  - 잔여 통화 존재 시 30초 지연 `WorkManager` 이어하기 체이닝(최대 8라운드).

## 3. JSON 로컬 저장소 스키마
| 저장소 | 위치 | 상한 | 쓰기 방식 |
| :--- | :--- | :--- | :--- |
| `daylog_records_v2.json` | `filesDir` | 무제한 | `synchronized` + `writeText` |
| `gps_visits.json` | `filesDir` | `5,000`건 | `synchronized` + `writeText` |
| `place_aliases.json` | `filesDir` | 무제한 | `synchronized` + `writeText` |
| `sns_captures_v2.json` | `filesDir` | `3,000`건 (180초 중복제거) | `synchronized` + `writeText` |
| `scan_history_v1.json` | `filesDir` | 날짜 730일 / 실행 20건 | `synchronized` + `writeText` |
| `app_error_logs_v1.json` | `filesDir` | `250`건 | `.tmp` → `renameTo` 원자적 |
| `daylog_v2_settings` | `SharedPreferences` | 단일 JSON (`geminiApiKey` 포함) | `apply()` |
| `daylog_geocache_v1` | `SharedPreferences` | `400`건 | `apply()` |

## 4. 필요 API 키 · 토큰 · 시크릿 참조표 (평문 금지)

| 항목 | 용도 | 저장 위치 | 공통 참고 |
| :--- | :--- | :--- | :--- |
| `DaylogSettings.geminiApiKey` | Gemini AI 5대 기능 | `SharedPreferences("daylog_v2_settings")` 평문 JSON | `GoogleAI_PJT\token.txt` (`Gemini API`) |
| `app/debug.keystore` | 고정 디버그 서명 키 | 저장소 커밋 (`!debug.keystore`) | 교체 금지 |

## 5. 타 프로젝트 이식 및 재사용 가이드
- **`SmsSpamFilter`**: Android 의존성 0 — 한국 카드/은행 SMS·MMS·RCS 결제 파서로 즉시 재사용.
- **`PlaceVisitEngine` + `PlaceClassifier` + `GeoUtils`**: 순수 Kotlin/JVM — GPS 체류 클러스터링/심야 오탐 억제 엔진.
- **`AppErrorLogStore` + `AppLogger` + `SettingsErrorLogComponents`**: 크래시 핸들러 포함 오프라인 디버그 로그 뷰어.
- **`GeminiClient`의 Files API 스트리밍 + `parseRateLimitHint`**: 대용량 오디오 & 429 방어 패턴.
