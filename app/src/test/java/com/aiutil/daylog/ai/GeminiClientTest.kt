package com.aiutil.daylog.ai

import com.aiutil.daylog.model.ActivityItem
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.DayPhoto
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.model.PlaceSource
import com.aiutil.daylog.model.PlaceVisit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiClientTest {

    @Test
    fun `신규 키 대응 엔드포인트 우선순위가 최신 모델을 먼저 호출한다`() {
        val endpoints = resolveGeminiEndpoints("AQ.test_key_123")
        assertTrue(endpoints.size >= 3)
        assertTrue(endpoints[0].contains("gemini-3.5-flash-lite"))
        assertTrue(endpoints[1].contains("gemini-4-hydrogen"))
    }

    @Test
    fun `AI 자연어 검색 JSON 응답에서 답변과 날짜 키를 정확히 파싱한다`() {
        val raw = """
            ```json
            {"answer": "지난주 화요일(2026-11-10)에 판교역에 머물렀습니다.", "dateKeys": ["2026-11-10", "invalid", "2026-11-10"]}
            ```
        """.trimIndent()
        val parsed = parseSearchResponse(raw)
        assertNotNull(parsed)
        assertEquals("지난주 화요일(2026-11-10)에 판교역에 머물렀습니다.", parsed!!.answer)
        assertEquals(listOf("2026-11-10"), parsed.matchedDateKeys)
    }

    @Test
    fun `기록 컨텍스트 생성 시 장소와 사진 분석 캡션 및 활동이 모두 포함된다`() {
        val ts = 1_794_880_000_000L
        val record = DayRecord(
            dateKey = "2026-11-17",
            places = listOf(
                PlaceVisit(
                    id = "p1",
                    dateKey = "2026-11-17",
                    startMs = ts,
                    endMs = ts + 3600_000L,
                    latitude = 37.4,
                    longitude = 127.1,
                    placeName = "판교역",
                    source = PlaceSource.GPS_TRACKER,
                ),
            ),
            photos = listOf(
                DayPhoto(
                    uri = "content://media/1",
                    displayName = "1.jpg",
                    folderName = "Camera",
                    dateTakenMs = ts + 600_000L,
                    placeLabel = "판교역",
                    aiCaption = "스타벅스 영수증 4,500원",
                ),
            ),
            activities = listOf(
                ActivityItem(
                    id = "a1",
                    dateKey = "2026-11-17",
                    timestampMs = ts + 1200_000L,
                    type = ActivityType.CALL,
                    title = "김팀장",
                    detail = "발신 · 3분",
                ),
            ),
        )

        val ctx = buildRecordsContext(listOf(record))
        assertTrue(ctx.contains("판교역"))
        assertTrue(ctx.contains("스타벅스 영수증 4,500원"))
        assertTrue(ctx.contains("김팀장"))
    }

    @Test
    fun `ixio 및 T전화 오디오 파일의 비표준 MIME과 매직 바이트를 Gemini 지원 MIME으로 정규화한다`() {
        assertEquals(
            "audio/mp4",
            resolveGeminiAudioMimeType("audio/x-m4a", "content://media/external/audio/media/10"),
        )
        assertEquals(
            "audio/amr",
            resolveGeminiAudioMimeType("application/octet-stream", "file:///storage/emulated/0/Recordings/TPhoneCallRecords/a.amr"),
        )
        val amrHeader = "#!AMR\n000000".toByteArray(Charsets.ISO_8859_1)
        assertEquals(
            "audio/amr",
            resolveGeminiAudioMimeType(null, "content://media/external/file/99", amrHeader),
        )
        val m4aHeader = byteArrayOf(
            0, 0, 0, 24,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'M'.code.toByte(), '4'.code.toByte(), 'A'.code.toByte(), ' '.code.toByte(),
        )
        assertEquals(
            "audio/mp4",
            resolveGeminiAudioMimeType("application/octet-stream", "content://media/external/audio/media/55", m4aHeader),
        )
    }

    @Test
    fun `Gemini Files API 업로드 응답과 상태 조회 JSON을 정확히 파싱한다`() {
        val uploadResp = """
            {
              "file": {
                "name": "files/abc123xyz",
                "displayName": "김팀장",
                "mimeType": "audio/mp4",
                "state": "PROCESSING",
                "uri": "https://generativelanguage.googleapis.com/v1beta/files/abc123xyz"
              }
            }
        """.trimIndent()
        val uploaded = parseUploadedFileInfo(uploadResp)
        assertNotNull(uploaded)
        assertEquals("files/abc123xyz", uploaded!!.name)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/files/abc123xyz", uploaded.uri)
        assertEquals("audio/mp4", uploaded.mimeType)
        assertEquals("PROCESSING", uploaded.state)

        val statusResp = """
            {
              "name": "files/abc123xyz",
              "mimeType": "audio/mp4",
              "state": "active",
              "uri": "https://generativelanguage.googleapis.com/v1beta/files/abc123xyz"
            }
        """.trimIndent()
        val polled = parseUploadedFileInfo(statusResp)
        assertNotNull(polled)
        assertEquals("ACTIVE", polled!!.state)
        assertEquals("files/abc123xyz", normalizeGeminiFileName("/files/abc123xyz"))
        assertEquals("files/abc123xyz", normalizeGeminiFileName("abc123xyz"))
        assertNull(parseUploadedFileInfo("{}"))
    }

    @Test
    fun `오디오 요약 요청 본문이 파일 크기에 따라 inlineData와 fileData를 구분해 생성한다`() {
        val inlineBody = buildAudioSummaryRequestBody(
            prompt = "요약해줘",
            mimeType = "audio/mp4",
            base64Data = "AQID",
        )
        assertTrue(inlineBody.contains("\"inlineData\""))
        assertTrue(inlineBody.contains("\"data\":\"AQID\""))
        assertFalse(inlineBody.contains("\"fileData\""))

        val fileDataBody = buildAudioSummaryRequestBody(
            prompt = "요약해줘",
            mimeType = "audio/mp4",
            fileUri = "https://generativelanguage.googleapis.com/v1beta/files/abc123xyz",
        )
        assertTrue(fileDataBody.contains("\"fileData\""))
        assertTrue(fileDataBody.contains("\"fileUri\":\"https://generativelanguage.googleapis.com/v1beta/files/abc123xyz\""))
        assertFalse(fileDataBody.contains("\"inlineData\""))
        assertEquals(12L * 1024 * 1024, AUDIO_INLINE_MAX_BYTES)
        assertEquals(500L * 1024 * 1024, AUDIO_FILES_API_MAX_BYTES)
    }

    @Test
    fun `Gemini API 오류 본문과 예외를 사용자 안내용 문자열로 정확히 파싱한다`() {
        val errJson = """
            {
              "error": {
                "code": 403,
                "message": "API key not valid. Please pass a valid API key.",
                "status": "PERMISSION_DENIED"
              }
            }
        """.trimIndent()
        val parsed = parseGeminiApiError(403, errJson)
        assertTrue(parsed.contains("HTTP 403"))
        assertTrue(parsed.contains("PERMISSION_DENIED"))
        assertTrue(parsed.contains("API key not valid"))

        assertEquals("HTTP 500", parseGeminiApiError(500, "not-json"))
        assertEquals(
            "파일 접근 권한 거부",
            describeNetworkOrIoException(SecurityException("denied")),
        )
        assertEquals(
            "요청 시간 초과(timeout)",
            describeNetworkOrIoException(java.net.SocketTimeoutException("timeout")),
        )
        val endpoints = resolveGeminiEndpoints("AQ.test_key_123")
        assertTrue(endpoints.any { it.contains("generativelanguage.googleapis.com") && it.contains("gemini-3.8") })
        assertTrue(endpoints.any { it.contains("aiplatform.googleapis.com") && it.contains("gemini-3.8") })
    }

    @Test
    fun `API 키 유형에 따라 Agent Platform 불필요 호출을 방지하고 올바른 엔드포인트를 선택한다`() {
        val rawAiZa = resolveGeminiEndpoints("AIzaSyTestKey123")
        val selectedForAiZa = selectEndpointsForApiKey(rawAiZa, "AIzaSyTestKey123")
        assertTrue(selectedForAiZa.isNotEmpty())
        assertTrue(selectedForAiZa.all { it.contains("generativelanguage.googleapis.com") })
        assertFalse(selectedForAiZa.any { it.contains("aiplatform.googleapis.com") })

        val rawAq = resolveGeminiEndpoints("AQ.AbCdEf123")
        val selectedForAq = selectEndpointsForApiKey(rawAq, "AQ.AbCdEf123")
        assertTrue(selectedForAq.first().contains("generativelanguage.googleapis.com"))
    }

    @Test
    fun `429 응답에서 Retry-After와 일일 한도 초과 여부를 정확히 파싱하고 기본 65초를 적용한다`() {
        val minuteBody = """
            {
              "error": {
                "code": 429,
                "message": "Quota exceeded for RequestsPerMinute. Please retry in 42.5s."
              }
            }
        """.trimIndent()
        val minuteHint = parseRateLimitHint(null, minuteBody)
        assertFalse(minuteHint.isDailyQuota)
        assertEquals(44_500L, minuteHint.waitMs)

        val headerHint = parseRateLimitHint("60", null)
        assertFalse(headerHint.isDailyQuota)
        assertEquals(62_000L, headerHint.waitMs)

        val defaultHint = parseRateLimitHint(null, """{"error":{"message":"RESOURCE_EXHAUSTED"}}""")
        assertFalse(defaultHint.isDailyQuota)
        assertEquals(DEFAULT_RPM_COOLDOWN_MS, defaultHint.waitMs)

        val dailyBody = """
            {
              "error": {
                "message": "Quota exceeded for GenerateRequestsPerDayPerProjectPerModel"
              }
            }
        """.trimIndent()
        val dailyHint = parseRateLimitHint(null, dailyBody)
        assertTrue(dailyHint.isDailyQuota)
    }
}
