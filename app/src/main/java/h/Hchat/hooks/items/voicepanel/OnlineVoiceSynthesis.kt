package h.Hchat.hooks.items.voicepanel

import android.content.Context
import android.util.Base64
import h.Hchat.preferences.HchatStorage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal data class OnlineTtsVoice(val id: String, val name: String)

internal data class OnlineTtsOptions(
    val async: Boolean = false,
    val lowLatency: Boolean = false,
    val language: String = "auto",
    val speechRate: Float = 1.0f,
    val vivid: Boolean = false,
    val emotionEnabled: Boolean = false,
    val emoAngry: Int = 0,
    val emoHappy: Int = 0,
    val emoNeutral: Int = 0,
    val emoSad: Int = 0,
    val emoContext: Int = 0,
    val textEmotionPriority: Boolean = true,
    val preset: String = "balance"
)

/** 语音面板「在线语音合成」使用的悟声（voc.ink）配置，按模块配置持久化。 */
internal object OnlineVoiceSettings {
    private const val PREFS_NAME = "Hchat_voice_panel_online_tts"
    private const val KEY_TOKEN = "api_key"
    private const val KEY_VOICES = "voices"
    private const val KEY_VOICE_ID = "voice_id"
    private const val KEY_VOICE_NAME = "voice_name"
    private const val KEY_ASYNC = "generation_async"
    private const val KEY_LOW_LATENCY = "low_latency"
    private const val KEY_LANGUAGE = "language"
    private const val KEY_SPEECH_RATE = "speech_rate"
    private const val KEY_VIVID = "vivid"
    private const val KEY_EMOTION_ENABLED = "emotion_enabled"
    private const val KEY_EMO_ANGRY = "emo_angry"
    private const val KEY_EMO_HAPPY = "emo_happy"
    private const val KEY_EMO_NEUTRAL = "emo_neutral"
    private const val KEY_EMO_SAD = "emo_sad"
    private const val KEY_EMO_CONTEXT = "emo_context"
    private const val KEY_BREAK_CLONE = "break_clone"
    private const val KEY_PRESET = "preset"

    private fun prefs(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    fun normalizeToken(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.startsWith("Bearer ", ignoreCase = true)) trimmed.substring(7).trim() else trimmed
    }

    fun token(context: Context): String = normalizeToken(prefs(context).getString(KEY_TOKEN, "").orEmpty())

    fun saveToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_TOKEN, normalizeToken(token)).apply()
    }

    fun cachedVoices(context: Context): List<OnlineTtsVoice> =
        parseOnlineTtsVoices(prefs(context).getString(KEY_VOICES, "").orEmpty())

    fun saveVoices(context: Context, voices: List<OnlineTtsVoice>) {
        val array = JSONArray()
        voices.forEach { voice ->
            array.put(JSONObject().apply {
                put("id", voice.id)
                put("name", voice.name)
            })
        }
        prefs(context).edit().putString(KEY_VOICES, array.toString()).apply()
    }

    fun voiceId(context: Context): String = prefs(context).getString(KEY_VOICE_ID, "").orEmpty()

    fun voiceName(context: Context): String = prefs(context).getString(KEY_VOICE_NAME, "").orEmpty()

    fun saveVoice(context: Context, voice: OnlineTtsVoice) {
        prefs(context).edit()
            .putString(KEY_VOICE_ID, voice.id)
            .putString(KEY_VOICE_NAME, voice.name)
            .apply()
    }

    fun options(context: Context): OnlineTtsOptions {
        val p = prefs(context)
        return OnlineTtsOptions(
            async = p.getBoolean(KEY_ASYNC, false),
            lowLatency = p.getBoolean(KEY_LOW_LATENCY, false),
            language = p.getString(KEY_LANGUAGE, "auto").orEmpty().ifBlank { "auto" },
            speechRate = p.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.5f, 2.0f),
            vivid = p.getBoolean(KEY_VIVID, false),
            emotionEnabled = p.getBoolean(KEY_EMOTION_ENABLED, false),
            emoAngry = p.getInt(KEY_EMO_ANGRY, 0).coerceIn(0, 10),
            emoHappy = p.getInt(KEY_EMO_HAPPY, 0).coerceIn(0, 10),
            emoNeutral = p.getInt(KEY_EMO_NEUTRAL, 0).coerceIn(0, 10),
            emoSad = p.getInt(KEY_EMO_SAD, 0).coerceIn(0, 10),
            emoContext = p.getInt(KEY_EMO_CONTEXT, 0).coerceIn(0, 10),
            textEmotionPriority = p.getBoolean(KEY_BREAK_CLONE, true),
            preset = p.getString(KEY_PRESET, "balance").orEmpty()
                .takeIf { it in setOf("creative", "balance", "stable") } ?: "balance"
        )
    }

    fun saveOptions(context: Context, options: OnlineTtsOptions) {
        prefs(context).edit()
            .putBoolean(KEY_ASYNC, options.async)
            .putBoolean(KEY_LOW_LATENCY, options.lowLatency)
            .putString(KEY_LANGUAGE, options.language)
            .putFloat(KEY_SPEECH_RATE, options.speechRate.coerceIn(0.5f, 2.0f))
            .putBoolean(KEY_VIVID, options.vivid)
            .putBoolean(KEY_EMOTION_ENABLED, options.emotionEnabled)
            .putInt(KEY_EMO_ANGRY, options.emoAngry.coerceIn(0, 10))
            .putInt(KEY_EMO_HAPPY, options.emoHappy.coerceIn(0, 10))
            .putInt(KEY_EMO_NEUTRAL, options.emoNeutral.coerceIn(0, 10))
            .putInt(KEY_EMO_SAD, options.emoSad.coerceIn(0, 10))
            .putInt(KEY_EMO_CONTEXT, options.emoContext.coerceIn(0, 10))
            .putBoolean(KEY_BREAK_CLONE, options.textEmotionPriority)
            .putString(KEY_PRESET, options.preset)
            .apply()
    }
}

/**
 * 悟声在线语音合成客户端。
 *
 * 接口与 ImmX 的 WuSound 客户端保持一致：
 * - GET  /voice 返回可用角色列表；
 * - POST /tts/simple-generate 的 {voiceId,text} 返回 data.audio 音频 URL；
 * - 部分部署会直接返回音频字节或 base64，这里都做兼容。
 */
internal class OnlineVoiceSynthesisClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    fun refreshVoices(apiKey: String): Pair<List<OnlineTtsVoice>, String> {
        val token = OnlineVoiceSettings.normalizeToken(apiKey)
        if (token.isBlank()) return emptyList<OnlineTtsVoice>() to "未配置 API Key"
        var lastError = "无可用接口"
        for (path in VOICE_PATHS) {
            val result = runCatching { request("GET", BASE + path, token, null) }
                .getOrElse { lastError = it.message ?: it.javaClass.simpleName; continue }
            if (result.code !in 200..299) {
                lastError = "获取角色失败 HTTP ${result.code}${result.errorMessage()}"
                continue
            }
            val voices = parseOnlineTtsVoices(result.text)
            if (voices.isNotEmpty()) return voices to ""
            lastError = "接口没有返回可用角色"
        }
        return emptyList<OnlineTtsVoice>() to lastError
    }

    fun synthesize(
        text: String,
        voiceId: String,
        apiKey: String,
        options: OnlineTtsOptions,
        target: File
    ) {
        val normalizedText = text.trim()
        require(normalizedText.isNotEmpty()) { "文字不能为空" }
        val token = OnlineVoiceSettings.normalizeToken(apiKey)
        require(token.isNotEmpty()) { "请先配置悟声 API Key" }
        require(voiceId.isNotBlank()) { "请先选择一个语音角色" }
        val content = JSONObject().apply {
            put("voiceId", voiceId.trim())
            put("text", normalizedText)
            put("promptId", "default")
            put("preset", options.preset)
            put("break_clone", options.textEmotionPriority)
            put("language", options.language)
            put("vivid", options.vivid)
            put("emo_switch", JSONArray().apply {
                val emotions = if (options.emotionEnabled) {
                    listOf(
                        options.emoAngry, options.emoHappy, options.emoNeutral,
                        options.emoSad, options.emoContext
                    )
                } else {
                    listOf(0, 0, 0, 0, 0)
                }
                emotions.forEach { put(it.coerceIn(0, 10)) }
            })
            put("speechRate", options.speechRate.coerceIn(0.5f, 2.0f).toDouble())
            put("flash", options.lowLatency)
            put("seed", -1)
            put("stream", false)
            put("srt", false)
        }
        if (options.async) {
            synthesizeAsync(content, token, target)
            return
        }
        val result = request("POST", "$BASE/tts/simple-generate", token, content.toString())
        if (result.code !in 200..299) error("悟声合成失败：${result.errorMessage()}")

        val bytes = result.bytes
        if (bytes.size > MIN_AUDIO_BYTES && !looksJson(bytes)) {
            target.writeBytes(bytes)
            return
        }
        val json = runCatching { JSONObject(result.text) }.getOrNull()
            ?: error("悟声返回无法识别：${result.text.take(120)}")
        val audio = findAudioSource(json) ?: error("悟声返回中没有音频地址")
        writeAudio(audio, target)
    }

    private fun synthesizeAsync(content: JSONObject, token: String, target: File) {
        val body = JSONObject().apply { put("contents", JSONArray().put(content)) }.toString()
        val result = request("POST", "$BASE/tts/generate", token, body)
        if (result.code !in 200..299) error("悟声异步合成失败：${result.errorMessage()}")
        var root = runCatching { JSONObject(result.text) }.getOrNull()
            ?: error("悟声异步返回无法识别")
        var data = root.optJSONObject("data") ?: error("悟声异步返回没有任务信息")
        val taskId = shallowString(data, arrayOf("id", "taskId", "task_id"))
            ?: error("悟声异步返回没有任务 ID")
        val deadline = System.currentTimeMillis() + ASYNC_TIMEOUT_MS
        var audio = findAudioSource(root)
        while (audio == null) {
            val status = data.optString("status").lowercase()
            if (status in ASYNC_FAILED_STATUSES) {
                val message = shallowString(data, arrayOf("message", "error", "detail"))
                error("悟声异步合成失败：${message ?: status}")
            }
            if (status == "generated") error("悟声任务已完成但没有返回音频")
            if (System.currentTimeMillis() >= deadline) error("悟声异步合成超时，请稍后重试")
            if (Thread.currentThread().isInterrupted) throw InterruptedException("interrupted")
            Thread.sleep(ASYNC_POLL_INTERVAL_MS)
            val poll = request("GET", "$BASE/tts/generate/$taskId", token, null)
            if (poll.code !in 200..299) error("查询悟声异步任务失败：${poll.errorMessage()}")
            root = runCatching { JSONObject(poll.text) }.getOrNull()
                ?: error("查询悟声异步任务返回无法识别")
            data = root.optJSONObject("data") ?: data
            audio = findAudioSource(root)
        }
        writeAudio(audio, target)
    }

    private fun writeAudio(audio: String, target: File) {
        if (audio.startsWith("http", ignoreCase = true)) {
            download(audio, target)
            return
        }
        val decoded = runCatching { Base64.decode(audio, Base64.DEFAULT) }.getOrNull()
            ?: error("悟声返回的 base64 音频无法解码")
        if (decoded.size <= MIN_AUDIO_BYTES) error("悟声返回的音频内容为空")
        target.writeBytes(decoded)
    }

    fun cancelAll() {
        client.dispatcher.cancelAll()
    }

    private fun request(method: String, url: String, token: String, body: String?): HttpResponse {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, audio/*, */*")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Hchat")
        if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
        if (body != null) builder.post(body.toRequestBody(JSON_MEDIA_TYPE))
        client.newCall(builder.build()).execute().use { response ->
            val bytes = response.body?.byteStream()?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (output.size() + read > MAX_RESPONSE_BYTES) error("语音服务返回内容过大")
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            } ?: ByteArray(0)
            return HttpResponse(response.code, bytes)
        }
    }

    private fun download(url: String, target: File) {
        val parsed = url.toHttpUrlOrNull() ?: error("悟声音频地址无效")
        require(parsed.isHttps) { "悟声音频地址不是 HTTPS" }
        val request = Request.Builder().url(parsed).header("Accept", "audio/*, */*").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("下载悟声音频失败：HTTP ${response.code}")
            val body = response.body ?: error("下载悟声音频失败：返回内容为空")
            if (body.contentLength() > MAX_AUDIO_BYTES) error("悟声音频超过 32 MiB")
            target.parentFile?.let { dir -> if (!dir.isDirectory && !dir.mkdirs()) error("无法创建语音缓存目录") }
            var total = 0L
            body.byteStream().use { input ->
                FileOutputStream(target, false).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_AUDIO_BYTES) error("悟声音频超过 32 MiB")
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (total <= MIN_AUDIO_BYTES) error("悟声返回的音频内容为空")
        }
    }

    private fun findAudioSource(root: JSONObject, depth: Int = 0): String? {
        if (depth > 4) return null
        shallowString(root, AUDIO_KEYS)?.let { return it }
        for (key in listOf("data", "result", "metadata")) {
            root.optJSONObject(key)?.let { nested ->
                findAudioSource(nested, depth + 1)?.let { return it }
            }
        }
        for (key in listOf("contents", "content", "results")) {
            val array = root.optJSONArray(key) ?: continue
            for (index in 0 until minOf(array.length(), 4)) {
                array.optJSONObject(index)?.let { item ->
                    findAudioSource(item, depth + 1)?.let { return it }
                }
            }
        }
        return null
    }

    private fun HttpResponse.errorMessage(): String {
        val json = runCatching { JSONObject(text) }.getOrNull()
        val message = json?.let { shallowString(it, arrayOf("message", "msg", "error", "detail")) }
            ?: text.take(120).ifBlank { "HTTP ${code}" }
        return " $message"
    }

    private class HttpResponse(val code: Int, val bytes: ByteArray) {
        val text: String get() = String(bytes, Charsets.UTF_8)
    }

    private companion object {
        const val BASE = "https://v1.wusound.cn/api"
        const val MIN_AUDIO_BYTES = 1024
        const val MAX_AUDIO_BYTES = 32L * 1024 * 1024
        const val MAX_RESPONSE_BYTES = 32L * 1024 * 1024
        const val ASYNC_POLL_INTERVAL_MS = 1500L
        const val ASYNC_TIMEOUT_MS = 180_000L
        val ASYNC_FAILED_STATUSES = setOf("failed", "error", "canceled", "cancelled")
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val VOICE_PATHS = listOf(
            "/voice", "/tts/voice", "/tts/voices", "/tts/voice/list",
            "/voice/list", "/user/voices", "/voices"
        )
        val AUDIO_KEYS = arrayOf("audio", "url", "audioUrl", "audio_url", "fileUrl", "src")
        val VOICE_STATUS_BAD = setOf("rejected", "deleted", "banned", "removed", "hidden")
    }

    fun voiceStatusBad(status: String?): Boolean = status.orEmpty().lowercase() in VOICE_STATUS_BAD

    private fun looksJson(bytes: ByteArray): Boolean {
        val first = bytes.firstOrNull { it != 0.toByte() && !it.toInt().toChar().isWhitespace() } ?: return false
        return first == '{'.code.toByte() || first == '['.code.toByte()
    }

    // 让 JSON 解析函数可复用且便于离线测试。
    internal fun voicesFromJson(text: String): List<OnlineTtsVoice> = parseOnlineTtsVoices(text)
}

private fun shallowString(obj: JSONObject, keys: Array<String>): String? {
    for (key in keys) {
        if (!obj.has(key) || obj.isNull(key)) continue
        val value = obj.opt(key)
        if (value is String && value.isNotBlank()) return value
        if (value != null && value !is JSONObject && value !is JSONArray) {
            val text = value.toString().trim()
            if (text.isNotEmpty()) return text
        }
    }
    return null
}

internal fun parseOnlineTtsVoices(text: String): List<OnlineTtsVoice> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    val array = if (trimmed.startsWith("[")) {
        runCatching { JSONArray(trimmed) }.getOrNull()
    } else {
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
        listOf("data", "voices", "list", "items", "result")
            .firstNotNullOfOrNull { key -> root.optJSONArray(key) }
    } ?: return emptyList()
    val bad = setOf("rejected", "deleted", "banned", "removed", "hidden")
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val status = shallowString(item, arrayOf("status", "state"))?.lowercase()
            if (status != null && status in bad) continue
            val id = shallowString(item, arrayOf("id", "voiceId", "voice_id", "voiceUuid", "idForGenerate"))
                ?.trim().orEmpty()
            if (id.isEmpty()) continue
            val name = shallowString(item, arrayOf("name", "title", "displayName", "voiceName", "nickName"))
                ?.ifBlank { id } ?: id
            add(OnlineTtsVoice(id, name))
        }
    }.distinctBy { it.id }
}
