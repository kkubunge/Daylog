package com.aiutil.daylog.ui.feed

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aiutil.daylog.collector.PhoneDataCollector
import com.aiutil.daylog.collector.SmsSpamFilter
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.AiSearchResult
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.ui.components.SummaryMetricStrip
import com.aiutil.daylog.util.DateUtils

private enum class FeedFilter(val label: String) {
    ALL("전체"),
    NOTE("메모"),
    PLACE("장소"),
    PHOTO("사진"),
    PAYMENT("결제"),
    CALL("통화"),
    SMS("문자"),
    SNS("SNS"),
}

@Composable
fun FeedScreen(
    records: List<DayRecord>,
    hasGeminiKey: Boolean,
    isAiSearching: Boolean,
    aiSearchResult: AiSearchResult?,
    onAskAi: (String) -> Unit,
    onClearAiSearch: () -> Unit,
    onSelectDateInCalendar: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(FeedFilter.ALL) }

    val storedDataDayCount = remember(records) {
        records.count { it.hasAnyData }
    }

    val filtered = remember(records, query, filter) {
        val q = query.trim().lowercase()
        records.filter { rec ->
            if (!rec.hasAnyData) return@filter false
            val matchType = when (filter) {
                FeedFilter.ALL -> true
                FeedFilter.NOTE -> rec.quickNote.isNotBlank() || rec.activities.any { it.type == ActivityType.NOTE }
                FeedFilter.PLACE -> rec.places.isNotEmpty()
                FeedFilter.PHOTO -> rec.photos.isNotEmpty()
                FeedFilter.PAYMENT -> rec.activities.any { it.type == ActivityType.PAYMENT }
                FeedFilter.CALL -> rec.activities.any { it.type == ActivityType.CALL }
                FeedFilter.SMS -> rec.activities.any { it.type == ActivityType.SMS }
                FeedFilter.SNS -> rec.activities.any { it.type == ActivityType.SNS }
            }
            if (!matchType) return@filter false
            matchesFeedRecordQuery(rec, q)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "feed_search") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = {
                            Text(
                                "통화 요약·장소·메모 검색 또는 AI 질문",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "검색어 지우기", modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { onAskAi(query) },
                        enabled = !isAiSearching && query.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        if (isAiSearching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("AI 질문", style = MaterialTheme.typography.labelMedium)
                    }
                }

                if (!hasGeminiKey) {
                    Text(
                        text = "AI 질문 검색을 쓰려면 설정에서 Gemini API 키를 입력하세요.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FeedFilter.entries.forEach { f ->
                        FilterChip(
                            selected = f == filter,
                            onClick = { filter = f },
                            label = { Text(f.label, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }

                if (storedDataDayCount > 0 && query.isNotBlank()) {
                    Text(
                        text = "저장된 ${storedDataDayCount}일 기록 중 ${filtered.size}일 일치",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // AI 질문 응답 카드
        if (aiSearchResult != null) {
            item(key = "ai_search_result") {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("AI 검색 결과", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            }
                            IconButton(onClick = onClearAiSearch, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "닫기", modifier = Modifier.size(16.dp))
                            }
                        }

                        Text(
                            text = aiSearchResult.answer,
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        if (aiSearchResult.matchedDateKeys.isNotEmpty()) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                aiSearchResult.matchedDateKeys.forEach { dateKey ->
                                    AssistChip(
                                        onClick = { onSelectDateInCalendar(dateKey) },
                                        label = { Text("${DateUtils.formatShortKoreanDate(dateKey)} 보기") },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item(key = "feed_empty") {
                val emptyReason = resolveFeedEmptyReason(
                    storedDataDayCount = storedDataDayCount,
                    normalizedQuery = query.trim(),
                    isAllFilter = filter == FeedFilter.ALL,
                )
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp),
                    ) {
                        when (emptyReason) {
                            FeedEmptyReason.NO_SEARCH_RESULTS -> {
                                Text(
                                    text = "\"${query.trim()}\" 검색 결과가 없습니다",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = buildString {
                                        append("현재 저장된 ${storedDataDayCount}일 치 데이터에서 일치하는 기록을 찾지 못했습니다.")
                                        if (filter != FeedFilter.ALL) {
                                            append("\n'${filter.label}' 필터가 선택되어 있으니 '전체'로 바꿔 보거나 'AI 질문'을 눌러 보세요.")
                                        } else {
                                            append("\n오른쪽 'AI 질문'으로 비슷한 의미의 기록도 찾아볼 수 있습니다.")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { query = "" }) {
                                        Text("검색어 지우기")
                                    }
                                    if (filter != FeedFilter.ALL) {
                                        OutlinedButton(onClick = { filter = FeedFilter.ALL }) {
                                            Text("전체 필터")
                                        }
                                    } else if (hasGeminiKey) {
                                        Button(
                                            onClick = { onAskAi(query) },
                                            enabled = !isAiSearching,
                                        ) {
                                            Text("AI 질문")
                                        }
                                    }
                                }
                            }

                            FeedEmptyReason.NO_FILTER_MATCH -> {
                                Text(
                                    text = "저장된 ${storedDataDayCount}일 기록 중 '${filter.label}' 항목이 없습니다",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedButton(onClick = { filter = FeedFilter.ALL }) {
                                    Text("전체 보기")
                                }
                            }

                            FeedEmptyReason.NO_STORED_RECORDS -> {
                                Text(
                                    text = "저장된 날짜별 기록이 없습니다",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "달력 화면에서 오늘 날짜를 새로고침하거나, 설정 > 과거 데이터 불러오기에서 기간을 불러오면 기록이 쌓입니다.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedButton(onClick = onOpenSettings) {
                                    Text("과거 데이터 불러오기")
                                }
                            }
                        }
                    }
                }
            }
        } else {
            items(filtered, key = { it.dateKey }) { rec ->
                val payments = rec.activities.count { it.type == ActivityType.PAYMENT }
                val calls = rec.activities.count { it.type == ActivityType.CALL }
                val sms = rec.activities.count { it.type == ActivityType.SMS }
                val sns = rec.activities.count { it.type == ActivityType.SNS }

                Card(
                    onClick = { onOpenDetail(rec.dateKey) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = DateUtils.formatKoreanDate(rec.dateKey),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            val rightMeta = buildList {
                                if (rec.totalPaymentWon > 0L) add("결제 ${SmsSpamFilter.formatWon(rec.totalPaymentWon)}")
                                if (rec.totalMoveMeters > 0) add("이동 ${DateUtils.formatDistanceKorean(rec.totalMoveMeters)}")
                            }.joinToString(" · ")
                            if (rightMeta.isNotBlank()) {
                                Text(
                                    text = rightMeta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        SummaryMetricStrip(
                            placeCount = rec.places.size,
                            photoCount = rec.photos.size,
                            paymentCount = payments,
                            callCount = calls,
                            smsCount = sms,
                            snsCount = sns,
                        )

                        if (rec.places.isNotEmpty()) {
                            val visitNames = rec.places
                                .map { it.nearbyPoi.ifBlank { it.placeName } }
                                .filter { it.isNotBlank() }
                                .distinct()
                                .joinToString(", ")
                            if (visitNames.isNotBlank()) {
                                Text(
                                    text = "방문: $visitNames",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        // 통화 녹음 AI 요약 미리보기 (검색어가 있으면 매칭된 통화 요약을 우선 노출)
                        val normalizedQ = query.trim().lowercase()
                        val summarizedCalls = remember(rec.activities, normalizedQ) {
                            val allSummarized = rec.activities.filter {
                                it.type == ActivityType.CALL && it.aiCallSummary.isNotBlank()
                            }
                            if (normalizedQ.isEmpty()) {
                                allSummarized
                            } else {
                                allSummarized.sortedByDescending { call ->
                                    call.aiCallSummary.lowercase().contains(normalizedQ) ||
                                        call.title.lowercase().contains(normalizedQ)
                                }
                            }
                        }
                        if (summarizedCalls.isNotEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        text = "통화 녹음 요약 (${summarizedCalls.size})",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    summarizedCalls.take(3).forEach { call ->
                                        val compactSummary = call.aiCallSummary
                                            .replace(Regex("\\s+"), " ")
                                            .trim()
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Default.Call,
                                                contentDescription = "통화 요약",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "${call.title}: $compactSummary",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                    if (summarizedCalls.size > 3) {
                                        Text(
                                            text = "외 통화 요약 ${summarizedCalls.size - 3}건 더 보기",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }

                        // 메모(간단 메모 + 구글 달력 일정) 표시
                        val noteItems = remember(rec.activities) {
                            rec.activities.filter { it.type == ActivityType.NOTE }
                        }
                        val quickNote = rec.quickNote.trim()
                        if (quickNote.isNotBlank() || noteItems.isNotEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "메모",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (quickNote.isNotBlank()) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Default.EditNote,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = quickNote,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    noteItems.take(4).forEach { note ->
                                        val isGcal = note.id.startsWith(PhoneDataCollector.GCAL_ACTIVITY_PREFIX)
                                        val cleanTitle = if (isGcal) {
                                            note.title.removePrefix(PhoneDataCollector.GCAL_TITLE_PREFIX)
                                        } else {
                                            note.title
                                        }
                                        val lineText = listOf(cleanTitle, note.detail)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · ")
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = if (isGcal) Icons.Default.CalendarMonth else Icons.Default.EditNote,
                                                contentDescription = if (isGcal) "구글 달력" else "메모",
                                                tint = if (isGcal) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = lineText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                    if (noteItems.size > 4) {
                                        Text(
                                            text = "외 메모 ${noteItems.size - 4}건 더 보기",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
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

internal enum class FeedEmptyReason {
    NO_STORED_RECORDS,
    NO_SEARCH_RESULTS,
    NO_FILTER_MATCH,
}

internal fun resolveFeedEmptyReason(
    storedDataDayCount: Int,
    normalizedQuery: String,
    isAllFilter: Boolean,
): FeedEmptyReason {
    return when {
        storedDataDayCount <= 0 -> FeedEmptyReason.NO_STORED_RECORDS
        normalizedQuery.isNotBlank() -> FeedEmptyReason.NO_SEARCH_RESULTS
        !isAllFilter -> FeedEmptyReason.NO_FILTER_MATCH
        else -> FeedEmptyReason.NO_STORED_RECORDS
    }
}

/**
 * 전체 기록(Feed) 검색어 매칭 함수.
 * 통화 녹음 AI 요약(aiCallSummary), 일일 AI 브리핑(aiSummary), 장소·주변 상호, 사진 캡션, 문자·SNS·메모 본문을 모두 검색한다.
 */
internal fun matchesFeedRecordQuery(rec: DayRecord, normalizedQuery: String): Boolean {
    val q = normalizedQuery.trim().lowercase()
    if (q.isEmpty()) return true

    return rec.dateKey.contains(q) ||
        rec.quickNote.lowercase().contains(q) ||
        rec.aiSummary.lowercase().contains(q) ||
        rec.places.any {
            it.placeName.lowercase().contains(q) ||
                it.nearbyPoi.lowercase().contains(q) ||
                it.cityName.lowercase().contains(q) ||
                it.address.lowercase().contains(q)
        } ||
        rec.photos.any {
            it.placeLabel.lowercase().contains(q) ||
                it.nearbyPoi.lowercase().contains(q) ||
                it.displayName.lowercase().contains(q) ||
                it.aiCaption.lowercase().contains(q)
        } ||
        rec.activities.any {
            it.title.lowercase().contains(q) ||
                it.detail.lowercase().contains(q) ||
                it.fullText.lowercase().contains(q) ||
                it.aiCallSummary.lowercase().contains(q)
        }
}
