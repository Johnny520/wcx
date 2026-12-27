package com.Johnny.wcx.features.items.chat

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.utils.HostInfo
import h.Hchat.hooks.api.core.WeChatApis
import java.io.File
import java.nio.ByteBuffer

/** 链接解析预览的保存 / 发送动作，全部在 IO 线程调用。 */
internal object LinkMediaActions {

    /** 从 mp4 中提取 AAC 音轨为 m4a；无音轨返回 null。 */
    fun extractAudio(video: File): File? {
        val target = File(HostInfo.application.cacheDir, "link_preview/audio_${System.currentTimeMillis()}.m4a")
        target.parentFile?.mkdirs()
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(video.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(256 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                info.size = extractor.readSampleData(buffer, 0)
                if (info.size < 0) break
                info.presentationTimeUs = extractor.sampleTime
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            return target.takeIf { it.isFile && it.length() > 0 }
        } catch (_: Throwable) {
            target.delete()
            return null
        } finally {
            runCatching { muxer?.stop(); muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    fun saveVideo(context: Context, file: File): Boolean =
        saveToMediaStore(
            context,
            file,
            mime = "video/mp4",
            relativePath = Environment.DIRECTORY_MOVIES + "/WCX",
            legacyDir = Environment.DIRECTORY_MOVIES,
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            displayName = "wcx_link_${System.currentTimeMillis()}.mp4",
        )

    fun saveAudio(context: Context, file: File): Boolean =
        saveToMediaStore(
            context,
            file,
            mime = "audio/mp4",
            relativePath = Environment.DIRECTORY_MUSIC + "/WCX",
            legacyDir = Environment.DIRECTORY_MUSIC,
            collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            displayName = "wcx_link_${System.currentTimeMillis()}.m4a",
        )

    private fun saveToMediaStore(
        context: Context,
        file: File,
        mime: String,
        relativePath: String,
        legacyDir: String,
        collection: android.net.Uri,
        displayName: String,
    ): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, values) ?: return false
            context.contentResolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: return false
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            true
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(legacyDir), "WCX")
            dir.mkdirs()
            val target = File(dir, displayName)
            file.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            true
        }
    }.getOrDefault(false)

    suspend fun sendVideo(talker: String, file: File): Boolean {
        if (!WeMessageApi.awaitSendReady()) return false
        val viaHchat = runCatching {
            WeChatApis.media()?.videos()?.send(talker, file.absolutePath) ?: false
        }.getOrDefault(false)
        return viaHchat || WeMessageApi.sendVideo(talker, file.absolutePath)
    }

    suspend fun sendImage(talker: String, file: File): Boolean {
        if (!WeMessageApi.awaitSendReady()) return false
        val viaHchat = runCatching {
            WeChatApis.media()?.images()?.sendOriginal(talker, file.absolutePath) ?: false
        }.getOrDefault(false)
        return viaHchat || WeMessageApi.sendImage(talker, file.absolutePath)
    }

    suspend fun sendAudio(talker: String, file: File): Boolean {
        if (!WeMessageApi.awaitSendReady()) return false
        return WeMessageApi.sendFile(talker, file.absolutePath, file.name, null)
    }
}
