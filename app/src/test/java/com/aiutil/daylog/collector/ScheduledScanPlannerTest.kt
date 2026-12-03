package com.aiutil.daylog.collector

import com.aiutil.daylog.model.ActivityItem
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.model.DaylogSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ScheduledScanPlannerTest {

    @Test
    fun `매일 새벽 2시 14일씩 과거로 이어서 스캔할 때 날짜 구간과 다음 커서를 정확히 계산한다`() {
        val baseSettings = DaylogSettings(
            autoScanEnabled = true,
            autoScanHour = 2,
            autoScanMinute = 0,
            autoScanStartDateKey = "2026-11-17",
            autoScanChunkDays = 14,
            autoScanStepBackDaily = true,
        )

        // 1회차: 2026-11-17부터 14일 (2026-11-04 ~ 2026-11-17)
        val first = ScheduledScanPlanner.computeNextWindow(baseSettings, todayKey = "2026-11-17")
        assertEquals("2026-11-04", first.startDateKey)
        assertEquals("2026-11-17", first.endDateKey)
        assertEquals(14, first.dateKeys.size)
        assertEquals("2026-11-03", first.nextCursorEndKey)

        // 2회차: 다음 커서(2026-11-03)부터 다시 14일
        val secondSettings = baseSettings.copy(autoScanCursorEndKey = first.nextCursorEndKey)
        val second = ScheduledScanPlanner.computeNextWindow(secondSettings, todayKey = "2026-11-18")
        assertEquals("2026-11-03", second.endDateKey)
        assertEquals(14, second.dateKeys.size)
        assertEquals("2026-10-21", second.startDateKey)
        assertEquals("2026-10-20", second.nextCursorEndKey)
    }

    @Test
    fun `1회 불러올 일수가 상한 30일을 초과해 저장되어 있어도 최대 30일까지만 계산한다`() {
        val overLimitSettings = DaylogSettings(
            autoScanEnabled = true,
            autoScanStartDateKey = "2026-12-03",
            autoScanChunkDays = 180,
            autoScanStepBackDaily = true,
        )
        val window = ScheduledScanPlanner.computeNextWindow(overLimitSettings, todayKey = "2026-12-03")
        assertEquals(ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS, window.dateKeys.size)
        assertEquals(30, window.dateKeys.size)
        assertEquals("2026-11-04", window.startDateKey)
        assertEquals("2026-12-03", window.endDateKey)
        assertEquals("2026-11-03", window.nextCursorEndKey)
    }

    @Test
    fun `알람 시각 계산 시 이미 지난 시각이면 다음 날 동일 시각을 반환한다`() {
        val nowCal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 17, 17, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val next2Am = ScheduledScanPlanner.computeNextAlarmTriggerMs(hour = 2, minute = 0, nowMs = nowCal.timeInMillis)
        val resCal = Calendar.getInstance().apply { timeInMillis = next2Am }

        assertTrue(next2Am > nowCal.timeInMillis)
        assertEquals(2026, resCal.get(Calendar.YEAR))
        assertEquals(Calendar.NOVEMBER, resCal.get(Calendar.MONTH))
        assertEquals(18, resCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(2, resCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, resCal.get(Calendar.MINUTE))
    }

    @Test
    fun `스캔 결과 로그 생성 시 통화 건수와 AI 요약 완료 통화 건수를 함께 집계한다`() {
        val rec = DayRecord(
            dateKey = "2026-11-20",
            aiSummary = "• 오전 회의 및 팀장님 통화 완료",
            activities = listOf(
                ActivityItem(
                    id = "c1",
                    dateKey = "2026-11-20",
                    timestampMs = 1_700_000_000_000L,
                    type = ActivityType.CALL,
                    title = "김팀장",
                    detail = "수신 · 1분 · 녹음 있음(ixio)",
                    audioUri = "content://media/external/audio/media/1",
                    aiCallSummary = "• 내일 오전 10시 회의 일정 확정",
                ),
                ActivityItem(
                    id = "c2",
                    dateKey = "2026-11-20",
                    timestampMs = 1_700_000_100_000L,
                    type = ActivityType.CALL,
                    title = "이대리",
                    detail = "발신 · 2분 · 녹음 있음(ixio)",
                    audioUri = "content://media/external/audio/media/2",
                ),
                ActivityItem(
                    id = "c3",
                    dateKey = "2026-11-20",
                    timestampMs = 1_700_000_200_000L,
                    type = ActivityType.CALL,
                    title = "홍길동",
                    detail = "발신 · 30초",
                ),
            ),
        )
        val log = ScheduledScanPlanner.toDateScanLog(rec, scannedAtMs = 1_700_000_500_000L, isScheduled = true)
        assertEquals(3, log.callCount)
        assertEquals(2, log.audioCallCount)
        assertEquals(1, log.summarizedCallCount)
        assertTrue(log.hasDaySummary)
    }
}
