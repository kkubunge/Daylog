package com.aiutil.daylog.data

import android.content.Context
import com.aiutil.daylog.collector.ScheduledScanPlanner
import com.aiutil.daylog.model.DaylogSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 데이로그 수집 항목 및 GPS 위치 추적 설정을 저장한다.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("daylog_v2_settings", Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _settings = MutableStateFlow(loadInitial())
    val settings: StateFlow<DaylogSettings> = _settings.asStateFlow()

    private fun loadInitial(): DaylogSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null) ?: return DaylogSettings()
        val parsed = runCatching { json.decodeFromString<DaylogSettings>(raw) }
            .getOrDefault(DaylogSettings())
        return clampSettings(parsed)
    }

    fun update(transform: (DaylogSettings) -> DaylogSettings) {
        val updated = clampSettings(transform(_settings.value))
        _settings.value = updated
        prefs.edit().putString(KEY_SETTINGS_JSON, json.encodeToString(updated)).apply()
    }

    private fun clampSettings(value: DaylogSettings): DaylogSettings {
        val safeChunk = value.autoScanChunkDays.coerceIn(1, ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS)
        return if (safeChunk == value.autoScanChunkDays) value else value.copy(autoScanChunkDays = safeChunk)
    }

    private companion object {
        const val KEY_SETTINGS_JSON = "daylog_v2_settings_json"
    }
}
