# 04. Daylog 작업 인계서 (기준일: 2026-12-21)

## 1. 완료된 기능 범위
- 월간 달력 & 일자별 통합 타임라인(좌우 스와이프, 메모+구글 달력, 장소/사진/활동, 라이트박스).
- 다중 소스 수집(사진 EXIF, 통화+4경로 녹음 1:1 매칭, SMS/MMS/삼성 RCS 결제 분리, 구글 달력, 실시간 알림 리스너, `ContentObserver`, 외부 공유).
- 위치 추적(`LocationTrackerService`), 150m 체류 누적, 3단 역지오코딩, 9개 카테고리·심야 상가 오탐 억제, 별칭/수동수정, Compose OSM 동선 지도.
- Gemini AI 5대 기능(일일 브리핑, 자연어 검색, 사진 읽기, Grounding POI 추정, 통화 녹음 요약 인라인/Files API + 429 65초 쿨다운).
- 예약 백그라운드 스캔(30일 상한, 60건 이어하기 최대 8라운드, 진행률 달력), 인앱 통화 녹음 플레이어, 전역 크래시 로그 뷰어, JSON 내보내기, 인앱 업데이터.

## 2. 미완성 / 알려진 한계 / TODO
- 코드 내 `TODO`/`FIXME`/`HACK` 주석 0건.
- **백업 JSON 복원(Import) 미구현** (내보내기 공유만 존재).
- `geminiApiKey`가 일반 `SharedPreferences` 평문 JSON으로 저장(`EncryptedSharedPreferences` 미적용).
- `gradlew`/`gradlew.bat`/`gradle-wrapper.jar` 미포함(CI `setup-gradle@v4` 의존).
- `AppErrorLogStore` 외 나머지 4개 JSON 스토어는 원자적 `.tmp` → `renameTo` 미적용.
- Gemini 모델명이 코드에 하드코딩되어 설정 UI에서 변경 불가.
- `app/src/androidTest` 계측/UI 테스트 부재.

## 3. 테스트 검증 방법
```bash
cd d:\99_MyPJT\GoogleAI_PJT\Daylog
gradle testDebugUnitTest assembleDebug --stacktrace --no-daemon
```
- **단위 테스트 파일 12종 (총 47건 `@Test`)**:
  1. `ai/GeminiClientTest.kt` (9건)
  2. `collector/DataIngestBudgetTest.kt` (2건)
  3. `collector/PhoneDataCollectorHelperTest.kt` (6건)
  4. `collector/ScheduledScanPlannerTest.kt` (4건)
  5. `collector/SmsSpamFilterTest.kt` (3건)
  6. `data/AppErrorLogStoreTest.kt` (2건)
  7. `location/PlaceClassifierTest.kt` (4건)
  8. `location/PlaceVisitEngineTest.kt` (5건)
  9. `ui/components/CallRecordingPlaybackHelperTest.kt` (5건)
  10. `ui/feed/FeedSearchTest.kt` (3건)
  11. `update/AppUpdaterTest.kt` (3건)
  12. `util/DateUtilsTest.kt` (1건)
- **기대 출력**: 47/47 PASS 및 `app-debug.apk` 생성.

## 4. 다음 개발 시작점 (Next Steps)
1. `DaylogStore` + `SettingsSheet`에 백업 JSON 가져오기(Import/복원) 구현.
2. 나머지 JSON 스토어 4종에 원자적 `.tmp` → `renameTo` 통일 및 `geminiApiKey` `EncryptedSharedPreferences` 적용.
3. `gradlew`/`gradlew.bat` 래퍼 추가 및 Gemini 모델 목록 설정 외부화.
4. 장기 데이터 누적 대비 월별 JSON 샤딩 또는 Room DB 전환 검토.
