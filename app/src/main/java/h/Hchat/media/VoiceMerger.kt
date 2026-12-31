package h.Hchat.media

import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal object VoiceMerger {
    private const val SILK_HZ = AudioTransformBridge.DEFAULT_HZ
    private const val BUFFER_SIZE = 64 * 1024

    fun merge(files: List<File>, target: File, gapMs: Int, checkActive: () -> Unit) {
        require(files.size >= 2) { "至少需要两条语音" }
        require(gapMs >= 0) { "语音间隔不能为负数" }
        val destination = target.canonicalFile
        files.forEach { source ->
            checkActive()
            require(source.isFile && source.length() > 0L) { "语音文件不存在或为空" }
            require(source.canonicalFile != destination) { "合并输出不能覆盖原始语音" }
        }
        val parent = destination.parentFile ?: error("无法创建合并目录")
        check(parent.isDirectory || parent.mkdirs()) { "无法创建合并目录" }
        val workDir = File(parent, "voice_merge_${UUID.randomUUID()}")
        check(workDir.mkdir()) { "无法创建语音合并缓存目录" }
        try {
            val bridge = AudioTransformBridge()
            val mergedPcm = File(workDir, "merged.pcm")
            val partPcm = File(workDir, "part.pcm")
            val buffer = ByteArray(BUFFER_SIZE)
            mergedPcm.outputStream().buffered(BUFFER_SIZE).use { output ->
                files.forEachIndexed { index, source ->
                    checkActive()
                    val decoded = bridge.autoToMonoPcmWithInfo(source.path, partPcm.path, SILK_HZ)
                    checkActive()
                    val bytes = partPcm.length()
                    check(decoded.code == 0 && decoded.sampleRate > 0 && bytes > 0L && bytes % 2 == 0L) {
                        "第 ${index + 1} 条语音解码失败：${decoded.code}"
                    }
                    appendPcm(partPcm, decoded.sampleRate, output, buffer, checkActive)
                    partPcm.delete()
                    if (gapMs > 0 && index != files.lastIndex) {
                        buffer.fill(0)
                        var remaining = gapMs.toLong() * SILK_HZ / 1000L * 2L
                        while (remaining > 0L) {
                            checkActive()
                            val count = minOf(remaining, buffer.size.toLong()).toInt()
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                    }
                }
            }
            checkActive()
            val encoded = File(workDir, "merged.silk")
            val code = bridge.pcmToSilk(mergedPcm.path, encoded.path, SILK_HZ, SILK_HZ, 1)
            checkActive()
            check(code == 0 && encoded.length() > 0L) { "PCM 转 Silk 失败：$code" }
            check(encoded.renameTo(destination)) { "无法保存合并语音" }
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun appendPcm(source: File, rate: Int, output: OutputStream, buffer: ByteArray, checkActive: () -> Unit) {
        if (rate == SILK_HZ) {
            source.inputStream().use { input ->
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        } else {
            val samples = source.length() / 2L
            val count = (samples.toDouble() * SILK_HZ / rate).roundToLong().coerceAtLeast(1L)
            writeResampledPcm16(source, output, 0L, samples, count, rate.toDouble() / SILK_HZ, checkActive) {
                _, sample -> sample
            }
        }
    }
}

/** 单声道小端 PCM。减速时多个输出点可能落在同一对输入采样点之间。 */
internal inline fun writeResampledPcm16(
    source: File,
    output: OutputStream,
    startSample: Long,
    sampleCount: Long,
    outputSamples: Long,
    step: Double,
    checkActive: () -> Unit,
    transform: (index: Long, sample: Double) -> Double
) {
    FileInputStream(source).use { stream ->
        stream.channel.position(startSample * 2L)
        val input = DataInputStream(stream.buffered(64 * 1024))
        var leftIndex = 0L
        var left = input.readPcm16()
        var right = if (sampleCount > 1L) input.readPcm16() else left
        for (index in 0L until outputSamples) {
            if (index % 4096L == 0L) checkActive()
            val position = index * step
            val base = position.toLong().coerceAtMost(sampleCount - 1L)
            while (leftIndex < base) {
                left = right
                leftIndex++
                right = if (leftIndex + 1L < sampleCount) input.readPcm16() else left
            }
            val interpolated = left + (right - left) * (position - base)
            val sample = transform(index, interpolated).roundToInt().coerceIn(-32768, 32767)
            output.write(sample and 0xff)
            output.write((sample ushr 8) and 0xff)
        }
    }
}

internal fun DataInputStream.readPcm16(): Int = java.lang.Short.reverseBytes(readShort()).toInt()
