package h.Hchat.hooks.items.linkparse

import java.io.File

/**
 * 供 WCX 消息长按菜单「解析」使用的同步门面：只把链接解析并下载为本地媒体文件，
 * 不做任何自动发送。发送与否、发送到哪个会话由调用方（用户）决定。
 */
object LinkParseResolver {

    sealed interface ParsedMedia {
        data class Video(val file: File) : ParsedMedia
        data class Images(val files: List<File>) : ParsedMedia
    }

    /** 识别文本里的抖音/小红书公开作品链接；同包内直接复用原有的严格 URL 校验。 */
    fun findMatch(text: String): WorkLinkMatcher.Match? = WorkLinkMatcher.find(text)

    /** 同步解析并下载，需在 IO 线程调用；失败返回 null，不留半截文件。 */
    fun resolve(match: WorkLinkMatcher.Match, cacheDir: File): ParsedMedia? {
        val dir = File(cacheDir, "link_preview").apply { mkdirs() }
        return when (val resolution = WorkVideoClient().resolve(match)) {
            is WorkResolution.Video -> {
                val target = File(dir, "video_${System.currentTimeMillis()}_${System.nanoTime()}.mp4")
                val client = WorkVideoClient()
                for (url in resolution.candidates) {
                    if (client.download(url, match.platform, target)) return ParsedMedia.Video(target)
                }
                null
            }
            is WorkResolution.Gallery -> {
                val client = WorkImageClient()
                val files = ArrayList<File>(resolution.images.size)
                resolution.images.take(WorkImageExtractor.MAX_IMAGES).forEachIndexed { index, source ->
                    val base = File(dir, "image_${System.currentTimeMillis()}_${System.nanoTime()}_$index")
                    client.download(source, match.platform, base)?.let { files += it.file }
                }
                files.takeIf { it.isNotEmpty() }?.let { ParsedMedia.Images(it) }
            }
            null -> null
        }
    }
}
