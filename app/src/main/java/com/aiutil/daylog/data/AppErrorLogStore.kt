package com.aiutil.daylog.data

import com.aiutil.daylog.model.AppErrorLogEntry
import com.aiutil.daylog.model.AppLogLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 앱 전역에서 발생한 오류·경고·진단 로그를 디스크에 영구 저장하는 스토어.
 * 설정 페이지의 '오류 · 디버그 로그' 화면에서 확인·복사·공유할 수 있다.
 */
class AppErrorLogStore(
    private val storageFile: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {

    @Serializable
    private data class Snapshot(
        val logs: List<AppErrorLogEntry> = emptyList(),
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val _logs = MutableStateFlow<List<AppErrorLogEntry>>(emptyList())
    val logs: StateFlow<List<AppErrorLogEntry>> = _logs.asStateFlow()

    init {
        loadFromDisk()
    }

    fun append(
        level: AppLogLevel,
        category: String,
        message: String,
        detail: String = "",
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val cleanCategory = category.trim().ifBlank { "시스템" }.take(32)
        val cleanMessage = message.trim().ifBlank { "(메시지 없음)" }.take(500)
        val cleanDetail = detail.trim().take(4000)
        val entry = AppErrorLogEntry(
            id = "${timestampMs}_${UUID.randomUUID().toString().take(8)}",
            timestampMs = timestampMs,
            level = level,
            category = cleanCategory,
            message = cleanMessage,
            detail = cleanDetail,
        )
        appendEntries(listOf(entry))
    }

    fun appendEntries(entries: List<AppErrorLogEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val next = (entries.sortedByDescending { it.timestampMs } + _logs.value)
                .distinctBy { it.id }
                .sortedByDescending { it.timestampMs }
                .take(maxEntries)
            _logs.value = next
            saveLocked(next)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            _logs.value = emptyList()
            runCatching { if (storageFile.exists()) storageFile.delete() }
        }
    }

    private fun loadFromDisk() {
        val loaded = runCatching {
            if (!storageFile.exists()) return
            json.decodeFromString<Snapshot>(storageFile.readText())
        }.getOrNull() ?: return
        _logs.value = loaded.logs
            .sortedByDescending { it.timestampMs }
            .take(maxEntries)
    }

    private fun saveLocked(entries: List<AppErrorLogEntry>) {
        runCatching {
            storageFile.parentFile?.mkdirs()
            val tmpFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmpFile.writeText(json.encodeToString(Snapshot(logs = entries)))
            if (!tmpFile.renameTo(storageFile)) {
                storageFile.writeText(json.encodeToString(Snapshot(logs = entries)))
                tmpFile.delete()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 250

        fun formatLogsForShare(entries: List<AppErrorLogEntry>): String {
            if (entries.isEmpty()) return "기록된 로그가 없습니다."
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.KOREA)
            return buildString {
                appendLine("=== Daylog 디버그 로그 (${entries.size}건) ===")
                entries.forEach { entry ->
                    val timeStr = fmt.format(Date(entry.timestampMs))
                    appendLine("[$timeStr] [${entry.level.label}] [${entry.category}] ${entry.message}")
                    if (entry.detail.isNotBlank()) {
                        appendLine("  상세: ${entry.detail.replace("\n", "\n  ")}")
                    }
                }
            }.trimEnd()
        }
    }
}

/**
 * Context 의존 없이 앱 어디서든 오류·경고·진단 로그를 남길 수 있는 전역 로거.
 * App.onCreate()에서 attach()가 호출되면 영구 스토어에 즉시 저장한다.
 */
object AppLogger {

    private val bufferLock = Any()
    private val pendingEntries = ArrayDeque<AppErrorLogEntry>()

    @Volatile
    private var attachedStore: AppErrorLogStore? = null

    @Volatile
    private var crashHandlerInstalled = false

    fun attach(store: AppErrorLogStore) {
        val flushed = synchronized(bufferLock) {
            attachedStore = store
            pendingEntries.toList().also { pendingEntries.clear() }
        }
        if (flushed.isNotEmpty()) {
            store.appendEntries(flushed)
        }
    }

    fun installUncaughtExceptionHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                error(
                    category = "시스템크래시",
                    message = "예기치 않은 앱 종료 (${thread.name}): ${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}",
                    detail = throwable.stackTraceToString(),
                )
            }
            prevHandler?.uncaughtException(thread, throwable)
        }
    }

    fun error(
        category: String,
        message: String,
        detail: String = "",
        throwable: Throwable? = null,
    ) {
        log(AppLogLevel.ERROR, category, message, mergeDetail(detail, throwable))
    }

    fun warn(
        category: String,
        message: String,
        detail: String = "",
        throwable: Throwable? = null,
    ) {
        log(AppLogLevel.WARN, category, message, mergeDetail(detail, throwable))
    }

    fun info(
        category: String,
        message: String,
        detail: String = "",
    ) {
        log(AppLogLevel.INFO, category, message, detail)
    }

    private fun mergeDetail(detail: String, throwable: Throwable?): String {
        if (throwable == null) return detail
        val stack = throwable.stackTraceToString().take(3000)
        return listOf(detail.trim(), stack).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun log(
        level: AppLogLevel,
        category: String,
        message: String,
        detail: String,
    ) {
        val store = attachedStore
        if (store != null) {
            store.append(
                level = level,
                category = category,
                message = message,
                detail = detail,
            )
            return
        }
        synchronized(bufferLock) {
            val now = System.currentTimeMillis()
            pendingEntries.addFirst(
                AppErrorLogEntry(
                    id = "${now}_${UUID.randomUUID().toString().take(8)}",
                    timestampMs = now,
                    level = level,
                    category = category.trim().ifBlank { "시스템" }.take(32),
                    message = message.trim().ifBlank { "(메시지 없음)" }.take(500),
                    detail = detail.trim().take(4000),
                )
            )
            while (pendingEntries.size > 50) {
                pendingEntries.removeLast()
            }
        }
    }
}
