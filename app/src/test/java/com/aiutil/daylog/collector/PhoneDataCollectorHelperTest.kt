package com.aiutil.daylog.collector

import com.aiutil.daylog.model.ActivityItem
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.model.DaylogSettings
import com.aiutil.daylog.model.SnsPlatform
import com.aiutil.daylog.ui.feed.matchesFeedRecordQuery
import com.aiutil.daylog.util.DateUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PhoneDataCollectorHelperTest {

    @Test
    fun `스크린샷 폴더와 파일명을 정확히 판별한다`() {
        assertTrue(PhoneDataCollector.isScreenshotFile("Screenshots", "Screenshot_20261117.png"))
        assertTrue(PhoneDataCollector.isScreenshotFile("Pictures", "스크린샷_1.jpg"))
        assertFalse(PhoneDataCollector.isScreenshotFile("Camera", "IMG_20261117_120000.jpg"))
    }

    @Test
    fun `구글 달력 종일 일정은 UTC 기준 밀림 없이 정확한 날짜에 펼쳐지고 다일 일정은 기간 전체에 반영된다`() {
        val targetKeys = setOf("2026-11-17", "2026-11-18", "2026-11-19", "2026-11-20")

        // 2026-11-18 1일 종일 일정 (Android CalendarContract: begin=18일 00:00 UTC, end=19일 00:00 UTC)
        val utcBegin = DateUtils.dateKeyToUtcMillis("2026-11-18")
        val utcEnd = DateUtils.dateKeyToUtcMillis("2026-11-19")
        val singleAllDay = PhoneDataCollector.expandCalendarEventDays(
            beginMs = utcBegin,
            rawEndMs = utcEnd,
            allDay = true,
            targetKeys = targetKeys,
        )
        assertEquals(listOf("2026-11-18"), singleAllDay)

        // 2026-11-18 ~ 2026-11-20 (2박3일 종일 일정: end=21일 00:00 UTC)
        val multiEnd = DateUtils.dateKeyToUtcMillis("2026-11-21")
        val multiAllDay = PhoneDataCollector.expandCalendarEventDays(
            beginMs = utcBegin,
            rawEndMs = multiEnd,
            allDay = true,
            targetKeys = targetKeys,
        )
        assertEquals(listOf("2026-11-18", "2026-11-19", "2026-11-20"), multiAllDay)
    }

    @Test
    fun `SNS 플랫폼별 수신 설정과 제외 키워드에 따라 알림을 정확히 구분한다`() {
        assertEquals(SnsPlatform.KAKAOTALK, SnsPlatform.fromPackageName("com.kakao.talk"))
        assertEquals(SnsPlatform.MESSENGER, SnsPlatform.fromPackageName("com.facebook.orca"))
        assertEquals(SnsPlatform.BAND, SnsPlatform.fromPackageName("com.nhn.android.band"))
        assertEquals(null, SnsPlatform.fromPackageName("com.kakaopay.app"))

        val settings = DaylogSettings(
            collectSns = true,
            disabledSnsPlatforms = setOf(SnsPlatform.YOUTUBE.name, SnsPlatform.INSTAGRAM.name),
            snsExcludeKeywords = "오픈채팅, 이벤트",
        )
        assertTrue(settings.isSnsContentAllowed(SnsPlatform.KAKAOTALK, "홍길동", "저녁 7시에 봬요"))
        assertFalse(settings.isSnsContentAllowed(SnsPlatform.YOUTUBE, "구독 채널", "새 영상이 업로드됨"))
        assertFalse(settings.isSnsContentAllowed(SnsPlatform.INSTAGRAM, "인스타", "좋아요를 눌렀습니다"))
        assertFalse(settings.isSnsContentAllowed(SnsPlatform.KAKAOTALK, "오픈채팅 알림", "공지사항"))
        assertFalse(settings.copy(collectSns = false).isSnsContentAllowed(SnsPlatform.KAKAOTALK, "홍길동", "안녕하세요"))

        val defaults = DaylogSettings()
        assertFalse(defaults.autoLoadOnLaunch)
        assertFalse(defaults.autoLoadOnDateSelect)
        assertFalse(defaults.autoAiOnDataLoad)
        assertTrue(defaults.autoAiWifiOnly)
    }

    @Test
    fun `Recordings 하위의 ixio와 TPhoneCallRecords 폴더 녹음 파일을 최우선으로 인식한다`() {
        assertEquals(
            2,
            PhoneDataCollector.classifyRecordingSource(
                folderPath = "Recordings/ixio/",
                displayName = "홍길동_20261120_143025.m4a",
                requireAudioExtension = true,
            ),
        )
        assertEquals(
            2,
            PhoneDataCollector.classifyRecordingSource(
                folderPath = "Recordings/TPhoneCallRecords/",
                displayName = "01012345678_20261120143025.amr",
                requireAudioExtension = true,
            ),
        )
        assertEquals(
            "녹음 있음(ixio)",
            PhoneDataCollector.resolveRecordingSourceBadge("Recordings/ixio", "홍길동_20261120_143025.m4a"),
        )
        assertEquals(
            "녹음 있음(T전화)",
            PhoneDataCollector.resolveRecordingSourceBadge("Recordings/TPhoneCallRecords", "01012345678_20261120143025.amr"),
        )
        // 벨소리나 숨김 메타 파일은 제외
        assertEquals(0, PhoneDataCollector.classifyRecordingSource("Ringtones", "ring.mp3", requireAudioExtension = true))
        assertEquals(0, PhoneDataCollector.classifyRecordingSource("Recordings/ixio", ".nomedia", requireAudioExtension = true))
    }

    @Test
    fun `다양한 녹음 파일명 타임스탬프를 파싱하고 수정 시각이 바뀐 과거 통화도 중복 없이 1대1 매칭한다`() {
        val baseCal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 20, 14, 30, 10)
            set(Calendar.MILLISECOND, 0)
        }
        val call1Start = baseCal.timeInMillis
        val call2Start = call1Start + 120_000L // 14:32:10

        val parsedIxio = PhoneDataCollector.parseRecordingTimestampMs("김팀장_20261120_143018.m4a")
        val parsedTPhone = PhoneDataCollector.parseRecordingTimestampMs("01033334444_20261120143215.amr")
        val parsedShortYear = PhoneDataCollector.parseRecordingTimestampMs("통화 녹음 박대리_261120_143025.m4a")

        assertNotNull(parsedIxio)
        assertNotNull(parsedTPhone)
        assertNotNull(parsedShortYear)

        // 기기 이동으로 파일 수정시각(dateModifiedMs)이 10일 뒤로 바뀌어 있는 상황을 시뮬레이션
        val copiedLaterMs = call1Start + 10L * 86_400_000L

        val recordings = listOf(
            PhoneDataCollector.AudioRecordingInfo(
                uri = "content://media/external/audio/media/101",
                displayName = "01033334444_20261120143215.amr",
                folderPath = "Recordings/TPhoneCallRecords",
                dateModifiedMs = copiedLaterMs,
                durationMs = 65_000L,
                parsedNameTimestampMs = parsedTPhone,
                sourcePriority = 2,
            ),
            PhoneDataCollector.AudioRecordingInfo(
                uri = "content://media/external/audio/media/102",
                displayName = "김팀장_20261120_143018.m4a",
                folderPath = "Recordings/ixio",
                dateModifiedMs = copiedLaterMs,
                durationMs = 88_000L,
                parsedNameTimestampMs = parsedIxio,
                sourcePriority = 2,
            ),
        )

        val calls = listOf(
            // 통화 1: 김팀장 (녹음 102와 매칭되어야 함)
            PhoneDataCollector.CallMatchCandidate(
                callKey = "call_1",
                callStartMs = call1Start,
                durationSec = 90L,
                personName = "김팀장",
                rawNumber = "010-1111-2222",
            ),
            // 통화 2: 다른 번호 010-5555-6666 (14:32:00, 녹음 없음 -> 01033334444 녹음이 오매칭되면 안 됨)
            PhoneDataCollector.CallMatchCandidate(
                callKey = "call_no_rec",
                callStartMs = call2Start - 10_000L,
                durationSec = 40L,
                personName = "정과장",
                rawNumber = "010-5555-6666",
            ),
            // 통화 3: 이대리 010-3333-4444 (녹음 101과 매칭되어야 함)
            PhoneDataCollector.CallMatchCandidate(
                callKey = "call_3",
                callStartMs = call2Start,
                durationSec = 65L,
                personName = "이대리",
                rawNumber = "+82 10-3333-4444",
            ),
        )

        val matched = PhoneDataCollector.matchCallsToRecordings(calls, recordings)
        assertEquals("content://media/external/audio/media/102", matched["call_1"]?.uri)
        assertEquals("content://media/external/audio/media/101", matched["call_3"]?.uri)
        assertEquals(null, matched["call_no_rec"])
    }

    @Test
    fun `저장된 통화 녹음 AI 요약 본문 키워드로 전체 기록 검색에서 언제든 날짜를 찾을 수 있다`() {
        val record = DayRecord(
            dateKey = "2026-11-20",
            activities = listOf(
                ActivityItem(
                    id = "call_77",
                    dateKey = "2026-11-20",
                    timestampMs = 1_795_000_000_000L,
                    type = ActivityType.CALL,
                    title = "김팀장",
                    detail = "수신 · 3분 12초 · 녹음 있음(ixio)",
                    audioUri = "content://media/external/audio/media/77",
                    aiCallSummary = "• 반도체 신규 장비 견적서를 금요일 오후 3시까지 전달하기로 합의",
                )
            ),
        )

        assertTrue(matchesFeedRecordQuery(record, "견적서"))
        assertTrue(matchesFeedRecordQuery(record, "금요일 오후 3시"))
        assertTrue(matchesFeedRecordQuery(record, "반도체"))
        assertFalse(matchesFeedRecordQuery(record, "존재하지않는단어"))
    }
}
