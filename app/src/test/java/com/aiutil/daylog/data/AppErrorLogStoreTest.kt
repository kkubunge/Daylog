package com.aiutil.daylog.data

import com.aiutil.daylog.model.AppLogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppErrorLogStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `로그 저장과 재로딩 시 최신순 정렬 및 최대 건수 상한을 유지한다`() {
        val file = File(tempFolder.root, "error_logs.json")
        val store = AppErrorLogStore(storageFile = file, maxEntries = 3)

        store.append(AppLogLevel.INFO, "통화요약", "첫 번째", timestampMs = 1000L)
        store.append(AppLogLevel.WARN, "예약스캔", "두 번째", timestampMs = 2000L)
        store.append(AppLogLevel.ERROR, "Gemini", "세 번째", detail = "HTTP 403", timestampMs = 3000L)
        store.append(AppLogLevel.ERROR, "데이터수집", "네 번째", timestampMs = 4000L)

        val reloaded = AppErrorLogStore(storageFile = file, maxEntries = 3)
        assertEquals(3, reloaded.logs.value.size)
        assertEquals("네 번째", reloaded.logs.value[0].message)
        assertEquals("세 번째", reloaded.logs.value[1].message)
        assertEquals("두 번째", reloaded.logs.value[2].message)

        reloaded.clearAll()
        assertTrue(reloaded.logs.value.isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun `공유용 로그 포맷터가 레벨·카테고리·상세 스택을 읽기 쉽게 직렬화한다`() {
        val file = File(tempFolder.root, "share_logs.json")
        val store = AppErrorLogStore(storageFile = file)
        store.append(
            level = AppLogLevel.ERROR,
            category = "통화요약",
            message = "Files API 업로드 실패",
            detail = "uri=content://media/external/audio/media/42\nHTTP 403",
            timestampMs = 1_796_100_000_000L,
        )

        val formatted = AppErrorLogStore.formatLogsForShare(store.logs.value)
        assertTrue(formatted.contains("[오류]"))
        assertTrue(formatted.contains("[통화요약]"))
        assertTrue(formatted.contains("Files API 업로드 실패"))
        assertTrue(formatted.contains("상세: uri=content://media/external/audio/media/42"))
    }
}
