package com.Johnny.wcx.features.items.shortvideos

import android.net.Uri
import android.util.Base64
import androidx.core.net.toUri
import com.Johnny.wcx.features.api.ui.WeShortVideosShareMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.utils.DownloadIcon
import com.Johnny.wcx.ui.utils.LinkIcon
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.copyToClipboard
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.android.showToastSuspend
import com.Johnny.wcx.utils.formatBytesSize
import com.Johnny.wcx.utils.fs.KnownPaths
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream

@Feature(name = "下载媒体", categories = ["视频号"], description = "向视频分享菜单中添加「复制链接」与「下载」菜单项")
object DownloadMedia : SwitchFeature(),
    WeShortVideosShareMenuApi.IMenuItemsProvider {

    private const val TAG = "DownloadMedia"
    private const val ENCRYPTED_PREFIX_SIZE = 128 * 1024
    private const val VIDEO_FORMAT_H265 = 2
    private const val VIDEO_FORMAT_H266 = 3

    override fun onEnable() {
        WeShortVideosShareMenuApi.addProvider(this)
    }

    override fun onDisable() {
        WeShortVideosShareMenuApi.removeProvider(this)
    }

    override fun getMenuItems(): List<WeShortVideosShareMenuApi.MenuItem> {
        return listOf(
            WeShortVideosShareMenuApi.MenuItem(
                777004,
                "复制链接",
                LinkIcon
            ) { _, mediaType, mediaList ->
                if (mediaType == 2) {
                    val imageUrls = mediaList.map { json ->
                        json.optString("url") + json.optString("url_token")
                    }

                    copyToClipboard(imageUrls.joinToString("\n"))
                    showToast("已复制")
                    return@MenuItem
                }

                if (mediaType == 4) {
                    val json = mediaList[0]

                    val clipItems = mutableListOf<Pair<String, String>>()

                    val duration = json.optInt("videoDuration")
                    val size = json.optInt("fileSize")
                    val displayDuration = "%02d:%02d:%02d".format(
                        Locale.CHINA,
                        duration / 3600, duration % 3600 / 60, duration % 60
                    )
                    val displaySize = formatBytesSize(size.toLong())
                    clipItems += "时长" to displayDuration
                    clipItems += "大小" to displaySize

                    val cdnInfo = json.optJSONObject("media_cdn_info")
                    if (cdnInfo == null || !cdnInfo.has("pcdn_url")) {
                        val url = json.optString("url")
                        val urlToken = json.optString("url_token")
                        val decodeKey = json.optString("decodeKey").ifBlank { json.optString("decode_key") }
                        clipItems += "密链" to joinUrlParts(url, urlToken)
                        clipItems += "密钥" to decodeKey
                    } else {
                        clipItems += "链接" to cdnInfo.optString("pcdn_url")
                    }

                    copyToClipboard(clipItems.joinToString("\n") { pair -> "${pair.first}: ${pair.second}" })
                    showToast("已复制")

                    return@MenuItem
                }

                showToast("未知的媒体类型!")
            },
            WeShortVideosShareMenuApi.MenuItem(
                777007,
                "下载",
                DownloadIcon
            ) { _, mediaType, mediaList ->
                if (mediaType == 2) {
                    val imageUrls = mediaList.map { json ->
                        json.optString("url") + json.optString("url_token")
                    }

                    CoroutineScope(Dispatchers.IO).launch {
                        downloadImages(imageUrls)
                    }

                    return@MenuItem
                }

                if (mediaType == 4) {
                    if (mediaList.isEmpty()) {
                        showToast("未找到视频信息")
                        return@MenuItem
                    }
                    val json = mediaList[0]

                    val cdnInfo = json.optJSONObject("media_cdn_info")

                    if (cdnInfo == null || !cdnInfo.has("pcdn_url")) {
                        val url = json.optString("url")
                        val urlToken = json.optString("url_token")
                        val decodeKey = json.optString("decodeKey").ifBlank { json.optString("decode_key") }

                        CoroutineScope(Dispatchers.IO).launch {
                            downloadAndDecryptVideo(decodeKey, url, urlToken, json)
                        }
                    } else {
                        val pcdnUrl = cdnInfo.optString("pcdn_url")

                        CoroutineScope(Dispatchers.IO).launch {
                            downloadPcdnVideo(pcdnUrl)
                        }
                    }

                    return@MenuItem
                }

                showToast("未知的媒体类型!")
            }
        )
    }

    private suspend fun downloadImages(imageUrls: List<String>) = withContext(Dispatchers.IO) {
        imageUrls.forEachIndexed { index, fullUrl ->
            val fileName = "image_${System.currentTimeMillis()}.png"

            showToastSuspend("开始下载第 ${index + 1} 张图片")

            runCatching {
                downloadFile(fullUrl, KnownPaths.downloads / fileName)
            }.onFailure {
                WeLogger.e(TAG, "failed to download ${index + 1}th image", it)
                showToastSuspend("第 ${index + 1} 张图片下载成功")
            }.onSuccess {
                showToastSuspend("已将图片下载到 /sdcard/Download/WCX/$fileName")
            }
        }
    }

    private suspend fun downloadAndDecryptVideo(
        decodeKey: String,
        url: String,
        urlToken: String,
        json: JSONObject? = null
    ) = withContext(Dispatchers.IO) {
        showToastSuspend("正在下载视频...")

        val baseDir = KnownPaths.downloads
        val fileName = "video_${System.currentTimeMillis()}.mp4"
        val tempFilePath = baseDir / "${fileName}.tmp"
        val finalFilePath = baseDir / fileName

        val fullUrl = if (json != null) resolveBestVideoUrl(url, urlToken, json)
        else preferCompatibleVideoFormat(joinUrlParts(url, urlToken))

        runCatching {
            downloadFile(fullUrl, tempFilePath)

            if (decodeKey.isNotBlank()) {
                showToastSuspend("正在解密视频...")
                val key = BigInteger(decodeKey)
                decryptFile(tempFilePath, finalFilePath, key)
                tempFilePath.deleteIfExists()
            } else {
                // 没有 decodeKey 说明该视频未加密，直接改名落盘
                Files.move(tempFilePath, finalFilePath, StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure {
            WeLogger.e(TAG, "failed to download video", it)
            showToastSuspend("视频下载失败!")
        }.onSuccess {
            showToastSuspend("已将视频下载到 /sdcard/Download/WCX/$fileName")
        }
    }

    private suspend fun downloadPcdnVideo(
        url: String
    ) = withContext(Dispatchers.IO) {
        showToastSuspend("开始下载视频")

        val fileName = "video_${System.currentTimeMillis()}.mp4"
        runCatching {
            downloadFile(url, KnownPaths.downloads / fileName)
        }.onFailure {
            WeLogger.e(TAG, "failed to download video", it)
            showToastSuspend("视频下载失败")
        }.onSuccess {
            showToastSuspend("已将视频下载到 /sdcard/Download/WCX/$fileName")
        }
    }

    private suspend fun downloadFile(url: String, targetPath: Path) = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        for (attempt in 1..2) {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Mobile MicroMessenger"
                    )
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) error("HTTP $code")
                    conn.inputStream.use { input ->
                        targetPath.outputStream().use { output -> input.copyTo(output) }
                    }
                } finally {
                    conn.disconnect()
                }
                return@withContext
            } catch (t: Throwable) {
                lastError = t
                WeLogger.w(TAG, "下载失败（第 $attempt 次）: ${t.message}")
                if (attempt < 2) Thread.sleep(800)
            }
        }
        throw lastError ?: IllegalStateException("下载失败")
    }

    // ── 视频 URL 选择（借鉴 wx_channel 的选流策略） ──────────────────────────────

    /**
     * 视频号直链的 url_token 可能是「?token=xxx」整段 query，也可能带 %26/%3d 编码。
     * 直接字符串相加在部分版本上会拼出坏链接（wx_channel 的 join_video_url_parts 同款处理）。
     */
    private fun joinUrlParts(baseUrl: String, urlToken: String): String {
        val base = baseUrl.trim()
        val tokenRaw = urlToken.trim()
        if (base.isEmpty()) return tokenRaw
        if (tokenRaw.isEmpty()) return base
        if (tokenRaw.startsWith("http://", true) || tokenRaw.startsWith("https://", true)) return tokenRaw
        var token = tokenRaw
        if (Regex("%(26|3d|3f)", RegexOption.IGNORE_CASE).containsMatchIn(token)) {
            token = token
                .replace("%26", "&", ignoreCase = true)
                .replace("%3d", "=", ignoreCase = true)
                .replace("%3f", "?", ignoreCase = true)
        }
        if (token.startsWith("http://", true) || token.startsWith("https://", true)) return token
        var b = base
        var fragment = ""
        val hash = b.indexOf('#')
        if (hash >= 0) {
            fragment = b.substring(hash)
            b = b.substring(0, hash)
        }
        val query = token.trimStart('?', '&')
        if (query.isEmpty()) return b + fragment
        val separator = when {
            !b.contains('?') -> "?"
            b.endsWith("?") || b.endsWith("&") -> ""
            else -> "&"
        }
        return b + separator + query + fragment
    }

    /** 去掉历史遗留的 X-snsvideoflag=original 标记（wx_channel 同款）。 */
    private fun stripLegacyFlag(url: String): String = runCatching {
        url.replace(Regex("([?&])X-snsvideoflag=[^&#]*&?")) { it.groupValues[1] }
            .replace("?&", "?")
            .replace("&&", "&")
            .trimEnd('?', '&')
    }.getOrDefault(url)

    /** 在 URL 上设置 X-snsvideoflag（指向 spec.fileFormat 的清晰度档位）。 */
    private fun withSpecFlag(url: String, format: String): String = runCatching {
        val cleaned = stripLegacyFlag(url)
        val separator = if (cleaned.contains('?')) "&" else "?"
        cleaned + separator + "X-snsvideoflag=" + URLEncoder.encode(format, "UTF-8")
    }.getOrDefault(url)

    /**
     * 从 spec 数组里挑最高码率的一档（H.266/VVC 多数播放器不支持，强行降权）。
     * wx_channel 的 __wx_channels_get_best_available_spec__ 同款逻辑。
     */
    private fun pickBestSpecFormat(json: JSONObject): String? {
        val specs = json.optJSONArray("spec") ?: return null
        var best: String? = null
        var bestScore = Long.MIN_VALUE
        for (i in 0 until specs.length()) {
            val spec = specs.optJSONObject(i) ?: continue
            val format = spec.optString("fileFormat").ifBlank { spec.optString("file_format") }
            if (format.isBlank()) continue
            val coding = spec.optString("codingFormat")
                .ifBlank { spec.optString("coding_format") }
                .lowercase()
            var bitrate = spec.optLong("videoBitrate") + spec.optLong("audioBitrate")
            if (bitrate <= 0) bitrate = spec.optLong("bitRate")
            val codecPenalty = if (coding == "h266" || coding == "vvc") -1_000_000_000L else 0L
            val score = bitrate + codecPenalty
            if (score > bestScore) {
                bestScore = score
                best = format
            }
        }
        return best
    }

    /**
     * 归一化视频下载直链：
     * 1) url + url_token 按 query 规则拼接；
     * 2) spec 列表存在时，挑最高画质（非 H.266）并加 X-snsvideoflag=<fileFormat>；
     * 3) 否则走旧逻辑：basedata 里 H.266 请求参数降级为 H.265（兼容多数播放器）。
     */
    private fun resolveBestVideoUrl(url: String, urlToken: String, json: JSONObject): String {
        val joined = stripLegacyFlag(joinUrlParts(url, urlToken))
        val bestFormat = pickBestSpecFormat(json)
        if (bestFormat != null) {
            WeLogger.i(TAG, "选择最高画质档位: $bestFormat")
            return withSpecFlag(joined, bestFormat)
        }
        return preferCompatibleVideoFormat(joined)
    }

    private fun decryptFile(originalPath: Path, newPath: Path, bigIntDecodeKey: BigInteger) {
        originalPath.inputStream().use { fileInputStream ->
            newPath.outputStream().use { fileOutputStream ->
                val encryptedPrefix = ByteArray(ENCRYPTED_PREFIX_SIZE)
                var prefixSize = 0
                while (prefixSize < encryptedPrefix.size) {
                    val bytesRead = fileInputStream.read(
                        encryptedPrefix,
                        prefixSize,
                        encryptedPrefix.size - prefixSize
                    )
                    if (bytesRead == -1) break
                    prefixSize += bytesRead
                }

                decryptBuffer(encryptedPrefix, bigIntDecodeKey)
                fileOutputStream.write(encryptedPrefix, 0, prefixSize)
                fileInputStream.copyTo(fileOutputStream)
            }
        }
    }

    /**
     * Finder CDN URLs carry the requested codec as field 1 of the basedata protobuf.
     * H.266 is not supported by most external players, so request the H.265 variant.
     */
    private fun preferCompatibleVideoFormat(url: String): String {
        return runCatching {
            val uri = url.toUri()
            val baseData = uri.getQueryParameter("basedata") ?: return url
            val decoded = Base64.decode(
                baseData,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )

            if (
                decoded.size < 2 ||
                decoded[0] != 0x08.toByte() ||
                decoded[1].toInt() != VIDEO_FORMAT_H266
            ) {
                return url
            }

            decoded[1] = VIDEO_FORMAT_H265.toByte()
            val replacement = Base64.encodeToString(
                decoded,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val encodedQuery = uri.encodedQuery ?: return url
            val oldParameter = "basedata=${Uri.encode(baseData)}"
            val newParameter = "basedata=${Uri.encode(replacement)}"
            val newQuery = encodedQuery.replaceFirst(oldParameter, newParameter)

            if (newQuery == encodedQuery) url else uri.buildUpon()
                .encodedQuery(newQuery)
                .build()
                .toString()
        }.getOrElse {
            WeLogger.w(TAG, "failed to request a compatible Finder video format", it)
            url
        }
    }

    /**
     * Core decryption logic.
     */
    private fun decryptBuffer(buffer: ByteArray, key: BigInteger) {
        // Constraint from decompiled code: if buffer is smaller than 128KB, do nothing.
        if (buffer.isEmpty() || buffer.size < 128 * 1024) {
            return
        }

        val cryptoState = CryptoState(key)
        val limit = ENCRYPTED_PREFIX_SIZE

        // Process the first 128KB of the buffer in 8-byte blocks
        for (i in 0 until limit step 8) {
            // Get current state index
            val f = cryptoState.f
            val keyBlock = cryptoState.c[f]

            // Update state index
            if (f == 0) {
                cryptoState.updateState() // Corresponds to cyh.h()
                cryptoState.f = 255
            } else {
                cryptoState.f = f - 1
            }

            // Convert BigInteger key block to 8 bytes (Big Endian)
            val keyBytes = ByteArray(8)
            for (j in 0 until 8) {
                // Shift right by j*8 bits, mask 0xFF, take byte value
                val shifted = keyBlock.shiftRight(j * 8)
                val masked = shifted.and(BigInteger.valueOf(255))
                // Place LSB at index 7, MSB at index 0
                keyBytes[7 - j] = masked.toByteArray().lastOrNull() ?: 0
            }

            // XOR the buffer segment with the key bytes
            for (j in 0 until 8) {
                val bufferIndex = i + j
                if (bufferIndex >= limit) {
                    return
                }
                buffer[bufferIndex] = (buffer[bufferIndex].toInt() xor keyBytes[j].toInt()).toByte()
            }
        }
    }

    /**
     * Handles the cryptographic state and key scheduling.
     */
    private class CryptoState(bigInteger: BigInteger) {
        // Mask: 0xffffffffffffffff
        private val mask = BigInteger("ffffffffffffffff", 16)

        // State arrays
        // Initialize b
        val b: Array<BigInteger> = Array(8) { BigInteger("9e3779b97f4a7c13", 16) } // Size 8

        // Initialize c, d, e with ZERO
        val c: Array<BigInteger> = Array(256) { BigInteger.ZERO } // Size 256
        val d: Array<BigInteger> = Array(256) { BigInteger.ZERO } // Size 256
        val e: Array<BigInteger> = Array(256) { BigInteger.ZERO } // Size 256

        // Index counter
        var f: Int = 255

        init {

            // Setup logic
            c[0] = bigInteger

            // First mixing loop (4 iterations)
            repeat(4) {
                mix(b)
            }

            // Fill d array based on c
            // Range 0 to 256 step 8
            var i6 = 0
            while (i6 < 256) {
                for (j in 0 until 8) {
                    b[j] = b[j].add(c[i6 + j]).and(mask)
                }
                mix(b)
                for (j in 0 until 8) {
                    d[i6 + j] = b[j]
                }
                i6 += 8
            }

            // Second mixing loop to fill d/e/c further
            var i11 = 0
            while (i11 < 256) {
                for (j in 0 until 8) {
                    b[j] = b[j].add(d[i11 + j]).and(mask)
                }
                mix(b)
                for (j in 0 until 8) {
                    d[i11 + j] = b[j]
                }
                i11 += 8
            }

            updateState()
        }

        /**
         * Mixes the state array 'b'.
         */
        private fun mix(state: Array<BigInteger>) {
            // 0 -= 4
            state[0] = state[0].subtract(state[4]).and(mask)

            // 5 ^= (7 >>> 9)
            state[5] = state[5].xor(state[7].shiftRight(9)).and(mask)
            // 7 += 0
            state[7] = state[7].add(state[0]).and(mask)

            // 1 -= 5
            state[1] = state[1].subtract(state[5]).and(mask)
            // 6 ^= (0 <<< 9)
            state[6] = state[6].xor(state[0].shiftLeft(9)).and(mask)
            // 0 += 1
            state[0] = state[0].add(state[1]).and(mask)

            // 2 -= 6
            state[2] = state[2].subtract(state[6]).and(mask)
            // 7 ^= (1 >>> 23)
            state[7] = state[7].xor(state[1].shiftRight(23)).and(mask)
            // 1 += 2
            state[1] = state[1].add(state[2]).and(mask)

            // 3 -= 7
            state[3] = state[3].subtract(state[7]).and(mask)
            // 0 ^= (2 <<< 15)
            state[0] = state[0].xor(state[2].shiftLeft(15)).and(mask)
            // 2 += 3
            state[2] = state[2].add(state[3]).and(mask)

            // 4 -= 0
            state[4] = state[4].subtract(state[0]).and(mask)
            // 1 ^= (3 >>> 14)
            state[1] = state[1].xor(state[3].shiftRight(14)).and(mask)
            // 3 += 4
            state[3] = state[3].add(state[4]).and(mask)

            // 5 -= 1
            state[5] = state[5].subtract(state[1]).and(mask)
            // 2 ^= (4 <<< 20)
            state[2] = state[2].xor(state[4].shiftLeft(20)).and(mask)
            // 4 += 5
            state[4] = state[4].add(state[5]).and(mask)

            // 6 -= 2
            state[6] = state[6].subtract(state[2]).and(mask)
            // 3 ^= (5 >>> 17)
            state[3] = state[3].xor(state[5].shiftRight(17)).and(mask)
            // 5 += 6
            state[5] = state[5].add(state[6]).and(mask)

            // 7 -= 3
            state[7] = state[7].subtract(state[3]).and(mask)
            // 4 ^= (6 <<< 14)
            state[4] = state[4].xor(state[6].shiftLeft(14)).and(mask)
            // 6 += 7
            state[6] = state[6].add(state[7]).and(mask)
        }

        /**
         * Updates the internal keystream state.
         */
        fun updateState() {
            // e[2]++
            e[2] = e[2].add(BigInteger.ONE).and(mask)
            // e[1] += e[2]
            e[1] = e[1].add(e[2]).and(mask)

            for (i in 0 until 256) {
                val i2 = i % 4
                when (i2) {
                    0 -> {
                        // e[0] = ~(e[0] ^ (e[0] <<< 21))
                        e[0] = e[0].xor(e[0].shiftLeft(21)).not().and(mask)
                    }

                    1 -> {
                        // e[0] ^= (e[0] >>> 5)
                        e[0] = e[0].xor(e[0].shiftRight(5))
                    }

                    2 -> {
                        // e[0] ^= (e[0] <<< 12)
                        e[0] = e[0].xor(e[0].shiftLeft(12))
                    }

                    3 -> {
                        // e[0] ^= (e[0] >>> 33)
                        e[0] = e[0].xor(e[0].shiftRight(33))
                    }
                }

                // e[0] += d[(i + 128) % 256]
                e[0] = e[0].add(d[(i + 128) % 256]).and(mask)

                // Complex update for d[i]
                val di = d[i]
                val shiftRight3 = di.shiftRight(3)
                val index1 = shiftRight3.mod(BigInteger.valueOf(256)).toInt()

                val sum1 = d[index1].add(e[0])
                val s = sum1.add(e[1]).and(mask)

                d[i] = s

                val shiftRight4 = s.shiftRight(11)
                val index2 = shiftRight4.mod(BigInteger.valueOf(256)).toInt()

                e[1] = d[index2].add(di).and(mask)
                c[i] = e[1]
            }
        }
    }
}
