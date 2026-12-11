package com.aiutil.daylog.ui.components

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aiutil.daylog.data.AppLogger
import com.aiutil.daylog.util.DateUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 통화 녹음 재생 UI 및 제어에 필요한 순수 계산 유틸리티.
 */
object CallRecordingPlaybackHelper {

    val SPEED_OPTIONS = listOf(1.0f, 1.25f, 1.5f, 2.0f)
    const val SKIP_INTERVAL_MS = 10_000L

    fun formatPlaybackTime(ms: Long): String {
        val safeSec = ms.coerceAtLeast(0L) / 1000L
        val hours = safeSec / 3600L
        val mins = (safeSec % 3600L) / 60L
        val secs = safeSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun clampSeekPosition(targetMs: Long, durationMs: Long): Int {
        val maxMs = durationMs.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong())
        return targetMs.coerceIn(0L, maxMs).toInt()
    }

    fun nextPlaybackSpeed(currentSpeed: Float): Float {
        val idx = SPEED_OPTIONS.indexOfFirst { abs(it - currentSpeed) < 0.01f }
        return if (idx < 0) {
            SPEED_OPTIONS.first()
        } else {
            SPEED_OPTIONS[(idx + 1) % SPEED_OPTIONS.size]
        }
    }

    fun formatSpeedLabel(speed: Float): String {
        return when {
            abs(speed - 1.0f) < 0.01f -> "1x"
            abs(speed - 1.25f) < 0.01f -> "1.25x"
            abs(speed - 1.5f) < 0.01f -> "1.5x"
            abs(speed - 2.0f) < 0.01f -> "2x"
            else -> String.format(Locale.US, "%.2fx", speed)
        }
    }

    fun extractFallbackFileNameFromUri(rawUri: String): String {
        if (rawUri.isBlank()) return ""
        val decoded = runCatching {
            URLDecoder.decode(rawUri.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(rawUri)
        val afterSlash = decoded.substringAfterLast('/')
        val afterColon = afterSlash.substringAfterLast(':')
        val cleaned = afterColon.substringBefore('?').substringBefore('#').trim()
        if (cleaned.isBlank() || cleaned.all { it.isDigit() }) return ""
        return cleaned
    }

    fun classifyPlaybackError(throwable: Throwable?): String {
        return when (throwable) {
            is SecurityException -> "녹음 파일 접근 권한이 없습니다. 설정에서 '통화 녹음 오디오' 권한 또는 녹음 폴더를 확인해 주세요."
            is FileNotFoundException -> "녹음 파일을 찾을 수 없습니다. 파일이 이동되었거나 삭제되었을 수 있습니다."
            null -> "녹음 파일을 재생할 수 없습니다."
            else -> {
                val msg = throwable.message?.trim().orEmpty()
                if (msg.isNotBlank()) {
                    "녹음 파일을 재생할 수 없습니다. ($msg)"
                } else {
                    "녹음 파일을 재생할 수 없습니다. 지원하지 않는 형식이거나 파일에 접근할 수 없습니다."
                }
            }
        }
    }
}

private enum class CallPlaybackStatus {
    IDLE,
    PREPARING,
    PLAYING,
    PAUSED,
    COMPLETED,
    ERROR,
}

private data class PreparedAudioResult(
    val player: MediaPlayer,
    val resolvedUri: Uri,
    val durationMs: Long,
)

private class CallAudioFocusController(
    context: Context,
    private val onFocusLost: () -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (
            change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        ) {
            onFocusLost()
        }
    }

    fun requestFocus(attributes: AudioAttributes): Boolean {
        val manager = audioManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            focusRequest = req
            manager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    fun abandonFocus() {
        val manager = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { manager.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(focusChangeListener)
            }
        }
    }
}

/**
 * 통화 상세 다이얼로그에서 연결된 녹음 파일을 바로 재생·탐색(±10초)·배속 조절할 수 있는 인앱 오디오 플레이어 카드.
 */
@Composable
fun CallRecordingPlayerCard(
    audioUri: String,
    fallbackDurationSec: Long = 0L,
    callerTitle: String = "",
    modifier: Modifier = Modifier,
) {
    if (audioUri.isBlank()) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val disposedRef = remember(audioUri) { AtomicBoolean(false) }

    var status by remember(audioUri) { mutableStateOf(CallPlaybackStatus.IDLE) }
    var positionMs by remember(audioUri) { mutableLongStateOf(0L) }
    var durationMs by remember(audioUri) {
        mutableLongStateOf((fallbackDurationSec * 1000L).coerceAtLeast(0L))
    }
    var playbackSpeed by remember(audioUri) { mutableFloatStateOf(1.0f) }
    var speedSupported by remember(audioUri) { mutableStateOf(true) }
    var errorMessage by remember(audioUri) { mutableStateOf<String?>(null) }
    var resolvedUri by remember(audioUri) { mutableStateOf<Uri?>(null) }
    var displayFileName by remember(audioUri) {
        mutableStateOf(CallRecordingPlaybackHelper.extractFallbackFileNameFromUri(audioUri))
    }
    var isScrubbing by remember(audioUri) { mutableStateOf(false) }
    var scrubPositionMs by remember(audioUri) { mutableLongStateOf(0L) }
    var mediaPlayer by remember(audioUri) { mutableStateOf<MediaPlayer?>(null) }

    val speechAttributes = remember {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    val focusController = remember(audioUri) {
        CallAudioFocusController(context) {
            scope.launch(Dispatchers.Main.immediate) {
                val mp = mediaPlayer
                if (mp != null && status == CallPlaybackStatus.PLAYING) {
                    runCatching {
                        if (mp.isPlaying) mp.pause()
                        positionMs = mp.currentPosition.toLong().coerceAtLeast(0L)
                    }
                    status = CallPlaybackStatus.PAUSED
                }
            }
        }
    }

    fun releasePlayer() {
        focusController.abandonFocus()
        val existing = mediaPlayer
        mediaPlayer = null
        if (existing != null) {
            runCatching {
                if (existing.isPlaying) existing.stop()
            }
            runCatching { existing.reset() }
            runCatching { existing.release() }
        }
    }

    fun applySpeedWhilePlaying(mp: MediaPlayer, speed: Float) {
        if (!speedSupported) return
        val currentSpeed = runCatching { mp.playbackParams.speed }.getOrNull()
        if (currentSpeed != null && abs(currentSpeed - speed) < 0.01f) return
        if (currentSpeed == null && abs(speed - 1.0f) < 0.01f) return
        val ok = runCatching {
            mp.playbackParams = mp.playbackParams.setSpeed(speed)
        }.isSuccess
        if (!ok) {
            speedSupported = false
            playbackSpeed = 1.0f
        }
    }

    fun startOrTogglePlayback() {
        when (status) {
            CallPlaybackStatus.PREPARING -> return

            CallPlaybackStatus.PLAYING -> {
                val mp = mediaPlayer ?: return
                runCatching {
                    if (mp.isPlaying) mp.pause()
                    positionMs = mp.currentPosition.toLong().coerceAtLeast(0L)
                }
                focusController.abandonFocus()
                status = CallPlaybackStatus.PAUSED
            }

            CallPlaybackStatus.PAUSED -> {
                val mp = mediaPlayer ?: run {
                    status = CallPlaybackStatus.IDLE
                    return
                }
                focusController.requestFocus(speechAttributes)
                val started = runCatching {
                    mp.start()
                    applySpeedWhilePlaying(mp, playbackSpeed)
                }.isSuccess
                if (started) {
                    status = CallPlaybackStatus.PLAYING
                } else {
                    releasePlayer()
                    status = CallPlaybackStatus.ERROR
                    errorMessage = "녹음 재생을 이어서 시작하지 못했습니다."
                }
            }

            CallPlaybackStatus.COMPLETED -> {
                val mp = mediaPlayer ?: run {
                    status = CallPlaybackStatus.IDLE
                    return
                }
                focusController.requestFocus(speechAttributes)
                val restarted = runCatching {
                    mp.seekTo(0)
                    positionMs = 0L
                    mp.start()
                    applySpeedWhilePlaying(mp, playbackSpeed)
                }.isSuccess
                if (restarted) {
                    status = CallPlaybackStatus.PLAYING
                } else {
                    releasePlayer()
                    status = CallPlaybackStatus.ERROR
                    errorMessage = "녹음을 처음부터 다시 재생하지 못했습니다."
                }
            }

            CallPlaybackStatus.IDLE, CallPlaybackStatus.ERROR -> {
                releasePlayer()
                status = CallPlaybackStatus.PREPARING
                errorMessage = null

                scope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            prepareCallAudioPlayer(context, audioUri, speechAttributes)
                        }
                    }

                    if (disposedRef.get()) {
                        result.getOrNull()?.player?.let { mp ->
                            runCatching { mp.release() }
                        }
                        return@launch
                    }

                    result.onSuccess { prepared ->
                        val mp = prepared.player
                        resolvedUri = prepared.resolvedUri
                        if (prepared.durationMs > 0L) {
                            durationMs = prepared.durationMs
                        }

                        mp.setOnCompletionListener {
                            scope.launch(Dispatchers.Main.immediate) {
                                if (disposedRef.get() || mediaPlayer !== mp) return@launch
                                focusController.abandonFocus()
                                positionMs = durationMs.coerceAtLeast(positionMs)
                                status = CallPlaybackStatus.COMPLETED
                            }
                        }
                        mp.setOnErrorListener { _, what, extra ->
                            scope.launch(Dispatchers.Main.immediate) {
                                if (disposedRef.get() || mediaPlayer !== mp) return@launch
                                AppLogger.error(
                                    category = "녹음재생",
                                    message = "통화 녹음 재생 오류 ($callerTitle): what=$what, extra=$extra",
                                    detail = "uri=$audioUri\nresolved=${prepared.resolvedUri}",
                                )
                                releasePlayer()
                                status = CallPlaybackStatus.ERROR
                                errorMessage = "녹음 재생 중 오류가 발생했습니다. (코드 $what/$extra)"
                            }
                            true
                        }

                        mediaPlayer = mp
                        focusController.requestFocus(speechAttributes)
                        val started = runCatching {
                            mp.start()
                            applySpeedWhilePlaying(mp, playbackSpeed)
                        }.isSuccess
                        if (started) {
                            positionMs = 0L
                            status = CallPlaybackStatus.PLAYING
                        } else {
                            releasePlayer()
                            status = CallPlaybackStatus.ERROR
                            errorMessage = "녹음 파일 재생을 시작할 수 없습니다."
                        }
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        AppLogger.error(
                            category = "녹음재생",
                            message = "통화 녹음 열기 실패 ($callerTitle): ${err.message ?: err.javaClass.simpleName}",
                            detail = "uri=$audioUri",
                            throwable = err,
                        )
                        status = CallPlaybackStatus.ERROR
                        errorMessage = CallRecordingPlaybackHelper.classifyPlaybackError(err)
                    }
                }
            }
        }
    }

    fun seekToMs(targetMs: Long) {
        val mp = mediaPlayer ?: return
        val maxDur = durationMs.coerceAtLeast(0L)
        val clamped = CallRecordingPlaybackHelper.clampSeekPosition(targetMs, maxDur)
        runCatching { mp.seekTo(clamped) }
        positionMs = clamped.toLong()
        if (status == CallPlaybackStatus.COMPLETED && clamped.toLong() < maxDur) {
            status = CallPlaybackStatus.PAUSED
        }
    }

    fun cyclePlaybackSpeed() {
        val next = CallRecordingPlaybackHelper.nextPlaybackSpeed(playbackSpeed)
        playbackSpeed = next
        val mp = mediaPlayer
        if (mp != null && status == CallPlaybackStatus.PLAYING) {
            applySpeedWhilePlaying(mp, next)
        }
    }

    // 녹음 파일 표시명 비동기 조회
    LaunchedEffect(audioUri) {
        val queriedName = withContext(Dispatchers.IO) {
            resolveAudioDisplayName(context, Uri.parse(audioUri))
        }
        if (!queriedName.isNullOrBlank()) {
            displayFileName = queriedName
        }
    }

    // 재생 중 진행 위치 주기 갱신
    LaunchedEffect(status, audioUri) {
        while (status == CallPlaybackStatus.PLAYING) {
            val mp = mediaPlayer ?: break
            runCatching {
                val cur = mp.currentPosition.toLong().coerceAtLeast(0L)
                val dur = mp.duration.toLong()
                if (dur > 0L && dur != durationMs) {
                    durationMs = dur
                }
                if (!isScrubbing) {
                    positionMs = if (durationMs > 0L) cur.coerceAtMost(durationMs) else cur
                }
            }
            delay(200L)
        }
    }

    // 다이얼로그가 닫히거나 항목이 바뀌면 즉시 재생 중지 및 리소스 해제
    DisposableEffect(audioUri) {
        disposedRef.set(false)
        onDispose {
            disposedRef.set(true)
            releasePlayer()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (status) {
                CallPlaybackStatus.IDLE -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surface),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Headphones,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "통화 녹음",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val subText = buildList {
                                if (fallbackDurationSec > 0L) {
                                    add(DateUtils.formatDurationKorean(fallbackDurationSec))
                                }
                                if (displayFileName.isNotBlank()) {
                                    add(displayFileName)
                                }
                            }.joinToString(" · ")
                            if (subText.isNotBlank()) {
                                Text(
                                    text = subText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Button(
                            onClick = { startOrTogglePlayback() },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "녹음 듣기",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                CallPlaybackStatus.PREPARING -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = "녹음 파일을 불러오는 중...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                CallPlaybackStatus.PLAYING,
                CallPlaybackStatus.PAUSED,
                CallPlaybackStatus.COMPLETED -> {
                    // 상단 헤더: 상태 + 파일명 + 배속 칩
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = if (status == CallPlaybackStatus.PLAYING) {
                                Icons.Default.GraphicEq
                            } else {
                                Icons.Default.Headphones
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (status) {
                                    CallPlaybackStatus.PLAYING -> "녹음 재생 중"
                                    CallPlaybackStatus.COMPLETED -> "재생 완료"
                                    else -> "일시정지"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (displayFileName.isNotBlank()) {
                                Text(
                                    text = displayFileName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (speedSupported) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { cyclePlaybackSpeed() },
                            ) {
                                Text(
                                    text = CallRecordingPlaybackHelper.formatSpeedLabel(playbackSpeed),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }

                    // 재생 슬라이더 + 시간 표시
                    val safeDuration = durationMs.coerceAtLeast(1L)
                    val shownPosMs = (if (isScrubbing) scrubPositionMs else positionMs)
                        .coerceIn(0L, safeDuration)
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Slider(
                            value = shownPosMs.toFloat(),
                            onValueChange = { raw ->
                                isScrubbing = true
                                scrubPositionMs = raw.toLong().coerceIn(0L, safeDuration)
                            },
                            onValueChangeFinished = {
                                val target = scrubPositionMs
                                isScrubbing = false
                                seekToMs(target)
                            },
                            valueRange = 0f..safeDuration.toFloat(),
                            enabled = durationMs > 0L,
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(28.dp),
                        )
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = CallRecordingPlaybackHelper.formatPlaybackTime(shownPosMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = CallRecordingPlaybackHelper.formatPlaybackTime(durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // 재생 컨트롤 (-10초 · 재생/일시정지 · +10초)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        IconButton(
                            onClick = {
                                val base = if (isScrubbing) scrubPositionMs else positionMs
                                seekToMs(base - CallRecordingPlaybackHelper.SKIP_INTERVAL_MS)
                            },
                            enabled = durationMs > 0L,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Replay10,
                                contentDescription = "10초 뒤로",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            shape = CircleShape,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable { startOrTogglePlayback() },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (status == CallPlaybackStatus.PLAYING) {
                                        Icons.Default.Pause
                                    } else {
                                        Icons.Default.PlayArrow
                                    },
                                    contentDescription = if (status == CallPlaybackStatus.PLAYING) {
                                        "일시정지"
                                    } else {
                                        "재생"
                                    },
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        IconButton(
                            onClick = {
                                val base = if (isScrubbing) scrubPositionMs else positionMs
                                seekToMs(base + CallRecordingPlaybackHelper.SKIP_INTERVAL_MS)
                            },
                            enabled = durationMs > 0L,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Forward10,
                                contentDescription = "10초 앞으로",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }

                CallPlaybackStatus.ERROR -> {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(18.dp),
                        )
                        Text(
                            text = errorMessage ?: "녹음 파일을 재생할 수 없습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { startOrTogglePlayback() },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("다시 시도", style = MaterialTheme.typography.labelSmall)
                        }

                        val externalTarget = (resolvedUri ?: Uri.parse(audioUri))
                            .takeIf { it.scheme.equals("content", ignoreCase = true) }
                        if (externalTarget != null) {
                            TextButton(
                                onClick = { openAudioInExternalPlayer(context, externalTarget) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("외부 앱으로 열기", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun prepareCallAudioPlayer(
    context: Context,
    rawUri: String,
    attributes: AudioAttributes,
): PreparedAudioResult {
    val primaryUri = Uri.parse(rawUri)
    val candidates = buildList {
        add(primaryUri)
        val fallback = findMediaStoreAudioFallbackUri(context, primaryUri)
        if (fallback != null && fallback != primaryUri) {
            add(fallback)
        }
    }

    var firstError: Throwable? = null
    for (candidate in candidates) {
        kotlin.coroutines.coroutineContext.ensureActive()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attributes)
            setMediaPlayerDataSource(context, mp, candidate)
            mp.prepare()
            kotlin.coroutines.coroutineContext.ensureActive()
            val durMs = runCatching { mp.duration.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
            return PreparedAudioResult(
                player = mp,
                resolvedUri = candidate,
                durationMs = durMs,
            )
        } catch (t: Throwable) {
            runCatching { mp.release() }
            if (t is CancellationException) throw t
            if (firstError == null) firstError = t
        }
    }
    throw firstError ?: FileNotFoundException("녹음 파일을 열 수 없습니다: $rawUri")
}

private fun setMediaPlayerDataSource(
    context: Context,
    mp: MediaPlayer,
    uri: Uri,
) {
    if (uri.scheme.equals("file", ignoreCase = true)) {
        val path = uri.path
        if (path.isNullOrBlank()) throw FileNotFoundException("잘못된 녹음 파일 경로")
        val file = File(path)
        if (!file.exists()) throw FileNotFoundException("녹음 파일 없음: ${file.name}")
        FileInputStream(file).use { fis ->
            mp.setDataSource(fis.fd)
        }
        return
    }

    val openedViaAfd = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
            if (afd.declaredLength < 0L) {
                mp.setDataSource(afd.fileDescriptor)
            } else {
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.declaredLength)
            }
            true
        } ?: false
    }

    if (openedViaAfd.getOrDefault(false)) return
    val afdErr = openedViaAfd.exceptionOrNull()
    if (afdErr is SecurityException || afdErr is FileNotFoundException) {
        throw afdErr
    }
    mp.setDataSource(context, uri)
}

private fun findMediaStoreAudioFallbackUri(context: Context, uri: Uri): Uri? {
    val fileName = resolveAudioDisplayName(context, uri) ?: return null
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
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                ContentUris.withAppendedId(audioUri, cursor.getLong(0))
            } else {
                null
            }
        }
    }.getOrNull()
}

private fun resolveAudioDisplayName(context: Context, uri: Uri): String? {
    if (uri.scheme.equals("file", ignoreCase = true)) {
        return uri.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()
    if (!queried.isNullOrBlank()) return queried
    return CallRecordingPlaybackHelper.extractFallbackFileNameFromUri(uri.toString())
        .takeIf { it.isNotBlank() }
}

private fun openAudioInExternalPlayer(context: Context, contentUri: Uri) {
    runCatching {
        val mime = runCatching { context.contentResolver.getType(contentUri) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "audio/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "녹음 파일 재생 앱 선택"))
    }
}
