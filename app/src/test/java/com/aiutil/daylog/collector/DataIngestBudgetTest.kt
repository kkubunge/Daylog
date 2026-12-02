package com.aiutil.daylog.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DataIngestBudgetTest {

    @Test
    fun `Wi-Fi 연결 시 예약 및 수동 통화 요약·AI 브리핑 예산이 대폭 확장된다`() {
        assertEquals(60, resolveBatchCallBudget(isScheduled = true, isWifi = true))
        assertEquals(15, resolveBatchCallBudget(isScheduled = true, isWifi = false))
        assertEquals(40, resolveBatchCallBudget(isScheduled = false, isWifi = true))
        assertEquals(10, resolveBatchCallBudget(isScheduled = false, isWifi = false))

        assertTrue(resolveDayBriefingBudget(60, isScheduled = true, isWifi = true) >= 180)
        assertEquals(60, resolveDayBriefingBudget(60, isScheduled = true, isWifi = false))
        assertEquals(25, resolveCatchUpCallBudget(isWifi = true))
        assertEquals(5, resolveCatchUpCallBudget(isWifi = false))
    }
}
