package h.Hchat.ui.miuix

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import h.Hchat.hooks.items.voicepanel.VoiceClip
import h.Hchat.hooks.items.voicepanel.copyVoiceDocument
import h.Hchat.hooks.items.voicepanel.voiceFileDurationMs
import h.Hchat.media.AudioTransformBridge
import h.Hchat.media.VoiceMerger
import h.Hchat.utils.HLog
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed class VoicePanelSource(val file: File) {
    class Save(file: File) : VoicePanelSource(file)
    class Trim(file: File) : VoicePanelSource(file)
    class Video(file: File) : VoicePanelSource(file)
    val saveOnly get() = this is Save
}

/** 只管理本次面板创建的文件，聊天原件和语音库文件由各自的所有者管理。 */
internal class VoicePanelMedia(context: Context) {
    private val app = context.applicationContext
    private val temp = File(app.cacheDir, "voice-panel-" + UUID.randomUUID())

    private fun target(extension: String): File {
        check(temp.isDirectory || temp.mkdirs()) { "无法创建音频缓存目录" }
        return File(temp, UUID.randomUUID().toString() + extension)
    }

    suspend fun importDocument(uri: Uri, video: Boolean): VoiceClip = withContext(Dispatchers.IO) {
        val name = queryDisplayName(app, uri) ?: if (video) "本地视频" else "本地语音"
        val file = copyVoiceDocument(app, uri, temp, name, video) { ensureActive() }
        var keep = false
        try {
            ensureActive()
            if (video) extract(file, name.substringBeforeLast('.') + " 音轨") else clip(file, name).also { keep = true }
        } finally {
            if (!keep) file.delete()
        }
    }

    suspend fun extract(source: File, name: String): VoiceClip = withContext(Dispatchers.IO) {
        val output = target(".m4a")
        try {
            val code = AudioTransformBridge().mp4ToM4a(source.path, output.path, AudioTransformBridge.DEFAULT_HZ)
            ensureActive()
            check(code == 0 && output.length() > 0L) { "无法提取音轨，请检查视频是否包含可解码的音频" }
            clip(output, name)
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    suspend fun merge(clips: List<VoiceClip>, gap: Int): VoiceClip = withContext(Dispatchers.IO) {
        val output = target(".silk")
        try {
            VoiceMerger.merge(clips.map { it.file }, output, gap) { ensureActive() }
            clip(output, "合并语音（" + clips.size + " 条）")
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    private fun clip(file: File, name: String): VoiceClip {
        val duration = voiceFileDurationMs(file)
        require(duration > 0) { "无法读取音频时长" }
        return VoiceClip(file.name, name, file, duration)
    }

    suspend fun export(activity: Activity, file: File, name: String): Boolean {
        val type = withContext(Dispatchers.IO) { AudioTransformBridge().getFileType(file.path) }
        val (extension, mime) = when (type) {
            2 -> ".mp3" to "audio/mpeg"
            3 -> ".wav" to "audio/wav"
            4 -> ".flac" to "audio/flac"
            5 -> ".ogg" to "audio/ogg"
            else -> ".m4a" to "audio/mp4"
        }
        val title = name.replace('/', '_').take(80).ifBlank { "语音" }
        val filename = if (title.endsWith(extension, true)) title else title + extension
        val uri = pickVoiceDocuments(activity, mime, createName = filename).firstOrNull() ?: return false
        withContext(Dispatchers.IO) {
            var converted: File? = null
            try {
                if (extension == ".m4a" && type != 7) {
                    converted = target(extension)
                    val bridge = AudioTransformBridge()
                    val code = bridge.autoToM4a(file.path, converted.path, AudioTransformBridge.DEFAULT_HZ)
                    check(code == 0 && converted.length() > 0L) { "转换 M4A 失败" }
                }
                ensureActive()
                val stream = app.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入所选文件")
                stream.use { dest ->
                    (converted ?: file).inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            dest.write(buffer, 0, count)
                        }
                    }
                }
            } catch (error: Throwable) {
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
                    .onFailure { HLog.e("[Hchat:VoicePanel] 清理未完成的音频导出失败", it) }
                throw error
            } finally {
                converted?.delete()
            }
        }
        return true
    }

    fun close() {
        temp.deleteRecursively()
    }
}
