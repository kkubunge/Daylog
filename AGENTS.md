# Daylog 에이전트 개발 규칙

## 1. 작업 전 필수 선독
코드 수정·기능 추가 전에 반드시 아래 인수인계 문서 4종을 먼저 읽고 설계 의도와 제약을 확인하세요.
- `docs/handoff/01_ARCHITECTURE.md` — 전체 구조, 19개 권한, WorkManager/Service, 파일 매핑
- `docs/handoff/02_INTERFACE_SPEC.md` — Gemini Files API/429, 수집/필터/예산, 저장소 스키마
- `docs/handoff/03_DECISIONS_AND_GOTCHAS.md` — ADR 및 **Do Not Touch** 제약
- `docs/handoff/04_HANDOFF_STATUS.md` — 완료 기능, 알려진 한계, 47개 단위 테스트 및 다음 작업

## 2. 핵심 Do Not Touch 제약
- **`google_search`와 `responseMimeType` 동시 전송 금지**, **`AIza*` 키의 `aiplatform` 호출 차단 유지**.
- **`SystemForegroundService` `foregroundServiceType="dataSync"` 병합 유지** (`ScheduledScanWorker` 콜백 내 `setForeground()` 호출 금지).
- **`MAX_AUTO_SCAN_CHUNK_DAYS = 30` 클램핑**, **`MediaStore.setRequireOriginal(uri)`**, **심야 상가 오탐 억제 규칙 유지**.
- **`app/debug.keystore` 교체 금지**, **JSON 기존 필드명 변경 금지**.

## 3. 작업 후 문서 현행화 및 Git 규칙
- 기능 변경·버그 수정 완료 후 `docs/handoff/` 문서도 함께 업데이트할 것.
- 문서 전용 커밋에는 반드시 `[skip ci]`를 포함할 것.

## 4. 시크릿 보안 규칙
- 실제 `geminiApiKey` 및 `..\token.txt`의 키/토큰 평문을 코드·문서·커밋에 절대 포함하지 말 것.
