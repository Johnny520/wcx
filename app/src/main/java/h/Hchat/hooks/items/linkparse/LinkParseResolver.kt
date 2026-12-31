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

    /** 对外只暴露纯数据，避免 public API 泄漏包内 internal 类型。 */
    data class LinkMatch(val platform: String, val url: String, val requiresRedirect: Boolean)

    /** 总开关状态；关掉后长按菜单也不显示「解析」。 */
    fun isEnabled(context: android.content.Context): Boolean = LinkParseSettings(context).enabled()

    /** 识别文本里的抖音/小红书公开作品链接；同包内直接复用原有的严格 URL 校验。 */
    fun findMatch(text: String): LinkMatch? = WorkLinkMatcher.find(text)?.let {
        LinkMatch(it.platform.name, it.url, it.requiresRedirect)
    }

    /** 同步解析并下载，需在 IO 线程调用；失败返回 null，不留半截文件。 */
    fun resolve(match: LinkMatch, cacheDir: File): ParsedMedia? {
        val internalMatch = WorkLinkMatcher.Match(
            WorkLinkMatcher.Platform.valueOf(match.platform),
            match.url,
            match.requiresRedirect,
        )
        val dir = File(cacheDir, "link_preview").apply { mkdirs() }
        return when (val resolution = WorkVideoClient().resolve(internalMatch)) {
            is WorkResolution.Video -> {
                val target = File(dir, "video_${System.currentTimeMillis()}_${System.nanoTime()}.mp4")
                val client = WorkVideoClient()
                for (url in resolution.candidates) {
                    if (client.download(url, internalMatch.platform, target)) return ParsedMedia.Video(target)
                }
                null
            }
            is WorkResolution.Gallery -> {
                val client = WorkImageClient()
                val files = ArrayList<File>(resolution.images.size)
                resolution.images.take(WorkImageExtractor.MAX_IMAGES).forEachIndexed { index, source ->
                    val base = File(dir, "image_${System.currentTimeMillis()}_${System.nanoTime()}_$index")
                    client.download(source, internalMatch.platform, base)?.let { files += it.file }
                }
                files.takeIf { it.isNotEmpty() }?.let { ParsedMedia.Images(it) }
            }
            null -> null
        }
    }
}
