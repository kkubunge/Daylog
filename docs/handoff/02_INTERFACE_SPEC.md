# 02. Daylog 인터페이스 · 스키마 · 보안 명세

## 1. `GeminiClient` 통신 및 대용량 오디오 프로토콜 (`ai/GeminiClient.kt`)

### 1.1 OkHttp 클라이언트 타임아웃 3종 분리
| 클라이언트 | Connect | Read | Write | 용도 |
| :--- | :--- | :--- | :--- | :--- |
| `httpClient` | `15s` | `75s` | `60s` | 일일 브리핑, AI 검색, 사진 읽기, Grounding POI 추정, Files API 상태 폴링/삭제 |
| `uploadClient` | `15s` | `120s` | `300s` | 대용량 통화 녹음 Files API Resumable 스트리밍 업로드 |
| `audioGenerateClient` | `15s` | `240s` | `180s` | 통화 녹음 멀티모달 오디오 추론 (장시간 통화 디코딩 대기 대응) |

### 1.2 엔드포인트 우선순위 및 API 키 접두사 분기
- **전체 후보 (`resolveGeminiEndpoints`)**:
  1. `https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent`
  2. `https://generativelanguage.googleapis.com/v1beta/models/gemini-4-hydrogen:generateContent`
  3. `https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8:generateContent`
  4. `https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.5-flash-lite:generateContent`
  5. `https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.8:generateContent`
- **키 유형별 필터링 (`selectEndpointsForApiKey`)**:
  - `AIza*` (Google AI Studio 표준 키): **1~3번(`generativelanguage.googleapis.com`)만 호출**. (`aiplatform` 호출 시 발생하는 부수적 `403` 오류가 실제 `429` 할당량 오류 메시지를 덮어쓰는 문제 방지)
  - `AQ.*` 및 기타 키: 1~3번 우선 시도 후 실패 시 4~5번(`aiplatform.googleapis.com`)으로 폴백.
  - 인증 전달: URL 쿼리 `?key=<URLEncoded>`와 HTTP 헤더 `x-goog-api-key` 동시 전송.

### 1.3 통화 녹음 오디오 전송 분기 및 MIME 정규화 (`summarizeCallRecordingWithDiagnostic`)
- **URI 열기 및 Scoped Storage 폴백 (`probeAudioSourceDetailed`)**:
  - `ContentResolver.openInputStream(uri)` → `file://` 직접 `FileInputStream` → 실패(`SecurityException` 등) 시 파일명(`DISPLAY_NAME`)으로 `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI`를 역조회해 유효한 `content://` URI로 자동 복구.
- **크기별 전송 프로토콜**:
  - **`<= 12MB` (`AUDIO_INLINE_MAX_BYTES`)**: 32KB 버퍼로 읽어 Base64 `inlineData` 단일 요청 전송.
  - **`> 12MB ~ 500MB` (`AUDIO_FILES_API_MAX_BYTES`)**: API 키 접두사(`AIza*` / `AQ.*`)와 무관하게 **Gemini Files API Resumable 스트리밍 업로드** 수행:
    1. `POST /upload/v1beta/files` (`X-Goog-Upload-Protocol: resumable`, `X-Goog-Upload-Command: start`)로 `X-Goog-Upload-URL` 획득
    2. 커스텀 `RequestBody.writeTo(BufferedSink)`로 **32KB 청크 스트리밍 전송** (`upload, finalize`, 힙 메모리 OOM 원천 방지)
    3. 파일 상태가 `ACTIVE`가 아닐 경우 최대 `15회 × 1.5초` 폴링 대기
    4. `fileData.fileUri`로 `generativelanguage` 엔드포인트에 요약 요청
    5. `finally` 블록에서 반드시 `DELETE /v1beta/{fileName}` 호출하여 Google 서버 임시 파일 즉시 삭제
    6. Files API 업로드가 실패했으나 파일 크기가 `<= 15MB`인 경우 `inlineData`(15MB 한도)로 1회 자동 폴백.
- **오디오 MIME 정규화 (`resolveGeminiAudioMimeType`)**:
  - 기기 `ContentResolver.getType()`이 `audio/x-m4a`, `audio/mp4a-latm`, `video/mp4`, `application/octet-stream` 등 비표준 값을 반환해 HTTP 400이 발생하는 것을 막기 위해 **① 선두 64바이트 매직 헤더(`#!AM`→`audio/amr`, `ftyp3gp*`→`audio/3gpp`, 기타 `ftyp`→`audio/mp4`, `RIFF..WAVE`→`audio/wav`, `OggS`→`audio/ogg`, `fLaC`→`audio/flac`, `ID3`/프레임헤더→`audio/mpeg`·`audio/aac`) → ② 확장자 → ③ MIME 매핑 테이블** 순으로 정규화.

### 1.4 HTTP 429 할당량 초과(RPM/TPM vs RPD) 파싱 및 쿨다운 (`parseRateLimitHint`)
- 응답 본문에 `"PerDay"`, `"per day"`, `"RequestsPerDay"`, `"daily"` 포함 시 **`isDailyQuota = true`(일일 한도 소진)**로 판정하여 즉시 배치를 중단하고 다음 날로 이월.
- 그 외 분당 한도(RPM/TPM) 초과 시 본문의 `"retry in Xs"` / `"retryDelay":"Xs"` 또는 `Retry-After` 헤더에 **+2초 안전 버퍼**(`5..90초`, 미추출 시 기본 **`65초`**)를 적용.
- 배치 요약(`summarizePendingCalls`) 중 분당 한도 발생 시 최대 **2회**까지 `15..75초` 쿨다운 대기 후 해당 통화를 재시도하며, 정상 연속 호출 간에는 **`1.2초`**(일일 브리핑 간 **`1.0초`**) 간격을 두어 스로틀링을 예방한다.

---

## 2. 데이터 수집 · 통화 녹음 매칭 · 예산 규격

### 2.1 통화 녹음 4단 탐색 및 고정밀 1:1 매칭 (`collector/PhoneDataCollector.kt`)
1. **4단 탐색 경로 및 중복 제거**:
   - **1단계 (`MediaStore.Audio`)**: `DATE_MODIFIED` WHERE 필터 없이 전체 오디오 메타데이터를 읽어 파일명 타임스탬프 또는 수정/등록 시각으로 기간(`±12시간` 버퍼) 필터링. (기기 이동·백업 복원으로 `DATE_MODIFIED`가 복원일로 덮인 과거 녹음도 100% 복원)
   - **2단계 (`MediaStore.Files`)**: `ixio`, `tphone`, `tphonecallrecords`, `recordings` 경로 조건으로 `.amr`, `.3gp`, `.m4a` 등 `MediaStore.Audio` 인덱싱 누락 파일 보충 (API 29 이상/미만 컬럼 분기).
   - **3단계 (표준 폴더 직접 탐색)**: `Environment.getExternalStorageDirectory()` 하위의 `Recordings/ixio`, `Recordings/TPhoneCallRecords`, `Recordings/Call`, `Recordings`, `TPhoneCallRecords`, `.TPhoneCallRecords`, `Music/TPhoneCallRecords`, `Call`, `Voice Recorder` 9개 경로를 `maxDepth(4)`로 순회.
   - **4단계 (선택적 SAF 트리)**: `settings.customRecordingTreeUri`가 지정된 경우 `DocumentsContract`로 하위 깊이 3단계까지 탐색.
   - 중복 제거: 정규화 파일 절대경로(`seenPaths`) + `소문자파일명_(시각ms/2000)` 시그니처(`seenNameSignatures`)로 `content://media/external/audio/...` URI를 최우선 유지.
2. **폴더·파일 우선순위 분류 (`classifyRecordingSource`)**:
   - `priority = 2` (**최우선**): 경로·파일명에 `ixio`, `ixi-o`, `ixi_o`, `익시오`, `tphonecallrecords`, `tphone`, `t전화`, `에이닷전화`, `adotcall` 포함 시 파일명에 `통화/녹음` 단어가 없어도 무조건 수집 (배지: `녹음 있음(ixio)` / `녹음 있음(T전화)`).
   - `priority = 1` (**일반**): `recordings`, `call`, `통화`, `녹음`, `voice recorder`, `soundrecorder` 폴더 또는 `call`, `통화`, `녹음`, `record`, `voice` 파일명.
   - `priority = 0` (**제외**): `.`으로 시작하는 숨김 메타파일(`.nomedia` 등) 및 `ringtones`, `alarms`, `notifications`, `podcasts`, `audiobooks` 경로.
3. **타임스탬프 파싱 및 오매칭 방지 1:1 점수제 (`scoreRecordingForCall` & `matchCallsToRecordings`)**:
   - 4종 날짜 정규식(`YYYY-MM-DD_HH-MM-SS`, 14자리 연속 `YYYYMMDDHHMMSS`, 2자리 연도 `YYMMDD_HHMMSS`, 분 단위 `YYYYMMDD_HHMM`)을 `Calendar(isLenient = false)`로 검증해 추출.
   - 파일명에서 타임스탬프 숫자를 먼저 제거(`stripTimestampFromFileName`)한 뒤 전화번호를 대조하여 시각 숫자와 번호 뒷자리 우연 일치 오탐을 차단하며, **파일명에 다른 한국 전화번호(`010...` 등)가 명시되어 있으면 즉시 `-1`(매칭 금지)** 처리.
   - 허용 오차: 이름/전체번호/뒷4자리 일치 시 통화 구간 기준 **`±15분`**, 미일치(날짜만 있는 파일명) 시 **`±3분`** 및 재생 길이 편차 검증.
   - 가산점(기본 `200` + 시간 근접 `0..300` + 파일명 시각 일치 `60` + 전체번호 `500`/뒷4자리 `280` + 이름 `350` + 최우선 폴더 `80` + 재생길이 일치 `30..60`) 내림차순으로 정렬해 **1:1 그리디 배정**(동일 녹음 중복 매칭 방지).

### 2.2 수집 예산 · 네트워크 게이트 · WorkManager 이어하기 (`collector/DataIngestCoordinator.kt`)
- **1회 스캔 일수 상한**: `ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS = 30` (수동 기간 스캔·예약 스캔 공통 최대 30일, 내부 10일 청크 분할 저장).
- **자동 AI 실행 게이트 (`canRunAutoAi`)**:
  - `geminiApiKey` 비어 있지 않음 AND (`isScheduled`이면 `autoScanAiSummary`, 수동/일반 로드이면 `autoAiOnDataLoad` 켜짐) AND (`!autoAiWifiOnly` 또는 비종량제 Wi-Fi 연결 상태).
- **상황별 통화 녹음 AI 요약 예산**:
  - 예약 스캔 + Wi-Fi: **60건** / 예약 스캔 + 모바일: **15건**
  - 수동 기간 불러오기 + Wi-Fi: **40건** / 수동 기간 불러오기 + 모바일: **10건**
  - 단일 날짜 로드(`ingestSingleDate`) 백그라운드 보강: 통화 **5건**, 미분류 장소 POI **2곳**
  - 기존 저장 레코드 보충(`launchCatchUpForSavedRecords`): 미매칭 녹음 재탐색 최근 **15일**, 미요약 보충 Wi-Fi **25건 × 최대 6라운드**(4초 간격) / 모바일 **5건 × 1라운드**
- **자동 연속 이어하기 체이닝 (`shouldContinueSummaryChain`)**:
  - 배치 완료 후 `doneCalls > 0 && remainingCalls > 0 && !stoppedByRateLimit && currentRound < 8` 조건 충족 시 `ScheduledScanScheduler.enqueueSummaryContinuation`(30초 지연, `MAX_CONTINUATION_ROUNDS = 8`)으로 남은 통화 요약과 해당 날짜 일일 브리핑 갱신을 자동 연쇄 실행.

### 2.3 문자 스팸/결제 분류 · 장소 분류 · 카테고리 검색 규격
- **`SmsSpamFilter`**: 하드 스팸(`(광고)`, `[국제발신]`, `인증번호`, `대출`, `당첨` 등) 즉시 차단 → 금융/결제 동사+금액 패턴은 `ActivityType.PAYMENT`로 분리 → 삼성 채팅+ RCS RBM JSON 본문 재귀 추출 → 금액 직전 8자에 `"잔액"`/`"누적"`이 붙은 숫자를 건너뛰고 실제 승인 금액 추출.
- **`PlaceVisitEngine` & `PlaceClassifier` & `GeocodingHelper`**:
  - GPS `150m` 체류 병합, 사진 `180m`/`240분` 클러스터링, GPS-사진 `250m`/`±30분` 중복 통합.
  - 심야·장기 체류(`>= 180분` 또는 `22~05시 && >= 45분`) 시 동시간대 오프라인 결제 단서가 없는 1층 상가/편의점/카페/식당 POI를 억제하고 주거지/건물명을 유지.
- **`FeedScreen` 검색 규격 (`ui/feed/FeedScreen.kt`)**:
  - `matchesFeedRecordFilterAndQuery`: 필터가 `ALL`일 때는 날짜·메모·일일 브리핑·장소(`nearbyPoi` 포함)·사진 캡션·활동(`aiCallSummary` 포함) 전체를 검색하고, 특정 카테고리 필터(`NOTE`, `PLACE`, `PHOTO`, `PAYMENT`, `CALL`, `SMS`, `SNS`) 선택 시에는 **해당 카테고리 데이터 필드 내부에서만** 검색어 일치를 판정.
  - `extractMatchedFeedSnippets`: 검색·필터 활성 시 일치한 항목만 최대 4건 스니펫으로 추출해 카드에 표시하며, 결과 없음 상태는 `NO_STORED_RECORDS` / `NO_FILTER_MATCH` / `NO_SEARCH_RESULTS` 3가지로 분기.

---

## 3. 핵심 도메인 모델 및 로컬 저장소 스키마

### 3.1 로컬 영속 저장소 8종
| 저장소 파일 / 키 | 구분 | 보관 상한 / 정책 | 동시성 · 쓰기 방식 |
| :--- | :--- | :--- | :--- |
| `daylog_records_v2.json` | `filesDir` | 제한 없음 (`List<DayRecord>`, 날짜 내림차순) | `synchronized(lock)` + `writeText` |
| `gps_visits.json` | `filesDir` | 최대 `5,000`건 (`List<PlaceVisit>`) | `synchronized(lock)` + `writeText` |
| `place_aliases.json` | `filesDir` | 제한 없음 (`List<SavedPlaceAlias>`) | `synchronized(lock)` + `writeText` |
| `sns_captures_v2.json` | `filesDir` | 최대 `3,000`건 (동일 앱·본문 180초 내 중복 제거) | `synchronized(lock)` + `writeText` |
| `scan_history_v1.json` | `filesDir` | 날짜별 `DateScanLog` `730`일 / 예약 실행 `ScheduledRunLog` `20`건 | `synchronized(lock)` + `writeText` |
| `app_error_logs_v1.json` | `filesDir` | 최대 `250`건 (`Snapshot(logs)` 최신순) | `synchronized(lock)` + **`.tmp` → `renameTo` 원자적 교체** |
| `daylog_v2_settings` | `SharedPreferences` | 단일 JSON (`DaylogSettings`, `autoScanChunkDays` 1~30 클램핑) | `apply()` |
| `daylog_geocache_v1` | `SharedPreferences` | 좌표 소수점 4자리 키 역지오코딩 캐시 `400`건 | `apply()` |

### 3.2 주요 직렬화 모델 필드 요약 (`model/Models.kt`)
- **`DayRecord`**: `dateKey`(`yyyy-MM-dd`), `photos: List<DayPhoto>`, `places: List<PlaceVisit>`, `activities: List<ActivityItem>`, `quickNote`, `aiSummary`, `updatedAtMs`
- **`ActivityItem`**: `id`(`call_`, `pay_sms_`, `pay_mms_`, `pay_rcs_`, `pay_push_`, `sms_`, `mms_`, `rcs_`, `sns_`, `gcal_`, `note_`, `share_` 접두사), `dateKey`, `timestampMs`, `type: ActivityType`, `snsPlatform`, `title`, `detail`, `fullText`, `durationSec`, `amountWon`, `audioUri`, `aiCallSummary`, `latitude`, `longitude`, `placeLabel`, `aiCaption`
- **`DateScanLog`**: `dateKey`, `status`(`SUCCESS`/`EMPTY`/`FAILED`), `scannedAtMs`, `isScheduled`, `placeCount`, `photoCount`, `paymentCount`, `callCount`, `audioCallCount`(매칭된 녹음 통화 수), `summarizedCallCount`(AI 요약 완료 통화 수), `hasDaySummary`, `activityCount`, `errorMessage`
- **`DaylogSettings` 주요 기본값**:
  - 수집 토글: `collectPhotos/Payments/Calls/matchCallRecordings/Sms/filterSpamSms/Sns/Calendar/trackLocation/extractPhotoGps = true`, `excludeScreenshots = false`
  - 데이터 절약 게이트: `autoLoadOnLaunch = false`, `autoLoadOnDateSelect = false`, `autoAiOnDataLoad = false`, `autoAiWifiOnly = true`
  - 예약 스캔: `autoScanEnabled = false`, `autoScanHour = 2`, `autoScanMinute = 0`, `autoScanChunkDays = 14`(상한 30), `autoScanStepBackDaily = true`, `autoScanAiSummary = true`
  - 인앱 업데이트: `autoCheckUpdateOnLaunch = true`, `skippedUpdateVersionCode = 0`
- **`RemoteVersionInfo` (`version.json`)**: `versionCode: Int`, `versionName: String`, `buildId: String`, `publishedAt: String`, `apkSizeBytes: Long`, `releaseNotes: String`, `apkUrl: String`

---

## 4. 시크릿 관리 및 보안 · 개인정보 보호 규격 (Security Spec)

| 보안 항목 | 현재 적용된 보호 메커니즘 및 운영 규칙 | 주의사항 / 절대 금지 |
| :--- | :--- | :--- |
| **Gemini API 키 (`geminiApiKey`)** | • 코드·리소스·CI 워크플로에 키 하드코딩 0건 (사용자 기기 `SharedPreferences`에만 보관)<br>• **로그 마스킹**: `GeminiClient` 진단 로그 기록 시 `url.substringAfter("://").substringBefore("?")`로 `?key=...` 쿼리를 제거하고, 키 유형은 `AQ.*` / `AIza*` / `len=N` 힌트만 기록하여 `app_error_logs_v1.json` 공유 시 키 유출 원천 차단<br>• **보완 권장**: `AndroidManifest.xml`이 `android:allowBackup="true"`로 설정되어 있어 OS 클라우드 자동 백업 시 `daylog_v2_settings` 평문 키가 포함될 수 있으므로 `dataExtractionRules`/`fullBackupContent`에서 제외 권장. `resolveGeminiEndpoints`의 `?key=` URL 쿼리 중복 전달도 향후 `x-goog-api-key` 헤더 전용 전환 권장 | `GoogleAI_PJT\token.txt` 또는 실제 API 키 평문을 소스·테스트·문서·커밋에 절대 기록 금지 |
| **원격 오디오 임시 파일 (Files API)** | `> 12MB` 통화 녹음 업로드 시 추론 성공/실패/예외 여부와 무관하게 `finally { deleteUploadedFile(...) }`에서 즉시 원격 `DELETE` 수행 | `finally` 삭제 블록 제거 금지 |
| **디버그 서명 키 (`app/debug.keystore`)** | GitHub Releases OTA 인앱 덮어쓰기 업데이트 서명 일관성 유지용 전용 디버그 키 | Play 스토어 상용 배포 키로 재사용 금지, 파일 교체·삭제 금지 |
| **백업 JSON 및 디버그 로그 외부 공유** | `shareBackupJson()`은 `DaylogStore.exportJson()`만 내보내 `DaylogSettings.geminiApiKey`가 포함되지 않으며, `shareBackupJson`·`formatLogsForShare` 모두 사용자가 직접 공유 시트를 열었을 때만 실행되는 완전 로컬 구조 (외부 분석/원격 텔레메트리 서버 전송 0건) | 백업 JSON에는 위치 좌표·통화 요약·문자 본문이, 디버그 로그에는 통화 상대방명·파일 URI가 포함될 수 있으므로 공개 채널 업로드 주의 |

---

## 5. 타 프로젝트 이식 및 재사용 가이드
- **`SmsSpamFilter` (`collector/SmsSpamFilter.kt`)**: Android 의존성 0 순수 Kotlin — 한국 카드/은행 SMS·MMS·RCS(RBM JSON 포함) 결제 금액·상호 파서 및 스팸 필터로 즉시 이식 가능.
- **`PhoneDataCollector`의 통화 녹음 타임스탬프 파서 & 1:1 그리디 매칭기**: `classifyRecordingSource`, `parseRecordingTimestampMs`, `matchCallsToRecordings`는 순수 Kotlin 함수로 분리되어 있어 통화 기록 연동 앱에 그대로 재사용 가능.
- **`PlaceVisitEngine` + `PlaceClassifier` + `GeoUtils`**: 순수 Kotlin GPS 체류 클러스터링 및 심야 상가 오탐 억제 엔진.
- **`AppErrorLogStore` + `AppLogger` + `SettingsErrorLogComponents`**: 크래시 핸들러 + 원자적 `.tmp` 교체 저장 + 인앱 필터/복사/공유 UI 일체형 디버그 로거.
- **`GeminiClient`의 Files API 32KB 스트리밍 업로드 + `parseRateLimitHint`**: 모바일 OOM 없는 대용량 미디어 업로드 및 429 RPM/RPD 구분 쿨다운 표준 모듈.
- **`AppUpdater` + `UpdateComponents` + CI `version.json`**: 서버리스 GitHub Releases 원터치 인앱 OTA 업데이트 모듈.
