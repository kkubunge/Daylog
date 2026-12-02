package com.aiutil.daylog.ai

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import com.aiutil.daylog.collector.SmsSpamFilter
import com.aiutil.daylog.data.AppLogger
import com.aiutil.daylog.model.ActivityItem
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.AiSearchResult
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.model.PlaceCategory
import com.aiutil.daylog.model.PlaceVisit
import com.aiutil.daylog.util.DateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class CallRecordingSummaryResult(
    val summary: String?,
    val errorMessage: String? = null,
    val detail: String = "",
    val isRateLimited: Boolean = false,
    val retryAfterMs: Long = 0L,
    val isDailyQuota: Boolean = false,
)

/**
 * Gemini API를 활용해 일자별 데이터 브리핑, 자연어 기록 검색, 사진(영수증/문서/장소) 분석을 수행한다.
 */
class GeminiClient {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(75, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    // 대용량 통화 녹음 Files API 스트리밍 업로드 전용 클라이언트
    private val uploadClient = httpClient.newBuilder()
        .writeTimeout(300, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    // 긴 통화 녹음 AI 요약 추론 대기용 클라이언트 (수십 분 분량 오디오 처리 시 75초 이상 소요 가능)
    private val audioGenerateClient = httpClient.newBuilder()
        .readTimeout(240, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 선택한 날짜의 장소·사진·통화·문자·SNS 데이터를 객관적인 팩트 브리핑으로 요약한다.
     */
    suspend fun summarizeDayFacts(
        record: DayRecord,
        apiKey: String,
    ): String? = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty() || !record.hasAnyData) return@withContext null

        val contextBlock = buildRecordsContext(listOf(record), maxDays = 1)
        val prompt = """
            너는 사용자의 하루 활동 데이터를 정리해 주는 '데이로그' 데이터 요약 도우미야.
            감성적인 일기체 대신 객관적이고 깔끔한 한국어 브리핑으로 작성해줘.

            규칙:
            1. 3~4줄 이내의 간결한 개조식(• 기호)으로 작성.
            2. 이동·체류 장소 및 총 이동거리, 주요 통화·메시지 요약, 문자·SNS 속에 포함된 약속/일정/예약/금액 등 중요 정보를 놓치지 말고 짚어줘.
            3. 기록에 없는 내용은 절대 추측하거나 지어내지 마.

            데이터:
            $contextBlock
        """.trimIndent()

        val bodyJson = buildTextRequestBody(prompt, temperature = 0.2, jsonMime = false)
        callGeminiGenerateContent(bodyJson, cleanKey)?.trim()?.takeIf { it.isNotBlank() }
    }

    /**
     * 전체 날짜 기록을 바탕으로 사용자의 자연어 질문에 답하고 관련 날짜 목록을 반환한다.
     */
    suspend fun askAboutRecords(
        query: String,
        records: List<DayRecord>,
        apiKey: String,
    ): AiSearchResult? = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val cleanQuery = query.trim()
        if (cleanKey.isEmpty() || cleanQuery.isEmpty()) return@withContext null

        val valid = records.filter { it.hasAnyData }
        if (valid.isEmpty()) {
            return@withContext AiSearchResult(
                answer = "조회할 수 있는 저장된 날짜 기록이 아직 없습니다.",
                matchedDateKeys = emptyList(),
            )
        }

        // 질문 키워드가 포함된 날짜를 우선 포함하고 최근 기록도 함께 전달 (최대 50일)
        val tokens = cleanQuery.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        val prioritized = valid.sortedByDescending { rec ->
            val blob = buildString {
                append(rec.dateKey).append(' ')
                append(rec.quickNote).append(' ')
                append(rec.aiSummary).append(' ')
                rec.places.forEach {
                    append(it.placeName).append(' ')
                    append(it.nearbyPoi).append(' ')
                    append(it.address).append(' ')
                }
                rec.photos.forEach {
                    append(it.placeLabel).append(' ')
                    append(it.nearbyPoi).append(' ')
                    append(it.aiCaption).append(' ')
                }
                rec.activities.forEach {
                    append(it.title).append(' ')
                    append(it.detail).append(' ')
                    append(it.fullText).append(' ')
                    append(it.aiCallSummary).append(' ')
                }
            }.lowercase()
            tokens.count { blob.contains(it) }
        }
        val contextBlock = buildRecordsContext(prioritized, maxDays = 50)

        val prompt = """
            너는 사용자의 폰 활동 기록(날짜별 장소·사진·통화·문자·SNS·메모)을 검색해 답하는 비서야.
            아래 기록만을 근거로 사용자 질문에 정확하고 간결하게 한국어로 답해줘.

            규칙:
            1. 날짜를 언급할 때는 yyyy-MM-dd 형식을 포함해 정확히 알려줘.
            2. 기록에서 찾을 수 없으면 추측하지 말고 "기록에서 확인되지 않습니다"라고 답해.
            3. 반드시 JSON 객체로만 응답해: {"answer":"답변 내용","dateKeys":["yyyy-MM-dd"]}

            질문: $cleanQuery

            날짜별 기록:
            $contextBlock
        """.trimIndent()

        val bodyJson = buildTextRequestBody(prompt, temperature = 0.1, jsonMime = true)
        val raw = callGeminiGenerateContent(bodyJson, cleanKey) ?: return@withContext null
        parseSearchResponse(raw)
    }

    /**
     * 사진 한 장을 Gemini 멀티모달로 분석해 영수증(상호·금액), 안내문/명함 텍스트, 장소/상황을 1줄로 추출한다.
     */
    suspend fun analyzePhoto(
        context: Context,
        photoUri: String,
        apiKey: String,
    ): String? = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty() || photoUri.isBlank()) return@withContext null

        val jpegBytes = encodeResizedJpeg(context, Uri.parse(photoUri), maxDim = 1024)
            ?: return@withContext null
        val base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)

        val prompt = """
            이 사진에서 기록용으로 남겨둘 핵심 정보를 한국어 한 줄(최대 60자)로 정리해줘.
            - 영수증·결제 화면이면: 상호명, 결제 금액, 주요 품목 위주
            - 문서·안내판·명함·화이트보드면: 핵심 제목이나 날짜·연락처 요약
            - 일반 장소·음식·풍경 사진이면: 장소/상황을 담백하게 한 줄로 설명
            군더더기 설명 없이 핵심 한 줄만 출력해.
        """.trimIndent()

        val bodyJson = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", "image/jpeg")
                                put("data", base64)
                            })
                        })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.2)
            })
        }.toString()

        callGeminiGenerateContent(bodyJson, cleanKey)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(90)
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * 방문 장소의 GPS 좌표·주소·인접 결제/활동 단서를 바탕으로 주변 상호와 카테고리(식당·병원·카페·업무 등)를 추정한다.
     */
    suspend fun inferPlaceCategoryAndPoi(
        visit: PlaceVisit,
        activities: List<ActivityItem>,
        apiKey: String,
    ): Pair<PlaceCategory, String>? = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) return@withContext null

        val nearbyActs = activities
            .filter { act ->
                kotlin.math.abs(act.timestampMs - visit.startMs) <= 90 * 60_000L ||
                    act.timestampMs in visit.startMs..visit.endMs
            }
            .take(8)
            .joinToString("\n") { "- ${DateUtils.formatTimeHm(it.timestampMs)} [${it.type.label}] ${it.title}: ${it.detail}" }

        val startCal = java.util.Calendar.getInstance().apply { timeInMillis = visit.startMs }
        val startHour = startCal.get(java.util.Calendar.HOUR_OF_DAY)
        val isNightOrLongStay = visit.durationMinutes >= 180L || startHour >= 22 || startHour <= 5

        val prompt = """
            아래 방문 장소의 GPS 좌표, 주소, 체류 시간, 같은 시간대 활동/결제 내역을 바탕으로 가장 가능성 높은 장소 카테고리와 실제 상호명(또는 시설/주거지/건물명)을 알려줘.
            구글 검색을 활용해 해당 위도·경도 좌표에 정확히 위치한 실제 장소나 건물명을 우선 찾되, 다음 규칙을 반드시 지켜:
            1) 진천군·백곡면·정자동 같은 단순 행정구역명만 poi에 적지 마.
            2) 아파트·빌라·오피스텔·주택 등 주거지이거나, 밤늦은 시간(22시~06시) 또는 결제 내역 없이 장시간(3시간 이상) 머문 곳은 바로 옆/1층 상가(다이소, 편의점, 카페 등)를 방문한 것처럼 오인해 상점명을 적지 말고 HOME(주거 건물/아파트명)이나 WORK(회사/건물명)로 신중히 판단해.
            3) 주변 시간대 활동에 해당 오프라인 매장의 실제 결제 내역이 있을 때만 그 상점명을 poi에 적어.

            카테고리 코드 (반드시 이 중 하나만 선택):
            RESTAURANT(식당), CAFE(카페), HOSPITAL(병원), WORK(업무), HOME(집), SHOPPING(쇼핑), TRANSIT(이동), OUTDOOR(야외), GENERAL(기타)

            반드시 아래 JSON 객체 한 줄만 출력해:
            {"category":"HOME","poi":"실제 건물 또는 상호명"}

            방문 정보:
            - 도시: ${visit.cityName}
            - 기존 장소명: ${visit.placeName}
            - 주소: ${visit.address}
            - 좌표: ${visit.latitude}, ${visit.longitude}
            - 체류: ${DateUtils.formatTimeHm(visit.startMs)} ~ ${DateUtils.formatTimeHm(visit.endMs)} (${visit.durationMinutes}분${if (isNightOrLongStay) ", 장시간/심야 체류" else ""})
            - 주변 시간대 활동:
            ${nearbyActs.ifBlank { "없음" }}
        """.trimIndent()

        // 1차: Google Search Grounding으로 실제 좌표 주변 상호명 검색 (responseMimeType 미사용 필수)
        val groundedBody = buildTextRequestBody(
            prompt = prompt,
            temperature = 0.1,
            jsonMime = false,
            useGoogleSearch = true,
        )
        val groundedRaw = callGeminiGenerateContent(groundedBody, cleanKey)
        val groundedParsed = groundedRaw?.let { parsePlaceClassificationResponse(it) }
        if (groundedParsed != null && groundedParsed.second.isNotBlank()) {
            return@withContext groundedParsed
        }

        // 2차 폴백: 일반 JSON 응답 모드
        val fallbackBody = buildTextRequestBody(
            prompt = prompt,
            temperature = 0.1,
            jsonMime = true,
            useGoogleSearch = false,
        )
        val fallbackRaw = callGeminiGenerateContent(fallbackBody, cleanKey) ?: return@withContext groundedParsed
        parsePlaceClassificationResponse(fallbackRaw) ?: groundedParsed
    }

    /**
     * 매칭된 통화 녹음 오디오 파일을 Gemini로 듣고 핵심 용건과 약속을 2~3줄로 요약한다.
     * Recordings/ixio, TPhoneCallRecords 등 다양한 오디오 포맷(m4a, amr, 3gp, mp3, aac, wav, ogg, flac)을 지원한다.
     */
    suspend fun summarizeCallRecording(
        context: Context,
        audioUri: String,
        callerTitle: String,
        apiKey: String,
        callDetail: String = "",
    ): String? = summarizeCallRecordingWithDiagnostic(
        context = context,
        audioUri = audioUri,
        callerTitle = callerTitle,
        apiKey = apiKey,
        callDetail = callDetail,
    ).summary

    /**
     * 통화 녹음 요약 결과와 실패 시 구체적인 원인 메시지를 함께 반환한다.
     */
    suspend fun summarizeCallRecordingWithDiagnostic(
        context: Context,
        audioUri: String,
        callerTitle: String,
        apiKey: String,
        callDetail: String = "",
    ): CallRecordingSummaryResult = withContext(Dispatchers.IO) {
        val diagNotes = mutableListOf<String>()
        val result = runCatching {
            runSummarizeCallRecordingDiagnostic(
                context = context,
                audioUri = audioUri,
                callerTitle = callerTitle,
                apiKey = apiKey,
                callDetail = callDetail,
                diagNotes = diagNotes,
            )
        }.getOrElse { err ->
            CallRecordingSummaryResult(
                summary = null,
                errorMessage = "통화 요약 중 예외 발생: ${describeNetworkOrIoException(err)}",
                detail = err.stackTraceToString(),
            )
        }

        val detailText = buildString {
            appendLine("caller=$callerTitle")
            appendLine("uri=$audioUri")
            if (callDetail.isNotBlank()) appendLine("callDetail=$callDetail")
            if (diagNotes.isNotEmpty()) appendLine(diagNotes.joinToString("\n"))
            if (result.detail.isNotBlank()) appendLine(result.detail)
        }.trim()

        if (result.summary != null) {
            AppLogger.info(
                category = "통화요약",
                message = "통화 녹음 요약 완료 ($callerTitle)",
                detail = detailText,
            )
        } else {
            AppLogger.error(
                category = "통화요약",
                message = result.errorMessage ?: "통화 녹음 요약 실패 ($callerTitle)",
                detail = detailText,
            )
        }
        result
    }

    private fun runSummarizeCallRecordingDiagnostic(
        context: Context,
        audioUri: String,
        callerTitle: String,
        apiKey: String,
        callDetail: String,
        diagNotes: MutableList<String>,
    ): CallRecordingSummaryResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return CallRecordingSummaryResult(null, "Gemini API 키가 설정되지 않았습니다.")
        }
        val keyHint = when {
            cleanKey.startsWith("AQ.") -> "AQ.*"
            cleanKey.startsWith("AIza") -> "AIza*"
            else -> "len=${cleanKey.length}"
        }
        diagNotes.add("keyType=$keyHint")

        if (audioUri.isBlank()) {
            return CallRecordingSummaryResult(null, "연결된 통화 녹음 파일 경로가 비어 있습니다.")
        }

        val uri = Uri.parse(audioUri)
        val probeAttempt = probeAudioSourceDetailed(context, uri)
        val probe = probeAttempt.probe
            ?: return CallRecordingSummaryResult(
                null,
                probeAttempt.errorMessage ?: "녹음 파일을 열 수 없습니다.",
            )

        diagNotes.add("resolvedUri=${probe.resolvedUri}")
        diagNotes.add("sizeBytes=${probe.sizeBytes} (${String.format("%.2f", probe.sizeBytes / (1024.0 * 1024.0))}MB)")

        if (probe.sizeBytes <= 0L) {
            return CallRecordingSummaryResult(null, "녹음 파일 크기가 0바이트입니다.")
        }
        if (probe.sizeBytes > AUDIO_FILES_API_MAX_BYTES) {
            val sizeMb = probe.sizeBytes / (1024L * 1024L)
            return CallRecordingSummaryResult(
                null,
                "녹음 파일(${sizeMb}MB)이 최대 지원 크기(500MB)를 초과했습니다.",
            )
        }

        val rawMime = runCatching { context.contentResolver.getType(probe.resolvedUri) }.getOrNull()
        val mimeType = resolveGeminiAudioMimeType(rawMime, audioUri, probe.headerBytes)
        diagNotes.add("rawMime=$rawMime -> mime=$mimeType")

        val metaHint = if (callDetail.isNotBlank()) " ($callDetail)" else ""
        val prompt = """
            아래는 '$callerTitle'님과의 통화 녹음 파일이야$metaHint.
            통화 내용을 듣고 핵심 내용을 한국어 2~3줄 개조식(• 기호)으로 간단하게 정리해줘.
            - 주된 용건/주제
            - 합의된 일정, 장소, 금액, 요청/할 일이 있다면 꼭 포함
            - 녹음이 불명확하거나 무음이면 확인 가능한 부분만 짧게 적어줘.
        """.trimIndent()

        if (probe.sizeBytes <= AUDIO_INLINE_MAX_BYTES) {
            diagNotes.add("mode=inlineData")
            return summarizeAudioInline(
                context = context,
                uri = probe.resolvedUri,
                maxBytes = AUDIO_INLINE_MAX_BYTES,
                prompt = prompt,
                mimeType = mimeType,
                cleanKey = cleanKey,
            )
        }

        // 12MB 초과 대용량 녹음은 키 접두사와 무관하게 먼저 Gemini Files API 스트리밍 업로드 시도
        diagNotes.add("mode=filesApiResumable")
        val uploadAttempt = uploadAudioViaFilesApi(
            context = context,
            uri = probe.resolvedUri,
            sizeBytes = probe.sizeBytes,
            mimeType = mimeType,
            displayName = callerTitle.ifBlank { "call-recording" },
            cleanKey = cleanKey,
        )
        val uploaded = uploadAttempt.info
        if (uploaded == null) {
            diagNotes.add("filesApiUploadFail=${uploadAttempt.errorMessage}")
            if (probe.sizeBytes <= 15L * 1024 * 1024) {
                diagNotes.add("fallback=inlineData_15MB")
                val inlineFallback = summarizeAudioInline(
                    context = context,
                    uri = probe.resolvedUri,
                    maxBytes = 15L * 1024 * 1024,
                    prompt = prompt,
                    mimeType = mimeType,
                    cleanKey = cleanKey,
                )
                if (inlineFallback.summary != null) return inlineFallback
                diagNotes.add("inlineFallbackFail=${inlineFallback.errorMessage}")
            }
            return CallRecordingSummaryResult(
                null,
                uploadAttempt.errorMessage ?: "Files API 녹음 업로드에 실패했습니다.",
            )
        }

        diagNotes.add("uploadedFile=${uploaded.name} state=${uploaded.state}")
        try {
            val readyFile = if (uploaded.state.isBlank() || uploaded.state == "ACTIVE") {
                uploaded
            } else {
                val polled = waitForUploadedFileActive(uploaded.name, cleanKey)
                if (polled.info == null) {
                    return CallRecordingSummaryResult(
                        null,
                        polled.errorMessage ?: "업로드된 녹음 파일 처리에 실패했습니다.",
                    )
                }
                polled.info
            }
            val fileEndpoints = resolveGeminiEndpoints(cleanKey)
                .filter { it.contains("generativelanguage.googleapis.com") }
            val bodyJson = buildAudioSummaryRequestBody(
                prompt = prompt,
                mimeType = readyFile.mimeType.ifBlank { mimeType },
                fileUri = readyFile.uri,
            )
            val genAttempt = callGeminiGenerateContentDetailed(
                bodyJson = bodyJson,
                rawApiKey = cleanKey,
                endpoints = fileEndpoints,
                client = audioGenerateClient,
            )
            val summary = genAttempt.text?.trim()?.take(320)?.takeIf { it.isNotBlank() }
            return if (summary != null) {
                CallRecordingSummaryResult(summary = summary)
            } else {
                CallRecordingSummaryResult(
                    summary = null,
                    errorMessage = genAttempt.errorMessage ?: "대용량 오디오 AI 요약 응답을 받지 못했습니다.",
                    isRateLimited = genAttempt.isRateLimited,
                    retryAfterMs = genAttempt.retryAfterMs,
                    isDailyQuota = genAttempt.isDailyQuota,
                )
            }
        } finally {
            deleteUploadedFile(uploaded.name, cleanKey)
        }
    }

    private fun summarizeAudioInline(
        context: Context,
        uri: Uri,
        maxBytes: Long,
        prompt: String,
        mimeType: String,
        cleanKey: String,
    ): CallRecordingSummaryResult {
        val readAttempt = readAudioBytesWithinLimit(context, uri, maxBytes)
        val audioBytes = readAttempt.first
            ?: return CallRecordingSummaryResult(null, readAttempt.second ?: "녹음 파일을 읽을 수 없습니다.")
        val base64 = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
        val bodyJson = buildAudioSummaryRequestBody(
            prompt = prompt,
            mimeType = mimeType,
            base64Data = base64,
        )
        val genAttempt = callGeminiGenerateContentDetailed(
            bodyJson = bodyJson,
            rawApiKey = cleanKey,
            client = audioGenerateClient,
        )
        val summary = genAttempt.text?.trim()?.take(320)?.takeIf { it.isNotBlank() }
        return if (summary != null) {
            CallRecordingSummaryResult(summary = summary)
        } else {
            CallRecordingSummaryResult(
                summary = null,
                errorMessage = genAttempt.errorMessage ?: "통화 녹음 AI 요약 응답을 받지 못했습니다.",
                isRateLimited = genAttempt.isRateLimited,
                retryAfterMs = genAttempt.retryAfterMs,
                isDailyQuota = genAttempt.isDailyQuota,
            )
        }
    }

    private data class AudioSourceProbe(
        val resolvedUri: Uri,
        val sizeBytes: Long,
        val headerBytes: ByteArray,
    )

    private data class AudioProbeAttempt(
        val probe: AudioSourceProbe?,
        val errorMessage: String? = null,
    )

    private data class FilesApiAttempt(
        val info: UploadedGeminiFileInfo?,
        val errorMessage: String? = null,
    )

    private fun openAudioInputStreamOrThrow(context: Context, uri: Uri): InputStream {
        var lastError: Throwable? = null
        try {
            val stream = context.contentResolver.openInputStream(uri)
            if (stream != null) return stream
        } catch (t: Throwable) {
            lastError = t
        }
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (!f.exists()) throw FileNotFoundException("녹음 파일 없음: ${f.name}")
                return FileInputStream(f)
            }
        }
        if (lastError != null) throw lastError
        throw FileNotFoundException("녹음 스트림을 열 수 없음: $uri")
    }

    private fun probeAudioSourceDetailed(context: Context, originalUri: Uri): AudioProbeAttempt {
        val firstTry = runCatching { probeSingleUri(context, originalUri) }
        val firstProbe = firstTry.getOrNull()
        if (firstProbe != null) return AudioProbeAttempt(firstProbe)

        // file:// 또는 MediaStore.Files 접근이 Scoped Storage로 거부되면 MediaStore.Audio에서 동일 파일명 재조회
        val fallbackUri = findMediaStoreAudioFallbackUri(context, originalUri)
        if (fallbackUri != null && fallbackUri != originalUri) {
            val secondTry = runCatching { probeSingleUri(context, fallbackUri) }
            val secondProbe = secondTry.getOrNull()
            if (secondProbe != null) return AudioProbeAttempt(secondProbe)
        }

        val err = firstTry.exceptionOrNull()
        val msg = when (err) {
            is SecurityException -> "녹음 파일 접근 권한이 없습니다. 설정에서 '통화 녹음/오디오' 권한을 허용해 주세요."
            is FileNotFoundException -> "녹음 파일을 찾을 수 없습니다(이동·삭제됨)."
            null -> "녹음 파일 크기 또는 헤더를 확인할 수 없습니다."
            else -> "녹음 파일 열기 실패: ${describeNetworkOrIoException(err)}"
        }
        return AudioProbeAttempt(null, msg)
    }

    private fun probeSingleUri(context: Context, uri: Uri): AudioSourceProbe? {
        val headerBytes = openAudioInputStreamOrThrow(context, uri).use { stream ->
            val buf = ByteArray(64)
            var total = 0
            while (total < buf.size) {
                val read = stream.read(buf, total, buf.size - total)
                if (read <= 0) break
                total += read
            }
            if (total == 0) null else buf.copyOf(total)
        } ?: return null

        val sizeBytes = resolveAudioByteLength(context, uri) ?: return null
        return AudioSourceProbe(
            resolvedUri = uri,
            sizeBytes = sizeBytes,
            headerBytes = headerBytes,
        )
    }

    private fun findMediaStoreAudioFallbackUri(context: Context, uri: Uri): Uri? {
        val fileName = resolveAudioFileName(context, uri) ?: return null
        if (fileName.isBlank()) return null

        return runCatching {
            val audioUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Audio.Media._ID)
            context.contentResolver.query(
                audioUri,
                projection,
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ?",
                arrayOf(fileName),
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC",
            )?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    ContentUris.withAppendedId(audioUri, id)
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun resolveAudioFileName(context: Context, uri: Uri): String? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        }
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        val lastSeg = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        return lastSeg.takeIf { it.isNotBlank() && it.contains('.') }
    }

    private fun resolveAudioByteLength(context: Context, uri: Uri): Long? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val fileLen = uri.path?.let { File(it) }?.takeIf { it.exists() && it.isFile }?.length()
            if (fileLen != null && fileLen > 0L) return fileLen
        }

        val queriedLen = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
            }
        }.getOrNull()
        if (queriedLen != null && queriedLen > 0L) return queriedLen

        val afdLen = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull()
        if (afdLen != null && afdLen > 0L) return afdLen

        // 메타데이터로 길이를 얻지 못한 스트림은 상한까지만 바이트를 세어 크기 확인
        return runCatching {
            openAudioInputStreamOrThrow(context, uri).use { stream ->
                val buf = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > AUDIO_FILES_API_MAX_BYTES) return@use total
                }
                total.takeIf { it > 0L }
            }
        }.getOrNull()
    }

    private fun readAudioBytesWithinLimit(
        context: Context,
        uri: Uri,
        maxBytes: Long,
    ): Pair<ByteArray?, String?> {
        return try {
            openAudioInputStreamOrThrow(context, uri).use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        return null to "녹음 파일이 인라인 허용 크기(${maxBytes / (1024L * 1024L)}MB)를 초과했습니다."
                    }
                    out.write(buf, 0, read)
                }
                val bytes = out.toByteArray()
                if (bytes.isEmpty()) {
                    null to "녹음 파일 내용이 비어 있습니다."
                } else {
                    bytes to null
                }
            }
        } catch (t: Throwable) {
            null to "녹음 파일 읽기 실패: ${describeNetworkOrIoException(t)}"
        }
    }

    private fun uploadAudioViaFilesApi(
        context: Context,
        uri: Uri,
        sizeBytes: Long,
        mimeType: String,
        displayName: String,
        cleanKey: String,
    ): FilesApiAttempt {
        val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
        val startUrl = "https://generativelanguage.googleapis.com/upload/v1beta/files?key=$encodedKey"
        val startMetaJson = buildJsonObject {
            put("file", buildJsonObject {
                put("display_name", displayName.take(80))
            })
        }.toString()

        var uploadUrl: String? = null
        var startError: String? = null
        try {
            val startReq = Request.Builder()
                .url(startUrl)
                .header("x-goog-api-key", cleanKey)
                .header("X-Goog-Upload-Protocol", "resumable")
                .header("X-Goog-Upload-Command", "start")
                .header("X-Goog-Upload-Header-Content-Length", sizeBytes.toString())
                .header("X-Goog-Upload-Header-Content-Type", mimeType)
                .post(startMetaJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            uploadClient.newCall(startReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = runCatching { resp.body?.string() }.getOrNull()
                    startError = "업로드 세션 시작 실패(${parseGeminiApiError(resp.code, errBody)})"
                } else {
                    uploadUrl = resp.header("X-Goog-Upload-URL")?.takeIf { it.isNotBlank() }
                    if (uploadUrl == null) {
                        startError = "업로드 세션 응답에 업로드 URL이 없습니다."
                    }
                }
            }
        } catch (t: Throwable) {
            startError = "업로드 세션 연결 실패(${describeNetworkOrIoException(t)})"
        }

        val targetUploadUrl = uploadUrl ?: return FilesApiAttempt(null, startError)

        val streamingBody = object : RequestBody() {
            override fun contentType(): MediaType? = mimeType.toMediaTypeOrNull()

            override fun contentLength(): Long = sizeBytes

            override fun writeTo(sink: BufferedSink) {
                openAudioInputStreamOrThrow(context, uri).use { stream ->
                    val buffer = ByteArray(32 * 1024)
                    var written = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            sink.write(buffer, 0, read)
                            written += read
                        }
                    }
                    if (written != sizeBytes) {
                        throw IOException("파일 크기 불일치(예상 ${sizeBytes}B, 읽힘 ${written}B)")
                    }
                }
            }
        }

        return try {
            val uploadReq = Request.Builder()
                .url(targetUploadUrl)
                .header("x-goog-api-key", cleanKey)
                .header("X-Goog-Upload-Offset", "0")
                .header("X-Goog-Upload-Command", "upload, finalize")
                .post(streamingBody)
                .build()
            uploadClient.newCall(uploadReq).execute().use { resp ->
                val raw = runCatching { resp.body?.string() }.getOrNull()
                if (!resp.isSuccessful) {
                    return FilesApiAttempt(
                        null,
                        "녹음 데이터 업로드 실패(${parseGeminiApiError(resp.code, raw)})",
                    )
                }
                val parsed = raw?.let { parseUploadedFileInfo(it) }
                if (parsed == null) {
                    FilesApiAttempt(null, "업로드 응답 파싱 실패")
                } else {
                    FilesApiAttempt(parsed)
                }
            }
        } catch (t: Throwable) {
            FilesApiAttempt(null, "녹음 전송 중 오류(${describeNetworkOrIoException(t)})")
        }
    }

    private fun waitForUploadedFileActive(fileName: String, cleanKey: String): FilesApiAttempt {
        val normalizedName = normalizeGeminiFileName(fileName)
            ?: return FilesApiAttempt(null, "업로드 파일 식별자가 올바르지 않습니다.")
        val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
        val statusUrl = "https://generativelanguage.googleapis.com/v1beta/$normalizedName?key=$encodedKey"

        var lastError: String? = null
        repeat(15) { attempt ->
            if (attempt > 0) runCatching { Thread.sleep(1500L) }
            try {
                val req = Request.Builder()
                    .url(statusUrl)
                    .header("x-goog-api-key", cleanKey)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val raw = runCatching { resp.body?.string() }.getOrNull()
                    if (!resp.isSuccessful) {
                        lastError = "파일 상태 조회 실패(${parseGeminiApiError(resp.code, raw)})"
                    } else {
                        val info = raw?.let { parseUploadedFileInfo(it) }
                        if (info != null) {
                            when (info.state) {
                                "ACTIVE", "" -> return FilesApiAttempt(info)
                                "FAILED" -> return FilesApiAttempt(null, "Gemini 서버에서 오디오 파일 처리에 실패했습니다(FAILED).")
                                else -> lastError = "파일 처리 상태: ${info.state}"
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                lastError = "파일 상태 확인 실패(${describeNetworkOrIoException(t)})"
            }
        }
        return FilesApiAttempt(null, lastError ?: "업로드 파일 처리 대기 시간 초과")
    }

    private fun deleteUploadedFile(fileName: String, cleanKey: String) {
        val normalizedName = normalizeGeminiFileName(fileName) ?: return
        val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
        val deleteUrl = "https://generativelanguage.googleapis.com/v1beta/$normalizedName?key=$encodedKey"
        runCatching {
            val req = Request.Builder()
                .url(deleteUrl)
                .header("x-goog-api-key", cleanKey)
                .delete()
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    /**
     * 매칭된 통화 녹음이 있으나 아직 AI 요약이 없는 통화들을 순차적으로 요약한다.
     * @return 새로 요약이 생성된 건수
     */
    suspend fun summarizePendingCalls(
        context: Context,
        records: List<DayRecord>,
        apiKey: String,
        maxCalls: Int = Int.MAX_VALUE,
        skipActivityIds: Set<String> = emptySet(),
        onProgress: ((completed: Int, total: Int, callerTitle: String) -> Unit)? = null,
        onAttemptFailed: ((activityId: String) -> Unit)? = null,
        onRateLimited: (() -> Unit)? = null,
        onSummarized: suspend (dateKey: String, activityId: String, summary: String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty() || maxCalls <= 0) return@withContext 0

        val pending = records
            .sortedByDescending { it.dateKey }
            .flatMap { rec ->
                rec.activities
                    .filter {
                        it.type == ActivityType.CALL &&
                            it.audioUri.isNotBlank() &&
                            it.aiCallSummary.isBlank() &&
                            it.id !in skipActivityIds
                    }
                    .sortedByDescending { it.timestampMs }
                    .map { rec.dateKey to it }
            }
            .take(maxCalls)

        if (pending.isEmpty()) return@withContext 0

        var done = 0
        var minuteCooldownCount = 0
        val maxMinuteCooldowns = 2
        for (idx in pending.indices) {
            val (dateKey, call) = pending[idx]
            onProgress?.invoke(done, pending.size, call.title)
            var result = summarizeCallRecordingWithDiagnostic(
                context = context,
                audioUri = call.audioUri,
                callerTitle = call.title,
                apiKey = cleanKey,
                callDetail = call.detail,
            )
            if (result.summary.isNullOrBlank() && result.isRateLimited && !result.isDailyQuota && minuteCooldownCount < maxMinuteCooldowns) {
                // 분당 할당량(RPM/TPM) 초과 시 4초 대신 서버 안내 시간(기본 65초)만큼 확실히 대기 후 1회 재시도
                val waitMs = result.retryAfterMs.coerceIn(15_000L, 75_000L)
                val waitSec = (waitMs / 1000L).toInt()
                minuteCooldownCount++
                onProgress?.invoke(done, pending.size, "할당량 대기 ${waitSec}초 후 재시도 · ${call.title}")
                AppLogger.info(
                    category = "통화요약",
                    message = "분당 할당량(429) 도달 · ${waitSec}초 대기 후 재시도 (${minuteCooldownCount}/${maxMinuteCooldowns})",
                    detail = "caller=${call.title}, completed=$done/${pending.size}",
                )
                delay(waitMs)
                result = summarizeCallRecordingWithDiagnostic(
                    context = context,
                    audioUri = call.audioUri,
                    callerTitle = call.title,
                    apiKey = cleanKey,
                    callDetail = call.detail,
                )
            }

            val summary = result.summary
            if (!summary.isNullOrBlank()) {
                onSummarized(dateKey, call.id, summary)
                done++
            } else if (result.isRateLimited) {
                val reasonLabel = if (result.isDailyQuota) {
                    "일일 API 할당량(RPD) 초과로 남은 통화 요약을 다음 날로 이월합니다."
                } else {
                    "API 할당량 초과(429)가 지속되어 남은 통화 요약을 다음 실행으로 이월합니다."
                }
                AppLogger.warn(
                    category = "통화요약",
                    message = reasonLabel,
                    detail = "completed=$done/${pending.size}, stoppedAt=${call.title}, cooldownUsed=$minuteCooldownCount",
                )
                onRateLimited?.invoke()
                break
            } else {
                onAttemptFailed?.invoke(call.id)
            }
            if (idx < pending.lastIndex) {
                // 대량 연속 요약 시 Gemini 무료/표준 RPM(429) 제한 방지를 위한 안정 대기
                delay(1_200L)
            }
        }
        onProgress?.invoke(done, pending.size, "")
        done
    }

    /**
     * 수집된 날짜 기록 중 아직 일일 AI 브리핑(aiSummary)이 없거나
     * 통화 녹음 AI 요약이 새로 추가되어 갱신이 필요한 날짜들의 브리핑을 순차 생성한다.
     * @return 새로 요약(또는 갱신)이 완료된 일수
     */
    suspend fun summarizePendingDays(
        records: List<DayRecord>,
        apiKey: String,
        forceRefreshDateKeys: Set<String> = emptySet(),
        maxDays: Int = 30,
        onDaySummarized: suspend (dateKey: String, summary: String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty() || maxDays <= 0) return@withContext 0

        val targets = records
            .filter { rec ->
                rec.hasAnyData && (rec.aiSummary.isBlank() || rec.dateKey in forceRefreshDateKeys)
            }
            .sortedByDescending { it.dateKey }
            .take(maxDays)

        var done = 0
        targets.forEachIndexed { idx, rec ->
            val summary = summarizeDayFacts(rec, cleanKey)
            if (!summary.isNullOrBlank()) {
                onDaySummarized(rec.dateKey, summary)
                done++
            }
            if (idx < targets.lastIndex) {
                delay(1_000L)
            }
        }
        done
    }

    private fun buildTextRequestBody(
        prompt: String,
        temperature: Double,
        jsonMime: Boolean,
        useGoogleSearch: Boolean = false,
    ): String {
        return buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                    })
                })
            })
            if (useGoogleSearch) {
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("google_search", buildJsonObject {})
                    })
                })
            }
            put("generationConfig", buildJsonObject {
                if (jsonMime && !useGoogleSearch) {
                    put("responseMimeType", "application/json")
                }
                put("temperature", temperature)
            })
        }.toString()
    }

    private data class GenerateContentAttempt(
        val text: String?,
        val errorMessage: String? = null,
        val isRateLimited: Boolean = false,
        val retryAfterMs: Long = 0L,
        val isDailyQuota: Boolean = false,
    )

    private fun callGeminiGenerateContent(
        bodyJson: String,
        rawApiKey: String,
        endpoints: List<String> = resolveGeminiEndpoints(rawApiKey),
        client: OkHttpClient = httpClient,
    ): String? = callGeminiGenerateContentDetailed(
        bodyJson = bodyJson,
        rawApiKey = rawApiKey,
        endpoints = endpoints,
        client = client,
    ).text

    private fun callGeminiGenerateContentDetailed(
        bodyJson: String,
        rawApiKey: String,
        endpoints: List<String> = resolveGeminiEndpoints(rawApiKey),
        client: OkHttpClient = httpClient,
    ): GenerateContentAttempt {
        val cleanKey = rawApiKey.trim()
        if (cleanKey.isEmpty()) return GenerateContentAttempt(null, "API 키가 비어 있습니다.")
        val urls = selectEndpointsForApiKey(endpoints, cleanKey)
        if (urls.isEmpty()) return GenerateContentAttempt(null, "호출 가능한 Gemini 엔드포인트가 없습니다.")
        val mediaType = "application/json; charset=utf-8".toMediaType()

        var bestError: String? = null
        var bestErrorPriority = -1
        var sawAnyRateLimit = false
        var bestRetryAfterMs = 0L
        var sawDailyQuota = false
        val endpointLogs = mutableListOf<String>()

        fun recordError(url: String, code: Int?, message: String) {
            val shortHostModel = url.substringAfter("://").substringBefore("?")
            endpointLogs.add("$shortHostModel -> $message")
            val isGenLangHost = url.contains("generativelanguage.googleapis.com")
            if (code == 429) sawAnyRateLimit = true
            // generativelanguage의 429/400/403이 aiplatform의 부수적 403(Agent Platform 비활성)에 덮이지 않도록 우선순위 부여
            val priority = when {
                isGenLangHost && code == 429 -> 6
                isGenLangHost && code != null && code != 404 -> 5
                isGenLangHost -> 3
                code != null && code != 404 -> 2
                else -> 1
            }
            if (priority >= bestErrorPriority) {
                bestErrorPriority = priority
                bestError = message
            }
        }

        repeat(2) { attempt ->
            var sawRetryableShortDelay = false
            var shortRetryWaitMs = 3_000L
            for (url in urls) {
                try {
                    val request = Request.Builder()
                        .url(url)
                        .header("x-goog-api-key", cleanKey)
                        .post(bodyJson.toRequestBody(mediaType))
                        .build()
                    client.newCall(request).execute().use { resp ->
                        val raw = runCatching { resp.body?.string() }.getOrNull()
                        if (resp.code == 429) {
                            val hint = parseRateLimitHint(resp.header("Retry-After"), raw)
                            if (hint.isDailyQuota) sawDailyQuota = true
                            if (bestRetryAfterMs == 0L || hint.waitMs < bestRetryAfterMs) {
                                bestRetryAfterMs = hint.waitMs
                            }
                            if (!hint.isDailyQuota && hint.waitMs <= 12_000L) {
                                sawRetryableShortDelay = true
                                shortRetryWaitMs = minOf(shortRetryWaitMs, hint.waitMs).coerceAtLeast(2_000L)
                            }
                            recordError(url, resp.code, parseGeminiApiError(resp.code, raw))
                            return@use
                        }
                        if (resp.code == 503) {
                            sawRetryableShortDelay = true
                            recordError(url, resp.code, parseGeminiApiError(resp.code, raw))
                            return@use
                        }
                        if (!resp.isSuccessful) {
                            recordError(url, resp.code, parseGeminiApiError(resp.code, raw))
                            return@use
                        }
                        val extracted = raw?.let { extractGeminiText(it) }
                        if (!extracted.isNullOrBlank()) {
                            return GenerateContentAttempt(extracted)
                        }
                        recordError(url, resp.code, "AI 응답 텍스트가 비어 있습니다.")
                    }
                } catch (t: Throwable) {
                    recordError(url, null, describeNetworkOrIoException(t))
                }
            }
            if (!sawRetryableShortDelay || attempt >= 1) {
                val finalErr = bestError ?: "AI 서버 응답을 받지 못했습니다."
                val resolvedWaitMs = if (sawAnyRateLimit) {
                    bestRetryAfterMs.takeIf { it > 0L } ?: DEFAULT_RPM_COOLDOWN_MS
                } else {
                    0L
                }
                AppLogger.error(
                    category = "Gemini",
                    message = finalErr,
                    detail = endpointLogs.joinToString("\n"),
                )
                return GenerateContentAttempt(
                    text = null,
                    errorMessage = finalErr,
                    isRateLimited = sawAnyRateLimit,
                    retryAfterMs = resolvedWaitMs,
                    isDailyQuota = sawDailyQuota,
                )
            }
            runCatching { Thread.sleep(shortRetryWaitMs) }
        }
        val fallbackErr = bestError ?: "AI 서버 응답을 받지 못했습니다."
        val fallbackWaitMs = if (sawAnyRateLimit) {
            bestRetryAfterMs.takeIf { it > 0L } ?: DEFAULT_RPM_COOLDOWN_MS
        } else {
            0L
        }
        AppLogger.error(
            category = "Gemini",
            message = fallbackErr,
            detail = endpointLogs.joinToString("\n"),
        )
        return GenerateContentAttempt(
            text = null,
            errorMessage = fallbackErr,
            isRateLimited = sawAnyRateLimit,
            retryAfterMs = fallbackWaitMs,
            isDailyQuota = sawDailyQuota,
        )
    }

    private fun extractGeminiText(responseBody: String): String? {
        return runCatching {
            val root = json.parseToJsonElement(responseBody).jsonObject
            val candidates = root["candidates"] as? JsonArray ?: return null
            val first = candidates.firstOrNull() as? JsonObject ?: return null
            val content = first["content"] as? JsonObject ?: return null
            val parts = content["parts"] as? JsonArray ?: return null
            parts.mapNotNull { part ->
                (part as? JsonObject)?.get("text")?.jsonPrimitive?.content
            }.joinToString("\n").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun encodeResizedJpeg(context: Context, uri: Uri, maxDim: Int): ByteArray? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null

            var sampleSize = 1
            while (srcW / sampleSize > maxDim * 2 || srcH / sampleSize > maxDim * 2) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: return@runCatching null

            val ratio = minOf(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height, 1f)
            val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
            val finalBmp = if (ratio < 1f) {
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val out = ByteArrayOutputStream()
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            finalBmp.recycle()
            out.toByteArray()
        }.getOrNull()
    }
}

internal fun resolveGeminiEndpoints(apiKey: String): List<String> {
    val cleanKey = apiKey.trim()
    if (cleanKey.isEmpty()) return emptyList()
    val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
    return listOf(
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$encodedKey",
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-hydrogen:generateContent?key=$encodedKey",
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8:generateContent?key=$encodedKey",
        "https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.5-flash-lite:generateContent?key=$encodedKey",
        "https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.8:generateContent?key=$encodedKey",
    )
}

/**
 * API 키 유형에 따라 실제 호출 가능한 엔드포인트 목록을 정제한다.
 * - AIza* (Google AI Studio): Agent Platform(aiplatform) 403 오류를 피하기 위해 generativelanguage만 사용
 * - AQ.* (최신 Google AI Studio / Express 키): generativelanguage를 먼저 시도한 뒤 필요 시 aiplatform으로 폴백
 */
internal fun selectEndpointsForApiKey(endpoints: List<String>, rawApiKey: String): List<String> {
    val cleanKey = rawApiKey.trim()
    if (endpoints.isEmpty() || cleanKey.isEmpty()) return endpoints
    return when {
        cleanKey.startsWith("AIza") -> endpoints
            .filter { it.contains("generativelanguage.googleapis.com") }
            .ifEmpty { endpoints }
        else -> endpoints
    }
}

internal fun buildRecordsContext(records: List<DayRecord>, maxDays: Int = 40): String {
    return records.take(maxDays).joinToString("\n\n") { rec ->
        buildString {
            append("[${DateUtils.formatKoreanDate(rec.dateKey)} / ${rec.dateKey}]")
            if (rec.totalMoveMeters > 0) {
                append(" 이동약 ${DateUtils.formatDistanceKorean(rec.totalMoveMeters)}")
            }
            if (rec.totalPaymentWon > 0L) {
                append(" 결제합계 ${SmsSpamFilter.formatWon(rec.totalPaymentWon)}")
            }
            if (rec.places.isNotEmpty()) {
                append("\n장소: ")
                append(
                    rec.places.joinToString(" -> ") { p ->
                        val stay = if (p.durationMinutes > 0) "(${DateUtils.formatStayMinutes(p.durationMinutes)})" else ""
                        val cityTag = if (p.cityName.isNotBlank()) "${p.cityName} " else ""
                        val catTag = if (p.category != PlaceCategory.GENERAL) "[${p.category.label}]" else ""
                        val poiTag = if (p.nearbyPoi.isNotBlank() && p.nearbyPoi != p.placeName) "(${p.nearbyPoi})" else ""
                        "${DateUtils.formatTimeHm(p.startMs)} $cityTag${p.placeName}$poiTag$catTag$stay"
                    }
                )
            }
            if (rec.photos.isNotEmpty()) {
                val photoSummary = rec.photos.take(8).joinToString(", ") { ph ->
                    val tags = listOf(
                        DateUtils.formatTimeHm(ph.dateTakenMs),
                        ph.placeLabel,
                        ph.aiCaption,
                    ).filter { it.isNotBlank() }.joinToString(" ")
                    "[$tags]"
                }
                append("\n사진(${rec.photos.size}장): $photoSummary")
            }
            if (rec.activities.isNotEmpty()) {
                append("\n활동:")
                // 통화 요약이나 결제가 있는 중요 활동이 많을 때도 잘리지 않도록 우선 선별 후 시간순 정렬
                val selectedActivities = if (rec.activities.size <= 24) {
                    rec.activities
                } else {
                    val important = rec.activities.filter {
                        it.aiCallSummary.isNotBlank() ||
                            it.type == ActivityType.CALL ||
                            it.type == ActivityType.PAYMENT
                    }
                    val others = rec.activities.filterNot { it in important }
                    (important + others).take(24).sortedBy { it.timestampMs }
                }
                selectedActivities.forEach { act ->
                    val label = if (act.type == ActivityType.SNS) act.snsPlatform.displayName else act.type.label
                    append("\n- ${DateUtils.formatTimeHm(act.timestampMs)} [$label] ${act.title}: ${act.detail}")
                    if (act.aiCallSummary.isNotBlank()) {
                        append(" (통화요약: ${act.aiCallSummary.replace("\n", " / ")})")
                    }
                }
            }
            if (rec.quickNote.isNotBlank()) {
                append("\n메모: ${rec.quickNote}")
            }
        }
    }
}

internal fun parseSearchResponse(rawText: String): AiSearchResult? {
    val clean = rawText.trim()
    val start = clean.indexOf('{')
    val end = clean.lastIndexOf('}')
    if (start < 0 || end <= start) {
        return AiSearchResult(answer = clean, matchedDateKeys = emptyList())
    }
    return runCatching {
        val parser = Json { ignoreUnknownKeys = true }
        val obj = parser.parseToJsonElement(clean.substring(start, end + 1)).jsonObject
        val answer = obj["answer"]?.jsonPrimitive?.content?.trim().orEmpty()
        val keys = obj["dateKeys"]?.jsonArray?.mapNotNull { el ->
            el.jsonPrimitive.content.trim().takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }
        }.orEmpty()
        if (answer.isBlank()) null else AiSearchResult(answer = answer, matchedDateKeys = keys.distinct())
    }.getOrNull() ?: AiSearchResult(answer = clean, matchedDateKeys = emptyList())
}

internal fun parsePlaceClassificationResponse(rawText: String): Pair<PlaceCategory, String>? {
    val clean = rawText.trim()
    val start = clean.indexOf('{')
    val end = clean.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    return runCatching {
        val parser = Json { ignoreUnknownKeys = true }
        val obj = parser.parseToJsonElement(clean.substring(start, end + 1)).jsonObject
        val catCode = obj["category"]?.jsonPrimitive?.content?.trim().orEmpty().uppercase()
        val poi = obj["poi"]?.jsonPrimitive?.content?.trim().orEmpty()
        val cat = PlaceCategory.entries.firstOrNull { it.name == catCode } ?: PlaceCategory.GENERAL
        cat to poi
    }.getOrNull()
}

/**
 * 기기 ContentResolver가 비표준 MIME(audio/x-m4a, audio/mp4a-latm, application/octet-stream 등)을
 * 반환하더라도 파일 헤더 매직 바이트와 확장자를 검사해 Gemini API가 지원하는 표준 오디오 MIME으로 정규화한다.
 */
internal fun resolveGeminiAudioMimeType(
    rawMime: String?,
    uriOrName: String,
    headerBytes: ByteArray = ByteArray(0),
): String {
    if (headerBytes.size >= 12) {
        val ascii0to4 = String(headerBytes, 0, 4, Charsets.ISO_8859_1)
        val ascii4to8 = String(headerBytes, 4, 4, Charsets.ISO_8859_1)
        val ascii8to12 = String(headerBytes, 8, 4, Charsets.ISO_8859_1)
        when {
            ascii0to4 == "#!AM" -> return "audio/amr"
            ascii4to8 == "ftyp" -> {
                return if (ascii8to12.startsWith("3gp", ignoreCase = true)) "audio/3gpp" else "audio/mp4"
            }
            ascii0to4 == "RIFF" && ascii8to12 == "WAVE" -> return "audio/wav"
            ascii0to4 == "OggS" -> return "audio/ogg"
            ascii0to4 == "fLaC" -> return "audio/flac"
            ascii0to4.startsWith("ID3") -> return "audio/mpeg"
            (headerBytes[0].toInt() and 0xFF) == 0xFF && ((headerBytes[1].toInt() and 0xE0) == 0xE0) -> {
                // ADTS AAC 또는 MP3 프레임 헤더 구분 (layer bits == 00 이면 ADTS AAC)
                val layerBits = (headerBytes[1].toInt() shr 1) and 0x03
                return if (layerBits == 0) "audio/aac" else "audio/mpeg"
            }
        }
    }

    val lowerRef = uriOrName.substringBefore('?').lowercase()
    val ext = lowerRef.substringAfterLast('.', "")
    when (ext) {
        "m4a", "mp4" -> return "audio/mp4"
        "amr", "awb" -> return "audio/amr"
        "3gp", "3ga", "3gpp" -> return "audio/3gpp"
        "mp3" -> return "audio/mpeg"
        "aac" -> return "audio/aac"
        "wav" -> return "audio/wav"
        "ogg", "oga", "opus" -> return "audio/ogg"
        "flac" -> return "audio/flac"
    }

    val cleanMime = rawMime?.trim()?.lowercase().orEmpty()
    return when {
        cleanMime in setOf("audio/x-m4a", "audio/m4a", "audio/mp4a-latm", "audio/mp4", "video/mp4") -> "audio/mp4"
        cleanMime in setOf("audio/amr", "audio/amr-wb") -> "audio/amr"
        cleanMime in setOf("audio/3gpp", "audio/3gp", "audio/3ga", "video/3gpp") -> "audio/3gpp"
        cleanMime in setOf("audio/mpeg", "audio/mp3", "audio/x-mp3") -> "audio/mpeg"
        cleanMime in setOf("audio/aac", "audio/x-aac", "audio/aacp") -> "audio/aac"
        cleanMime in setOf("audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave") -> "audio/wav"
        cleanMime in setOf("audio/ogg", "audio/opus", "application/ogg") -> "audio/ogg"
        cleanMime in setOf("audio/flac", "audio/x-flac") -> "audio/flac"
        cleanMime.startsWith("audio/") -> cleanMime
        else -> "audio/mp4"
    }
}

internal const val AUDIO_INLINE_MAX_BYTES = 12L * 1024 * 1024
internal const val AUDIO_FILES_API_MAX_BYTES = 500L * 1024 * 1024

internal data class UploadedGeminiFileInfo(
    val name: String,
    val uri: String,
    val mimeType: String,
    val state: String,
)

internal fun normalizeGeminiFileName(rawName: String): String? {
    val trimmed = rawName.trim().trimStart('/')
    if (trimmed.isEmpty()) return null
    return if (trimmed.startsWith("files/")) trimmed else "files/$trimmed"
}

internal fun parseUploadedFileInfo(rawJson: String): UploadedGeminiFileInfo? {
    return runCatching {
        val root = Json.parseToJsonElement(rawJson).jsonObject
        val fileObj = root["file"]?.jsonObject ?: root
        val name = fileObj["name"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty().trim()
        val uri = fileObj["uri"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty().trim()
        val mimeType = fileObj["mimeType"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty().trim()
        val state = fileObj["state"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty().trim().uppercase()
        if (name.isEmpty() || uri.isEmpty()) return@runCatching null
        UploadedGeminiFileInfo(
            name = name,
            uri = uri,
            mimeType = mimeType,
            state = state,
        )
    }.getOrNull()
}

/**
 * 통화 녹음 파일 크기에 따라 inlineData(Base64) 또는 fileData(Files API URI) 파트를 선택해 요청 본문을 생성한다.
 */
internal fun buildAudioSummaryRequestBody(
    prompt: String,
    mimeType: String,
    base64Data: String? = null,
    fileUri: String? = null,
): String {
    return buildJsonObject {
        put("contents", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", prompt) })
                    if (!fileUri.isNullOrBlank()) {
                        add(buildJsonObject {
                            put("fileData", buildJsonObject {
                                put("mimeType", mimeType)
                                put("fileUri", fileUri)
                            })
                        })
                    } else if (!base64Data.isNullOrBlank()) {
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", mimeType)
                                put("data", base64Data)
                            })
                        })
                    }
                })
            })
        })
        put("generationConfig", buildJsonObject {
            put("temperature", 0.2)
        })
    }.toString()
}

internal const val DEFAULT_RPM_COOLDOWN_MS = 65_000L

internal data class RateLimitHint(
    val waitMs: Long,
    val isDailyQuota: Boolean,
)

private val REGEX_RETRY_IN_SECONDS = Regex("retry\\s+in\\s+(\\d+(?:\\.\\d+)?)s", RegexOption.IGNORE_CASE)
private val REGEX_RETRY_DELAY_SECONDS = Regex("\"retryDelay\"\\s*:\\s*\"(\\d+(?:\\.\\d+)?)s\"", RegexOption.IGNORE_CASE)

/**
 * Gemini 429 응답의 Retry-After 헤더 또는 에러 본문에서 대기 시간(기본 65초)과 일일 한도 초과 여부를 판별한다.
 */
internal fun parseRateLimitHint(retryAfterHeader: String?, rawErrorBody: String?): RateLimitHint {
    val body = rawErrorBody.orEmpty()
    val isDaily = listOf(
        "PerDay",
        "per day",
        "RequestsPerDay",
        "daily",
    ).any { body.contains(it, ignoreCase = true) }

    val headerSec = retryAfterHeader?.trim()?.toDoubleOrNull()
    val bodyRetrySec = REGEX_RETRY_IN_SECONDS.find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        ?: REGEX_RETRY_DELAY_SECONDS.find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

    val sec = bodyRetrySec ?: headerSec
    val waitMs = if (sec != null && sec > 0.0) {
        // 안내된 대기 시간 + 2초 안전 버퍼
        ((sec * 1000.0).toLong() + 2_000L).coerceIn(5_000L, 90_000L)
    } else {
        DEFAULT_RPM_COOLDOWN_MS
    }
    return RateLimitHint(waitMs = waitMs, isDailyQuota = isDaily)
}

internal fun parseGeminiApiError(httpCode: Int, rawBody: String?): String {
    val parsedMsg = rawBody?.let { raw ->
        runCatching {
            val root = Json.parseToJsonElement(raw).jsonObject
            val err = root["error"]?.jsonObject ?: root
            val status = err["status"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty().trim()
            val message = err["message"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty().trim()
            when {
                status.isNotEmpty() && message.isNotEmpty() -> "$status: ${message.take(120)}"
                message.isNotEmpty() -> message.take(120)
                else -> ""
            }
        }.getOrNull().orEmpty()
    }.orEmpty()
    return if (parsedMsg.isNotEmpty()) "HTTP $httpCode ($parsedMsg)" else "HTTP $httpCode"
}

internal fun describeNetworkOrIoException(error: Throwable): String {
    return when (error) {
        is SocketTimeoutException -> "요청 시간 초과(timeout)"
        is UnknownHostException -> "네트워크 DNS/연결 불가"
        is SecurityException -> "파일 접근 권한 거부"
        is FileNotFoundException -> "파일을 찾을 수 없음"
        else -> error.message?.take(100)?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
    }
}
