# 데이로그 (Daylog)

달력에서 원하는 날짜를 터치하거나 좌우 스와이프로 넘기며 그날 있었던 **이동·체류 장소(GPS · 동선 지도), 촬영 사진, 카드/간편결제, 통화(녹음 재생 · AI 요약), 문자, 구글 달력 일정, SNS 알림, 메모**를 한눈에 조회·검색할 수 있는 깔끔한 모노톤 라이프로그 안드로이드 앱입니다.

---

## 주요 기능

1. **첫 화면 월간 달력 & 스와이프 일자 조회 (`CalendarScreen`, `DayDetailSheet`)**
   - 앱을 열면 깔끔한 무채색 월간 달력이 표시되며, 달력 영역 좌우 스와이프로 월 이동·하단 타임라인 좌우 스와이프로 이전/다음 날짜 이동이 가능합니다.
   - 구글 달력(`CalendarContract`) 종일·다일 일정을 월별로 동기화해 달력 배지와 상단 메모 섹션에 함께 표시합니다.
   - 데이터 절약을 위해 앱 시작·날짜 선택 시 자동 스캔 여부를 설정에서 직접 제어할 수 있습니다.

2. **이동 · 체류 장소 타임라인 & 네이티브 동선 지도 (`LocationTrackerService`, `PlaceVisitEngine`, `PlacesMapOverlay`)**
   - 백그라운드 저전력 GPS 자동 기록을 켜두면 150m 반경 기준으로 체류 시간을 누적하고 장소 간 이동 거리(`m` / `km`)를 계산합니다.
   - `Android Geocoder` → `Overpass API(90m POI)` → `Nominatim` 3단 역지오코딩과 동시간대 결제 단서를 조합해 **방문 도시명·카테고리(식당·카페·병원·업무·집 등)·추정 상호**를 분류하며, 심야·장시간 체류 시 오프라인 결제가 없는 1층 상가 오탐을 자동 억제합니다.
   - 과거 날짜라도 사진 EXIF GPS(`MediaStore.setRequireOriginal`)가 남아 있으면 방문 장소를 복원하며, 별칭(`집`, `회사` 등 반경 지정) 등록·단건 수동 수정과 외부 지도 SDK 없는 **Compose 네이티브 동선 지도(`전체 지도`)**를 지원합니다.

3. **통화 녹음(`ixio` · `TPhoneCallRecords` · `Call`) 자동 매칭, 인앱 재생기 & AI 요약 (`PhoneDataCollector`, `CallRecordingPlayerCard`)**
   - `MediaStore.Audio` · `MediaStore.Files` · 외부 저장소 표준 녹음 폴더(`Recordings/ixio`, `Recordings/TPhoneCallRecords`, `Recordings/Call`, `.TPhoneCallRecords`, `Music/TPhoneCallRecords` 등) · 사용자 지정 SAF 폴더를 4단계로 모두 참조합니다.
   - 스마트 스위치·백업 복원으로 파일 수정일(`DATE_MODIFIED`)이 변경된 과거 녹음도 파일명 타임스탬프와 이름/전화번호 대조를 통해 중복·오매칭 없이 1:1 매칭합니다(`녹음 있음(ixio)` / `녹음 있음(T전화)` 표시).
   - **인앱 통화 녹음 플레이어**: 외부 앱을 열지 않고도 통화 상세 화면에서 바로 재생·일시정지, 슬라이더 탐색, `±10초` 이동, 배속(`1x` / `1.25x` / `1.5x` / `2x`) 조절이 가능합니다.
   - **수집·저장 시점 AI 통화 요약**: 해당 날짜 페이지를 열어볼 때가 아니라 데이터를 불러와 저장하거나 실시간 통화가 종료(`ContentObserver` 감지)될 때 요약이 저장되어 언제든 통화 내용으로 검색할 수 있습니다.

4. **시간순 통합 활동(결제 · 문자 · SNS) & 스와이프 사진 뷰어 (`SmsSpamFilter`, `DaylogNotificationListener`)**
   - **사진**: 전체화면 라이트박스에서 좌우 스와이프로 사진을 넘기며 촬영 시각·위치와 Gemini AI 사진/영수증 읽기 결과를 확인합니다.
   - **결제**: SMS · LMS/MMS · 삼성 채팅+(RCS RBM JSON 포함) 및 금융/간편결제 앱 푸시 알림에서 카드 승인·출금 내역을 자동 분리하고(`잔액`/`누적` 금액 오탐 회피) 일일 결제 합계를 집계합니다.
   - **문자 & SNS 알림**: 광고·인증번호·스팸 문자를 걸러내고, 카카오톡·인스타그램·스레드·텔레그램·디스코드·라인·X·유튜브·밴드·슬랙 등 플랫폼별 수신 온/오프 및 제외 키워드 필터링, 외부 앱 `공유하기` 수신을 지원합니다.

5. **카테고리 스코프 전체 기록 검색 & AI 자연어 질문 (`FeedScreen`, `PlacesScreen`)**
   - 통화 녹음 AI 요약(`aiCallSummary`), 일일 AI 브리핑, 방문 장소·추정 상호, 사진 캡션, 결제·문자·SNS·메모를 키워드로 즉시 검색합니다.
   - 카테고리 필터(`메모`, `장소`, `사진`, `결제`, `통화`, `문자`, `SNS`) 선택 시 해당 카테고리 데이터 범위 안에서만 정확히 검색어를 매칭하고, 결과 카드 내에 **일치 항목 미리보기**를 바로 노출합니다.

6. **예약 · 기간 불러오기 & Gemini 대용량/할당량 보호 파이프라인 (`DataIngestCoordinator`, `ScheduledScanWorker`, `GeminiClient`)**
   - **통합 과거·예약 불러오기**: 수동 기간 스캔과 매일 지정 시각 자동 백그라운드 수집을 제공하며(무료 API 할당량 보호를 위해 1회 최대 **30일** 상한), 설정 내 **불러오기·통화 요약 현황 달력**에서 일자별 수집 결과와 통화 요약 완료/대기 건수를 확인할 수 있습니다.
   - **대용량 녹음 Files API 스트리밍 & 429 쿨다운·이어하기**: `12MB` 초과 대용량 통화 녹음(최대 `500MB`)은 Gemini Files API Resumable 스트리밍 업로드 후 서버 임시 파일을 즉시 삭제하며, 분당 한도(429 RPM/TPM) 도달 시 서버 안내 시간(기본 `65초`) 대기 후 자동 재시도하고, 1회 배치 상한(`60건`) 이후 남은 미요약 통화는 `WorkManager` 체이닝(최대 8라운드)으로 자동 연속 처리합니다.

7. **원터치 인앱 업데이트 & 오프라인 디버그 로그 뷰어 (`AppUpdater`, `AppErrorLogStore`)**
   - **원터치 인앱 업데이트**: GitHub `latest` 릴리스의 `version.json`을 확인해 새 빌드가 있으면 브라우저 접속 없이 앱 안에서 바로 다운로드·덮어쓰기 업데이트를 수행합니다(고정 서명 키로 기존 데이터 100% 유지).
   - **오류 · 디버그 로그 뷰어**: 비정상 종료(`UncaughtExceptionHandler`) 및 API/재생/수집 진단 로그(최대 250건, API 키 쿼리 자동 마스킹)를 설정 화면에서 바로 조회·복사·공유할 수 있습니다.

---

## 빌드 및 내려받기

- `master` 브랜치 푸시 시 GitHub Actions([android-build.yml](.github/workflows/android-build.yml))가 단위 테스트(`testDebugUnitTest`, 12개 파일 47건)와 디버그 APK(`assembleDebug`) 빌드 및 `version.json` 메타데이터 생성을 자동 수행합니다.
- **[Releases의 `latest`](https://github.com/kkubunge/Daylog/releases/tag/latest)** 에서 `Daylog-debug.apk`를 내려받아 최초 설치할 수 있으며, 이후에는 앱 상단 배너 또는 `설정 > 앱 · 디버그 > 앱 업데이트`에서 원터치로 업데이트할 수 있습니다.

## 아키텍처 및 인수인계 문서 (`docs/handoff/`)

- [01_ARCHITECTURE.md](docs/handoff/01_ARCHITECTURE.md) — 시스템 아키텍처, 권한/컴포넌트 구조, 수집·요약 데이터 흐름도 및 파일 매핑
- [02_INTERFACE_SPEC.md](docs/handoff/02_INTERFACE_SPEC.md) — Gemini API(인라인/Files API/429), 4경로 통화 녹음 매칭, 예산·스키마 및 시크릿 보안 규격
- [03_DECISIONS_AND_GOTCHAS.md](docs/handoff/03_DECISIONS_AND_GOTCHAS.md) — 주요 설계 의사결정(ADR), **Do Not Touch** 제약 및 트러블슈팅 이력
- [04_HANDOFF_STATUS.md](docs/handoff/04_HANDOFF_STATUS.md) — 구현 완료 범위, 보안 점검 현황, 알려진 한계, 단위 테스트 검증 및 다음 작업 과제
- [AGENTS.md](AGENTS.md) — 에이전트 개발·검증 규칙 및 핵심 Do Not Touch 요약
