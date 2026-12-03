package com.aiutil.daylog.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.aiutil.daylog.App
import com.aiutil.daylog.collector.ScheduledScanPlanner
import com.aiutil.daylog.collector.ScheduledScanScheduler
import com.aiutil.daylog.data.AppLogger
import com.aiutil.daylog.location.LocationTrackerService
import com.aiutil.daylog.model.ActivityItem
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.AiSearchResult
import com.aiutil.daylog.model.DayPhoto
import com.aiutil.daylog.model.PermissionStatus
import com.aiutil.daylog.model.PlaceCategory
import com.aiutil.daylog.model.PlaceSource
import com.aiutil.daylog.model.PlaceVisit
import com.aiutil.daylog.model.SnsPlatform
import com.aiutil.daylog.ui.calendar.CalendarScreen
import com.aiutil.daylog.ui.components.PhotoLightboxDialog
import com.aiutil.daylog.ui.components.PlacesMapOverlay
import com.aiutil.daylog.ui.components.UpdateBannerCard
import com.aiutil.daylog.ui.editor.DayDetailSheet
import com.aiutil.daylog.ui.feed.FeedScreen
import com.aiutil.daylog.ui.places.PlacesScreen
import com.aiutil.daylog.ui.settings.SettingsSheet
import com.aiutil.daylog.update.UpdateUiState
import com.aiutil.daylog.util.DateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class SharedIncomingPayload(
    val text: String,
    val imageUris: List<String>,
)

private data class LightboxState(
    val dateKey: String,
    val photos: List<DayPhoto>,
    val initialIndex: Int,
)

private data class MapOverlayState(
    val title: String,
    val places: List<PlaceVisit>,
)

private enum class DaylogTab(val label: String) {
    CALENDAR("달력"),
    FEED("전체 기록"),
    PLACES("이동 장소"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(
    permissionStatus: PermissionStatus,
    sharedPayload: SharedIncomingPayload?,
    onConsumeSharedPayload: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onRequestBackgroundLocation: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val records by App.daylogs.records.collectAsState()
    val settings by App.settings.settings.collectAsState()
    val snsCaptures by App.snsCaptures.captures.collectAsState()
    val aliases by App.locationVisits.aliases.collectAsState()
    val scanLogsByDate by App.scanHistory.dateLogs.collectAsState()
    val scheduledRuns by App.scanHistory.runLogs.collectAsState()
    val errorLogs by App.errorLogs.logs.collectAsState()
    val isTrackingRunning by LocationTrackerService.isRunning.collectAsState()
    val ingestProgress by App.ingest.progress.collectAsState()
    val updateState by App.updater.state.collectAsState()
    val hasAvailableUpdate = updateState is UpdateUiState.UpdateAvailable

    val todayKey = DateUtils.todayKey()
    val recordsByDate = remember(records) { records.associateBy { it.dateKey } }

    var activeTab by rememberSaveable { mutableStateOf(DaylogTab.CALENDAR) }
    var selectedDateKey by rememberSaveable { mutableStateOf(todayKey) }
    var detailSheetDateKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var lightboxState by remember { mutableStateOf<LightboxState?>(null) }
    var mapOverlayState by remember { mutableStateOf<MapOverlayState?>(null) }
    var isScanning by remember { mutableStateOf(false) }
    var isAiBusy by remember { mutableStateOf(false) }
    var aiSearchResult by remember { mutableStateOf<AiSearchResult?>(null) }
    var autoScannedDates by remember { mutableStateOf(setOf<String>()) }
    val hasGeminiKey = settings.geminiApiKey.isNotBlank()
    val isBusyScanning = isScanning || ingestProgress.isBusy

    val recordingFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            App.settings.update { it.copy(customRecordingTreeUri = treeUri.toString()) }
            App.ingest.launchCatchUpForSavedRecords(force = true)
            scope.launch {
                snackbarHostState.showSnackbar("통화 녹음 폴더를 연결했습니다. 저장된 통화 녹음 매칭 및 AI 요약을 자동 진행합니다.")
            }
        }
    }

    fun scanDate(dateKey: String, showToast: Boolean = false) {
        if (!permissionStatus.anyDataGranted && !permissionStatus.snsNotificationEnabled) {
            if (showToast) {
                onRequestRuntimePermissions()
                scope.launch {
                    snackbarHostState.showSnackbar("사진·통화·문자·위치 권한을 허용하면 데이터를 불러올 수 있습니다.")
                }
            }
            return
        }
        scope.launch {
            isScanning = true
            try {
                val (updated, summarizedCalls) = App.ingest.ingestSingleDate(
                    dateKey = dateKey,
                    regeocodeGps = showToast,
                    summarizeDayBriefing = true,
                )
                autoScannedDates = autoScannedDates + dateKey
                if (showToast) {
                    val callSummaryTag = if (summarizedCalls > 0) " · 통화요약 ${summarizedCalls}건" else ""
                    snackbarHostState.showSnackbar(
                        "${DateUtils.formatShortKoreanDate(dateKey)} 저장 완료 (장소 ${updated.places.size} · 사진 ${updated.photos.size} · 활동 ${updated.activities.size}$callSummaryTag)"
                    )
                }
            } catch (t: Throwable) {
                AppLogger.error(
                    category = "데이터수집",
                    message = "$dateKey 불러오기 실패: ${t.message ?: t.javaClass.simpleName}",
                    throwable = t,
                )
                if (showToast) {
                    snackbarHostState.showSnackbar("데이터 불러오기 실패: ${t.message ?: "오류 발생"}")
                }
            } finally {
                isScanning = false
            }
        }
    }

    fun selectAndLoadDate(dateKey: String) {
        selectedDateKey = dateKey
        if (!settings.autoLoadOnDateSelect) return
        // 설정에서 날짜 선택 시 자동 불러오기가 켜진 경우에만 미조회 날짜를 수집·저장한다.
        val neverScanned = dateKey !in autoScannedDates &&
            recordsByDate[dateKey] == null &&
            scanLogsByDate[dateKey] == null
        if (neverScanned) {
            scanDate(dateKey, showToast = false)
        }
    }

    fun batchScanDateRange(startDateKey: String, endDateKey: String) {
        if (!permissionStatus.anyDataGranted && !permissionStatus.snsNotificationEnabled) {
            onRequestRuntimePermissions()
            return
        }
        if (isBusyScanning) return
        val keys = DateUtils.dateKeysBetween(startDateKey, endDateKey, maxDays = ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS)
        if (keys.isEmpty()) return
        autoScannedDates = autoScannedDates + keys

        // 설정 창을 닫거나 다른 탭으로 이동해도 끝까지 수집·저장 및 통화 녹음 AI 요약을 완료한다.
        App.ingest.launchBatchIngestInAppScope(
            startDateKey = startDateKey,
            endDateKey = endDateKey,
            maxDays = ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS,
        ) { result, fromLabel, toLabel ->
            scope.launch {
                val extraParts = buildList {
                    if (result.summarizedCalls > 0) add("통화요약 ${result.summarizedCalls}건")
                    if (result.summarizedDays > 0) add("AI브리핑 ${result.summarizedDays}일")
                }.joinToString(" · ")
                val suffix = if (extraParts.isNotBlank()) " · $extraParts" else ""
                snackbarHostState.showSnackbar(
                    "$fromLabel ~ $toLabel 저장 완료 (${result.dataDays}일 데이터 · 통화 ${result.totalCalls}건 · 결제 ${result.totalPayments}건$suffix)"
                )
            }
        }
    }

    fun checkInCurrentLocation(targetDateKey: String) {
        if (!permissionStatus.locationGranted) {
            onRequestRuntimePermissions()
            scope.launch { snackbarHostState.showSnackbar("위치 권한을 허용한 뒤 다시 시도해 주세요.") }
            return
        }
        scope.launch {
            isScanning = true
            try {
                val loc = withContext(Dispatchers.IO) { readBestLastLocation(context) }
                if (loc == null) {
                    snackbarHostState.showSnackbar("현재 GPS 좌표를 가져오지 못했습니다. 위치 서비스(GPS)를 켜주세요.")
                    return@launch
                }
                val now = System.currentTimeMillis()
                val geo = App.geocoder.reverseGeocode(loc.latitude, loc.longitude)
                val updatedVisits = App.locationVisits.recordLocationSample(
                    dateKey = targetDateKey,
                    timestampMs = now,
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    placeName = geo.placeName,
                    address = geo.address,
                    source = PlaceSource.CHECK_IN,
                    cityName = geo.cityName,
                    nearbyPoi = geo.nearbyPoi,
                    osmCategoryHint = geo.osmCategoryHint,
                )
                App.daylogs.updatePlacesForDate(targetDateKey, updatedVisits, aliases)
                snackbarHostState.showSnackbar("위치 기록됨: ${geo.placeName}")
            } catch (t: Throwable) {
                AppLogger.error(
                    category = "위치",
                    message = "현재 위치 기록 실패: ${t.message ?: t.javaClass.simpleName}",
                    throwable = t,
                )
                snackbarHostState.showSnackbar("위치 기록 실패: ${t.message ?: "오류 발생"}")
            } finally {
                isScanning = false
            }
        }
    }

    fun toggleLocationTracking() {
        if (!permissionStatus.locationGranted) {
            onRequestRuntimePermissions()
            return
        }
        if (isTrackingRunning) {
            LocationTrackerService.stop(context)
            App.settings.update { it.copy(trackLocation = false) }
            scope.launch { snackbarHostState.showSnackbar("백그라운드 위치 기록을 중지했습니다.") }
        } else {
            App.settings.update { it.copy(trackLocation = true) }
            LocationTrackerService.start(context)
            scope.launch { snackbarHostState.showSnackbar("이동 및 체류 장소 자동 기록을 시작했습니다.") }
        }
    }

    fun generateAiSummary(dateKey: String) {
        if (!hasGeminiKey) {
            showSettings = true
            scope.launch { snackbarHostState.showSnackbar("설정에서 Gemini API 키를 먼저 입력해 주세요.") }
            return
        }
        val rec = App.daylogs.getRecord(dateKey) ?: return
        if (isAiBusy) return
        scope.launch {
            isAiBusy = true
            try {
                val summary = App.gemini.summarizeDayFacts(rec, settings.geminiApiKey)
                if (summary != null) {
                    App.daylogs.updateAiSummary(dateKey, summary)
                    App.daylogs.getRecord(dateKey)?.let { latest ->
                        App.scanHistory.recordScanResults(
                            listOf(
                                ScheduledScanPlanner.toDateScanLog(
                                    record = latest,
                                    scannedAtMs = System.currentTimeMillis(),
                                    isScheduled = false,
                                )
                            )
                        )
                    }
                } else {
                    AppLogger.warn("Gemini", "하루 AI 브리핑 생성 실패 ($dateKey)")
                    snackbarHostState.showSnackbar("AI 요약 생성에 실패했습니다. API 키와 네트워크를 확인해 주세요.")
                }
            } catch (t: Throwable) {
                AppLogger.error("Gemini", "하루 AI 브리핑 예외 ($dateKey)", throwable = t)
                snackbarHostState.showSnackbar("AI 요약 중 오류가 발생했습니다. 설정 로그를 확인해 주세요.")
            } finally {
                isAiBusy = false
            }
        }
    }

    fun askAiAboutRecords(query: String) {
        if (!hasGeminiKey) {
            showSettings = true
            scope.launch { snackbarHostState.showSnackbar("설정에서 Gemini API 키를 먼저 입력해 주세요.") }
            return
        }
        if (isAiBusy) return
        scope.launch {
            isAiBusy = true
            try {
                val result = App.gemini.askAboutRecords(query, records, settings.geminiApiKey)
                if (result != null) {
                    aiSearchResult = result
                } else {
                    AppLogger.warn("Gemini", "AI 질문 검색 실패", detail = "query=${query.take(100)}")
                    snackbarHostState.showSnackbar("AI 질문 검색에 실패했습니다. API 키와 네트워크를 확인해 주세요.")
                }
            } catch (t: Throwable) {
                AppLogger.error("Gemini", "AI 질문 검색 예외", detail = "query=${query.take(100)}", throwable = t)
                snackbarHostState.showSnackbar("AI 검색 중 오류가 발생했습니다. 설정 로그를 확인해 주세요.")
            } finally {
                isAiBusy = false
            }
        }
    }

    fun analyzeTargetPhoto(dateKey: String, photo: DayPhoto) {
        if (!hasGeminiKey) {
            lightboxState = null
            showSettings = true
            scope.launch { snackbarHostState.showSnackbar("설정에서 Gemini API 키를 먼저 입력해 주세요.") }
            return
        }
        if (isAiBusy) return
        scope.launch {
            isAiBusy = true
            try {
                val caption = App.gemini.analyzePhoto(context, photo.uri, settings.geminiApiKey)
                if (caption != null) {
                    App.daylogs.updatePhotoAiCaption(dateKey, photo.uri, caption)
                    lightboxState = lightboxState?.let { cur ->
                        val updatedList = cur.photos.map { p ->
                            if (p.uri == photo.uri) p.copy(aiCaption = caption) else p
                        }
                        cur.copy(photos = updatedList)
                    }
                } else {
                    AppLogger.warn("사진분석", "사진 AI 분석 실패", detail = "uri=${photo.uri}")
                    snackbarHostState.showSnackbar("사진 분석에 실패했습니다. API 키와 네트워크를 확인해 주세요.")
                }
            } catch (t: Throwable) {
                AppLogger.error("사진분석", "사진 AI 분석 예외", detail = "uri=${photo.uri}", throwable = t)
                snackbarHostState.showSnackbar("사진 분석 중 오류가 발생했습니다. 설정 로그를 확인해 주세요.")
            } finally {
                isAiBusy = false
            }
        }
    }

    fun classifyPlaceWithAi(visit: PlaceVisit) {
        if (!hasGeminiKey) {
            showSettings = true
            scope.launch { snackbarHostState.showSnackbar("AI 주변 상호 추정을 쓰려면 Gemini API 키를 먼저 입력해 주세요.") }
            return
        }
        if (isAiBusy) return
        scope.launch {
            isAiBusy = true
            try {
                val dayActs = App.daylogs.getRecord(visit.dateKey)?.activities.orEmpty()
                val res = App.gemini.inferPlaceCategoryAndPoi(visit, dayActs, settings.geminiApiKey)
                if (res != null) {
                    App.daylogs.updatePlaceClassification(visit.dateKey, visit.id, res.first, res.second)
                    val label = listOf(res.second, res.first.label).filter { it.isNotBlank() }.joinToString(" · ")
                    snackbarHostState.showSnackbar("장소 추정: $label")
                } else {
                    AppLogger.warn("장소추정", "AI 주변 상호 추정 실패", detail = "visit=${visit.placeName}")
                    snackbarHostState.showSnackbar("주변 상호 추정에 실패했습니다. API 키와 네트워크를 확인해 주세요.")
                }
            } catch (t: Throwable) {
                AppLogger.error("장소추정", "AI 주변 상호 추정 예외", detail = "visit=${visit.placeName}", throwable = t)
                snackbarHostState.showSnackbar("장소 추정 중 오류가 발생했습니다. 설정 로그를 확인해 주세요.")
            } finally {
                isAiBusy = false
            }
        }
    }

    fun saveAliasAndRefresh(name: String, radiusMeters: Int, visit: PlaceVisit) {
        App.locationVisits.saveAlias(name, visit.latitude, visit.longitude, radiusMeters)
        App.daylogs.refreshAliasesAcrossRecords(App.locationVisits.aliases.value)
        scope.launch { snackbarHostState.showSnackbar("장소 이름 '${name}'(반경 ${radiusMeters}m)을 저장했습니다.") }
    }

    fun overrideVisitAndRefresh(
        visit: PlaceVisit,
        newName: String,
        newPoi: String,
        newCategory: PlaceCategory,
    ) {
        App.locationVisits.overrideVisitInfo(visit.dateKey, visit.id, newName, newPoi, newCategory)
        App.daylogs.overrideVisitInfo(visit.dateKey, visit.id, newName, newPoi, newCategory)
        scope.launch { snackbarHostState.showSnackbar("장소 이름을 '${newName}'으로 수정했습니다.") }
    }

    fun summarizeCallRecording(item: ActivityItem) {
        if (item.audioUri.isBlank()) {
            scope.launch { snackbarHostState.showSnackbar("이 통화에 연결된 녹음 파일이 없습니다.") }
            return
        }
        if (!hasGeminiKey) {
            showSettings = true
            scope.launch { snackbarHostState.showSnackbar("통화 녹음 요약을 쓰려면 Gemini API 키를 먼저 입력해 주세요.") }
            return
        }
        if (isAiBusy) return
        scope.launch {
            isAiBusy = true
            try {
                val result = App.gemini.summarizeCallRecordingWithDiagnostic(
                    context = context,
                    audioUri = item.audioUri,
                    callerTitle = item.title,
                    apiKey = settings.geminiApiKey,
                    callDetail = item.detail,
                )
                val summary = result.summary
                if (summary != null) {
                    App.daylogs.updateCallAiSummary(item.dateKey, item.id, summary)
                    App.daylogs.getRecord(item.dateKey)?.let { latest ->
                        App.scanHistory.recordScanResults(
                            listOf(
                                ScheduledScanPlanner.toDateScanLog(
                                    record = latest,
                                    scannedAtMs = System.currentTimeMillis(),
                                    isScheduled = false,
                                )
                            )
                        )
                    }
                    snackbarHostState.showSnackbar("${item.title} 통화 녹음을 요약했습니다.")
                } else {
                    val reason = result.errorMessage?.takeIf { it.isNotBlank() }
                        ?: "네트워크 상태, 파일 접근 권한, API 키를 확인해 주세요."
                    snackbarHostState.showSnackbar(
                        message = "통화 녹음 요약 실패: $reason",
                        duration = SnackbarDuration.Long,
                    )
                }
            } finally {
                isAiBusy = false
            }
        }
    }

    fun syncCalendarMonth(year: Int, month: Int) {
        if (!permissionStatus.calendarGranted || !settings.collectCalendar) return
        scope.launch {
            val currentMap = App.daylogs.records.value.associateBy { it.dateKey }
            val updated = App.collector.collectCalendarMonth(year, month, currentMap, settings)
            if (updated.isNotEmpty()) {
                App.daylogs.upsertAll(updated)
            }
        }
    }

    // 앱 진입 시 '앱 실행 시 자동 불러오기' 설정이 켜져 있을 때만 오늘 날짜 자동 조회
    LaunchedEffect(settings.autoLoadOnLaunch, permissionStatus.anyDataGranted, todayKey) {
        if (settings.autoLoadOnLaunch && permissionStatus.anyDataGranted && todayKey !in autoScannedDates) {
            scanDate(todayKey, showToast = false)
        }
    }

    // 달력 권한·설정 활성화 시 현재 선택한 달의 구글 달력 일정 자동 동기화
    LaunchedEffect(permissionStatus.calendarGranted, settings.collectCalendar) {
        if (permissionStatus.calendarGranted && settings.collectCalendar) {
            val (ymY, ymM) = DateUtils.yearMonthOf(selectedDateKey)
            syncCalendarMonth(ymY, ymM)
        }
    }

    // SNS·결제 알림 수신 시 오늘 날짜 활동에 즉시 반영 (설정된 SNS 플랫폼·키워드 기준)
    LaunchedEffect(snsCaptures.firstOrNull()?.id, snsCaptures.size, todayKey) {
        val todaySns = snsCaptures.filter { item ->
            if (item.dateKey != todayKey) return@filter false
            if (item.type == ActivityType.PAYMENT) {
                settings.collectPayments
            } else {
                settings.isSnsContentAllowed(
                    platform = item.snsPlatform,
                    title = item.title,
                    body = item.fullText.ifBlank { item.detail },
                )
            }
        }
        if (todaySns.isEmpty()) return@LaunchedEffect
        val existingIds = App.daylogs.getRecord(todayKey)?.activities.orEmpty().map { it.id }.toSet()
        todaySns.filter { it.id !in existingIds }.forEach { item ->
            App.daylogs.addActivity(todayKey, item)
        }
    }

    // 외부 앱에서 공유하기 수신 시 오늘 날짜 데이터에 추가
    LaunchedEffect(sharedPayload) {
        val payload = sharedPayload ?: return@LaunchedEffect
        onConsumeSharedPayload()
        val now = System.currentTimeMillis()

        if (payload.text.isNotBlank()) {
            val clean = payload.text.replace(Regex("\\s+"), " ").trim().take(160)
            App.daylogs.addActivity(
                dateKey = todayKey,
                item = ActivityItem(
                    id = "share_${now}_${clean.hashCode()}",
                    dateKey = todayKey,
                    timestampMs = now,
                    type = ActivityType.SNS,
                    snsPlatform = SnsPlatform.OTHER,
                    title = "공유 기록",
                    detail = clean,
                ),
            )
        }
        if (payload.imageUris.isNotEmpty()) {
            val savedPhotos = withContext(Dispatchers.IO) {
                payload.imageUris.mapNotNull { raw ->
                    copySharedImage(context, Uri.parse(raw), now)
                }
            }
            if (savedPhotos.isNotEmpty()) {
                val cur = App.daylogs.getRecord(todayKey) ?: com.aiutil.daylog.model.DayRecord(dateKey = todayKey)
                val merged = (cur.photos + savedPhotos).distinctBy { it.uri }.sortedBy { it.dateTakenMs }
                App.daylogs.upsertRecord(cur.copy(photos = merged, updatedAtMs = now))
            }
        }
        selectedDateKey = todayKey
        activeTab = DaylogTab.CALENDAR
        snackbarHostState.showSnackbar("공유한 데이터를 오늘 날짜에 추가했습니다.")
    }

    val curLightbox = lightboxState
    val curMapOverlay = mapOverlayState

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // 미니멀 캘린더·로그 포인트 아이콘
                        Surface(
                            color = MaterialTheme.colorScheme.onBackground,
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier.size(22.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(10.dp)
                                            .height(2.dp)
                                            .clip(RoundedCornerShape(1.dp))
                                            .background(MaterialTheme.colorScheme.background),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.background),
                                    )
                                }
                            }
                        }
                        Text(
                            text = buildAnnotatedString {
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = (-0.4).sp,
                                        color = MaterialTheme.colorScheme.onBackground,
                                    )
                                ) {
                                    append("Day")
                                }
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.2.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                ) {
                                    append("log")
                                }
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                },
                navigationIcon = {
                    Surface(
                        color = if (isTrackingRunning) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .clickable { activeTab = DaylogTab.PLACES },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Place,
                                contentDescription = null,
                                tint = if (isTrackingRunning) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = if (isTrackingRunning) "GPS ON" else "GPS OFF",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isTrackingRunning) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { scanDate(selectedDateKey, showToast = true) }, enabled = !isBusyScanning) {
                        Icon(Icons.Default.Refresh, contentDescription = "선택 날짜 새로고침")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        if (hasAvailableUpdate) {
                            BadgedBox(badge = { Badge() }) {
                                Icon(Icons.Default.Settings, contentDescription = "설정")
                            }
                        } else {
                            Icon(Icons.Default.Settings, contentDescription = "설정")
                        }
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = activeTab == DaylogTab.CALENDAR,
                    onClick = { activeTab = DaylogTab.CALENDAR },
                    icon = { Icon(Icons.Default.CalendarMonth, contentDescription = null) },
                    label = { Text(DaylogTab.CALENDAR.label) },
                )
                NavigationBarItem(
                    selected = activeTab == DaylogTab.FEED,
                    onClick = { activeTab = DaylogTab.FEED },
                    icon = { Icon(Icons.Default.FormatListBulleted, contentDescription = null) },
                    label = { Text(DaylogTab.FEED.label) },
                )
                NavigationBarItem(
                    selected = activeTab == DaylogTab.PLACES,
                    onClick = { activeTab = DaylogTab.PLACES },
                    icon = { Icon(Icons.Default.Place, contentDescription = null) },
                    label = { Text(DaylogTab.PLACES.label) },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            UpdateBannerCard(
                updateState = updateState,
                skippedVersionCode = settings.skippedUpdateVersionCode,
                onStartUpdate = { info -> App.updater.startDownloadAndInstall(info) },
                onRetryInstall = { info, path -> App.updater.triggerInstallAgain(info, path) },
                onOpenPermissionSettings = { App.updater.openUnknownSourcesSettings(context) },
                onSkipVersion = { code ->
                    App.settings.update { it.copy(skippedUpdateVersionCode = code) }
                },
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
            ) {
                when (activeTab) {
                DaylogTab.CALENDAR -> CalendarScreen(
                    todayKey = todayKey,
                    selectedDateKey = selectedDateKey,
                    recordsByDate = recordsByDate,
                    isScanning = isBusyScanning,
                    isAiBusy = isAiBusy,
                    hasGeminiKey = hasGeminiKey,
                    permissionStatus = permissionStatus,
                    stayThresholdMin = settings.stayThresholdMin,
                    onSelectDate = { dateKey -> selectAndLoadDate(dateKey) },
                    onRefreshDate = { dateKey -> scanDate(dateKey, showToast = true) },
                    onGenerateAiSummary = { dateKey -> generateAiSummary(dateKey) },
                    onOpenFullDetail = { dateKey -> detailSheetDateKey = dateKey },
                    onCheckInCurrentLocation = { dateKey -> checkInCurrentLocation(dateKey) },
                    onAddNote = { dateKey, title, detail ->
                        val now = System.currentTimeMillis()
                        val ts = if (dateKey == todayKey) now else DateUtils.dayRangeMs(dateKey).first + 12 * 3600_000L
                        App.daylogs.addActivity(
                            dateKey,
                            ActivityItem(
                                id = "note_${now}_${detail.hashCode()}",
                                dateKey = dateKey,
                                timestampMs = ts,
                                type = ActivityType.NOTE,
                                title = title,
                                detail = detail,
                            ),
                        )
                    },
                    onDeleteNote = { dateKey, activityId -> App.daylogs.deleteActivity(dateKey, activityId) },
                    onSavePlaceAlias = { name, radiusMeters, visit ->
                        saveAliasAndRefresh(name, radiusMeters, visit)
                    },
                    onOverridePlaceVisit = { visit, newName, newPoi, newCategory ->
                        overrideVisitAndRefresh(visit, newName, newPoi, newCategory)
                    },
                    onClassifyPlaceWithAi = { visit -> classifyPlaceWithAi(visit) },
                    onSummarizeCall = { item -> summarizeCallRecording(item) },
                    onPhotoClick = { photos, idx -> lightboxState = LightboxState(selectedDateKey, photos, idx) },
                    onOpenPlacesMap = { title, places -> mapOverlayState = MapOverlayState(title, places) },
                    onMonthChanged = { y, m -> syncCalendarMonth(y, m) },
                    onOpenPermissions = { showSettings = true },
                )

                DaylogTab.FEED -> FeedScreen(
                    records = records,
                    hasGeminiKey = hasGeminiKey,
                    isAiSearching = isAiBusy,
                    aiSearchResult = aiSearchResult,
                    onAskAi = { q -> askAiAboutRecords(q) },
                    onClearAiSearch = { aiSearchResult = null },
                    onSelectDateInCalendar = { dateKey ->
                        selectAndLoadDate(dateKey)
                        activeTab = DaylogTab.CALENDAR
                    },
                    onOpenDetail = { dateKey -> detailSheetDateKey = dateKey },
                    onOpenSettings = { showSettings = true },
                )

                DaylogTab.PLACES -> PlacesScreen(
                    todayKey = todayKey,
                    selectedDateKey = selectedDateKey,
                    recordsByDate = recordsByDate,
                    stayThresholdMin = settings.stayThresholdMin,
                    onSelectDate = { dateKey -> selectAndLoadDate(dateKey) },
                    onRefreshDate = { dateKey -> scanDate(dateKey, showToast = true) },
                    onSaveAlias = { name, radiusMeters, visit ->
                        saveAliasAndRefresh(name, radiusMeters, visit)
                    },
                    onOverrideVisit = { visit, newName, newPoi, newCategory ->
                        overrideVisitAndRefresh(visit, newName, newPoi, newCategory)
                    },
                    onClassifyPlaceWithAi = { visit -> classifyPlaceWithAi(visit) },
                    onOpenPlacesMap = { title, places -> mapOverlayState = MapOverlayState(title, places) },
                )
            }
            }
        }
    }

        val sheetDate = detailSheetDateKey
        if (sheetDate != null && curLightbox == null && curMapOverlay == null) {
            DayDetailSheet(
            dateKey = sheetDate,
            record = recordsByDate[sheetDate],
            isScanning = isBusyScanning,
            isAiBusy = isAiBusy,
            stayThresholdMin = settings.stayThresholdMin,
            onDismiss = { detailSheetDateKey = null },
            onRefreshDate = { scanDate(sheetDate, showToast = true) },
            onSaveQuickNote = { note ->
                App.daylogs.updateQuickNote(sheetDate, note)
                scope.launch { snackbarHostState.showSnackbar("메모를 저장했습니다.") }
            },
            onAddActivityNote = { title, detail ->
                val now = System.currentTimeMillis()
                val ts = if (sheetDate == todayKey) now else DateUtils.dayRangeMs(sheetDate).first + 12 * 3600_000L
                App.daylogs.addActivity(
                    sheetDate,
                    ActivityItem(
                        id = "note_${now}_${detail.hashCode()}",
                        dateKey = sheetDate,
                        timestampMs = ts,
                        type = ActivityType.NOTE,
                        title = title,
                        detail = detail,
                    ),
                )
            },
            onDeleteActivity = { activityId -> App.daylogs.deleteActivity(sheetDate, activityId) },
            onSavePlaceAlias = { name, radiusMeters, visit ->
                saveAliasAndRefresh(name, radiusMeters, visit)
            },
            onOverridePlaceVisit = { visit, newName, newPoi, newCategory ->
                overrideVisitAndRefresh(visit, newName, newPoi, newCategory)
            },
            onClassifyPlaceWithAi = { visit -> classifyPlaceWithAi(visit) },
            onSummarizeCall = { item -> summarizeCallRecording(item) },
            onDeleteRecord = {
                App.daylogs.deleteRecord(sheetDate)
                detailSheetDateKey = null
            },
            onPhotoClick = { photos, idx -> lightboxState = LightboxState(sheetDate, photos, idx) },
            onOpenPlacesMap = { title, places -> mapOverlayState = MapOverlayState(title, places) },
        )
    }

        if (showSettings && curLightbox == null && curMapOverlay == null) {
            SettingsSheet(
                todayKey = todayKey,
                settings = settings,
                permissionStatus = permissionStatus,
                isTrackingRunning = isTrackingRunning,
                isBatchScanning = isBusyScanning,
                batchProgressLabel = ingestProgress.stageLabel,
                aliases = aliases,
                scanLogsByDate = scanLogsByDate,
                scheduledRuns = scheduledRuns,
                recordsByDate = recordsByDate,
                errorLogs = errorLogs,
                updateState = updateState,
                onClearErrorLogs = {
                    App.errorLogs.clearAll()
                    scope.launch { snackbarHostState.showSnackbar("디버그 로그를 모두 지웠습니다.") }
                },
                onCheckUpdate = { App.updater.checkForUpdate(silentIfUpToDate = false) },
                onStartUpdate = { info -> App.updater.startDownloadAndInstall(info) },
                onRetryInstall = { info, path -> App.updater.triggerInstallAgain(info, path) },
                onOpenInstallPermissionSettings = { App.updater.openUnknownSourcesSettings(context) },
                onDismiss = { showSettings = false },
                onRequestRuntimePermissions = onRequestRuntimePermissions,
                onRequestBackgroundLocation = onRequestBackgroundLocation,
                onOpenNotificationListenerSettings = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                },
                onToggleTrackingService = { toggleLocationTracking() },
                onCheckInNow = { checkInCurrentLocation(todayKey) },
                onUpdateAlias = { aliasId, newName, newRadius ->
                    App.locationVisits.updateAlias(aliasId, newName, newRadius)
                    App.daylogs.refreshAliasesAcrossRecords(App.locationVisits.aliases.value)
                    scope.launch { snackbarHostState.showSnackbar("'${newName}'(반경 ${newRadius}m)로 수정했습니다.") }
                },
                onDeleteAlias = { aliasId -> App.locationVisits.deleteAlias(aliasId) },
                onPickRecordingFolder = { recordingFolderLauncher.launch(null) },
                onClearRecordingFolder = {
                    App.settings.update { it.copy(customRecordingTreeUri = "") }
                    scope.launch { snackbarHostState.showSnackbar("직접 연결한 녹음 폴더 설정을 해제했습니다. (기본 자동 탐색 유지)") }
                },
                onBatchScanRange = { startKey, endKey -> batchScanDateRange(startKey, endKey) },
            onRunScheduledScanNow = {
                ScheduledScanScheduler.enqueueBackgroundScan(context)
                scope.launch {
                    snackbarHostState.showSnackbar("백그라운드 예약 불러오기를 시작했습니다. 완료되면 달력에 반영됩니다.")
                }
            },
            onUpdateSettings = { transform ->
                val prevKey = App.settings.settings.value.geminiApiKey
                App.settings.update(transform)
                val updatedSettings = App.settings.settings.value
                ScheduledScanScheduler.syncSchedule(context, updatedSettings)
                if (updatedSettings.geminiApiKey.isNotBlank() && updatedSettings.geminiApiKey != prevKey) {
                    App.ingest.launchCatchUpForSavedRecords()
                }
            },
            onExportJsonBackup = { scope.launch { shareBackupJson(context) } },
            onClearAllRecords = {
                App.daylogs.clearAll()
                App.snsCaptures.clearAll()
                App.locationVisits.clearAll()
                App.scanHistory.clearAll()
                autoScannedDates = emptySet()
                showSettings = false
                scope.launch { snackbarHostState.showSnackbar("모든 기록을 초기화했습니다.") }
            },
        )
    }

        if (curLightbox != null) {
            PhotoLightboxDialog(
                photos = curLightbox.photos,
                initialIndex = curLightbox.initialIndex,
                hasGeminiKey = hasGeminiKey,
                isAnalyzing = isAiBusy,
                onAnalyzePhoto = { targetPhoto -> analyzeTargetPhoto(curLightbox.dateKey, targetPhoto) },
                onDismiss = { lightboxState = null },
            )
        }

        if (curMapOverlay != null) {
            PlacesMapOverlay(
                title = curMapOverlay.title,
                places = curMapOverlay.places,
                stayThresholdMin = settings.stayThresholdMin,
                onDismiss = { mapOverlayState = null },
            )
        }
    }
}

@SuppressLint("MissingPermission")
private fun readBestLastLocation(context: Context): Location? {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val providers = lm.getProviders(true)
    var best: Location? = null
    for (provider in providers) {
        val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
        if (best == null || loc.time > best.time) {
            best = loc
        }
    }
    return best
}

private fun copySharedImage(context: Context, uri: Uri, ts: Long): DayPhoto? {
    return runCatching {
        val dir = File(context.filesDir, "shared_images").apply { mkdirs() }
        val target = File(dir, "share_${ts}_${uri.toString().hashCode()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        val finalUri = if (target.exists() && target.length() > 0L) Uri.fromFile(target).toString() else uri.toString()
        DayPhoto(
            uri = finalUri,
            displayName = target.name,
            folderName = "공유됨",
            dateTakenMs = ts,
        )
    }.getOrNull()
}

private suspend fun shareBackupJson(context: Context) {
    val file = withContext(Dispatchers.IO) {
        val jsonText = App.daylogs.exportJson()
        val out = File(context.cacheDir, "daylog_backup_${DateUtils.todayKey()}.json")
        out.writeText(jsonText, Charsets.UTF_8)
        out
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "데이로그 데이터 백업 (${DateUtils.todayKey()})")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(shareIntent, "데이로그 백업 내보내기"))
    }
}
