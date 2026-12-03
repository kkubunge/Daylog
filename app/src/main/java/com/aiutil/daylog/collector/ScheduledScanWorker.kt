package com.aiutil.daylog.collector

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.aiutil.daylog.App
import com.aiutil.daylog.data.AppLogger
import com.aiutil.daylog.model.DateScanLog
import com.aiutil.daylog.model.ScanStatus
import com.aiutil.daylog.model.ScheduledRunLog
import com.aiutil.daylog.ui.MainActivity
import com.aiutil.daylog.util.DateUtils

/**
 * 예약된 시각에 백그라운드에서 지정 일수(예: 100일)만큼 과거 데이터를 10일 청크로 나눠 수집하고,
 * 날짜별 성공/실패 여부(ScanHistoryStore)와 다음 진행 커서를 기록하는 WorkManager 워커.
 */
class ScheduledScanWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val settings = App.settings.settings.value
        val continuationOnly = inputData.getBoolean(KEY_CONTINUATION_ONLY, false)
        val currentRound = inputData.getInt(KEY_CONTINUATION_ROUND, 0)
        if (continuationOnly) {
            return runContinuationWork(settings, currentRound)
        }

        val todayKey = DateUtils.todayKey()
        val window = ScheduledScanPlanner.computeNextWindow(settings, todayKey)
        val runAtMs = System.currentTimeMillis()

        val collector = App.collector
        val hasFineLoc = ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasAnyPermission = collector.hasPhotoPermission() ||
            collector.hasCallLogPermission() ||
            collector.hasSmsPermission() ||
            hasFineLoc

        if (!hasAnyPermission) {
            AppLogger.warn(
                category = "예약스캔",
                message = "데이터 조회 권한(사진·통화·문자·위치) 미허용으로 예약 스캔 건너뜀",
                detail = "range=${window.startDateKey}~${window.endDateKey}",
            )
            val failedLogs = window.dateKeys.map { key ->
                DateScanLog(
                    dateKey = key,
                    status = ScanStatus.FAILED,
                    scannedAtMs = runAtMs,
                    isScheduled = true,
                    errorMessage = "데이터 조회 권한(사진·통화·문자·위치) 미허용",
                )
            }
            App.scanHistory.recordScanResults(failedLogs)
            App.scanHistory.recordScheduledRun(
                ScheduledRunLog(
                    runAtMs = runAtMs,
                    startDateKey = window.startDateKey,
                    endDateKey = window.endDateKey,
                    totalDays = window.dateKeys.size,
                    successDays = 0,
                    dataDays = 0,
                    failedDays = window.dateKeys.size,
                    message = "권한 미허용으로 실패",
                )
            )
            postSummaryNotification("예약 불러오기 실패", "사진·문자·통화 권한을 허용해 주세요.")
            return Result.success()
        }

        runCatching {
            setForeground(
                buildProgressForegroundInfo(
                    "Daylog 예약 데이터 불러오는 중",
                    "${window.startDateKey} ~ ${window.endDateKey} 구간 수집 및 통화 AI 요약 중",
                )
            )
        }

        val batchResult = App.ingest.ingestDateKeysSuspend(
            dateKeys = window.dateKeys,
            isScheduled = true,
            summarizeDayBriefing = true,
            maxDayBriefings = ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS,
            updateUiProgress = true,
            onProgressText = { stageMsg ->
                updateProgressNotification("Daylog 예약 데이터 · AI 요약 저장 중", stageMsg)
            },
        )

        val successDays = batchResult.successDays
        val dataDays = batchResult.dataDays
        val failedDays = batchResult.failedDays
        val totalPayments = batchResult.totalPayments
        val totalCalls = batchResult.totalCalls
        val summarizedCalls = batchResult.summarizedCalls
        val summarizedDays = batchResult.summarizedDays

        if (settings.autoScanStepBackDaily && successDays > 0) {
            App.settings.update { cur ->
                cur.copy(autoScanCursorEndKey = window.nextCursorEndKey)
            }
        }

        val missingAudioPermHint = if (
            totalCalls > 0 &&
            settings.matchCallRecordings &&
            !collector.hasAudioPermission() &&
            settings.customRecordingTreeUri.isBlank()
        ) {
            " · 통화녹음 권한 필요"
        } else {
            ""
        }
        val callPart = if (summarizedCalls > 0) " · 통화요약 ${summarizedCalls}건" else ""
        val dayAiPart = if (summarizedDays > 0) " · AI브리핑 ${summarizedDays}일" else ""
        val summaryMsg = if (failedDays == 0) {
            "${window.startDateKey} ~ ${window.endDateKey} · ${successDays}일 완료 (${dataDays}일 데이터 · 통화 ${totalCalls}건 · 결제 ${totalPayments}건$callPart$dayAiPart$missingAudioPermHint)"
        } else {
            "${window.startDateKey} ~ ${window.endDateKey} · 성공 ${successDays}일 / 실패 ${failedDays}일$callPart$dayAiPart$missingAudioPermHint"
        }

        App.scanHistory.recordScheduledRun(
            ScheduledRunLog(
                runAtMs = System.currentTimeMillis(),
                startDateKey = window.startDateKey,
                endDateKey = window.endDateKey,
                totalDays = window.dateKeys.size,
                successDays = successDays,
                dataDays = dataDays,
                failedDays = failedDays,
                message = summaryMsg,
            )
        )

        postSummaryNotification("Daylog 예약 불러오기 완료", summaryMsg)

        if (shouldContinueSummaryChain(
                allowAutoAi = App.ingest.canRunScheduledAutoAiNow(),
                doneCalls = summarizedCalls,
                remainingCalls = batchResult.remainingPendingCalls,
                stoppedByRateLimit = batchResult.stoppedByRateLimit,
                currentRound = 0,
                maxRounds = MAX_CONTINUATION_ROUNDS,
            )
        ) {
            AppLogger.info(
                category = "이어하기",
                message = "1회 상한(${summarizedCalls}건) 완료 후 남은 통화(${batchResult.remainingPendingCalls}건) 자동 이어하기 예약",
            )
            ScheduledScanScheduler.enqueueSummaryContinuation(
                context = applicationContext,
                requireWifi = settings.autoAiWifiOnly,
                delaySeconds = 30L,
                round = 1,
            )
        }
        return Result.success()
    }

    private suspend fun runContinuationWork(
        settings: com.aiutil.daylog.model.DaylogSettings,
        currentRound: Int,
    ): Result {
        runCatching {
            setForeground(
                buildProgressForegroundInfo(
                    "Daylog 통화 녹음 이어서 요약 중",
                    "자동 연속 요약 ${currentRound}회차 진행 중",
                )
            )
        }

        val cont = App.ingest.runScheduledSummaryContinuationSuspend(
            maxCalls = resolveBatchCallBudget(
                isScheduled = true,
                isWifi = App.ingest.isUnmeteredWifiConnectedNow(),
            ),
            maxDayBriefings = 60,
            updateUiProgress = true,
            onProgressText = { stageMsg ->
                updateProgressNotification("Daylog 통화 녹음 이어서 요약 중 (${currentRound}회차)", stageMsg)
            },
        )

        val chainNext = shouldContinueSummaryChain(
            allowAutoAi = App.ingest.canRunScheduledAutoAiNow(),
            doneCalls = cont.summarizedCalls,
            remainingCalls = cont.remainingCalls,
            stoppedByRateLimit = cont.stoppedByRateLimit,
            currentRound = currentRound,
            maxRounds = MAX_CONTINUATION_ROUNDS,
        )

        if (chainNext) {
            AppLogger.info(
                category = "이어하기",
                message = "연속 요약 ${currentRound}회차 완료(${cont.summarizedCalls}건), 남은 ${cont.remainingCalls}건 다음 회차 자동 예약",
            )
            ScheduledScanScheduler.enqueueSummaryContinuation(
                context = applicationContext,
                requireWifi = settings.autoAiWifiOnly,
                delaySeconds = 30L,
                round = currentRound + 1,
            )
        } else {
            AppLogger.info(
                category = "이어하기",
                message = "연속 요약 완료 (${currentRound}회차): ${cont.summarizedCalls}건 요약 · 남은 ${cont.remainingCalls}건",
                detail = "stoppedBy429=${cont.stoppedByRateLimit}, summarizedDays=${cont.summarizedDays}",
            )
            val rateHint = if (cont.stoppedByRateLimit) " · API 할당량 제한으로 이월" else ""
            val contMsg = "통화요약 자동 이어하기 ${currentRound}회차 · ${cont.summarizedCalls}건 요약 · 남은 ${cont.remainingCalls}건$rateHint"
            App.scanHistory.recordScheduledRun(
                ScheduledRunLog(
                    runAtMs = System.currentTimeMillis(),
                    startDateKey = DateUtils.todayKey(),
                    endDateKey = DateUtils.todayKey(),
                    totalDays = 0,
                    successDays = cont.summarizedDays,
                    dataDays = cont.summarizedDays,
                    failedDays = 0,
                    message = contMsg,
                )
            )
            postSummaryNotification(
                "Daylog 통화 녹음 연속 요약 완료",
                "이번 회차 ${cont.summarizedCalls}건 요약 완료 · 남은 미요약 ${cont.remainingCalls}건$rateHint",
            )
        }
        return Result.success()
    }

    private fun updateProgressNotification(title: String, message: String) {
        runCatching {
            val mgr = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(title)
                .setContentText(message)
                .setOngoing(true)
                .setSilent(true)
                .setProgress(0, 0, true)
                .build()
            mgr.notify(PROGRESS_NOTIF_ID, notif)
        }
    }

    private fun buildProgressForegroundInfo(title: String, message: String): ForegroundInfo {
        val mgr = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mgr != null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Daylog 예약 불러오기",
                NotificationManager.IMPORTANCE_LOW,
            )
            mgr.createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(title)
            .setContentText(message)
            .setOngoing(true)
            .setProgress(0, 0, true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(PROGRESS_NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(PROGRESS_NOTIF_ID, notif)
        }
    }

    private fun postSummaryNotification(title: String, message: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val mgr = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Daylog 예약 불러오기",
                NotificationManager.IMPORTANCE_LOW,
            )
            mgr.createNotificationChannel(ch)
        }
        val openIntent = PendingIntent.getActivity(
            applicationContext,
            4402,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        mgr.notify(NOTIF_ID, notif)
    }

    companion object {
        const val KEY_CONTINUATION_ONLY = "continuation_only"
        const val KEY_CONTINUATION_ROUND = "continuation_round"
        const val MAX_CONTINUATION_ROUNDS = 8
        private const val CHANNEL_ID = "daylog_scheduled_scan"
        private const val PROGRESS_NOTIF_ID = 4401
        private const val NOTIF_ID = 4402
    }
}
