package com.aiutil.daylog.ui.settings

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aiutil.daylog.BuildConfig
import com.aiutil.daylog.data.AppErrorLogStore
import com.aiutil.daylog.model.AppErrorLogEntry
import com.aiutil.daylog.model.AppLogLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 설정 > 오류 · 디버그 로그 서브 페이지.
 * 앱 전역에서 기록된 오류·경고·진단 로그를 레벨별로 필터링하고 상세 내용을 펼치거나 복사·공유할 수 있다.
 */
@Composable
fun ErrorLogsSubPage(
    logs: List<AppErrorLogEntry>,
    onClearLogs: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var selectedLevel by remember { mutableStateOf<AppLogLevel?>(null) }
    var copiedNotice by remember { mutableStateOf<String?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val errorCount = remember(logs) { logs.count { it.level == AppLogLevel.ERROR } }
    val warnCount = remember(logs) { logs.count { it.level == AppLogLevel.WARN } }
    val infoCount = remember(logs) { logs.count { it.level == AppLogLevel.INFO } }

    val filtered = remember(logs, selectedLevel) {
        if (selectedLevel == null) logs else logs.filter { it.level == selectedLevel }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.BugReport,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "앱 오류 · 디버그 로그",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = "버전 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · 전체 ${logs.size}건 (오류 ${errorCount} · 경고 ${warnCount} · 정보 ${infoCount})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = selectedLevel == null,
                        onClick = { selectedLevel = null },
                        label = { Text("전체 (${logs.size})") },
                    )
                    FilterChip(
                        selected = selectedLevel == AppLogLevel.ERROR,
                        onClick = { selectedLevel = AppLogLevel.ERROR },
                        label = { Text("오류 ($errorCount)") },
                    )
                    FilterChip(
                        selected = selectedLevel == AppLogLevel.WARN,
                        onClick = { selectedLevel = AppLogLevel.WARN },
                        label = { Text("경고 ($warnCount)") },
                    )
                    FilterChip(
                        selected = selectedLevel == AppLogLevel.INFO,
                        onClick = { selectedLevel = AppLogLevel.INFO },
                        label = { Text("정보 ($infoCount)") },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val text = AppErrorLogStore.formatLogsForShare(filtered)
                            clipboard.setText(AnnotatedString(text))
                            copiedNotice = "표시 중인 로그 ${filtered.size}건을 클립보드에 복사했습니다."
                        },
                        enabled = filtered.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("전체 복사", maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = {
                            val text = AppErrorLogStore.formatLogsForShare(filtered)
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Daylog 디버그 로그")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(sendIntent, "로그 공유"))
                            }
                        },
                        enabled = filtered.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("공유", maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = { showClearConfirm = true },
                        enabled = logs.isNotEmpty(),
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "로그 비우기",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                if (!copiedNotice.isNullOrBlank()) {
                    Text(
                        text = copiedNotice.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "기록된 로그가 없습니다.\nAI 요약·수집·업데이트 등에서 오류나 진단 이벤트가 발생하면 여기에 자동으로 남습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            filtered.forEach { entry ->
                ErrorLogEntryCard(
                    entry = entry,
                    onCopySingle = { formatted ->
                        clipboard.setText(AnnotatedString(formatted))
                        copiedNotice = "[${entry.category}] 로그 1건을 클립보드에 복사했습니다."
                    },
                )
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("디버그 로그를 모두 비울까요?") },
            text = { Text("저장된 오류·경고·진단 로그 ${logs.size}건이 삭제됩니다.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        copiedNotice = null
                        onClearLogs()
                    },
                ) {
                    Text("비우기", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("취소") }
            },
        )
    }
}

@Composable
private fun ErrorLogEntryCard(
    entry: AppErrorLogEntry,
    onCopySingle: (String) -> Unit,
) {
    var expanded by remember(entry.id) { mutableStateOf(false) }
    val timeFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA) }
    val timeLabel = remember(entry.timestampMs) { timeFmt.format(Date(entry.timestampMs)) }

    val badgeColor = when (entry.level) {
        AppLogLevel.ERROR -> MaterialTheme.colorScheme.error
        AppLogLevel.WARN -> Color(0xFFD97706)
        AppLogLevel.INFO -> MaterialTheme.colorScheme.primary
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (entry.level == AppLogLevel.ERROR) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    color = badgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = entry.level.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = entry.category,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "접기" else "상세 펼치기",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            Text(
                text = entry.message,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )

            if (expanded) {
                HorizontalDivider()
                if (entry.detail.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = entry.detail,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text = "추가 상세 정보 없음",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = {
                            onCopySingle(AppErrorLogStore.formatLogsForShare(listOf(entry)))
                        },
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("이 로그 복사", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
