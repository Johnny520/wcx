package h.Hchat.hooks.items.voicepanel

import h.Hchat.media.readPcm16
import h.Hchat.media.writeResampledPcm16
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow

/** 在分段器的单声道 16 位小端 PCM 上调音，保留源采样率，最后统一编码为 Silk。 */
internal data class VoiceAdjustments(
    val speed: Float = 1f,
    val gainDb: Float = 0f,
    val fadeInMillis: Int = 0,
    val fadeOutMillis: Int = 0,
    val trimSilence: Boolean = false
) {
    val enabled: Boolean
        get() = speed != 1f || gainDb != 0f || fadeInMillis > 0 || fadeOutMillis > 0 || trimSilence

    fun apply(pcm: File, sampleRate: Int, cancelled: AtomicBoolean) {
        require(sampleRate > 0) { "采样率无效" }
        checkCancelled(cancelled)
        val adjusted = File.createTempFile("adjust-", ".pcm", pcm.parentFile)
        try {
            val bytes = pcm.length()
            check(bytes > 0L && bytes % 2L == 0L) { "语音 PCM 为空或不完整" }
            val samples = bytes / 2L
            val range = if (trimSilence) findVoiceRange(pcm, samples, cancelled) else 0L until samples
            check(!range.isEmpty()) { "语音全部是静音" }
            processPcm(pcm, adjusted, range, sampleRate, cancelled)
            checkCancelled(cancelled)
            check(adjusted.renameTo(pcm)) { "无法保存调音语音" }
        } finally {
            adjusted.delete()
        }
    }

    private fun findVoiceRange(pcm: File, samples: Long, cancelled: AtomicBoolean): LongRange {
        var first = samples
        var last = -1L
        DataInputStream(pcm.inputStream().buffered(IO_BUFFER)).use { input ->
            for (index in 0L until samples) {
                if (index % 4096L == 0L) checkCancelled(cancelled)
                if (abs(input.readPcm16()) >= SILENCE_THRESHOLD) {
                    if (first == samples) first = index
                    last = index
                }
            }
        }
        return first..last
    }

    private fun processPcm(source: File, target: File, range: LongRange, sampleRate: Int, cancelled: AtomicBoolean) {
        val step = speed.coerceIn(0.5f, 2f).toDouble()
        val sampleCount = range.last - range.first + 1L
        val outputSamples = ceil(sampleCount / step).toLong()
        val gain = 10.0.pow(gainDb.coerceIn(-12f, 12f) / 20.0)
        fun fadeSamples(ms: Int) = (sampleRate.toLong() * ms.coerceIn(0, MAX_FADE_MILLIS) / 1000L).coerceAtMost(outputSamples)
        val fadeIn = fadeSamples(fadeInMillis)
        val fadeOut = fadeSamples(fadeOutMillis)
        target.outputStream().buffered(IO_BUFFER).use { output ->
            writeResampledPcm16(source, output, range.first, sampleCount, outputSamples, step,
                checkActive = { checkCancelled(cancelled) }) { index, sample ->
                var value = sample * gain
                if (index < fadeIn) value *= index.toDouble() / fadeIn
                val remaining = outputSamples - index - 1L
                if (remaining < fadeOut) value *= remaining.toDouble() / fadeOut
                value
            }
        }
    }

    private fun checkCancelled(cancelled: AtomicBoolean) {
        if (cancelled.get()) throw VoiceAdjustmentCancelledException()
    }

    private companion object {
        const val IO_BUFFER = 64 * 1024
        const val SILENCE_THRESHOLD = 500
        const val MAX_FADE_MILLIS = 10_000
    }
}

internal class VoiceAdjustmentCancelledException : RuntimeException("调音操作已取消")
