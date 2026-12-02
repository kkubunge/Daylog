package com.aiutil.daylog.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `자동 연속 이어하기 체이닝 조건이 남은 통화와 429·최대 회차를 정확히 판단한다`() {
        assertTrue(
            shouldContinueSummaryChain(
                allowAutoAi = true,
                doneCalls = 60,
                remainingCalls = 120,
                stoppedByRateLimit = false,
                currentRound = 0,
                maxRounds = 8,
            )
        )
        assertFalse(
            shouldContinueSummaryChain(
                allowAutoAi = true,
                doneCalls = 10,
                remainingCalls = 50,
                stoppedByRateLimit = true,
                currentRound = 1,
                maxRounds = 8,
            )
        )
        assertFalse(
            shouldContinueSummaryChain(
                allowAutoAi = true,
                doneCalls = 60,
                remainingCalls = 0,
                stoppedByRateLimit = false,
                currentRound = 1,
                maxRounds = 8,
            )
        )
        assertFalse(
            shouldContinueSummaryChain(
                allowAutoAi = true,
                doneCalls = 60,
                remainingCalls = 30,
                stoppedByRateLimit = false,
                currentRound = 8,
                maxRounds = 8,
            )
        )
    }
}
