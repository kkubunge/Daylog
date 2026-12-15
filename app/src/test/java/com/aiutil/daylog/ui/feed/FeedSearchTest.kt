package com.aiutil.daylog.ui.feed

import com.aiutil.daylog.model.ActivityItem
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.DayRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedSearchTest {

    @Test
    fun `저장된 데이터가 있는데 검색 결과가 없으면 일괄 스캔 안내 대신 검색 결과 없음을 반환한다`() {
        assertEquals(
            FeedEmptyReason.NO_SEARCH_RESULTS,
            resolveFeedEmptyReason(
                storedDataDayCount = 120,
                normalizedQuery = "한진",
                isAllFilter = true,
            ),
        )
        assertEquals(
            FeedEmptyReason.NO_FILTER_MATCH,
            resolveFeedEmptyReason(
                storedDataDayCount = 120,
                normalizedQuery = "",
                isAllFilter = false,
            ),
        )
        assertEquals(
            FeedEmptyReason.NO_STORED_RECORDS,
            resolveFeedEmptyReason(
                storedDataDayCount = 0,
                normalizedQuery = "한진",
                isAllFilter = true,
            ),
        )
    }

    @Test
    fun `전체 기록 검색어가 통화 요약·메모·활동 제목을 정확히 매칭한다`() {
        val record = DayRecord(
            dateKey = "2026-12-10",
            activities = listOf(
                ActivityItem(
                    id = "c1",
                    dateKey = "2026-12-10",
                    timestampMs = 1_796_800_000_000L,
                    type = ActivityType.CALL,
                    title = "김철수",
                    detail = "수신 · 2분",
                    aiCallSummary = "• 한진택배 배송 주소 확인 요청",
                ),
            ),
        )
        assertTrue(matchesFeedRecordQuery(record, "한진"))
        assertTrue(matchesFeedRecordQuery(record, "김철수"))
        assertFalse(matchesFeedRecordQuery(record, "존재하지않는단어"))
    }

    @Test
    fun `문자 카테고리 선택 후 택배 검색 시 통화나 SNS에만 택배가 있는 날짜는 제외하고 문자에 있는 날짜와 내용만 추출한다`() {
        val recSmsOnlyAuth = DayRecord(
            dateKey = "2026-09-03",
            activities = listOf(
                ActivityItem(
                    id = "c1",
                    dateKey = "2026-09-03",
                    timestampMs = 1_788_400_000_000L,
                    type = ActivityType.CALL,
                    title = "홍길동",
                    detail = "수신 · 1분",
                    aiCallSummary = "• 내일 택배 수령 관련 통화",
                ),
                ActivityItem(
                    id = "s1",
                    dateKey = "2026-09-03",
                    timestampMs = 1_788_400_100_000L,
                    type = ActivityType.SMS,
                    title = "은행",
                    detail = "인증번호 123456",
                    fullText = "[Web발신] 본인확인 인증번호 123456입니다.",
                ),
            ),
        )
        val recSmsHasDelivery = DayRecord(
            dateKey = "2026-09-04",
            activities = listOf(
                ActivityItem(
                    id = "c2",
                    dateKey = "2026-09-04",
                    timestampMs = 1_788_500_000_000L,
                    type = ActivityType.CALL,
                    title = "이영희",
                    detail = "수신 · 30초",
                    aiCallSummary = "• 회의 일정 확인",
                ),
                ActivityItem(
                    id = "s2",
                    dateKey = "2026-09-04",
                    timestampMs = 1_788_500_100_000L,
                    type = ActivityType.SMS,
                    title = "CJ대한통운",
                    detail = "택배 배송완료",
                    fullText = "고객님 소중한 택배가 문 앞에 배송 완료되었습니다.",
                ),
            ),
        )

        assertFalse(matchesFeedRecordFilterAndQuery(recSmsOnlyAuth, FeedFilter.SMS, "택배"))
        assertTrue(matchesFeedRecordFilterAndQuery(recSmsOnlyAuth, FeedFilter.CALL, "택배"))
        assertTrue(matchesFeedRecordFilterAndQuery(recSmsOnlyAuth, FeedFilter.ALL, "택배"))

        assertTrue(matchesFeedRecordFilterAndQuery(recSmsHasDelivery, FeedFilter.SMS, "택배"))
        val snippets = extractMatchedFeedSnippets(recSmsHasDelivery, FeedFilter.SMS, "택배")
        assertEquals(1, snippets.size)
        assertEquals("문자", snippets[0].categoryTag)
        assertTrue(snippets[0].content.contains("CJ대한통운"))
        assertTrue(snippets[0].content.contains("택배"))
    }
}
