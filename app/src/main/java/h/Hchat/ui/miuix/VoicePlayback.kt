package h.Hchat.ui.miuix

import android.app.Activity
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.items.voicepanel.VoiceClip
import h.Hchat.media.AudioTransformBridge
import h.Hchat.utils.HLog
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 面板内共用一个播放器，切换语音时取消上一次的准备工作。 */
internal class VoicePlayback(private val activity: Activity, private val scope: CoroutineScope) {
    var active: VoiceClip? by mutableStateOf(null)
        private set
    var playing: Boolean by mutableStateOf(false)
        private set
    var progress: Float by mutableStateOf(0f)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val preparation = Semaphore(1)
    private var player: MediaPlayer? = null
    private var prepareJob: Job? = null
    private var prepared = false
    private var foreground = true
    private var pendingSeek: Float? = null

    private val ticker = object : Runnable {
        override fun run() {
            val current = player ?: return
            if (!playing) return
            runCatching {
                val duration = current.duration
                if (duration > 0) progress = (current.currentPosition.toFloat() / duration).coerceIn(0f, 1f)
                main.postDelayed(this, 80L)
            }.onFailure(::fail)
        }
    }

    fun onForegroundChanged(visible: Boolean) {
        foreground = visible
        if (!visible) {
            if (prepared) pause() else stop()
        }
    }

    fun toggle(clip: VoiceClip) {
        if (!foreground || activity.isFinishing || activity.isDestroyed) return
        if (active?.id != clip.id || active?.file != clip.file) {
            stop()
            active = clip
            prepareJob = scope.launch {
                try {
                    preparation.withPermit {
                        withContext(Dispatchers.IO) { prepare(clip.file) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    currentCoroutineContext().ensureActive()
                    fail(error)
                }
            }
        } else if (playing) {
            pause()
        } else if (prepared) {
            if (progress >= 1f) seek(0f)
            play()
        }
    }

    private suspend fun prepare(source: File) {
        require(source.isFile) { "语音文件不存在" }
        val bridge = AudioTransformBridge()
        val converted = if (bridge.getFileType(source.absolutePath) == 1) {
            File.createTempFile("hchat_voice_", ".m4a", activity.cacheDir)
        } else null
        try {
            if (converted != null) {
                val code = bridge.silkToM4a(source.absolutePath, converted.absolutePath, AudioTransformBridge.DEFAULT_HZ)
                check(code == 0 && converted.length() > 0) { "Silk 转试听文件失败" }
            }
            currentCoroutineContext().ensureActive()
            // setDataSource 会复制文件描述符，交给播放器后即可清理本次转码的临时文件。
            FileInputStream(converted ?: source).use { input ->
                withContext(Dispatchers.Main.immediate) {
                    val next = MediaPlayer()
                    player = next
                    next.setOnPreparedListener { media ->
                        if (player !== media) return@setOnPreparedListener
                        prepared = true
                        pendingSeek?.let(::seek)
                        if (foreground) play()
                    }
                    next.setOnCompletionListener { media ->
                        if (player !== media) return@setOnCompletionListener
                        playing = false
                        progress = 1f
                        main.removeCallbacks(ticker)
                    }
                    next.setOnErrorListener { media, what, extra ->
                        if (player === media) fail(IllegalStateException("MediaPlayer: $what/$extra"))
                        true
                    }
                    next.setDataSource(input.fd)
                    next.prepareAsync()
                }
            }
        } finally {
            converted?.delete()
        }
    }

    private fun play() {
        val current = player ?: return
        runCatching {
            current.start()
            playing = true
            main.post(ticker)
        }.onFailure(::fail)
    }

    private fun pause() {
        if (!playing) return
        main.removeCallbacks(ticker)
        playing = false
        runCatching { player?.pause() }.onFailure(::fail)
    }

    fun seek(fraction: Float) {
        if (active == null) return
        val value = fraction.coerceIn(0f, 1f)
        if (!prepared) {
            pendingSeek = value
            progress = value
            return
        }
        val current = player ?: return
        pendingSeek = null
        runCatching {
            val duration = current.duration
            if (duration > 0) {
                current.seekTo((duration * value).toInt().coerceIn(0, duration))
                progress = value
            }
        }.onFailure(::fail)
    }

    fun stop() {
        prepareJob?.cancel()
        prepareJob = null
        main.removeCallbacks(ticker)
        val previous = player
        player = null
        runCatching { previous?.release() }
        playing = false
        prepared = false
        active = null
        progress = 0f
        pendingSeek = null
    }

    private fun fail(error: Throwable) {
        stop()
        HLog.e("[Hchat:VoicePlayback] 语音试听失败", error)
        if (foreground && !activity.isFinishing && !activity.isDestroyed) {
            Toast.makeText(activity, "无法播放语音", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun rememberVoicePlayback(activity: Activity): VoicePlayback {
    val scope = rememberCoroutineScope()
    val playback = remember(activity) { VoicePlayback(activity, scope) }
    DisposableEffect(playback) {
        val subscription = WeChatApis.lifecycle()?.subscribe { event ->
            if (event.activity === activity) {
                if (event.isDestroy) playback.stop() else playback.onForegroundChanged(event.isResume)
            }
        }
        onDispose {
            subscription?.unsubscribe()
            playback.stop()
        }
    }
    return playback
}

private object VoiceWaveformCache {
    private const val MAX_ENTRIES = 32
    private val values = LinkedHashMap<String, FloatArray>(MAX_ENTRIES, 0.75f, true)
    private val permit = Semaphore(1)

    suspend fun get(clip: VoiceClip, cacheDir: File): FloatArray? {
        if (clip.durationMs !in 1L..60_000L) return null
        return try {
            val file = clip.file
            val length = file.length()
            if (length !in 1L..(6L * 1024 * 1024)) return null
            val key = "${file.absolutePath}:$length:${file.lastModified()}"
            permit.withPermit {
                values[key]?.let { return@withPermit it }
                val result = decode(file, cacheDir) ?: return@withPermit null
                if (values.size >= MAX_ENTRIES) values.remove(values.keys.first())
                values[key] = result
                result
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            HLog.e("[Hchat:VoicePlayback] 读取语音波形失败", error)
            null
        }
    }

    private suspend fun decode(file: File, cacheDir: File): FloatArray? {
        val pcm = File.createTempFile("hchat_wave_", ".pcm", cacheDir)
        try {
            val decoded = AudioTransformBridge().autoToMonoPcmWithInfo(file.absolutePath, pcm.absolutePath)
            if (decoded.code != 0 || pcm.length() < 2L) return null
            val peaks = FloatArray(WAVEFORM_BARS)
            val samples = pcm.length() / 2L
            var index = 0L
            val buffer = ByteArray(32 * 1024)
            DataInputStream(FileInputStream(pcm)).use { input ->
                while (index < samples) {
                    currentCoroutineContext().ensureActive()
                    val read = min(buffer.size.toLong(), (samples - index) * 2L).toInt()
                    input.readFully(buffer, 0, read)
                    for (offset in 0 until read step 2) {
                        val low = buffer[offset].toInt() and 0xff
                        val high = buffer[offset + 1].toInt()
                        val sample = abs((high shl 8) or low)
                        val bucket = (index * peaks.size / samples).toInt()
                        peaks[bucket] = max(peaks[bucket], sample.toFloat())
                        index++
                    }
                }
            }
            val peak = peaks.maxOrNull()?.coerceAtLeast(1f) ?: return null
            return FloatArray(peaks.size) { (peaks[it] / peak).coerceIn(0.08f, 1f) }
        } finally {
            pcm.delete()
        }
    }
}

@Composable
internal fun VoiceClipWaveform(
    clip: VoiceClip,
    progress: Float,
    modifier: Modifier = Modifier,
    onSeek: ((Float) -> Unit)? = null
) {
    val context = LocalContext.current
    val peaks by produceState<FloatArray?>(null, clip.file, clip.durationMs) {
        value = null
        value = withContext(Dispatchers.IO) { VoiceWaveformCache.get(clip, context.cacheDir) }
    }
    val bars = peaks
    val played = progress.coerceIn(0f, 1f)
    val activeColor = MiuixTheme.colorScheme.primary
    val idleColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.32f)
    val seek by rememberUpdatedState(onSeek)
    Canvas(modifier.pointerInput(clip.file, onSeek != null) {
        if (onSeek != null) awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            var dragging = false
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed) break
                val delta = change.position - down.position
                if (!dragging) {
                    if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                    dragging = abs(delta.x) > viewConfiguration.touchSlop
                }
                if (dragging || !change.pressed) {
                    change.consume()
                    seek?.invoke((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                }
                if (!change.pressed) break
            }
        }
    }) {
        if (bars == null) {
            drawLine(idleColor, Offset(0f, center.y), Offset(size.width, center.y), size.height * 0.16f, StrokeCap.Round)
            if (played > 0f) drawLine(activeColor, Offset(0f, center.y), Offset(size.width * played, center.y), size.height * 0.16f, StrokeCap.Round)
            return@Canvas
        }
        val gap = size.width / bars.size
        bars.forEachIndexed { index, value ->
            val x = gap * (index + 0.5f)
            val height = (size.height * value).coerceIn(size.height * 0.06f, size.height)
            val color = if ((index + 0.5f) / bars.size <= played) activeColor else idleColor
            drawLine(color, Offset(x, (size.height - height) / 2f), Offset(x, (size.height + height) / 2f),
                (gap * 0.58f).coerceAtLeast(1.5f), StrokeCap.Round)
        }
    }
}

private const val WAVEFORM_BARS = 48
