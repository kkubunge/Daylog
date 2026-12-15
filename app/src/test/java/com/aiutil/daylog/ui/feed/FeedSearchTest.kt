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
}
