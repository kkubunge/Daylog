package com.aiutil.daylog.collector

import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.MediaStore
import com.aiutil.daylog.ai.GeminiClient
import com.aiutil.daylog.data.AppLogger
import com.aiutil.daylog.data.DaylogStore
import com.aiutil.daylog.data.ScanHistoryStore
import com.aiutil.daylog.data.SettingsStore
import com.aiutil.daylog.location.GeocodingHelper
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.DateScanLog
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.model.ScanStatus
import com.aiutil.daylog.util.DateUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections

/**
 * 데이터 수집·불러오기·저장 시점에 통화 녹음(Recordings/ixio, TPhoneCallRecords 등) 매칭과
 * AI 통화 내용 요약(aiCallSummary) 및 일일 브리핑(aiSummary)을 즉시 함께 생성·저장하는 코디네이터.
 *
 * 날짜 페이지를 직접 열어보지 않아도 수집/저장 단계 및 실시간 통화 종료 감지 시 요약이 미리 저장되어
 * 언제든지 전체 기록 검색(키워드·AI 질문)에서 통화 내용을 바로 찾을 수 있도록 보장한다.
 */
class DataIngestCoordinator(
    private val appContext: Context,
    private val settingsStore: SettingsStore,
    private val daylogStore: DaylogStore,
    private val scanHistoryStore: ScanHistoryStore,
    private val collector: PhoneDataCollector,
    private val geocoder: GeocodingHelper,
    private val gemini: GeminiClient,
) {

    data class IngestProgress(
        val isBusy: Boolean = false,
        val stageLabel: String = "",
        val completedCalls: Int = 0,
        val totalCalls: Int = 0,
    )

    data class BatchIngestResult(
        val totalDays: Int,
        val successDays: Int,
        val dataDays: Int,
        val failedDays: Int,
        val totalCalls: Int,
        val totalPayments: Int,
        val summarizedCalls: Int,
        val summarizedDays: Int,
    )

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val summarizeMutex = Mutex()
    private val inFlightCallIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val failedCallIdsInSession: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    private val _progress = MutableStateFlow(IngestProgress())
    val progress: StateFlow<IngestProgress> = _progress.asStateFlow()

    @Volatile
    private var callLogObserverRegistered = false

    @Volatile
    private var audioStoreObserverRegistered = false

    private var realtimeDebounceJob: Job? = null
    private var backgroundCatchUpJob: Job? = null

    private val contentChangeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            scheduleRealtimeTodayIngest()
        }
    }

    /**
     * 통화 기록(CallLog) 및 녹음 미디어(MediaStore.Audio) 변경 감지 옵저버를 등록한다.
     * 통화 종료 후 ixio / TPhoneCallRecords 녹음 파일이 생성되면 페이지를 열지 않아도 자동 수집·요약·저장된다.
     */
    fun ensureRealtimeObserversRegistered() {
        if (!callLogObserverRegistered && collector.hasCallLogPermission()) {
            val ok = runCatching {
                appContext.contentResolver.registerContentObserver(
                    CallLog.Calls.CONTENT_URI,
                    true,
                    contentChangeObserver,
                )
                true
            }.getOrDefault(false)
            if (ok) callLogObserverRegistered = true
        }

        if (!audioStoreObserverRegistered && collector.hasAudioPermission()) {
            val ok = runCatching {
                appContext.contentResolver.registerContentObserver(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    true,
                    contentChangeObserver,
                )
                true
            }.getOrDefault(false)
            if (ok) audioStoreObserverRegistered = true
        }
    }

    private fun scheduleRealtimeTodayIngest() {
        realtimeDebounceJob?.cancel()
        realtimeDebounceJob = appScope.launch {
            // 통화 종료 직후 녹음 앱(ixio, T전화 등)이 파일 저장·인덱싱을 마칠 때까지 잠시 대기
            delay(8_000L)
            val settings = settingsStore.settings.value
            if (!settings.collectCalls) return@launch
            val today = DateUtils.todayKey()
            val yesterday = DateUtils.daysAgoKey(today, 1)
            ingestDateKeysSuspend(
                dateKeys = listOf(today, yesterday),
                isScheduled = false,
                summarizeDayBriefing = false,
                updateUiProgress = false,
            )
        }
    }

    private fun isUnmeteredWifiConnected(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo ?: return false
            @Suppress("DEPRECATION")
            info.isConnected && info.type == ConnectivityManager.TYPE_WIFI
        }
    }

    private fun canRunAutoAi(
        settings: com.aiutil.daylog.model.DaylogSettings,
        isScheduled: Boolean,
    ): Boolean {
        if (settings.geminiApiKey.isBlank()) return false
        val settingEnabled = if (isScheduled) settings.autoScanAiSummary else settings.autoAiOnDataLoad
        if (!settingEnabled) return false
        return !settings.autoAiWifiOnly || isUnmeteredWifiConnected()
    }

    /**
     * 단일 날짜를 빠르게 수집·저장한다.
     * 무거운 AI 요약·장소 추정은 설정('불러오기 시 AI 자동 요약' + Wi-Fi 조건)이 켜진 경우에만 백그라운드로 비동기 수행해
     * 화면 로딩 지연과 모바일 데이터 과다 소모를 막는다.
     */
    suspend fun ingestSingleDate(
        dateKey: String,
        regeocodeGps: Boolean = false,
        summarizeDayBriefing: Boolean = true,
    ): Pair<DayRecord, Int> {
        _progress.value = IngestProgress(isBusy = true, stageLabel = "${DateUtils.formatShortKoreanDate(dateKey)} 불러오는 중...")
        val updated: DayRecord
        try {
            val settings = settingsStore.settings.value
            if (regeocodeGps) {
                geocoder.clearCache()
                collector.regeocodeGpsVisitsForDate(dateKey)
            }
            val existing = daylogStore.getRecord(dateKey)
            updated = collector.collectDate(dateKey, existing, settings)
            daylogStore.upsertRecord(updated)

            scanHistoryStore.recordScanResults(
                listOf(
                    ScheduledScanPlanner.toDateScanLog(
                        record = updated,
                        scannedAtMs = System.currentTimeMillis(),
                        isScheduled = false,
                    )
                )
            )
        } finally {
            _progress.value = IngestProgress()
        }

        // 설정이 허용된 경우에만 백그라운드로 AI 요약 보강 (화면 스피너 블로킹·불필요 데이터 소모 방지)
        val latestSettings = settingsStore.settings.value
        val apiKey = latestSettings.geminiApiKey.trim()
        if (canRunAutoAi(latestSettings, isScheduled = false)) {
            appScope.launch {
                val (summarizedCalls, _) = summarizeCallsForRecordsLocked(
                    records = listOf(updated),
                    apiKey = apiKey,
                    maxCalls = 5,
                    updateUiProgress = false,
                )
                val missingPoiVisits = updated.places.filter { it.nearbyPoi.isBlank() }.take(2)
                for (visit in missingPoiVisits) {
                    val res = gemini.inferPlaceCategoryAndPoi(
                        visit = visit,
                        activities = updated.activities,
                        apiKey = apiKey,
                    )
                    if (res != null && (res.second.isNotBlank() || res.first != visit.category)) {
                        daylogStore.updatePlaceClassification(dateKey, visit.id, res.first, res.second)
                    }
                }
                val latest = daylogStore.getRecord(dateKey) ?: updated
                if (summarizeDayBriefing && latestSettings.autoScanAiSummary && latest.hasAnyData &&
                    (latest.aiSummary.isBlank() || summarizedCalls > 0)
                ) {
                    val daySummary = gemini.summarizeDayFacts(latest, apiKey)
                    if (!daySummary.isNullOrBlank()) {
                        daylogStore.updateAiSummary(dateKey, daySummary)
                    }
                }
            }
        }
        return updated to 0
    }

    /**
     * 여러 날짜(수동 기간 불러오기 또는 예약 백그라운드 불러오기)를 10일 청크 단위로 수집·저장하면서,
     * 수집하는 즉시 매칭된 모든 통화 녹음을 AI로 요약해 함께 저장한다.
     */
    suspend fun ingestDateKeysSuspend(
        dateKeys: List<String>,
        isScheduled: Boolean,
        summarizeDayBriefing: Boolean = true,
        maxDayBriefings: Int = 60,
        updateUiProgress: Boolean = true,
        onProgressText: ((String) -> Unit)? = null,
    ): BatchIngestResult {
        if (dateKeys.isEmpty()) {
            return BatchIngestResult(0, 0, 0, 0, 0, 0, 0, 0)
        }
        val settings = settingsStore.settings.value
        val apiKey = settings.geminiApiKey.trim()
        val allowAutoAi = canRunAutoAi(settings, isScheduled = isScheduled)
        val shouldSummarizeDays = allowAutoAi && summarizeDayBriefing && settings.autoScanAiSummary

        var successDays = 0
        var dataDays = 0
        var failedDays = 0
        var totalPayments = 0
        var totalCalls = 0
        var summarizedCalls = 0
        var summarizedDays = 0
        var remainingDayBudget = maxDayBriefings

        if (updateUiProgress) {
            _progress.value = IngestProgress(
                isBusy = true,
                stageLabel = "기간 데이터 수집 및 통화 녹음 매칭 중...",
            )
        }

        try {
            val subChunks = dateKeys.chunked(10)
            for ((chunkIdx, chunkKeys) in subChunks.withIndex()) {
                val chunkTime = System.currentTimeMillis()
                val progressMsg = "데이터 수집 중 (${(chunkIdx * 10 + chunkKeys.size).coerceAtMost(dateKeys.size)}/${dateKeys.size}일)..."
                if (updateUiProgress) {
                    _progress.value = _progress.value.copy(isBusy = true, stageLabel = progressMsg)
                }
                onProgressText?.invoke(progressMsg)

                val attempt = runCatching {
                    val existingMap = daylogStore.records.value.associateBy { it.dateKey }
                    collector.collectBatch(chunkKeys, existingMap, settings)
                }
                val collected = attempt.getOrNull()
                if (collected != null) {
                    val nonEmpty = collected.filter { it.hasAnyData }
                    if (nonEmpty.isNotEmpty()) {
                        daylogStore.upsertAll(nonEmpty)

                        // 설정된 자동 AI 및 Wi-Fi 조건을 충족할 때만 통화 녹음을 일괄 요약 (최대 건수 제한으로 과다 트래픽 방지)
                        var callsUpdatedDates = emptySet<String>()
                        val callBudget = if (isScheduled) 15 else 10
                        if (allowAutoAi && summarizedCalls < callBudget) {
                            val (doneCount, touchedDates) = summarizeCallsForRecordsLocked(
                                records = nonEmpty,
                                apiKey = apiKey,
                                maxCalls = callBudget - summarizedCalls,
                                updateUiProgress = updateUiProgress,
                                onProgressText = onProgressText,
                            )
                            summarizedCalls += doneCount
                            callsUpdatedDates = touchedDates
                        }

                        if (shouldSummarizeDays && remainingDayBudget > 0) {
                            val latestRecords = nonEmpty.map { rec ->
                                daylogStore.getRecord(rec.dateKey) ?: rec
                            }
                            val doneDays = gemini.summarizePendingDays(
                                records = latestRecords,
                                apiKey = apiKey,
                                forceRefreshDateKeys = callsUpdatedDates,
                                maxDays = remainingDayBudget,
                            ) { dKey, daySummary ->
                                daylogStore.updateAiSummary(dKey, daySummary)
                            }
                            summarizedDays += doneDays
                            remainingDayBudget -= doneDays
                        }
                    }

                    val logs = collected.map { rec ->
                        val latest = daylogStore.getRecord(rec.dateKey) ?: rec
                        ScheduledScanPlanner.toDateScanLog(latest, chunkTime, isScheduled = isScheduled)
                    }
                    scanHistoryStore.recordScanResults(logs)
                    successDays += collected.size
                    dataDays += nonEmpty.size
                    totalPayments += logs.sumOf { it.paymentCount }
                    totalCalls += logs.sumOf { it.callCount }
                } else {
                    val err = attempt.exceptionOrNull()
                    val reason = err?.message?.take(60).orEmpty().ifBlank { "수집 오류" }
                    AppLogger.error(
                        category = "데이터수집",
                        message = "날짜 수집 실패 (${chunkKeys.firstOrNull()}~${chunkKeys.lastOrNull()}): $reason",
                        throwable = err,
                    )
                    val failedLogs = chunkKeys.map { key ->
                        DateScanLog(
                            dateKey = key,
                            status = ScanStatus.FAILED,
                            scannedAtMs = chunkTime,
                            isScheduled = isScheduled,
                            errorMessage = reason,
                        )
                    }
                    scanHistoryStore.recordScanResults(failedLogs)
                    failedDays += chunkKeys.size
                }
            }
        } finally {
            if (updateUiProgress) {
                _progress.value = IngestProgress()
            }
        }

        return BatchIngestResult(
            totalDays = dateKeys.size,
            successDays = successDays,
            dataDays = dataDays,
            failedDays = failedDays,
            totalCalls = totalCalls,
            totalPayments = totalPayments,
            summarizedCalls = summarizedCalls,
            summarizedDays = summarizedDays,
        )
    }

    /**
     * 화면 전환·종료와 무관하게 애플리케이션 스코프에서 기간 일괄 수집·저장·통화요약을 실행한다.
     */
    fun launchBatchIngestInAppScope(
        startDateKey: String,
        endDateKey: String,
        maxDays: Int = 180,
        onCompleted: ((BatchIngestResult, firstKey: String, lastKey: String) -> Unit)? = null,
    ) {
        appScope.launch {
            val keys = DateUtils.dateKeysBetween(startDateKey, endDateKey, maxDays = maxDays)
            if (keys.isEmpty()) return@launch
            val result = ingestDateKeysSuspend(
                dateKeys = keys,
                isScheduled = false,
                summarizeDayBriefing = true,
                updateUiProgress = true,
            )
            onCompleted?.invoke(result, keys.last(), keys.first())
        }
    }

    /**
     * 앱 시작 시 또는 API 키·권한 변경 시 이미 저장되어 있는 모든 날짜 기록을 점검하여:
     * 1) 녹음 매칭(audioUri)이 비어 있던 과거 통화가 있으면 녹음 파일을 다시 매칭하고,
     * 2) 아직 요약되지 않은 모든 통화 녹음(aiCallSummary.isBlank)을 백그라운드에서 요약·저장한다.
     */
    fun launchCatchUpForSavedRecords(force: Boolean = false) {
        if (backgroundCatchUpJob?.isActive == true) return
        backgroundCatchUpJob = appScope.launch {
            val settings = settingsStore.settings.value
            val apiKey = settings.geminiApiKey.trim()
            if (apiKey.isEmpty()) return@launch
            if (!force && !canRunAutoAi(settings, isScheduled = false)) return@launch

            // 1단계: 기존 저장된 날짜 중 통화는 있으나 녹음 URI가 비어 있는 최근 날짜만 재매칭 시도
            if (settings.collectCalls && settings.matchCallRecordings &&
                (collector.hasAudioPermission() || settings.customRecordingTreeUri.isNotBlank()) &&
                collector.hasCallLogPermission()
            ) {
                val datesMissingAudio = daylogStore.records.value
                    .filter { rec ->
                        rec.activities.any {
                            it.type == ActivityType.CALL && it.durationSec > 0L && it.audioUri.isBlank()
                        }
                    }
                    .map { it.dateKey }
                    .take(15)
                if (datesMissingAudio.isNotEmpty()) {
                    for (chunk in datesMissingAudio.chunked(15)) {
                        runCatching {
                            val existingMap = daylogStore.records.value.associateBy { it.dateKey }
                            val rematched = collector.collectBatch(chunk, existingMap, settingsStore.settings.value)
                            val changed = rematched.filter { rec ->
                                val prev = existingMap[rec.dateKey]
                                val prevAudioCount = prev?.activities.orEmpty().count { it.audioUri.isNotBlank() }
                                val newAudioCount = rec.activities.count { it.audioUri.isNotBlank() }
                                newAudioCount > prevAudioCount
                            }
                            if (changed.isNotEmpty()) {
                                daylogStore.upsertAll(changed)
                            }
                        }
                    }
                }
            }

            // 2단계: 미요약 통화 녹음 백그라운드 요약 (1회 최대 5건으로 과다 데이터 소모 방지)
            val pendingRecords = daylogStore.records.value.filter { rec ->
                rec.activities.any {
                    it.type == ActivityType.CALL &&
                        it.audioUri.isNotBlank() &&
                        it.aiCallSummary.isBlank() &&
                        it.id !in failedCallIdsInSession
                }
            }
            if (pendingRecords.isNotEmpty()) {
                val (_, touchedDates) = summarizeCallsForRecordsLocked(
                    records = pendingRecords,
                    apiKey = apiKey,
                    maxCalls = 5,
                    updateUiProgress = false,
                )
                if (touchedDates.isNotEmpty()) {
                    val refreshedLogs = touchedDates.mapNotNull { dKey ->
                        daylogStore.getRecord(dKey)?.let { latest ->
                            ScheduledScanPlanner.toDateScanLog(
                                record = latest,
                                scannedAtMs = System.currentTimeMillis(),
                                isScheduled = false,
                            )
                        }
                    }
                    if (refreshedLogs.isNotEmpty()) {
                        scanHistoryStore.recordScanResults(refreshedLogs)
                    }
                }
            }
        }
    }

    private suspend fun summarizeCallsForRecordsLocked(
        records: List<DayRecord>,
        apiKey: String,
        maxCalls: Int = 10,
        updateUiProgress: Boolean,
        onProgressText: ((String) -> Unit)? = null,
    ): Pair<Int, Set<String>> = summarizeMutex.withLock {
        val latestSnapshots = records.map { rec -> daylogStore.getRecord(rec.dateKey) ?: rec }
        val candidates = latestSnapshots
            .sortedByDescending { it.dateKey }
            .flatMap { rec ->
                rec.activities
                    .filter {
                        it.type == ActivityType.CALL &&
                            it.audioUri.isNotBlank() &&
                            it.aiCallSummary.isBlank() &&
                            it.id !in inFlightCallIds &&
                            it.id !in failedCallIdsInSession
                    }
                    .sortedByDescending { it.timestampMs }
            }

        if (candidates.isEmpty()) return@withLock 0 to emptySet()

        val candidateIds = candidates.map { it.id }
        inFlightCallIds.addAll(candidateIds)
        val touchedDates = mutableSetOf<String>()
        val summarizedIds = mutableSetOf<String>()

        try {
            val done = gemini.summarizePendingCalls(
                context = appContext,
                records = latestSnapshots,
                apiKey = apiKey,
                maxCalls = maxCalls,
                skipActivityIds = failedCallIdsInSession.toSet(),
                onProgress = { completed, total, caller ->
                    val label = if (caller.isNotBlank()) {
                        "통화 녹음 AI 요약 저장 중 (${completed + 1}/$total · $caller)"
                    } else {
                        "통화 녹음 AI 요약 완료 ($completed/$total)"
                    }
                    if (updateUiProgress) {
                        _progress.value = IngestProgress(
                            isBusy = true,
                            stageLabel = label,
                            completedCalls = completed,
                            totalCalls = total,
                        )
                    }
                    onProgressText?.invoke(label)
                },
            ) { dKey, actId, summary ->
                daylogStore.updateCallAiSummary(dKey, actId, summary)
                touchedDates.add(dKey)
                summarizedIds.add(actId)
            }

            // 요약 응답이 비어 실패한 항목은 현재 앱 세션에서 반복 재시도하지 않도록 표시
            candidateIds.filterNot { it in summarizedIds }.forEach { failedId ->
                failedCallIdsInSession.add(failedId)
            }
            done to touchedDates
        } finally {
            inFlightCallIds.removeAll(candidateIds.toSet())
        }
    }
}
