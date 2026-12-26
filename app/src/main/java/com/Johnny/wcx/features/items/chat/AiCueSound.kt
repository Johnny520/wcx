package com.Johnny.wcx.features.items.chat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.Johnny.wcx.features.ai.AiConfig
import com.Johnny.wcx.utils.WeLogger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * 三击提示音。所有音色都是现场合成的短音，不带音频资源（资源要打进 APK、换音色得重新打包）。
 *
 * 声音集中在 300Hz~1600Hz：手机扬声器对 200Hz 以下响应很弱，太低的频率会「明明在播却听不见」。
 * 衰减时间也留够，避免短到被 AudioTrack 启动延迟吃掉。
 *
 * 走 **媒体** 通道（`USAGE_MEDIA`）而不是提示音通道：后者挂在系统音量的「提示音」档上，
 * MIUI 上静音或该档为 0 时完全没有声音（实机上就是这么「哑」的）。
 */
internal object AiCueSound {

    /** 音色。id 存进 `AiConfig`，增删枚举不会让已选的音色错位。 */
    enum class Style(val id: String, val label: String, val hint: String, val durationMs: Int) {
        WOOD(AiConfig.CUE_STYLE_WOOD, "木质", "一下低沉的敲击", 260),
        DEEP(AiConfig.CUE_STYLE_DEEP, "低沉", "一声柔和的低频水滴", 460),
        CRISP("crisp", "清脆", "短促的一声高音", 260),
        BELL("bell", "叮咚", "两声上行的短铃", 360),
        SOFT("soft", "柔和", "一段平缓的正弦，安静环境用", 420),
        KNOCK("knock", "叩门", "两下快速的木质叩击", 340),
        BUBBLE("bubble", "气泡", "一下轻快上滑的泡泡音", 220),
        MARIMBA("marimba", "木琴", "三连音上行，清亮有节奏", 380),
        ELECTRONIC("electronic", "电子", "两声科技感短提示", 320),
        CHIME("chime", "风铃", "三声轻柔的高音铃", 480);

        companion object {
            /** id → 序号；未知 id 落到第一个，不抛异常。 */
            fun indexOf(id: String): Int = values().indexOfFirst { it.id == id }.coerceAtLeast(0)
        }
    }

    private const val TAG = "AiCueSound"
    private const val SAMPLE_RATE = 44_100

    private val playLock = Any()
    @Volatile
    private var activeTrack: AudioTrack? = null
    @Volatile
    private var playGeneration = 0

    /** 三击触发时调用：关掉开关就什么都不做。 */
    fun play() {
        if (!AiConfig.isCueSoundEnabled) return
        preview(Style.indexOf(AiConfig.cueSoundId))
    }

    /** 试听指定音色。设置页用它，**不受开关影响** —— 关着也能先听再决定。 */
    fun preview(style: Int) {
        val generation = ++playGeneration
        val resolved = style.coerceIn(0, Style.values().lastIndex)
        Thread {
            // 新一次试听立即抢占上一声：连续点不同音色时每一声都要响，不能因为上一声还在播被吞掉。
            synchronized(playLock) {
                if (generation == playGeneration) stopActive()
            }
            runCatching { playNow(resolved, generation) }
                .onFailure { WeLogger.w(TAG, "提示音播放失败", it) }
        }.apply { isDaemon = true }.start()
    }

    private fun stopActive() {
        runCatching { activeTrack?.stop() }
        runCatching { activeTrack?.release() }
        activeTrack = null
    }

    private fun playNow(style: Int, generation: Int) {
        val pcm = render(style)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        synchronized(playLock) {
            if (generation != playGeneration) {
                runCatching { track.release() }
                return
            }
            stopActive()
            activeTrack = track
        }
        try {
            // 静态模式下写入之前 state 恒为 STATE_NO_STATIC_DATA(2)，写完才变 STATE_INITIALIZED。
            // 所以这里不能拿 state 当门槛（之前就是被它挡住、一声没出），只看写入结果。
            val written = track.write(pcm, 0, pcm.size)
            if (written <= 0) {
                WeLogger.w(TAG, "写入失败：written=$written state=${track.state}")
                return
            }
            track.play()
            val durationMs = pcm.size * 1000L / SAMPLE_RATE
            WeLogger.d(TAG, "播放提示音 #$style：${Style.values()[style].label} $written 帧 / ${durationMs}ms")
            Thread.sleep(durationMs + 40L)
        } finally {
            synchronized(playLock) {
                if (activeTrack === track) activeTrack = null
            }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun render(style: Int): ShortArray {
        val spec = Style.values().getOrElse(style) { Style.WOOD }
        val total = SAMPLE_RATE * spec.durationMs / 1000
        val pcm = ShortArray(total)
        for (index in 0 until total) {
            val time = index.toFloat() / SAMPLE_RATE
            val value = when (spec) {
                Style.WOOD -> wood(time)
                Style.DEEP -> deep(time)
                Style.CRISP -> crisp(time)
                Style.BELL -> bell(time)
                Style.SOFT -> soft(time)
                Style.KNOCK -> knock(time)
                Style.BUBBLE -> bubble(time)
                Style.MARIMBA -> marimba(time)
                Style.ELECTRONIC -> electronic(time)
                Style.CHIME -> chime(time)
            }
            pcm[index] = (value.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
        }
        return pcm
    }

    /** 木质敲击：300Hz 基频 + 600Hz 泛音，约 180ms 内衰减干净。 */
    private fun wood(time: Float): Double {
        val attack = (time / 0.002f).coerceAtMost(1f)
        val seconds = time.toDouble()
        val fundamental = sin(2.0 * PI * 300.0 * seconds) * exp(-18.0 * seconds)
        val partial = sin(2.0 * PI * 600.0 * seconds) * exp(-28.0 * seconds) * 0.24
        return (fundamental + partial) * attack * 0.58
    }

    /** 低频水滴：200 → 420Hz 上滑 150ms，衰减慢、尾巴柔。 */
    private fun deep(time: Float): Double {
        val span = 0.15f
        val sweep = time.coerceAtMost(span)
        val tail = time - sweep
        val from = 200.0
        val to = 420.0
        val phase = 2.0 * PI * (
            from * sweep + (to - from) * sweep * sweep / (2.0 * span) + to * tail
            )
        val attack = (time / 0.008f).coerceAtMost(1f)
        return sin(phase) * exp(-5.5 * time.toDouble()) * attack * 0.60
    }

    /** 清脆：880Hz 主音 + 1760Hz 泛音，短促但够听得见。 */
    private fun crisp(time: Float): Double {
        val t = time.toDouble()
        val attack = (time / 0.0015f).coerceAtMost(1f)
        val fundamental = sin(2.0 * PI * 880.0 * t) * exp(-14.0 * t)
        val partial = sin(2.0 * PI * 1760.0 * t) * exp(-24.0 * t) * 0.25
        return (fundamental + partial) * attack * 0.52
    }

    /** 叮咚：660Hz → 880Hz 两声，每声约 120ms，第二声起音稍软。 */
    private fun bell(time: Float): Double {
        val t = time.toDouble()
        val firstEnd = 0.12
        return if (t < firstEnd) {
            sin(2.0 * PI * 660.0 * t) * exp(-10.0 * t) * 0.55
        } else {
            val u = t - firstEnd
            val attack = (u / 0.004).coerceAtMost(1.0)
            sin(2.0 * PI * 880.0 * u) * exp(-11.0 * u) * attack * 0.58
        }
    }

    /** 柔和：523Hz 单一正弦 + 慢起慢落，适合安静环境。 */
    private fun soft(time: Float): Double {
        val t = time.toDouble()
        val attack = (time / 0.02f).coerceAtMost(1f)
        return sin(2.0 * PI * 523.0 * t) * exp(-4.5 * t) * attack * 0.48
    }

    /** 叩门：两下 320Hz 的木质敲击，间隔 110ms。 */
    private fun knock(time: Float): Double {
        val t = time.toDouble()
        val gap = 0.11
        val beat = if (t < gap) t else t - gap
        val attack = (beat / 0.0015).coerceAtMost(1.0)
        return sin(2.0 * PI * 320.0 * beat) * exp(-18.0 * beat) * attack * 0.60
    }

    /** 气泡：380 → 920Hz 快速上滑的 pop 音。 */
    private fun bubble(time: Float): Double {
        val span = 0.09f
        val sweep = time.coerceAtMost(span)
        val tail = time - sweep
        val from = 380.0
        val to = 920.0
        val phase = 2.0 * PI * (
            from * sweep + (to - from) * sweep * sweep / (2.0 * span) + to * tail
            )
        val attack = (time / 0.002f).coerceAtMost(1f)
        return sin(phase) * exp(-16.0 * time.toDouble()) * attack * 0.58
    }

    /** 木琴：C5 → E5 → G5 三连音，每音 100ms。 */
    private fun marimba(time: Float): Double {
        val t = time.toDouble()
        val step = 0.10
        val index = (t / step).toInt().coerceIn(0, 2)
        val u = t - index * step
        val freq = when (index) {
            0 -> 523.25
            1 -> 659.25
            else -> 783.99
        }
        val attack = (u / 0.002).coerceAtMost(1.0)
        val fundamental = sin(2.0 * PI * freq * u) * exp(-11.0 * u)
        val overtone = sin(2.0 * PI * freq * 2.0 * u) * exp(-20.0 * u) * 0.18
        return (fundamental + overtone) * attack * 0.54
    }

    /** 电子：两声短 beep（1000Hz / 1400Hz），带轻微三次谐波增加辨识度。 */
    private fun electronic(time: Float): Double {
        val t = time.toDouble()
        val gap = 0.13
        if (t >= gap + 0.10) return 0.0
        val second = t >= gap
        val u = if (second) t - gap else t
        val freq = if (second) 1400.0 else 1000.0
        val attack = (u / 0.003).coerceAtMost(1.0)
        val release = ((0.10 - u) / 0.012).coerceAtMost(1.0).coerceAtLeast(0.0)
        val fundamental = sin(2.0 * PI * freq * u)
        val harmonic = sin(2.0 * PI * freq * 3.0 * u) * 0.16
        return (fundamental + harmonic) * attack * release * 0.42
    }

    /** 风铃：1046 / 1318 / 1568Hz 三声轻柔高音铃，依次间隔 100ms。 */
    private fun chime(time: Float): Double {
        val t = time.toDouble()
        val step = 0.10
        val index = (t / step).toInt().coerceIn(0, 2)
        val u = t - index * step
        val freq = when (index) {
            0 -> 1046.5
            1 -> 1318.5
            else -> 1568.0
        }
        val attack = (u / 0.003).coerceAtMost(1.0)
        return sin(2.0 * PI * freq * u) * exp(-8.0 * u) * attack * 0.44
    }
}
