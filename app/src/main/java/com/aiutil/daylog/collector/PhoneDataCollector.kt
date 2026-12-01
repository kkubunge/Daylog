package com.aiutil.daylog.collector

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Telephony
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.aiutil.daylog.data.LocationVisitStore
import com.aiutil.daylog.data.SnsCaptureStore
import com.aiutil.daylog.location.GeoUtils
import com.aiutil.daylog.location.GeocodingHelper
import com.aiutil.daylog.location.PlaceVisitEngine
import com.aiutil.daylog.model.ActivityItem
import com.aiutil.daylog.model.ActivityType
import com.aiutil.daylog.model.DayPhoto
import com.aiutil.daylog.model.DayRecord
import com.aiutil.daylog.model.DaylogSettings
import com.aiutil.daylog.model.PlaceCategory
import com.aiutil.daylog.model.PlaceVisit
import com.aiutil.daylog.util.DateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

/**
 * 선택한 날짜(또는 기간)의 사진(+EXIF GPS), 통화, 문자, SNS, GPS 체류 장소를
 * 폰 데이터베이스에서 조회해 일자별 DayRecord로 통합한다.
 */
class PhoneDataCollector(
    private val context: Context,
    private val snsCaptureStore: SnsCaptureStore,
    private val locationVisitStore: LocationVisitStore,
    private val geocoder: GeocodingHelper,
) {

    private val recordingCacheLock = Any()
    private var cachedRecordings: List<AudioRecordingInfo> = emptyList()
    private var cachedRecordingAtMs: Long = 0L
    private var cachedRecordingTreeUri: String = ""

    fun hasPhotoPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasMediaLocationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasCallLogPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasCalendarPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun hasAudioPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * 특정 일자의 모든 폰 데이터(사진·EXIF GPS·통화·문자·SNS·이동/체류 장소)를 조회해 통합한다.
     */
    suspend fun collectDate(
        dateKey: String,
        currentRecord: DayRecord?,
        settings: DaylogSettings,
    ): DayRecord = withContext(Dispatchers.IO) {
        collectBatch(
            dateKeys = listOf(dateKey),
            existingMap = currentRecord?.let { mapOf(dateKey to it) } ?: emptyMap(),
            settings = settings,
        ).firstOrNull() ?: (currentRecord ?: DayRecord(dateKey = dateKey, updatedAtMs = System.currentTimeMillis()))
    }

    /**
     * 여러 날짜의 데이터를 한 번의 MediaStore/CallLog/SMS 쿼리로 고속 조회한다.
     */
    suspend fun collectBatch(
        dateKeys: List<String>,
        existingMap: Map<String, DayRecord>,
        settings: DaylogSettings,
    ): List<DayRecord> = withContext(Dispatchers.IO) {
        if (dateKeys.isEmpty()) return@withContext emptyList()
        val targetSet = dateKeys.toSet()
        val minKey = dateKeys.minOrNull() ?: return@withContext emptyList()
        val maxKey = dateKeys.maxOrNull() ?: return@withContext emptyList()
        val startMs = DateUtils.dayRangeMs(minKey).first
        val endMs = DateUtils.dayRangeMs(maxKey).second

        val contactCache = mutableMapOf<String, String>()
        val aliases = locationVisitStore.aliases.value
        val existingPhotosByUri = buildMap {
            targetSet.forEach { key ->
                existingMap[key]?.photos.orEmpty().forEach { ph ->
                    put(ph.uri, ph)
                }
            }
        }
        val existingCallAudioById = buildMap {
            targetSet.forEach { key ->
                existingMap[key]?.activities.orEmpty().forEach { act ->
                    if (act.type == ActivityType.CALL && act.audioUri.isNotBlank()) {
                        put(act.id, act)
                    }
                }
            }
        }

        val photosMap = if (settings.collectPhotos && hasPhotoPermission()) {
            queryPhotos(
                startMs = startMs,
                endMs = endMs,
                targetKeys = targetSet,
                excludeScreenshots = settings.excludeScreenshots,
                extractGps = settings.extractPhotoGps,
                maxExifReads = (targetSet.size * 12).coerceIn(40, 240),
                aliases = aliases,
                existingPhotosByUri = existingPhotosByUri,
            )
        } else {
            emptyMap()
        }

        val callsMap = if (settings.collectCalls && hasCallLogPermission()) {
            queryCallLogsOptimized(
                startMs = startMs,
                endMs = endMs,
                targetKeys = targetSet,
                contactCache = contactCache,
                settings = settings,
                existingCallById = existingCallAudioById,
            )
        } else {
            emptyMap()
        }

        val smsMap = if ((settings.collectSms || settings.collectPayments) && hasSmsPermission()) {
            querySmsLogs(
                startMs = startMs,
                endMs = endMs,
                targetKeys = targetSet,
                collectSms = settings.collectSms,
                collectPayments = settings.collectPayments,
                filterSpam = settings.filterSpamSms,
                contactCache = contactCache,
            )
        } else {
            emptyMap()
        }

        val mmsMap = if ((settings.collectSms || settings.collectPayments) && hasSmsPermission()) {
            queryMmsLogs(
                startMs = startMs,
                endMs = endMs,
                targetKeys = targetSet,
                collectSms = settings.collectSms,
                collectPayments = settings.collectPayments,
                filterSpam = settings.filterSpamSms,
                contactCache = contactCache,
            )
        } else {
            emptyMap()
        }

        val rcsMap = if ((settings.collectSms || settings.collectPayments) && hasSmsPermission()) {
            queryRcsLogs(
                startMs = startMs,
                endMs = endMs,
                targetKeys = targetSet,
                collectSms = settings.collectSms,
                collectPayments = settings.collectPayments,
                filterSpam = settings.filterSpamSms,
                contactCache = contactCache,
            )
        } else {
            emptyMap()
        }

        val notifMap = if (settings.collectSns || settings.collectPayments) {
            snsCaptureStore.itemsByDateRange(targetSet).mapValues { (_, list) ->
                list.filter { item ->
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
            }
        } else {
            emptyMap()
        }

        val shouldSyncCalendar = settings.collectCalendar && hasCalendarPermission()
        val calendarMap = if (shouldSyncCalendar) {
            queryGoogleCalendarEvents(startMs, endMs, targetSet)
        } else {
            emptyMap()
        }

        val gpsMap = locationVisitStore.visitsByDateRange(targetSet)

        dateKeys.map { key ->
            val current = existingMap[key]
            val prevCaptions = current?.photos.orEmpty().associate { it.uri to it.aiCaption }
            val rawPhotos = photosMap[key] ?: current?.photos.orEmpty()
            val photos = rawPhotos.map { ph ->
                val savedCaption = prevCaptions[ph.uri].orEmpty()
                if (ph.aiCaption.isBlank() && savedCaption.isNotBlank()) ph.copy(aiCaption = savedCaption) else ph
            }
            val prevCallSummaries = current?.activities.orEmpty()
                .filter { it.aiCallSummary.isNotBlank() }
                .associate { it.id to it.aiCallSummary }
            val prevCallAudioUris = current?.activities.orEmpty()
                .filter { it.type == ActivityType.CALL && it.audioUri.isNotBlank() }
                .associate { it.id to it.audioUri }
            val manualNotes = current?.activities.orEmpty().filter { act ->
                act.type == ActivityType.NOTE && (!shouldSyncCalendar || !act.id.startsWith("gcal_"))
            }
            val rawMergedActivities = (
                manualNotes +
                    calendarMap[key].orEmpty() +
                    callsMap[key].orEmpty() +
                    smsMap[key].orEmpty() +
                    mmsMap[key].orEmpty() +
                    rcsMap[key].orEmpty() +
                    notifMap[key].orEmpty()
                )
                .distinctBy { it.id }
                .map { act ->
                    val savedSummary = prevCallSummaries[act.id].orEmpty()
                    val savedAudio = if (settings.matchCallRecordings) prevCallAudioUris[act.id].orEmpty() else ""
                    val mergedAudio = act.audioUri.ifBlank { savedAudio }
                    val mergedDetail = if (act.type == ActivityType.CALL && mergedAudio.isNotBlank() && !act.detail.contains("녹음 있음")) {
                        "${act.detail} · 녹음 있음"
                    } else {
                        act.detail
                    }
                    act.copy(
                        detail = mergedDetail,
                        audioUri = mergedAudio,
                        aiCallSummary = act.aiCallSummary.ifBlank { savedSummary },
                    )
                }
                .sortedBy { it.timestampMs }
            val mergedActivities = deduplicatePaymentActivities(rawMergedActivities)

            val photoVisits = PlaceVisitEngine.buildPlacesFromPhotos(key, photos, aliases)
            val gpsVisits = gpsMap[key].orEmpty()
            val prevPlaces = current?.places.orEmpty()
            val mergedPlaces: List<PlaceVisit> = PlaceVisitEngine.mergeDayPlaces(
                gpsVisits = gpsVisits,
                photoVisits = photoVisits,
                aliases = aliases,
                nearbyActivities = mergedActivities,
            ).map { visit ->
                val matchedPrev = prevPlaces.firstOrNull { prev ->
                    prev.id == visit.id || GeoUtils.distanceMeters(
                        prev.latitude, prev.longitude, visit.latitude, visit.longitude
                    ) <= 120.0
                }
                when {
                    matchedPrev != null && matchedPrev.isManualOverride -> visit.copy(
                        placeName = matchedPrev.placeName,
                        nearbyPoi = matchedPrev.nearbyPoi,
                        category = matchedPrev.category,
                        isManualOverride = true,
                    )
                    visit.nearbyPoi.isNotBlank() -> visit
                    else -> {
                        val matchedAlias = PlaceVisitEngine.resolveAlias(visit.latitude, visit.longitude, aliases)
                        if (matchedAlias != null) {
                            visit
                        } else if (matchedPrev != null && matchedPrev.nearbyPoi.isNotBlank()) {
                            // 심야·장시간 체류에서 이미 상가 오탐으로 억제된 경우가 아닐 때만 이전 AI 추정치 보존
                            val classifiedCheck = com.aiutil.daylog.location.PlaceClassifier.classify(
                                placeName = visit.placeName,
                                address = visit.address,
                                nearbyPoi = matchedPrev.nearbyPoi,
                                startMs = visit.startMs,
                                endMs = visit.endMs,
                                nearbyActivities = mergedActivities,
                            )
                            visit.copy(
                                nearbyPoi = classifiedCheck.nearbyPoi,
                                category = if (visit.category == PlaceCategory.GENERAL) classifiedCheck.category else visit.category,
                            )
                        } else {
                            visit
                        }
                    }
                }
            }

            DayRecord(
                dateKey = key,
                photos = photos.sortedBy { it.dateTakenMs },
                places = mergedPlaces,
                activities = mergedActivities,
                quickNote = current?.quickNote.orEmpty(),
                aiSummary = current?.aiSummary.orEmpty(),
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    /**
     * 수동 새로고침 시 해당 날짜의 저장된 GPS 방문지 중 수동 수정·별칭이 없는 항목을
     * 최신 역지오코딩 로직으로 재조회해 기존 잘못된 상호명(예: 먼 상가 오탐)을 정정한다.
     */
    suspend fun regeocodeGpsVisitsForDate(dateKey: String) = withContext(Dispatchers.IO) {
        val currentVisits = locationVisitStore.visitsForDate(dateKey)
        if (currentVisits.isEmpty()) return@withContext
        val aliases = locationVisitStore.aliases.value
        val updated = currentVisits.map { visit ->
            if (visit.isManualOverride) return@map visit
            val matchedAlias = PlaceVisitEngine.resolveAlias(visit.latitude, visit.longitude, aliases)
            if (matchedAlias != null) {
                val aliasCat = com.aiutil.daylog.location.PlaceClassifier.classifyByText(matchedAlias.name)
                return@map visit.copy(
                    placeName = matchedAlias.name,
                    nearbyPoi = "",
                    category = if (aliasCat != PlaceCategory.GENERAL) aliasCat else visit.category,
                )
            }
            val geo = geocoder.reverseGeocode(visit.latitude, visit.longitude)
            val classified = com.aiutil.daylog.location.PlaceClassifier.classify(
                placeName = geo.placeName,
                address = geo.address.ifBlank { visit.address },
                nearbyPoi = geo.nearbyPoi,
                osmCategoryHint = geo.osmCategoryHint,
                startMs = visit.startMs,
                endMs = visit.endMs,
            )
            val finalName = if (classified.nearbyPoi.isBlank() && geo.nearbyPoi.isNotBlank() && geo.placeName == geo.nearbyPoi) {
                PlaceVisitEngine.cleanAddressFallback(geo.address.ifBlank { visit.address }, geo.cityName.ifBlank { visit.cityName }, geo.placeName)
            } else {
                geo.placeName
            }
            visit.copy(
                cityName = geo.cityName.ifBlank { visit.cityName },
                placeName = finalName,
                nearbyPoi = classified.nearbyPoi,
                category = classified.category,
                address = geo.address.ifBlank { visit.address },
            )
        }
        locationVisitStore.replaceVisitsForDate(dateKey, updated)
    }

    private suspend fun queryPhotos(
        startMs: Long,
        endMs: Long,
        targetKeys: Set<String>,
        excludeScreenshots: Boolean,
        extractGps: Boolean,
        maxExifReads: Int = MAX_EXIF_READ_PER_SCAN,
        aliases: List<com.aiutil.daylog.model.SavedPlaceAlias> = emptyList(),
        existingPhotosByUri: Map<String, DayPhoto> = emptyMap(),
    ): Map<String, List<DayPhoto>> {
        val result = mutableMapOf<String, MutableList<DayPhoto>>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE,
        )

        val startSec = (startMs / 1000L) - 86_400L
        val endSec = (endMs / 1000L) + 86_400L
        val selection = "${MediaStore.Images.Media.DATE_MODIFIED} BETWEEN ? AND ?"
        val args = arrayOf(startSec.toString(), endSec.toString())
        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} ASC"

        val canReadExifLocation = extractGps && hasMediaLocationPermission()
        var exifAnalyzedCount = 0
        var lastGeoSpot: Triple<Double, Double, GeocodingHelper.GeoLabel>? = null

        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                sortOrder,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val bucketIdx = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val takenIdx = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                val modIdx = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                val widthIdx = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH)
                val heightIdx = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val dateTaken = if (takenIdx >= 0) cursor.getLong(takenIdx) else 0L
                    val dateModSec = if (modIdx >= 0) cursor.getLong(modIdx) else 0L
                    val effectiveMs = if (dateTaken > 0L) dateTaken else dateModSec * 1000L
                    if (effectiveMs !in startMs..endMs) continue

                    val dateKey = DateUtils.dateKeyFromMs(effectiveMs)
                    if (dateKey !in targetKeys) continue

                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else "photo.jpg"
                    val folderName = if (bucketIdx >= 0) cursor.getString(bucketIdx).orEmpty() else ""
                    val isShot = isScreenshotFile(folderName, displayName)
                    if (excludeScreenshots && isShot) continue

                    val width = if (widthIdx >= 0) cursor.getInt(widthIdx) else 0
                    val height = if (heightIdx >= 0) cursor.getInt(heightIdx) else 0
                    val sizeBytes = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L

                    val uri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id,
                    )
                    val uriStr = uri.toString()

                    // 이미 기존 기록에 좌표/위치 정보가 저장된 사진은 EXIF 오픈·네트워크 역지오코딩을 생략
                    val existing = existingPhotosByUri[uriStr]
                    if (existing != null && (existing.latitude == null || existing.placeLabel.isNotBlank())) {
                        result.getOrPut(dateKey) { mutableListOf() }.add(
                            existing.copy(
                                width = if (existing.width > 0) existing.width else width,
                                height = if (existing.height > 0) existing.height else height,
                                sizeBytes = if (existing.sizeBytes > 0L) existing.sizeBytes else sizeBytes,
                            )
                        )
                        continue
                    }

                    var lat: Double? = null
                    var lng: Double? = null
                    var cityName = ""
                    var placeLabel = ""
                    var nearbyPoi = ""
                    var osmCategoryHint = ""
                    var address = ""

                    if (canReadExifLocation && !isShot && exifAnalyzedCount < maxExifReads) {
                        val latLng = extractExifLatLong(uri)
                        exifAnalyzedCount++
                        if (latLng != null) {
                            lat = latLng.first
                            lng = latLng.second
                            val matchedAlias = PlaceVisitEngine.resolveAlias(lat, lng, aliases)
                            val prevSpot = lastGeoSpot
                            val geo = when {
                                // 등록된 별칭 반경이면 외부 POI 검색 없이 내장 주소만 조회
                                matchedAlias != null -> geocoder.reverseGeocode(lat, lng, useNetworkPoi = false)
                                // 직전 사진과 80m 이내 같은 장소면 외부 네트워크 재호출 없이 결과 재사용
                                prevSpot != null && GeoUtils.distanceMeters(prevSpot.first, prevSpot.second, lat, lng) <= 80.0 -> prevSpot.third
                                else -> geocoder.reverseGeocode(lat, lng, useNetworkPoi = true).also {
                                    lastGeoSpot = Triple(lat, lng, it)
                                }
                            }
                            cityName = geo.cityName
                            placeLabel = matchedAlias?.name ?: geo.placeName
                            nearbyPoi = if (matchedAlias != null) "" else geo.nearbyPoi
                            osmCategoryHint = if (matchedAlias != null) "" else geo.osmCategoryHint
                            address = geo.address
                        }
                    }

                    result.getOrPut(dateKey) { mutableListOf() }.add(
                        DayPhoto(
                            uri = uriStr,
                            displayName = displayName,
                            folderName = folderName,
                            dateTakenMs = effectiveMs,
                            width = width,
                            height = height,
                            sizeBytes = sizeBytes,
                            isScreenshot = isShot,
                            latitude = lat,
                            longitude = lng,
                            cityName = cityName,
                            placeLabel = placeLabel,
                            nearbyPoi = nearbyPoi,
                            osmCategoryHint = osmCategoryHint,
                            address = address,
                        )
                    )
                }
            }
        }
        return result
    }

    private fun extractExifLatLong(uri: Uri): Pair<Double, Double>? {
        return runCatching {
            val targetUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.setRequireOriginal(uri)
            } else {
                uri
            }
            context.contentResolver.openInputStream(targetUri)?.use { stream ->
                val exif = ExifInterface(stream)
                val latLong = exif.latLong ?: return@use null
                val lat = latLong[0]
                val lng = latLong[1]
                if (lat == 0.0 && lng == 0.0) null else lat to lng
            }
        }.getOrNull()
    }

    private data class RawCallLogRow(
        val activityId: String,
        val dateKey: String,
        val dateMs: Long,
        val durationSec: Long,
        val personName: String,
        val rawNumber: String,
        val typeLabel: String,
    )

    /**
     * 기기 내 통화 녹음 파일을 다중 경로(MediaStore.Audio, MediaStore.Files, Recordings/ixio,
     * Recordings/TPhoneCallRecords, Call 및 선택적 SAF 폴더)에서 통합 조회한다.
     * 파일 이동·백업 복원으로 수정 시각(DATE_MODIFIED)이 바뀌었더라도 파일명 속 타임스탬프로 과거 통화와 매칭한다.
     */
    private fun queryCallRecordings(
        startMs: Long,
        endMs: Long,
        settings: DaylogSettings,
    ): List<AudioRecordingInfo> {
        val now = System.currentTimeMillis()
        val fullIndex = synchronized(recordingCacheLock) {
            val isFresh = (now - cachedRecordingAtMs) <= RECORDING_CACHE_TTL_MS &&
                cachedRecordingTreeUri == settings.customRecordingTreeUri &&
                cachedRecordings.isNotEmpty()
            if (isFresh) {
                cachedRecordings
            } else {
                val list = mutableListOf<AudioRecordingInfo>()
                val seenPaths = mutableSetOf<String>()
                val seenNameSignatures = mutableSetOf<String>()
                val wideStart = 0L
                val wideEnd = now + 86_400_000L

                if (hasAudioPermission()) {
                    queryMediaStoreAudioRecordings(wideStart, wideEnd, seenPaths, seenNameSignatures, list)
                    queryMediaStoreFileRecordings(wideStart, wideEnd, seenPaths, seenNameSignatures, list)
                    scanStandardRecordingDirectories(wideStart, wideEnd, seenPaths, seenNameSignatures, list)
                }
                if (settings.customRecordingTreeUri.isNotBlank()) {
                    scanCustomSafRecordingTree(
                        treeUriStr = settings.customRecordingTreeUri,
                        startMs = wideStart,
                        endMs = wideEnd,
                        seenNameSignatures = seenNameSignatures,
                        out = list,
                    )
                }
                cachedRecordings = list
                cachedRecordingAtMs = now
                cachedRecordingTreeUri = settings.customRecordingTreeUri
                list
            }
        }
        return fullIndex.filter { rec -> isRecordingInTimeWindow(rec, startMs, endMs) }
    }

    private fun queryMediaStoreAudioRecordings(
        startMs: Long,
        endMs: Long,
        seenPaths: MutableSet<String>,
        seenNameSignatures: MutableSet<String>,
        out: MutableList<AudioRecordingInfo>,
    ) {
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            add(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATA)
            add(MediaStore.Audio.Media.DATE_MODIFIED)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.DURATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
            }
        }.toTypedArray()

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val bucketIdx = cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val modIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val addIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val durIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else {
                    -1
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    if (name.isBlank()) continue
                    val bucket = if (bucketIdx >= 0) cursor.getString(bucketIdx).orEmpty() else ""
                    val dataPath = if (dataIdx >= 0) cursor.getString(dataIdx).orEmpty() else ""
                    val relPath = if (relIdx >= 0) cursor.getString(relIdx).orEmpty() else ""
                    val folderPath = buildFolderContext(relPath, bucket, dataPath)

                    val priority = classifyRecordingSource(
                        folderPath = folderPath,
                        displayName = name,
                        requireAudioExtension = false,
                    )
                    if (priority <= 0) continue

                    val modMs = (if (modIdx >= 0) cursor.getLong(modIdx) else 0L) * 1000L
                    val addMs = (if (addIdx >= 0) cursor.getLong(addIdx) else 0L) * 1000L
                    val durMs = if (durIdx >= 0) cursor.getLong(durIdx) else 0L
                    val parsedTs = parseRecordingTimestampMs(name)

                    val rec = AudioRecordingInfo(
                        uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString(),
                        displayName = name,
                        folderPath = folderPath,
                        dateModifiedMs = modMs,
                        dateAddedMs = addMs,
                        durationMs = durMs,
                        parsedNameTimestampMs = parsedTs,
                        sourcePriority = priority,
                    )
                    if (!isRecordingInTimeWindow(rec, startMs, endMs)) continue

                    if (dataPath.isNotBlank()) {
                        seenPaths.add(normalizeFilePathKey(dataPath))
                    }
                    seenNameSignatures.add(buildNameSignature(name, parsedTs ?: modMs))
                    out.add(rec)
                }
            }
        }
    }

    /**
     * 일부 기기/앱(ixio, TPhoneCallRecords 등)의 .amr, .3gp, .m4a 파일이 MediaStore.Audio 대신
     * MediaStore.Files에만 등록된 경우를 보완한다.
     */
    private fun queryMediaStoreFileRecordings(
        startMs: Long,
        endMs: Long,
        seenPaths: MutableSet<String>,
        seenNameSignatures: MutableSet<String>,
        out: MutableList<AudioRecordingInfo>,
    ) {
        val filesUri = MediaStore.Files.getContentUri("external")
        val projection = buildList {
            add(MediaStore.Files.FileColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATA)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.DATE_ADDED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                add(MediaStore.MediaColumns.RELATIVE_PATH)
                add(MediaStore.MediaColumns.DURATION)
            }
        }.toTypedArray()

        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "LOWER(${MediaStore.MediaColumns.RELATIVE_PATH}) LIKE ? OR " +
                "LOWER(${MediaStore.MediaColumns.RELATIVE_PATH}) LIKE ? OR " +
                "LOWER(${MediaStore.MediaColumns.RELATIVE_PATH}) LIKE ? OR " +
                "LOWER(${MediaStore.MediaColumns.DATA}) LIKE ? OR " +
                "LOWER(${MediaStore.MediaColumns.DATA}) LIKE ?"
        } else {
            "LOWER(${MediaStore.MediaColumns.DATA}) LIKE ? OR " +
                "LOWER(${MediaStore.MediaColumns.DATA}) LIKE ? OR " +
                "LOWER(${MediaStore.MediaColumns.DATA}) LIKE ?"
        }
        val args = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf("%ixio%", "%tphone%", "%recordings%", "%/ixio/%", "%tphonecallrecords%")
        } else {
            arrayOf("%/ixio/%", "%tphone%", "%/recordings/%")
        }

        runCatching {
            context.contentResolver.query(
                filesUri,
                projection,
                selection,
                args,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val bucketIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                } else {
                    -1
                }
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val addIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else {
                    -1
                }
                val durIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.DURATION)
                } else {
                    -1
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val dataPath = if (dataIdx >= 0) cursor.getString(dataIdx).orEmpty() else ""
                    val rawName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val name = rawName.ifBlank { dataPath.substringAfterLast('/') }
                    if (name.isBlank()) continue
                    if (dataPath.isNotBlank() && normalizeFilePathKey(dataPath) in seenPaths) continue

                    val bucket = if (bucketIdx >= 0) cursor.getString(bucketIdx).orEmpty() else ""
                    val relPath = if (relIdx >= 0) cursor.getString(relIdx).orEmpty() else ""
                    val folderPath = buildFolderContext(relPath, bucket, dataPath)

                    val priority = classifyRecordingSource(
                        folderPath = folderPath,
                        displayName = name,
                        requireAudioExtension = true,
                    )
                    if (priority <= 0) continue

                    val modMs = (if (modIdx >= 0) cursor.getLong(modIdx) else 0L) * 1000L
                    val addMs = (if (addIdx >= 0) cursor.getLong(addIdx) else 0L) * 1000L
                    val durMs = if (durIdx >= 0) cursor.getLong(durIdx) else 0L
                    val parsedTs = parseRecordingTimestampMs(name)
                    val sig = buildNameSignature(name, parsedTs ?: modMs)
                    if (sig in seenNameSignatures) continue

                    val rec = AudioRecordingInfo(
                        uri = ContentUris.withAppendedId(filesUri, id).toString(),
                        displayName = name,
                        folderPath = folderPath,
                        dateModifiedMs = modMs,
                        dateAddedMs = addMs,
                        durationMs = durMs,
                        parsedNameTimestampMs = parsedTs,
                        sourcePriority = priority,
                    )
                    if (!isRecordingInTimeWindow(rec, startMs, endMs)) continue

                    if (dataPath.isNotBlank()) {
                        seenPaths.add(normalizeFilePathKey(dataPath))
                    }
                    seenNameSignatures.add(sig)
                    out.add(rec)
                }
            }
        }
    }

    /**
     * 표준 외부 저장소(Recordings/ixio, Recordings/TPhoneCallRecords, Call 등)를 직접 탐색하여
     * 미디어 인덱싱이 지연되었거나 누락된 통화 녹음 오디오 파일을 보충한다.
     */
    @Suppress("DEPRECATION")
    private fun scanStandardRecordingDirectories(
        startMs: Long,
        endMs: Long,
        seenPaths: MutableSet<String>,
        seenNameSignatures: MutableSet<String>,
        out: MutableList<AudioRecordingInfo>,
    ) {
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return
        val candidateDirs = listOf(
            File(extRoot, "Recordings/ixio"),
            File(extRoot, "Recordings/TPhoneCallRecords"),
            File(extRoot, "Recordings/Call"),
            File(extRoot, "Recordings"),
            File(extRoot, "TPhoneCallRecords"),
            File(extRoot, ".TPhoneCallRecords"),
            File(extRoot, "Music/TPhoneCallRecords"),
            File(extRoot, "Call"),
            File(extRoot, "Voice Recorder"),
        )

        for (baseDir in candidateDirs) {
            runCatching {
                if (!baseDir.exists() || !baseDir.isDirectory) return@runCatching
                baseDir.walkTopDown()
                    .maxDepth(4)
                    .filter { it.isFile && it.length() > 0L }
                    .forEach { file ->
                        val absPath = file.absolutePath
                        val normPath = normalizeFilePathKey(absPath)
                        if (normPath in seenPaths) return@forEach

                        val name = file.name
                        val cleanAbs = absPath.replace('\\', '/')
                        val cleanRoot = extRoot.absolutePath.replace('\\', '/')
                        val parentRel = cleanAbs.removePrefix(cleanRoot).trimStart('/')
                            .substringBeforeLast('/', "")
                        val priority = classifyRecordingSource(
                            folderPath = parentRel.ifBlank { file.parentFile?.name.orEmpty() },
                            displayName = name,
                            requireAudioExtension = true,
                        )
                        if (priority <= 0) return@forEach

                        val modMs = file.lastModified()
                        val parsedTs = parseRecordingTimestampMs(name)
                        val sig = buildNameSignature(name, parsedTs ?: modMs)
                        if (sig in seenNameSignatures) return@forEach

                        val rec = AudioRecordingInfo(
                            uri = Uri.fromFile(file).toString(),
                            displayName = name,
                            folderPath = parentRel,
                            dateModifiedMs = modMs,
                            dateAddedMs = modMs,
                            durationMs = 0L,
                            parsedNameTimestampMs = parsedTs,
                            sourcePriority = priority,
                        )
                        if (!isRecordingInTimeWindow(rec, startMs, endMs)) return@forEach

                        seenPaths.add(normPath)
                        seenNameSignatures.add(sig)
                        out.add(rec)
                    }
            }
        }
    }

    /**
     * 사용자가 설정에서 직접 지정한 SAF 폴더(예: Recordings) 하위의 ixio / TPhoneCallRecords 등을 탐색한다.
     */
    private fun scanCustomSafRecordingTree(
        treeUriStr: String,
        startMs: Long,
        endMs: Long,
        seenNameSignatures: MutableSet<String>,
        out: MutableList<AudioRecordingInfo>,
    ) {
        val treeUri = runCatching { Uri.parse(treeUriStr) }.getOrNull() ?: return
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return

        fun walkSafFolder(docId: String, folderPath: String, depth: Int) {
            if (depth > 3) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            runCatching {
                context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                    val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    while (c.moveToNext()) {
                        val childId = if (idIdx >= 0) c.getString(idIdx).orEmpty() else ""
                        val name = if (nameIdx >= 0) c.getString(nameIdx).orEmpty() else ""
                        val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty() else ""
                        val modMs = if (modIdx >= 0) c.getLong(modIdx) else 0L
                        if (childId.isBlank() || name.isBlank()) continue

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            val subPath = if (folderPath.isBlank()) name else "$folderPath/$name"
                            walkSafFolder(childId, subPath, depth + 1)
                        } else {
                            val isAudio = mime.startsWith("audio/", ignoreCase = true) || isSupportedAudioFileName(name)
                            if (!isAudio) continue
                            val effFolder = folderPath.ifBlank { "Recordings" }
                            val priority = classifyRecordingSource(
                                folderPath = effFolder,
                                displayName = name,
                                requireAudioExtension = false,
                            ).coerceAtLeast(1)
                            val parsedTs = parseRecordingTimestampMs(name)
                            val sig = buildNameSignature(name, parsedTs ?: modMs)
                            if (sig in seenNameSignatures) continue

                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId).toString()
                            val rec = AudioRecordingInfo(
                                uri = docUri,
                                displayName = name,
                                folderPath = effFolder,
                                dateModifiedMs = modMs,
                                dateAddedMs = modMs,
                                durationMs = 0L,
                                parsedNameTimestampMs = parsedTs,
                                sourcePriority = priority,
                            )
                            if (isRecordingInTimeWindow(rec, startMs, endMs)) {
                                seenNameSignatures.add(sig)
                                out.add(rec)
                            }
                        }
                    }
                }
            }
        }

        walkSafFolder(rootDocId, "", 0)
    }

    private fun queryCallLogsOptimized(
        startMs: Long,
        endMs: Long,
        targetKeys: Set<String>,
        contactCache: MutableMap<String, String>,
        settings: DaylogSettings,
        existingCallById: Map<String, ActivityItem>,
    ): Map<String, List<ActivityItem>> {
        val result = mutableMapOf<String, MutableList<ActivityItem>>()
        val loadedRows = mutableListOf<RawCallLogRow>()
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
        )
        val selection = "${CallLog.Calls.DATE} BETWEEN ? AND ?"
        val args = arrayOf(startMs.toString(), endMs.toString())
        val sortOrder = "${CallLog.Calls.DATE} ASC"

        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selection,
                args,
                sortOrder,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CallLog.Calls._ID)
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)

                while (cursor.moveToNext()) {
                    val callId = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    val cachedName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val durationSec = if (durIdx >= 0) cursor.getLong(durIdx) else 0L

                    if (type == CallLog.Calls.BLOCKED_TYPE) continue
                    val dateKey = DateUtils.dateKeyFromMs(dateMs)
                    if (dateKey !in targetKeys) continue

                    val personName = resolvePersonName(cachedName, number, contactCache)
                    val typeLabel = when (type) {
                        CallLog.Calls.INCOMING_TYPE -> "수신"
                        CallLog.Calls.OUTGOING_TYPE -> "발신"
                        CallLog.Calls.MISSED_TYPE -> "부재중"
                        CallLog.Calls.REJECTED_TYPE -> "거절"
                        else -> "통화"
                    }
                    loadedRows.add(
                        RawCallLogRow(
                            activityId = "call_${callId}_$dateMs",
                            dateKey = dateKey,
                            dateMs = dateMs,
                            durationSec = durationSec,
                            personName = personName,
                            rawNumber = number,
                            typeLabel = typeLabel,
                        )
                    )
                }
            }
        }

        if (loadedRows.isEmpty()) return emptyMap()

        val canQueryRecordings = settings.matchCallRecordings &&
            (hasAudioPermission() || settings.customRecordingTreeUri.isNotBlank())
        val unmappedConnectedCalls = loadedRows.filter { row ->
            row.durationSec > 0L && existingCallById[row.activityId]?.audioUri.isNullOrBlank()
        }
        val recordings = if (canQueryRecordings && unmappedConnectedCalls.isNotEmpty()) {
            queryCallRecordings(startMs, endMs, settings)
        } else {
            emptyList()
        }

        val matchedMap = if (recordings.isNotEmpty() && unmappedConnectedCalls.isNotEmpty()) {
            matchCallsToRecordings(
                calls = unmappedConnectedCalls.map { row ->
                    CallMatchCandidate(
                        callKey = row.activityId,
                        callStartMs = row.dateMs,
                        durationSec = row.durationSec,
                        personName = row.personName,
                        rawNumber = row.rawNumber,
                    )
                },
                recordings = recordings,
            )
        } else {
            emptyMap()
        }

        for (row in loadedRows) {
            val prevCall = existingCallById[row.activityId]
            val matchedRec = matchedMap[row.activityId]
            val matchedAudioUri = prevCall?.audioUri?.takeIf { it.isNotBlank() } ?: matchedRec?.uri.orEmpty()
            val detail = when {
                prevCall != null && prevCall.audioUri.isNotBlank() && prevCall.detail.isNotBlank() -> prevCall.detail
                else -> buildString {
                    append(row.typeLabel)
                    if (row.durationSec > 0L) {
                        append(" · ")
                        append(DateUtils.formatDurationKorean(row.durationSec))
                    }
                    if (matchedRec != null && matchedAudioUri.isNotBlank()) {
                        append(" · ")
                        append(resolveRecordingSourceBadge(matchedRec.folderPath, matchedRec.displayName))
                    }
                }
            }
            result.getOrPut(row.dateKey) { mutableListOf() }.add(
                ActivityItem(
                    id = row.activityId,
                    dateKey = row.dateKey,
                    timestampMs = row.dateMs,
                    type = ActivityType.CALL,
                    title = row.personName,
                    detail = detail,
                    durationSec = row.durationSec,
                    audioUri = matchedAudioUri,
                )
            )
        }
        return result
    }

    private fun querySmsLogs(
        startMs: Long,
        endMs: Long,
        targetKeys: Set<String>,
        collectSms: Boolean,
        collectPayments: Boolean,
        filterSpam: Boolean,
        contactCache: MutableMap<String, String>,
    ): Map<String, List<ActivityItem>> {
        val result = mutableMapOf<String, MutableList<ActivityItem>>()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
        )
        val selection = "${Telephony.Sms.DATE} BETWEEN ? AND ?"
        val args = arrayOf(startMs.toString(), endMs.toString())
        val sortOrder = "${Telephony.Sms.DATE} ASC"

        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                selection,
                args,
                sortOrder,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)

                while (cursor.moveToNext()) {
                    val smsId = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                    val address = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val rawBody = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val body = SmsSpamFilter.extractReadableMessageText(rawBody)
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val msgType = if (typeIdx >= 0) cursor.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX

                    if (msgType != Telephony.Sms.MESSAGE_TYPE_INBOX && msgType != Telephony.Sms.MESSAGE_TYPE_SENT) {
                        continue
                    }

                    val dateKey = DateUtils.dateKeyFromMs(dateMs)
                    if (dateKey !in targetKeys) continue

                    val isPayment = SmsSpamFilter.isPaymentOrBankSms(body)
                    if (!isPayment && filterSpam && SmsSpamFilter.isSpamOrNoiseSms(address, body)) continue

                    val personName = resolvePersonName("", address, contactCache)

                    if (isPayment) {
                        if (!collectPayments) continue
                        val parsed = SmsSpamFilter.parsePaymentDetail(personName, body)
                        result.getOrPut(dateKey) { mutableListOf() }.add(
                            ActivityItem(
                                id = "pay_sms_${smsId}_$dateMs",
                                dateKey = dateKey,
                                timestampMs = dateMs,
                                type = ActivityType.PAYMENT,
                                title = parsed.title,
                                detail = parsed.detail,
                                fullText = body.trim(),
                                amountWon = parsed.amountWon,
                            )
                        )
                    } else {
                        if (!collectSms) continue
                        val title = if (msgType == Telephony.Sms.MESSAGE_TYPE_SENT) {
                            "$personName (발신)"
                        } else {
                            personName
                        }
                        result.getOrPut(dateKey) { mutableListOf() }.add(
                            ActivityItem(
                                id = "sms_${smsId}_$dateMs",
                                dateKey = dateKey,
                                timestampMs = dateMs,
                                type = ActivityType.SMS,
                                title = title,
                                detail = SmsSpamFilter.cleanSmsSummary(body, 64),
                                fullText = body.trim(),
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    /**
     * LMS/MMS(장문 카드 승인·안내 문자 포함) 본문과 발신번호를 조회한다.
     * Android Telephony.Mms.DATE는 초(seconds) 단위로 저장된다.
     */
    private fun queryMmsLogs(
        startMs: Long,
        endMs: Long,
        targetKeys: Set<String>,
        collectSms: Boolean,
        collectPayments: Boolean,
        filterSpam: Boolean,
        contactCache: MutableMap<String, String>,
    ): Map<String, List<ActivityItem>> {
        val result = mutableMapOf<String, MutableList<ActivityItem>>()
        val startSec = startMs / 1000L
        val endSec = endMs / 1000L
        val projection = arrayOf(
            Telephony.Mms._ID,
            Telephony.Mms.DATE,
            Telephony.Mms.MESSAGE_BOX,
        )
        val selection = "${Telephony.Mms.DATE} BETWEEN ? AND ?"
        val args = arrayOf(startSec.toString(), endSec.toString())
        val sortOrder = "${Telephony.Mms.DATE} ASC"

        runCatching {
            context.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                projection,
                selection,
                args,
                sortOrder,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Mms._ID)
                val dateIdx = cursor.getColumnIndex(Telephony.Mms.DATE)
                val boxIdx = cursor.getColumnIndex(Telephony.Mms.MESSAGE_BOX)

                while (cursor.moveToNext()) {
                    val mmsId = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                    val rawDateSec = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val msgBox = if (boxIdx >= 0) cursor.getInt(boxIdx) else Telephony.Mms.MESSAGE_BOX_INBOX
                    if (msgBox != Telephony.Mms.MESSAGE_BOX_INBOX && msgBox != Telephony.Mms.MESSAGE_BOX_SENT) {
                        continue
                    }

                    val dateMs = if (rawDateSec in 1L..9_999_999_999L) rawDateSec * 1000L else rawDateSec
                    val dateKey = DateUtils.dateKeyFromMs(dateMs)
                    if (dateKey !in targetKeys) continue

                    val body = readMmsPlainText(mmsId)
                    if (body.isBlank()) continue
                    val address = readMmsSenderAddress(mmsId)

                    val isPayment = SmsSpamFilter.isPaymentOrBankSms(body)
                    if (!isPayment && filterSpam && SmsSpamFilter.isSpamOrNoiseSms(address, body)) continue

                    val personName = resolvePersonName("", address, contactCache)
                    if (isPayment) {
                        if (!collectPayments) continue
                        val parsed = SmsSpamFilter.parsePaymentDetail(personName, body)
                        result.getOrPut(dateKey) { mutableListOf() }.add(
                            ActivityItem(
                                id = "pay_mms_${mmsId}_$dateMs",
                                dateKey = dateKey,
                                timestampMs = dateMs,
                                type = ActivityType.PAYMENT,
                                title = parsed.title,
                                detail = parsed.detail,
                                fullText = body.trim(),
                                amountWon = parsed.amountWon,
                            )
                        )
                    } else if (collectSms) {
                        val title = if (msgBox == Telephony.Mms.MESSAGE_BOX_SENT) {
                            "$personName (발신)"
                        } else {
                            personName
                        }
                        result.getOrPut(dateKey) { mutableListOf() }.add(
                            ActivityItem(
                                id = "mms_${mmsId}_$dateMs",
                                dateKey = dateKey,
                                timestampMs = dateMs,
                                type = ActivityType.SMS,
                                title = title,
                                detail = SmsSpamFilter.cleanSmsSummary(body, 64),
                                fullText = body.trim(),
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    private fun readMmsPlainText(mmsId: Long): String {
        val sb = StringBuilder()
        runCatching {
            val partUri = Uri.parse("content://mms/part")
            context.contentResolver.query(
                partUri,
                arrayOf("_id", "ct", "_data", "text"),
                "mid = ?",
                arrayOf(mmsId.toString()),
                null,
            )?.use { c ->
                val idIdx = c.getColumnIndex("_id")
                val ctIdx = c.getColumnIndex("ct")
                val dataIdx = c.getColumnIndex("_data")
                val textIdx = c.getColumnIndex("text")
                while (c.moveToNext()) {
                    val ct = if (ctIdx >= 0) c.getString(ctIdx).orEmpty() else ""
                    if (ct != "text/plain") continue
                    val dataPath = if (dataIdx >= 0) c.getString(dataIdx) else null
                    val partText = if (!dataPath.isNullOrBlank()) {
                        val partId = if (idIdx >= 0) c.getString(idIdx) else ""
                        context.contentResolver.openInputStream(Uri.parse("content://mms/part/$partId"))
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            .orEmpty()
                    } else if (textIdx >= 0) {
                        c.getString(textIdx).orEmpty()
                    } else {
                        ""
                    }
                    if (partText.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append(' ')
                        sb.append(partText.trim())
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun readMmsSenderAddress(mmsId: Long): String {
        return runCatching {
            val addrUri = Uri.parse("content://mms/$mmsId/addr")
            context.contentResolver.query(
                addrUri,
                arrayOf("address", "type"),
                "type = 137",
                null,
                null,
            )?.use { c ->
                val addrIdx = c.getColumnIndex("address")
                while (c.moveToNext()) {
                    val raw = if (addrIdx >= 0) c.getString(addrIdx).orEmpty().trim() else ""
                    if (raw.isNotBlank() && raw != "insert-address-token") {
                        return@use raw
                    }
                }
                ""
            }.orEmpty()
        }.getOrDefault("")
    }

    /**
     * 삼성 채팅+(RCS / 확인된 발신번호 기업 알림) DB 경로(content://im/chat, content://im/rcs_read_im)에서
     * 카드 승인·결제·일반 RCS 문자를 조회한다.
     */
    private fun queryRcsLogs(
        startMs: Long,
        endMs: Long,
        targetKeys: Set<String>,
        collectSms: Boolean,
        collectPayments: Boolean,
        filterSpam: Boolean,
        contactCache: MutableMap<String, String>,
    ): Map<String, List<ActivityItem>> {
        val result = mutableMapOf<String, MutableList<ActivityItem>>()
        val candidateUris = listOf(
            Uri.parse("content://im/chat"),
            Uri.parse("content://im/rcs_read_im"),
        )
        val seenKeys = mutableSetOf<String>()

        for (rcsUri in candidateUris) {
            var usedFilteredQuery = true
            val cursor = runCatching {
                context.contentResolver.query(
                    rcsUri,
                    null,
                    "date BETWEEN ? AND ?",
                    arrayOf(startMs.toString(), endMs.toString()),
                    null,
                )
            }.getOrNull() ?: run {
                usedFilteredQuery = false
                runCatching {
                    context.contentResolver.query(rcsUri, null, null, null, "_id DESC")
                }.getOrNull() ?: runCatching {
                    context.contentResolver.query(rcsUri, null, null, null, null)
                }.getOrNull()
            } ?: continue

            runCatching {
                cursor.use { c ->
                    val colIdx = c.columnNames.associateWith { name -> c.getColumnIndex(name) }
                    fun firstLong(vararg keys: String): Long {
                        for (k in keys) {
                            val idx = colIdx[k] ?: continue
                            if (idx >= 0) {
                                val v = runCatching { c.getLong(idx) }.getOrNull()
                                    ?: runCatching { c.getString(idx)?.toLongOrNull() }.getOrNull()
                                if (v != null && v > 0L) return v
                            }
                        }
                        return 0L
                    }
                    fun firstStr(vararg keys: String): String {
                        for (k in keys) {
                            val idx = colIdx[k] ?: continue
                            if (idx >= 0) {
                                val v = runCatching { c.getString(idx) }.getOrNull()?.trim().orEmpty()
                                if (v.isNotBlank()) return v
                            }
                        }
                        return ""
                    }

                    val totalCount = c.count
                    val indices: Iterable<Int> = if (usedFilteredQuery) {
                        0 until totalCount
                    } else {
                        // 필터 없는 전체 조회일 때는 역순으로 최신 5000건을 우선 탐색
                        val startPos = totalCount - 1
                        val minPos = (totalCount - 5000).coerceAtLeast(0)
                        startPos downTo minPos
                    }

                    var scanned = 0
                    for (pos in indices) {
                        if (!c.moveToPosition(pos)) continue
                        scanned++
                        val rawDate = firstLong("date", "date_sent", "displayed_timestamp", "sent_timestamp", "timestamp")
                        val dateMs = when {
                            rawDate <= 0L -> continue
                            rawDate < 10_000_000_000L -> rawDate * 1000L
                            else -> rawDate
                        }
                        if (dateMs !in startMs..endMs) continue

                        val dateKey = DateUtils.dateKeyFromMs(dateMs)
                        if (dateKey !in targetKeys) continue

                        val rawBody = firstStr("body", "content", "text", "snippet", "msg_content")
                        if (rawBody.isBlank()) continue
                        val body = SmsSpamFilter.extractReadableMessageText(rawBody)
                        if (body.isBlank()) continue

                        val rawAddr = firstStr("address", "remote_uri", "sender", "from_address", "session_address", "recipient_address")
                        val address = normalizeRcsAddress(rawAddr)
                        val rowId = firstStr("_id", "msg_id", "message_id")
                        val dedupKey = "${dateMs / 1000L}_${address}_${body.take(40)}"
                        if (!seenKeys.add(dedupKey)) continue

                        val isPayment = SmsSpamFilter.isPaymentOrBankSms(body)
                        if (!isPayment && filterSpam && SmsSpamFilter.isSpamOrNoiseSms(address, body)) continue

                        val msgTypeInt = firstLong("type", "direction", "msg_type").toInt()
                        val isSent = msgTypeInt == 2 || msgTypeInt == 0 // 일부 RCS DB에서 0/2가 발신일 수 있으나 TEXT 우선 구분
                        val personName = resolvePersonName("", address, contactCache)

                        if (isPayment) {
                            if (!collectPayments) continue
                            val parsed = SmsSpamFilter.parsePaymentDetail(personName, body)
                            result.getOrPut(dateKey) { mutableListOf() }.add(
                                ActivityItem(
                                    id = "pay_rcs_${rowId.ifBlank { scanned.toString() }}_$dateMs",
                                    dateKey = dateKey,
                                    timestampMs = dateMs,
                                    type = ActivityType.PAYMENT,
                                    title = parsed.title,
                                    detail = parsed.detail,
                                    fullText = body.trim(),
                                    amountWon = parsed.amountWon,
                                )
                            )
                        } else if (collectSms) {
                            val title = if (isSent && address.isNotBlank() && personName != address) {
                                "$personName (RCS)"
                            } else {
                                personName
                            }
                            result.getOrPut(dateKey) { mutableListOf() }.add(
                                ActivityItem(
                                    id = "rcs_${rowId.ifBlank { scanned.toString() }}_$dateMs",
                                    dateKey = dateKey,
                                    timestampMs = dateMs,
                                    type = ActivityType.SMS,
                                    title = title,
                                    detail = SmsSpamFilter.cleanSmsSummary(body, 64),
                                    fullText = body.trim(),
                                )
                            )
                        }
                    }
                }
            }
        }
        return result
    }

    private fun normalizeRcsAddress(raw: String): String {
        var clean = raw.trim()
        if (clean.startsWith("tel:", ignoreCase = true)) clean = clean.substring(4)
        if (clean.startsWith("sip:", ignoreCase = true)) clean = clean.substring(4).substringBefore("@")
        if (clean.startsWith("+82")) {
            val rest = clean.substring(3)
            clean = if (rest.startsWith("10")) "0$rest" else rest
        }
        return clean.trim()
    }

    private fun deduplicatePaymentActivities(items: List<ActivityItem>): List<ActivityItem> {
        val result = mutableListOf<ActivityItem>()
        for (item in items) {
            if (item.type != ActivityType.PAYMENT || item.amountWon <= 0L) {
                result.add(item)
                continue
            }
            val dupIdx = result.indexOfFirst { prev ->
                prev.type == ActivityType.PAYMENT &&
                    prev.amountWon == item.amountWon &&
                    kotlin.math.abs(prev.timestampMs - item.timestampMs) <= 180_000L
            }
            if (dupIdx < 0) {
                result.add(item)
            } else if (item.detail.length > result[dupIdx].detail.length && !result[dupIdx].id.startsWith("pay_sms_")) {
                result[dupIdx] = item
            }
        }
        return result
    }

    /**
     * 달력 화면에서 현재 보고 있는 연·월의 구글 달력 일정을 빠르게 조회해
     * 일자별 DayRecord의 메모(`gcal_...`)로 병합한다.
     */
    suspend fun collectCalendarMonth(
        year: Int,
        month: Int,
        existingMap: Map<String, DayRecord>,
        settings: DaylogSettings,
    ): List<DayRecord> = withContext(Dispatchers.IO) {
        if (!settings.collectCalendar || !hasCalendarPermission()) return@withContext emptyList()
        val (_, dayKeys) = DateUtils.monthGridDays(year, month)
        if (dayKeys.isEmpty()) return@withContext emptyList()

        val startMs = DateUtils.dayRangeMs(dayKeys.first()).first
        val endMs = DateUtils.dayRangeMs(dayKeys.last()).second
        val calendarMap = queryGoogleCalendarEvents(startMs, endMs, dayKeys.toSet())

        val updatedRecords = mutableListOf<DayRecord>()
        for (key in dayKeys) {
            val existing = existingMap[key]
            val incoming = calendarMap[key].orEmpty()
            val prevGcal = existing?.activities.orEmpty().filter { it.id.startsWith(GCAL_ACTIVITY_PREFIX) }
            if (prevGcal == incoming) continue
            if (existing == null && incoming.isEmpty()) continue

            val nonGcal = existing?.activities.orEmpty().filterNot { it.id.startsWith(GCAL_ACTIVITY_PREFIX) }
            val merged = (nonGcal + incoming).sortedBy { it.timestampMs }
            val base = existing ?: DayRecord(dateKey = key)
            updatedRecords.add(
                base.copy(
                    activities = merged,
                    updatedAtMs = System.currentTimeMillis(),
                )
            )
        }
        updatedRecords
    }

    private fun queryGoogleCalendarEvents(
        startMs: Long,
        endMs: Long,
        targetKeys: Set<String>,
    ): Map<String, List<ActivityItem>> {
        val result = mutableMapOf<String, MutableList<ActivityItem>>()
        val allowedCalendarIds = queryAllowedCalendarIds()
        if (allowedCalendarIds != null && allowedCalendarIds.isEmpty()) return result

        val queryStart = startMs - 86_400_000L
        val queryEnd = endMs + 86_400_000L
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, queryStart)
        ContentUris.appendId(builder, queryEnd)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.STATUS,
        )

        val seenKeys = mutableSetOf<String>()

        runCatching {
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val eventIdIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val descIdx = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val locIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val calNameIdx = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
                val calIdIdx = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_ID)
                val statusIdx = cursor.getColumnIndex(CalendarContract.Instances.STATUS)

                while (cursor.moveToNext()) {
                    val calId = if (calIdIdx >= 0) cursor.getLong(calIdIdx) else -1L
                    if (allowedCalendarIds != null && calId !in allowedCalendarIds) continue

                    val status = if (statusIdx >= 0) cursor.getInt(statusIdx) else CalendarContract.Events.STATUS_CONFIRMED
                    if (status == CalendarContract.Events.STATUS_CANCELED) continue

                    val eventId = if (eventIdIdx >= 0) cursor.getLong(eventIdIdx) else 0L
                    val rawTitle = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty().trim() else ""
                    if (rawTitle.isBlank()) continue

                    val beginMs = if (beginIdx >= 0) cursor.getLong(beginIdx) else 0L
                    val rawEndMs = if (endIdx >= 0) cursor.getLong(endIdx) else beginMs
                    if (beginMs <= 0L) continue

                    val allDay = (if (allDayIdx >= 0) cursor.getInt(allDayIdx) else 0) == 1
                    val description = if (descIdx >= 0) cursor.getString(descIdx).orEmpty().trim() else ""
                    val location = if (locIdx >= 0) cursor.getString(locIdx).orEmpty().trim() else ""
                    val calName = if (calNameIdx >= 0) cursor.getString(calNameIdx).orEmpty().trim() else ""

                    val dayKeysForEvent = expandCalendarEventDays(beginMs, rawEndMs, allDay, targetKeys)
                    for (dKey in dayKeysForEvent) {
                        val dedupKey = "${eventId}_${dKey}"
                        if (!seenKeys.add(dedupKey)) continue

                        val timeLabel = if (allDay) {
                            "종일"
                        } else {
                            val startHm = DateUtils.formatTimeHm(beginMs)
                            val endHm = if (rawEndMs > beginMs) DateUtils.formatTimeHm(rawEndMs) else ""
                            if (endHm.isNotBlank() && endHm != startHm) "$startHm ~ $endHm" else startHm
                        }
                        val itemTs = if (allDay) {
                            DateUtils.dayRangeMs(dKey).first + 9 * 3600_000L
                        } else {
                            beginMs
                        }

                        val cleanDesc = description.replace(Regex("\\s+"), " ").trim()
                        val detailParts = buildList {
                            add(timeLabel)
                            if (calName.isNotBlank()) add(calName)
                            if (location.isNotBlank()) add(location)
                            if (cleanDesc.isNotBlank()) add(cleanDesc.take(48))
                        }
                        val fullText = buildString {
                            appendLine(rawTitle)
                            appendLine("일정: ${DateUtils.formatKoreanDate(dKey)} · $timeLabel")
                            if (calName.isNotBlank()) appendLine("달력: $calName")
                            if (location.isNotBlank()) appendLine("장소: $location")
                            if (description.isNotBlank()) {
                                appendLine()
                                append(description)
                            }
                        }.trim()

                        result.getOrPut(dKey) { mutableListOf() }.add(
                            ActivityItem(
                                id = "${GCAL_ACTIVITY_PREFIX}${eventId}_$dKey",
                                dateKey = dKey,
                                timestampMs = itemTs,
                                type = ActivityType.NOTE,
                                title = "$GCAL_TITLE_PREFIX$rawTitle",
                                detail = detailParts.joinToString(" · "),
                                fullText = fullText,
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    private fun queryAllowedCalendarIds(): Set<Long>? {
        return runCatching {
            val googleIds = mutableSetOf<Long>()
            val visibleIds = mutableSetOf<Long>()
            val projection = arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.VISIBLE,
            )
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { c ->
                val idIdx = c.getColumnIndex(CalendarContract.Calendars._ID)
                val typeIdx = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
                val visIdx = c.getColumnIndex(CalendarContract.Calendars.VISIBLE)
                while (c.moveToNext()) {
                    val id = if (idIdx >= 0) c.getLong(idIdx) else continue
                    val accType = if (typeIdx >= 0) c.getString(typeIdx).orEmpty() else ""
                    val visible = if (visIdx >= 0) c.getInt(visIdx) == 1 else true
                    if (!visible) continue
                    visibleIds.add(id)
                    if (accType == "com.google") {
                        googleIds.add(id)
                    }
                }
            }
            // Google 계정 캘린더가 하나라도 있으면 구글 달력만 우선 조회, 없으면 표시된 기기 캘린더 폴백
            if (googleIds.isNotEmpty()) googleIds else visibleIds
        }.getOrNull()
    }

    private fun resolvePersonName(
        cachedName: String,
        rawNumber: String,
        cache: MutableMap<String, String>,
    ): String {
        if (cachedName.isNotBlank()) return cachedName.trim()
        val cleanNumber = rawNumber.trim()
        if (cleanNumber.isBlank()) return "알 수 없음"
        cache[cleanNumber]?.let { return it }

        val lookedUp = if (hasContactsPermission()) {
            runCatching {
                val uri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(cleanNumber),
                )
                context.contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
        } else {
            null
        }

        val resolved = lookedUp?.takeIf { it.isNotBlank() } ?: cleanNumber
        cache[cleanNumber] = resolved
        return resolved
    }

    internal data class AudioRecordingInfo(
        val uri: String,
        val displayName: String,
        val folderPath: String,
        val dateModifiedMs: Long,
        val dateAddedMs: Long = 0L,
        val durationMs: Long = 0L,
        val parsedNameTimestampMs: Long? = null,
        val sourcePriority: Int = 1,
    )

    internal data class CallMatchCandidate(
        val callKey: String,
        val callStartMs: Long,
        val durationSec: Long,
        val personName: String,
        val rawNumber: String,
    )

    companion object {
        private const val MAX_EXIF_READ_PER_SCAN = 120
        private const val RECORDING_CACHE_TTL_MS = 60_000L
        const val GCAL_ACTIVITY_PREFIX = "gcal_"
        const val GCAL_TITLE_PREFIX = "[구글 달력] "

        internal fun expandCalendarEventDays(
            beginMs: Long,
            rawEndMs: Long,
            allDay: Boolean,
            targetKeys: Set<String>,
        ): List<String> {
            val result = mutableListOf<String>()
            if (allDay) {
                val startKey = DateUtils.utcMillisToDateKey(beginMs)
                val inclusiveEndMs = (rawEndMs - 1L).coerceAtLeast(beginMs)
                val endKey = DateUtils.utcMillisToDateKey(inclusiveEndMs)
                var cursor = startKey
                var guard = 0
                while (cursor <= endKey && guard < 31) {
                    if (cursor in targetKeys) result.add(cursor)
                    cursor = DateUtils.daysAgoKey(cursor, -1)
                    guard++
                }
            } else {
                val startKey = DateUtils.dateKeyFromMs(beginMs)
                val inclusiveEndMs = if (rawEndMs > beginMs) rawEndMs - 1L else beginMs
                val endKey = DateUtils.dateKeyFromMs(inclusiveEndMs)
                var cursor = startKey
                var guard = 0
                while (cursor <= endKey && guard < 31) {
                    if (cursor in targetKeys) result.add(cursor)
                    cursor = DateUtils.daysAgoKey(cursor, -1)
                    guard++
                }
            }
            return result
        }

        internal fun isScreenshotFile(folderName: String, displayName: String): Boolean {
            val f = folderName.lowercase()
            val n = displayName.lowercase()
            return listOf("screenshot", "screenshots", "screen_", "capture", "스크린샷", "캡처")
                .any { f.contains(it) || n.contains(it) }
        }

        private const val RECORDING_WINDOW_BUFFER_MS = 12 * 3600_000L

        private val SUPPORTED_AUDIO_EXTENSIONS = setOf(
            "m4a", "amr", "awb", "mp3", "aac", "3gp", "3ga", "3gpp",
            "wav", "ogg", "oga", "opus", "flac", "qcp", "wma", "mp4", "webm", "caf",
        )

        private val PRIORITY_RECORDING_KEYWORDS = listOf(
            "ixio",
            "ixi-o",
            "ixi_o",
            "익시오",
            "tphonecallrecords",
            "tphone",
            "t전화",
            "에이닷전화",
            "adotcall",
        )

        private val GENERAL_RECORDING_FOLDER_KEYWORDS = listOf(
            "recordings",
            "call",
            "통화",
            "녹음",
            "voice recorder",
            "soundrecorder",
        )

        private val GENERAL_RECORDING_NAME_KEYWORDS = listOf(
            "call",
            "통화",
            "녹음",
            "record",
            "voice",
        )

        private val EXCLUDED_AUDIO_FOLDER_KEYWORDS = listOf(
            "ringtones",
            "alarms",
            "notifications",
            "podcasts",
            "audiobooks",
        )

        private val REGEX_4DIGIT_TS = Regex(
            "(?<!\\d)(20\\d{2})[-_.\\s년/]?(\\d{2})[-_.\\s월/]?(\\d{2})(?:일)?[-_.\\sT]+(\\d{2})[-_.:시]?(\\d{2})[-_.:분]?(\\d{2})(?:초)?(?!\\d)"
        )
        private val REGEX_14DIGIT_COMPACT = Regex(
            "(?<!\\d)(20\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(?!\\d)"
        )
        private val REGEX_2DIGIT_TS = Regex(
            "(?<!\\d)(\\d{2})[-_.]?(\\d{2})[-_.]?(\\d{2})[-_\\s]+(\\d{2})[-_.:]?(\\d{2})[-_.:]?(\\d{2})(?!\\d)"
        )
        private val REGEX_4DIGIT_HM = Regex(
            "(?<!\\d)(20\\d{2})[-_.\\s]?(\\d{2})[-_.\\s]?(\\d{2})[-_\\sT]+(\\d{2})[-_.:](\\d{2})(?![-_.:]?\\d)"
        )
        private val REGEX_KR_PHONE_IN_NAME = Regex(
            "(?<!\\d)(01[016789][-_.\\s]?\\d{3,4}[-_.\\s]?\\d{4}|0\\d{1,2}[-_.\\s]?\\d{3,4}[-_.\\s]?\\d{4})(?!\\d)"
        )

        private fun buildFolderContext(relPath: String, bucket: String, dataPath: String): String {
            val parentFromData = dataPath.replace('\\', '/').substringBeforeLast('/', "")
            return listOf(relPath.replace('\\', '/'), parentFromData, bucket)
                .filter { it.isNotBlank() }
                .joinToString("/")
        }

        private fun normalizeFilePathKey(path: String): String =
            path.replace('\\', '/').trim().lowercase()

        private fun buildNameSignature(displayName: String, approxMs: Long): String =
            "${displayName.trim().lowercase()}_${approxMs / 2000L}"

        internal fun isSupportedAudioFileName(displayName: String): Boolean {
            val clean = displayName.trim()
            if (clean.isEmpty() || clean.startsWith(".")) return false
            val ext = clean.substringAfterLast('.', "").lowercase()
            return ext in SUPPORTED_AUDIO_EXTENSIONS
        }

        /**
         * 폴더 경로 및 파일명을 기준으로 통화 녹음 소스 우선순위를 반환한다.
         * - 2: Recordings/ixio, Recordings/TPhoneCallRecords 등 핵심 통화 녹음 앱 폴더 (최우선)
         * - 1: 일반 Recordings/Call 및 통화 녹음 폴더·파일
         * - 0: 벨소리/알림음/일반 음악 등 통화 녹음 아님
         */
        internal fun classifyRecordingSource(
            folderPath: String,
            displayName: String,
            requireAudioExtension: Boolean = false,
        ): Int {
            val cleanName = displayName.trim()
            if (cleanName.isEmpty() || cleanName.startsWith(".")) return 0
            if (requireAudioExtension && !isSupportedAudioFileName(cleanName)) return 0

            val f = folderPath.replace('\\', '/').lowercase()
            val n = cleanName.lowercase()
            val combined = "$f $n"

            if (EXCLUDED_AUDIO_FOLDER_KEYWORDS.any { f.contains(it) }) return 0
            if (PRIORITY_RECORDING_KEYWORDS.any { combined.contains(it) }) return 2
            if (GENERAL_RECORDING_FOLDER_KEYWORDS.any { f.contains(it) }) return 1
            if (GENERAL_RECORDING_NAME_KEYWORDS.any { n.contains(it) }) return 1
            return 0
        }

        internal fun resolveRecordingSourceBadge(folderPath: String, displayName: String): String {
            val combined = "${folderPath.lowercase()} ${displayName.lowercase()}"
            return when {
                listOf("ixio", "ixi-o", "ixi_o", "익시오").any { combined.contains(it) } -> "녹음 있음(ixio)"
                listOf("tphonecallrecords", "tphone", "t전화", "에이닷", "adotcall").any { combined.contains(it) } -> "녹음 있음(T전화)"
                else -> "녹음 있음"
            }
        }

        internal fun parseRecordingTimestampMs(displayName: String): Long? {
            val stem = displayName.substringBeforeLast('.')
            if (stem.isBlank()) return null

            REGEX_4DIGIT_TS.findAll(stem).forEach { m ->
                val (y, mo, d, h, mi, s) = m.destructured
                validateCalendarEpochMs(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
                    ?.let { return it }
            }
            REGEX_14DIGIT_COMPACT.findAll(stem).forEach { m ->
                val (y, mo, d, h, mi, s) = m.destructured
                validateCalendarEpochMs(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
                    ?.let { return it }
            }
            REGEX_2DIGIT_TS.findAll(stem).forEach { m ->
                val (yy, mo, d, h, mi, s) = m.destructured
                val fullYear = 2000 + yy.toInt()
                validateCalendarEpochMs(fullYear, mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
                    ?.let { return it }
            }
            REGEX_4DIGIT_HM.findAll(stem).forEach { m ->
                val (y, mo, d, h, mi) = m.destructured
                validateCalendarEpochMs(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), 0)
                    ?.let { return it }
            }
            return null
        }

        internal fun stripTimestampFromFileName(displayName: String): String {
            var stem = displayName.substringBeforeLast('.')
            stem = REGEX_4DIGIT_TS.replace(stem, " ")
            stem = REGEX_14DIGIT_COMPACT.replace(stem, " ")
            stem = REGEX_2DIGIT_TS.replace(stem, " ")
            stem = REGEX_4DIGIT_HM.replace(stem, " ")
            return stem
        }

        private fun validateCalendarEpochMs(
            year: Int,
            month: Int,
            day: Int,
            hour: Int,
            minute: Int,
            second: Int,
        ): Long? {
            if (year !in 2015..2036 || month !in 1..12 || day !in 1..31) return null
            if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
            return runCatching {
                Calendar.getInstance().apply {
                    isLenient = false
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month - 1)
                    set(Calendar.DAY_OF_MONTH, day)
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, second)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }.getOrNull()
        }

        internal fun isRecordingInTimeWindow(
            rec: AudioRecordingInfo,
            startMs: Long,
            endMs: Long,
        ): Boolean {
            val minAllowed = startMs - RECORDING_WINDOW_BUFFER_MS
            val maxAllowed = endMs + RECORDING_WINDOW_BUFFER_MS
            return (rec.parsedNameTimestampMs != null && rec.parsedNameTimestampMs in minAllowed..maxAllowed) ||
                (rec.dateModifiedMs in minAllowed..maxAllowed) ||
                (rec.dateAddedMs in minAllowed..maxAllowed)
        }

        private fun normalizePhoneDigits(rawNumber: String): String {
            val trimmed = rawNumber.trim()
            if (trimmed.isEmpty()) return ""
            val digits = trimmed.filter { it.isDigit() }
            return if (trimmed.startsWith("+82") && digits.startsWith("82") && digits.length >= 10) {
                "0" + digits.substring(2)
            } else {
                digits
            }
        }

        internal fun scoreRecordingForCall(
            call: CallMatchCandidate,
            rec: AudioRecordingInfo,
        ): Int {
            if (call.durationSec <= 0L) return -1
            val callEndMs = call.callStartMs + call.durationSec * 1000L

            val candidateTimes = buildList {
                rec.parsedNameTimestampMs?.let { add(it) }
                if (rec.dateModifiedMs > 0L) add(rec.dateModifiedMs)
                if (rec.dateAddedMs > 0L) add(rec.dateAddedMs)
            }
            if (candidateTimes.isEmpty()) return -1

            fun gapToCallWindow(ts: Long): Long = when {
                ts < call.callStartMs -> call.callStartMs - ts
                ts > callEndMs -> ts - callEndMs
                else -> 0L
            }

            // 파일명에 유효한 통화 일시가 있으면 백업 복원 등으로 달라진 수정 시각보다 파일명 시각을 우선 신뢰
            val bestGapMs = if (rec.parsedNameTimestampMs != null) {
                val nameGap = gapToCallWindow(rec.parsedNameTimestampMs)
                val modGap = if (rec.dateModifiedMs > 0L) gapToCallWindow(rec.dateModifiedMs) else Long.MAX_VALUE
                minOf(nameGap, modGap)
            } else {
                candidateTimes.minOf { gapToCallWindow(it) }
            }

            val cleanStem = stripTimestampFromFileName(rec.displayName)
            val stemDigits = cleanStem.filter { it.isDigit() }
            val callDigits = normalizePhoneDigits(call.rawNumber)
            val numberTail = callDigits.takeLast(4)

            // 파일명에 다른 전화번호가 명시되어 있으면 인접 시간대 다른 통화와의 오매칭 방지
            if (callDigits.length >= 8) {
                val phonesInName = REGEX_KR_PHONE_IN_NAME.findAll(cleanStem)
                    .map { normalizePhoneDigits(it.value) }
                    .filter { it.length >= 8 }
                    .toList()
                if (phonesInName.isNotEmpty() && phonesInName.none { it == callDigits || it.takeLast(8) == callDigits.takeLast(8) }) {
                    return -1
                }
            }

            val fullPhoneMatch = callDigits.length >= 8 && stemDigits.contains(callDigits)
            val tailPhoneMatch = !fullPhoneMatch && numberTail.length == 4 && cleanStem.contains(numberTail)

            val cleanPerson = call.personName.trim()
            val isRealPersonName = cleanPerson.length >= 2 &&
                cleanPerson != "알 수 없음" &&
                cleanPerson.any { !it.isDigit() && it != '-' && it != '+' && it != ' ' }
            val normPerson = cleanPerson.replace(" ", "").lowercase()
            val normStem = cleanStem.replace(" ", "").replace("_", "").lowercase()
            val nameMatch = isRealPersonName && normPerson.isNotBlank() && normStem.contains(normPerson)

            val hasIdentityMatch = fullPhoneMatch || tailPhoneMatch || nameMatch
            val maxAllowedGapMs = if (hasIdentityMatch) 15 * 60_000L else 180_000L
            if (bestGapMs > maxAllowedGapMs) return -1

            if (!hasIdentityMatch && rec.durationMs > 0L) {
                val durDiffMs = kotlin.math.abs(rec.durationMs - call.durationSec * 1000L)
                val maxDurDiffMs = maxOf(90_000L, call.durationSec * 1000L)
                if (durDiffMs > maxDurDiffMs) return -1
            }

            var score = 200
            score += (((maxAllowedGapMs - bestGapMs) * 300L) / maxAllowedGapMs).toInt()
            if (rec.parsedNameTimestampMs != null && gapToCallWindow(rec.parsedNameTimestampMs) <= 180_000L) {
                score += 60
            }
            if (fullPhoneMatch) score += 500 else if (tailPhoneMatch) score += 280
            if (nameMatch) score += 350
            if (rec.sourcePriority >= 2) score += 80
            if (rec.durationMs > 0L) {
                val secDiff = kotlin.math.abs((rec.durationMs / 1000L) - call.durationSec)
                if (secDiff <= 15L) score += 60 else if (secDiff <= 45L) score += 30
            }
            return score
        }

        /**
         * 통화 목록과 녹음 파일 후보들을 매칭 점수 내림차순으로 1:1 최적 배정한다.
         */
        internal fun matchCallsToRecordings(
            calls: List<CallMatchCandidate>,
            recordings: List<AudioRecordingInfo>,
        ): Map<String, AudioRecordingInfo> {
            if (calls.isEmpty() || recordings.isEmpty()) return emptyMap()
            data class ScoredPair(
                val callKey: String,
                val recording: AudioRecordingInfo,
                val score: Int,
            )

            val pairs = mutableListOf<ScoredPair>()
            for (call in calls) {
                if (call.durationSec <= 0L) continue
                for (rec in recordings) {
                    val s = scoreRecordingForCall(call, rec)
                    if (s > 0) {
                        pairs.add(ScoredPair(call.callKey, rec, s))
                    }
                }
            }
            if (pairs.isEmpty()) return emptyMap()

            pairs.sortByDescending { it.score }
            val assignedCalls = mutableMapOf<String, AudioRecordingInfo>()
            val usedUris = mutableSetOf<String>()
            for (pair in pairs) {
                if (pair.callKey in assignedCalls) continue
                if (!usedUris.add(pair.recording.uri)) continue
                assignedCalls[pair.callKey] = pair.recording
            }
            return assignedCalls
        }
    }
}
