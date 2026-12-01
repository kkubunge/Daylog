package com.aiutil.daylog

import android.app.Application
import com.aiutil.daylog.ai.GeminiClient
import com.aiutil.daylog.collector.DataIngestCoordinator
import com.aiutil.daylog.collector.PhoneDataCollector
import com.aiutil.daylog.collector.ScheduledScanScheduler
import com.aiutil.daylog.data.AppErrorLogStore
import com.aiutil.daylog.data.AppLogger
import com.aiutil.daylog.data.DaylogStore
import com.aiutil.daylog.data.LocationVisitStore
import com.aiutil.daylog.data.ScanHistoryStore
import com.aiutil.daylog.data.SettingsStore
import com.aiutil.daylog.data.SnsCaptureStore
import com.aiutil.daylog.location.GeocodingHelper
import com.aiutil.daylog.update.AppUpdater
import java.io.File

/**
 * 데이로그 전역 데이터 스토어 및 수집/위치/AI 엔진을 초기화한다.
 */
class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        errorLogs = AppErrorLogStore(File(filesDir, "app_error_logs_v1.json"))
        AppLogger.attach(errorLogs)
        AppLogger.installUncaughtExceptionHandler()
        settings = SettingsStore(this)
        snsCaptures = SnsCaptureStore(File(filesDir, "sns_captures_v2.json"))
        locationVisits = LocationVisitStore(
            visitsFile = File(filesDir, "gps_visits.json"),
            aliasesFile = File(filesDir, "place_aliases.json"),
        )
        daylogs = DaylogStore(File(filesDir, "daylog_records_v2.json"))
        scanHistory = ScanHistoryStore(File(filesDir, "scan_history_v1.json"))
        geocoder = GeocodingHelper(this)
        collector = PhoneDataCollector(
            context = this,
            snsCaptureStore = snsCaptures,
            locationVisitStore = locationVisits,
            geocoder = geocoder,
        )
        gemini = GeminiClient()
        ingest = DataIngestCoordinator(
            appContext = applicationContext,
            settingsStore = settings,
            daylogStore = daylogs,
            scanHistoryStore = scanHistory,
            collector = collector,
            geocoder = geocoder,
            gemini = gemini,
        )
        ingest.ensureRealtimeObserversRegistered()
        if (settings.settings.value.autoLoadOnLaunch) {
            ingest.launchCatchUpForSavedRecords()
        }
        updater = AppUpdater(applicationContext)
        ScheduledScanScheduler.syncSchedule(this, settings.settings.value)
        if (settings.settings.value.autoCheckUpdateOnLaunch) {
            updater.checkForUpdate(silentIfUpToDate = true)
        }
    }

    companion object {
        lateinit var instance: App
            private set

        lateinit var settings: SettingsStore
            private set

        lateinit var snsCaptures: SnsCaptureStore
            private set

        lateinit var locationVisits: LocationVisitStore
            private set

        lateinit var daylogs: DaylogStore
            private set

        lateinit var scanHistory: ScanHistoryStore
            private set

        lateinit var errorLogs: AppErrorLogStore
            private set

        lateinit var geocoder: GeocodingHelper
            private set

        lateinit var collector: PhoneDataCollector
            private set

        lateinit var gemini: GeminiClient
            private set

        lateinit var ingest: DataIngestCoordinator
            private set

        lateinit var updater: AppUpdater
            private set
    }
}
