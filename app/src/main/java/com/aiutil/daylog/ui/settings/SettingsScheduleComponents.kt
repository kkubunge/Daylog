package com.aiutil.daylog.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aiutil.daylog.collector.ScheduledScanPlanner
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.DateScanLog
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.model.DaylogSettings
import com.aiutil.daylog.model.ScanStatus
import com.aiutil.daylog.model.ScheduledRunLog
import com.aiutil.daylog.util.DateUtils
import java.util.Locale

private val ScanSuccessGreen = Color(0xFF2E7D32)
private val ScanFailedRed = Color(0xFFC62828)
private val ScanCallDoneBlue = Color(0xFF2563EB)
private val ScanCallPendingAmber = Color(0xFFD97706)

/**
 * 매일 정해진 시각에 과거 데이터를 지정 일수씩 백그라운드로 불러오는 예약 설정 컨텐츠.
 * [wrapInCard]가 false이면 상위 통합 카드 내부에 자연스럽게 임베드된다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledAutoScanCard(
    todayKey: String,
    settings: DaylogSettings,
    onUpdateSettings: ((DaylogSettings) -> DaylogSettings) -> Unit,
    onRunScheduledScanNow: () -> Unit,
    wrapInCard: Boolean = true,
) {
    var showTimePicker by remember { mutableStateOf(false) }
    var showChunkDaysDialog by remember { mutableStateOf(false) }

    val nextWindow = remember(settings, todayKey) {
        ScheduledScanPlanner.computeNextWindow(settings, todayKey)
    }

    val content: @Composable () -> Unit = {
        Column(
            modifier = if (wrapInCard) Modifier.padding(14.dp) else Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val safeChunkDays = settings.autoScanChunkDays.coerceIn(1, ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "매일 자동 예약",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (settings.autoScanEnabled) {
                            "매일 ${formatKoreanHourMinute(settings.autoScanHour, settings.autoScanMinute)} · ${safeChunkDays}일씩 수집"
                        } else {
                            "꺼짐 (켜면 지정한 시각마다 과거 데이터를 자동 수집합니다)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.autoScanEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(autoScanEnabled = enabled) }
                    },
                )
            }

            if (settings.autoScanEnabled) {
                HorizontalDivider()

                // 1. 실행 시각 선택 (눌러서 시계 피커로 변경)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showTimePicker = true },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.AccessTime,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "실행 시각: ${formatKoreanHourMinute(settings.autoScanHour, settings.autoScanMinute)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = "변경",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                // 2. 1회 불러올 일수 (무료 API 키 기준 안정 상한 30일)
                Text(
                    text = "1회 불러올 일수 (최대 ${ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS}일)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                val chunkPresets = listOf(7, 14, 21, 30)
                val isCustomChunk = safeChunkDays !in chunkPresets
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    chunkPresets.forEach { days ->
                        FilterChip(
                            selected = safeChunkDays == days,
                            onClick = {
                                onUpdateSettings {
                                    it.copy(autoScanChunkDays = days, autoScanCursorEndKey = "")
                                }
                            },
                            label = { Text("${days}일") },
                        )
                    }
                    FilterChip(
                        selected = isCustomChunk,
                        onClick = { showChunkDaysDialog = true },
                        label = {
                            Text(if (isCustomChunk) "직접 (${safeChunkDays}일)" else "직접")
                        },
                    )
                }
                Text(
                    text = "무료 API 키 기준 할당량 초과(429) 없이 안정적으로 백업하기 위해 최대 ${ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS}일로 제한됩니다.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("매일 이어서 더 과거로 불러오기", style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = if (settings.autoScanStepBackDaily) {
                                "어제 구간 이전 ${safeChunkDays}일을 차례로 수집"
                            } else {
                                "매일 최근 ${safeChunkDays}일만 새로고침"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.autoScanStepBackDaily,
                        onCheckedChange = { stepBack ->
                            onUpdateSettings {
                                it.copy(
                                    autoScanStepBackDaily = stepBack,
                                    autoScanCursorEndKey = if (stepBack) it.autoScanCursorEndKey else "",
                                )
                            }
                        },
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("통화 · 일일 AI 요약 함께 실행", style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = if (settings.geminiApiKey.isNotBlank()) {
                                "수집된 통화 녹음과 일일 브리핑을 자동 요약"
                            } else {
                                "Gemini API 키 설정 시 자동 요약 실행"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.autoScanAiSummary,
                        onCheckedChange = { autoAi ->
                            onUpdateSettings { it.copy(autoScanAiSummary = autoAi) }
                        },
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "다음 구간: ${nextWindow.startDateKey} ~ ${nextWindow.endDateKey} (${nextWindow.dateKeys.size}일)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (settings.autoScanCursorEndKey.isNotBlank() || settings.autoScanStartDateKey.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    onUpdateSettings {
                                        it.copy(autoScanStartDateKey = "", autoScanCursorEndKey = "")
                                    }
                                },
                            ) {
                                Text("초기화", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                Button(
                    onClick = onRunScheduledScanNow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("지금 백그라운드 1회 실행")
                }
            }
        }
    }

    if (wrapInCard) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            content()
        }
    } else {
        content()
    }

    if (showTimePicker) {
        val timeState = rememberTimePickerState(
            initialHour = settings.autoScanHour.coerceIn(0, 23),
            initialMinute = settings.autoScanMinute.coerceIn(0, 59),
            is24Hour = false,
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text("예약 실행 시각 선택") },
            text = {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state = timeState)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateSettings {
                            it.copy(
                                autoScanHour = timeState.hour,
                                autoScanMinute = timeState.minute,
                            )
                        }
                        showTimePicker = false
                    },
                ) { Text("적용") }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) { Text("취소") }
            },
        )
    }

    if (showChunkDaysDialog) {
        val maxChunk = ScheduledScanPlanner.MAX_AUTO_SCAN_CHUNK_DAYS
        var chunkDraft by remember(settings.autoScanChunkDays) {
            mutableStateOf(settings.autoScanChunkDays.coerceIn(1, maxChunk).toString())
        }
        val parsed = chunkDraft.trim().toIntOrNull()
        val isValid = parsed != null && parsed in 1..maxChunk
        AlertDialog(
            onDismissRequest = { showChunkDaysDialog = false },
            title = { Text("1회 불러올 일수 설정 (최대 ${maxChunk}일)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "무료 API 키 할당량(429) 초과 방지를 위해 1회 최대 ${maxChunk}일까지만 설정할 수 있습니다. (1~${maxChunk}일)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = chunkDraft,
                        onValueChange = { input -> chunkDraft = input.filter { it.isDigit() }.take(2) },
                        label = { Text("일수 (1~$maxChunk)") },
                        isError = chunkDraft.isNotBlank() && !isValid,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (parsed != null && parsed > maxChunk) {
                        Text(
                            text = "최대 ${maxChunk}일을 초과해 설정할 수 없습니다.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (parsed != null && isValid) {
                            onUpdateSettings {
                                it.copy(autoScanChunkDays = parsed, autoScanCursorEndKey = "")
                            }
                        }
                        showChunkDaysDialog = false
                    },
                    enabled = isValid,
                ) { Text("적용") }
            },
            dismissButton = {
                TextButton(onClick = { showChunkDaysDialog = false }) { Text("취소") }
            },
        )
    }
}

private data class DayCallSummaryStat(
    val callCount: Int,
    val audioCallCount: Int,
    val summarizedCallCount: Int,
    val hasDaySummary: Boolean,
) {
    val pendingCallCount: Int
        get() = (audioCallCount - summarizedCallCount).coerceAtLeast(0)
}

private fun resolveDayCallSummaryStat(
    log: DateScanLog?,
    record: DayRecord?,
): DayCallSummaryStat {
    val recordCalls = record?.activities?.filter { it.type == ActivityType.CALL }.orEmpty()
    val recCallCount = recordCalls.size
    val recAudioCount = recordCalls.count { it.audioUri.isNotBlank() }
    val recSummarizedCount = recordCalls.count { it.aiCallSummary.isNotBlank() }

    return DayCallSummaryStat(
        callCount = maxOf(log?.callCount ?: 0, recCallCount),
        audioCallCount = if (record != null) recAudioCount else (log?.audioCallCount ?: 0),
        summarizedCallCount = if (record != null) recSummarizedCount else (log?.summarizedCallCount ?: 0),
        hasDaySummary = (record?.aiSummary?.isNotBlank() == true) || (log?.hasDaySummary == true),
    )
}

/**
 * 설정 화면 내부에 표시되는 월별 데이터 불러오기(스캔) 성공/실패 및 통화 요약 현황 달력 카드.
 */
@Composable
fun ScanStatusCalendarCard(
    todayKey: String,
    scanLogsByDate: Map<String, DateScanLog>,
    scheduledRuns: List<ScheduledRunLog>,
    recordsByDate: Map<String, DayRecord> = emptyMap(),
) {
    val initYm = remember(todayKey) { DateUtils.yearMonthOf(todayKey) }
    var viewYear by remember { mutableIntStateOf(initYm.first) }
    var viewMonth by remember { mutableIntStateOf(initYm.second) }
    var selectedDateKey by remember { mutableStateOf(todayKey) }
    var expanded by rememberSaveable { mutableStateOf(false) }

    val (leadingEmpty, monthKeys) = remember(viewYear, viewMonth) {
        DateUtils.monthGridDays(viewYear, viewMonth)
    }

    val monthLogs = remember(monthKeys, scanLogsByDate) {
        monthKeys.mapNotNull { scanLogsByDate[it] }
    }
    val monthCallStats = remember(monthKeys, scanLogsByDate, recordsByDate) {
        monthKeys.associateWith { key ->
            resolveDayCallSummaryStat(scanLogsByDate[key], recordsByDate[key])
        }
    }
    val successCount = monthLogs.count { it.status == ScanStatus.SUCCESS }
    val emptyCount = monthLogs.count { it.status == ScanStatus.EMPTY }
    val failedCount = monthLogs.count { it.status == ScanStatus.FAILED }
    val monthSummarizedCalls = monthCallStats.values.sumOf { it.summarizedCallCount }
    val monthPendingCalls = monthCallStats.values.sumOf { it.pendingCallCount }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "불러오기 기록 달력",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    val callHeaderPart = buildString {
                        if (monthSummarizedCalls > 0) append(" · 통화요약 ${monthSummarizedCalls}건")
                        if (monthPendingCalls > 0) append(" · 대기 ${monthPendingCalls}건")
                    }
                    Text(
                        text = if (scanLogsByDate.isEmpty() && recordsByDate.isEmpty()) {
                            "아직 수집 기록이 없습니다"
                        } else {
                            "${viewMonth}월 성공 $successCount · 빈날 $emptyCount · 실패 $failedCount$callHeaderPart"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "접기" else "펼치기",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!expanded) return@Column

            HorizontalDivider()

            // 월 네비게이션 + 요약 카운트
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (viewMonth == 1) {
                                viewYear -= 1
                                viewMonth = 12
                            } else {
                                viewMonth -= 1
                            }
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "이전 달")
                    }
                    Text(
                        text = "${viewYear}년 ${viewMonth}월",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    IconButton(
                        onClick = {
                            if (viewMonth == 12) {
                                viewYear += 1
                                viewMonth = 1
                            } else {
                                viewMonth += 1
                            }
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "다음 달")
                    }
                }

                Text(
                    text = "성공 $successCount · 요약 ${monthSummarizedCalls}건" +
                        if (monthPendingCalls > 0) " · 대기 ${monthPendingCalls}건" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 범례 (수집 상태 + 통화 요약 상태)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LegendDotLabel(color = ScanSuccessGreen, label = "성공(데이터)")
                LegendDotLabel(color = ScanCallDoneBlue, label = "통화요약 완료")
                LegendDotLabel(color = ScanCallPendingAmber, label = "통화요약 대기")
                LegendDotLabel(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f), label = "빈날")
                LegendDotLabel(color = ScanFailedRed, label = "실패")
            }

            // 요일 헤더
            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("일", "월", "화", "수", "목", "금", "토").forEachIndexed { idx, w ->
                    Text(
                        text = w,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (idx == 0) ScanFailedRed.copy(alpha = 0.75f) else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // 달력 7열 그리드
            val cells: List<String?> = remember(leadingEmpty, monthKeys) {
                val list = mutableListOf<String?>()
                repeat(leadingEmpty) { list.add(null) }
                list.addAll(monthKeys)
                while (list.size % 7 != 0) list.add(null)
                list
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                cells.chunked(7).forEach { week ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        week.forEach { key ->
                            if (key == null) {
                                Spacer(modifier = Modifier.weight(1f).aspectRatio(1f))
                            } else {
                                val log = scanLogsByDate[key]
                                val callStat = monthCallStats[key]
                                    ?: resolveDayCallSummaryStat(log, recordsByDate[key])
                                val isSelected = key == selectedDateKey
                                val dayNum = key.takeLast(2).toIntOrNull()?.toString().orEmpty()
                                val dotColor = when (log?.status) {
                                    ScanStatus.SUCCESS -> ScanSuccessGreen
                                    ScanStatus.EMPTY -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                    ScanStatus.FAILED -> ScanFailedRed
                                    null -> null
                                }
                                val cellBg = when {
                                    isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    log?.status == ScanStatus.SUCCESS -> ScanSuccessGreen.copy(alpha = 0.10f)
                                    log?.status == ScanStatus.FAILED -> ScanFailedRed.copy(alpha = 0.10f)
                                    else -> Color.Transparent
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(cellBg)
                                        .then(
                                            if (isSelected) {
                                                Modifier.border(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.primary,
                                                    RoundedCornerShape(8.dp),
                                                )
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .clickable { selectedDateKey = key },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Text(
                                            text = dayNum,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (key == todayKey || isSelected) FontWeight.Bold else FontWeight.Normal,
                                            color = if (log?.status == ScanStatus.FAILED) ScanFailedRed else MaterialTheme.colorScheme.onSurface,
                                        )
                                        Spacer(modifier = Modifier.height(1.dp))
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (dotColor != null) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(dotColor),
                                                )
                                            }
                                            when {
                                                callStat.pendingCallCount > 0 -> {
                                                    Text(
                                                        text = "${callStat.summarizedCallCount}/${callStat.audioCallCount}",
                                                        fontSize = 8.sp,
                                                        lineHeight = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = ScanCallPendingAmber,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Clip,
                                                    )
                                                }
                                                callStat.summarizedCallCount > 0 -> {
                                                    Text(
                                                        text = "요${callStat.summarizedCallCount}",
                                                        fontSize = 8.sp,
                                                        lineHeight = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = ScanCallDoneBlue,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Clip,
                                                    )
                                                }
                                                dotColor == null -> {
                                                    Spacer(modifier = Modifier.height(6.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 선택한 날짜의 상세 성공 여부 + 통화 요약 이력 표시
            val selectedLog = scanLogsByDate[selectedDateKey]
            val selectedRec = recordsByDate[selectedDateKey]
            val selectedCallStat = resolveDayCallSummaryStat(selectedLog, selectedRec)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (selectedLog == null && selectedRec == null) {
                        Text(
                            text = "${DateUtils.formatKoreanDate(selectedDateKey)} · 아직 조회 기록 없음",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val effectiveStatus = selectedLog?.status
                            ?: if (selectedRec?.hasAnyData == true) ScanStatus.SUCCESS else ScanStatus.EMPTY
                        val modeLabel = if (selectedLog?.isScheduled == true) "백그라운드 예약" else "직접 조회"
                        val statusColor = when (effectiveStatus) {
                            ScanStatus.SUCCESS -> ScanSuccessGreen
                            ScanStatus.FAILED -> ScanFailedRed
                            ScanStatus.EMPTY -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "${DateUtils.formatShortKoreanDate(selectedDateKey)} · ${effectiveStatus.label}",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = statusColor,
                            )
                            if (selectedLog != null) {
                                Text(
                                    text = "$modeLabel · ${DateUtils.formatTimeHm(selectedLog.scannedAtMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (selectedLog?.status == ScanStatus.FAILED) {
                            Text(
                                text = "사유: ${selectedLog.errorMessage.ifBlank { "알 수 없는 오류" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = ScanFailedRed,
                            )
                        } else {
                            val placeCnt = selectedLog?.placeCount ?: selectedRec?.places?.size ?: 0
                            val photoCnt = selectedLog?.photoCount ?: selectedRec?.photos?.size ?: 0
                            val payCnt = selectedLog?.paymentCount
                                ?: selectedRec?.activities?.count { it.type == ActivityType.PAYMENT }
                                ?: 0
                            val actCnt = selectedLog?.activityCount ?: selectedRec?.activities?.size ?: 0
                            Text(
                                text = "장소 ${placeCnt} · 사진 ${photoCnt} · 통화 ${selectedCallStat.callCount} · 결제 ${payCnt} · 활동 ${actCnt}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            val callSummaryColor = when {
                                selectedCallStat.pendingCallCount > 0 -> ScanCallPendingAmber
                                selectedCallStat.summarizedCallCount > 0 -> ScanCallDoneBlue
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            val callStatusTag = when {
                                selectedCallStat.audioCallCount == 0 && selectedCallStat.summarizedCallCount == 0 ->
                                    "녹음 파일 없음"
                                selectedCallStat.pendingCallCount > 0 ->
                                    "대기 ${selectedCallStat.pendingCallCount}건"
                                else -> "모두 요약 완료"
                            }
                            val dayAiTag = if (selectedCallStat.hasDaySummary) "일일 브리핑 완료" else "일일 브리핑 미생성"
                            Text(
                                text = "통화요약: 녹음 ${selectedCallStat.audioCallCount}건 중 ${selectedCallStat.summarizedCallCount}건 완료 ($callStatusTag) · $dayAiTag",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = callSummaryColor,
                            )
                        }
                    }
                }
            }

            // 최근 백그라운드 예약 실행 이력
            if (scheduledRuns.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "최근 예약 실행 로그",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                scheduledRuns.take(4).forEach { run ->
                    val runTimeLabel = "${DateUtils.dateKeyFromMs(run.runAtMs).takeLast(5)} ${DateUtils.formatTimeHm(run.runAtMs)}"
                    Text(
                        text = "• [$runTimeLabel] ${run.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (run.failedDays > 0 && run.successDays == 0) ScanFailedRed else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendDotLabel(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun formatKoreanHourMinute(hour: Int, minute: Int): String {
    val safeH = hour.coerceIn(0, 23)
    val safeM = minute.coerceIn(0, 59)
    val period = if (safeH < 12) "오전" else "오후"
    val h12 = when {
        safeH == 0 -> 12
        safeH > 12 -> safeH - 12
        else -> safeH
    }
    return String.format(Locale.KOREAN, "%s %02d:%02d", period, h12, safeM)
}
