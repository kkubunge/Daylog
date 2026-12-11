package com.aiutil.daylog.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException

class CallRecordingPlaybackHelperTest {

    @Test
    fun `재생 시간 포맷이 초 분 시 단위로 정확히 변환된다`() {
        assertEquals("00:00", CallRecordingPlaybackHelper.formatPlaybackTime(-5_000L))
        assertEquals("00:00", CallRecordingPlaybackHelper.formatPlaybackTime(0L))
        assertEquals("00:09", CallRecordingPlaybackHelper.formatPlaybackTime(9_400L))
        assertEquals("01:30", CallRecordingPlaybackHelper.formatPlaybackTime(90_000L))
        assertEquals("59:59", CallRecordingPlaybackHelper.formatPlaybackTime(3_599_000L))
        assertEquals("1:00:00", CallRecordingPlaybackHelper.formatPlaybackTime(3_600_000L))
        assertEquals("1:05:09", CallRecordingPlaybackHelper.formatPlaybackTime(3_909_000L))
    }

    @Test
    fun `탐색 위치 클램핑이 음수와 전체 길이 초과를 안전하게 제한한다`() {
        assertEquals(0, CallRecordingPlaybackHelper.clampSeekPosition(-10_000L, 90_000L))
        assertEquals(45_000, CallRecordingPlaybackHelper.clampSeekPosition(45_000L, 90_000L))
        assertEquals(90_000, CallRecordingPlaybackHelper.clampSeekPosition(120_000L, 90_000L))
        assertEquals(0, CallRecordingPlaybackHelper.clampSeekPosition(10_000L, 0L))
    }

    @Test
    fun `재생 배속 순환과 라벨 포맷이 예상대로 동작한다`() {
        assertEquals(1.25f, CallRecordingPlaybackHelper.nextPlaybackSpeed(1.0f), 0.001f)
        assertEquals(1.5f, CallRecordingPlaybackHelper.nextPlaybackSpeed(1.25f), 0.001f)
        assertEquals(2.0f, CallRecordingPlaybackHelper.nextPlaybackSpeed(1.5f), 0.001f)
        assertEquals(1.0f, CallRecordingPlaybackHelper.nextPlaybackSpeed(2.0f), 0.001f)
        assertEquals(1.0f, CallRecordingPlaybackHelper.nextPlaybackSpeed(0.75f), 0.001f)

        assertEquals("1x", CallRecordingPlaybackHelper.formatSpeedLabel(1.0f))
        assertEquals("1.25x", CallRecordingPlaybackHelper.formatSpeedLabel(1.25f))
        assertEquals("1.5x", CallRecordingPlaybackHelper.formatSpeedLabel(1.5f))
        assertEquals("2x", CallRecordingPlaybackHelper.formatSpeedLabel(2.0f))
    }

    @Test
    fun `URI에서 표시용 녹음 파일명을 추출하고 MediaStore 숫자 ID는 제외한다`() {
        assertEquals(
            "통화 녹음 +821012345678_260511_162015.m4a",
            CallRecordingPlaybackHelper.extractFallbackFileNameFromUri(
                "file:///storage/emulated/0/Recordings/ixio/%ED%86%B5%ED%99%94%20%EB%85%B9%EC%9D%8C%20+821012345678_260511_162015.m4a"
            ),
        )
        assertEquals(
            "IPS_SW_이헌.amr",
            CallRecordingPlaybackHelper.extractFallbackFileNameFromUri(
                "content://com.android.externalstorage.documents/tree/primary%3ARecordings/document/primary%3ARecordings%2Fixio%2FIPS_SW_%EC%9D%B4%ED%97%8C.amr"
            ),
        )
        assertEquals(
            "",
            CallRecordingPlaybackHelper.extractFallbackFileNameFromUri(
                "content://media/external/audio/media/100004567"
            ),
        )
        assertEquals("", CallRecordingPlaybackHelper.extractFallbackFileNameFromUri(""))
    }

    @Test
    fun `재생 오류 분류가 예외 유형에 맞는 안내 문구를 반환한다`() {
        assertTrue(
            CallRecordingPlaybackHelper.classifyPlaybackError(SecurityException("denied"))
                .contains("권한")
        )
        assertTrue(
            CallRecordingPlaybackHelper.classifyPlaybackError(FileNotFoundException("missing"))
                .contains("찾을 수 없습니다")
        )
        assertTrue(
            CallRecordingPlaybackHelper.classifyPlaybackError(IllegalStateException("codec error"))
                .contains("codec error")
        )
    }
}
