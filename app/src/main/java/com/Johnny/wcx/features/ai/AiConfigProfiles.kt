package com.Johnny.wcx.features.ai

import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.utils.WeLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * AI 多配置档案。
 *
 * 取舍：模块内所有 AI 功能只读 [AiConfig] 的那一套全局键。
 * 多配置 = 档案列表 + 「当前激活哪一份」；保存/切换时把档案整体写回全局键，
 * 调用方（自动回复、总结、翻译……）完全不用改。
 */
object AiConfigProfiles {

    private const val TAG = "AiConfigProfiles"
    private const val KEY_LIST = "ai_config_profiles_v1"
    private const val KEY_ACTIVE = "ai_config_active_profile_v1"
    private const val KEY_FAVORITES = "ai_config_favorite_models_v1"

    data class Profile(
        val id: String,
        val name: String,
        val provider: String = "自定义",
        val apiStyle: String = AiConfig.STYLE_CHAT,
        val url: String = "",
        val apiKey: String = "",
        val endpoint: String = AiConfig.ENDPOINT_AUTO,
        val model: String = "",
        val extraHeaders: String = "",
        val temperature: Double = AiConfig.DEFAULT_TEMPERATURE,
        val maxTokens: Int = AiConfig.DEFAULT_MAX_TOKENS,
        val thinkMode: String = AiConfig.THINK_AUTO,
        val stream: Boolean = false,
        val timeoutSeconds: Int = AiConfig.DEFAULT_TIMEOUT_SECONDS,
        val systemPrompt: String = "",
        val imageRecognition: Boolean = false,
        val retryCount: Int = 0,
        val favoriteModels: List<String> = emptyList(),
        // ── 采样微调（null / 空串 = 不传） ──
        val topP: Double? = null,
        val seed: Int? = null,
        val stop: String = "",
        val jsonMode: Boolean = false,
        val presencePenalty: Double? = null,
        val frequencyPenalty: Double? = null,
    )

    // ── 档案存取 ──────────────────────────────────────────────

    fun loadAll(): List<Profile> = runCatching {
        val raw = WePrefs.getStringOrDef(KEY_LIST, "")
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
    }.getOrElse {
        WeLogger.w(TAG, "读取配置列表失败: ${it.message}")
        emptyList()
    }

    fun saveAll(list: List<Profile>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { arr.put(toJson(it)) }
            WePrefs.putString(KEY_LIST, arr.toString())
        }.onFailure { WeLogger.w(TAG, "保存配置列表失败: ${it.message}") }
    }

    fun activeId(): String =
        runCatching { WePrefs.getStringOrDef(KEY_ACTIVE, "") }.getOrDefault("")

    fun setActiveId(id: String) {
        runCatching { WePrefs.putString(KEY_ACTIVE, id) }
    }

    fun upsert(profile: Profile) {
        val list = loadAll().toMutableList()
        val index = list.indexOfFirst { it.id == profile.id }
        if (index >= 0) list[index] = profile else list.add(profile)
        saveAll(list)
    }

    fun delete(id: String) {
        val list = loadAll().filterNot { it.id == id }
        saveAll(list)
        if (activeId() == id) setActiveId(list.firstOrNull()?.id.orEmpty())
    }

    /** 生成新档案 id（时间戳足够，配置数量很少）。 */
    fun newId(): String = "p${System.currentTimeMillis()}"

    // ── 全局配置 ↔ 档案 ──────────────────────────────────────

    /** 把当前全局配置拍成一份档案（打开面板时作为初始值）。 */
    fun snapshot(id: String = "current", name: String = "当前配置"): Profile = Profile(
        id = id,
        name = name,
        provider = "自定义",
        apiStyle = AiConfig.apiStyle,
        url = AiConfig.rawUrl,
        apiKey = AiConfig.rawApiKey,
        endpoint = AiConfig.endpointChoice,
        model = AiConfig.rawModel,
        extraHeaders = AiConfig.rawExtraHeaders,
        temperature = AiConfig.temperature,
        maxTokens = AiConfig.maxTokens,
        thinkMode = AiConfig.thinkMode,
        stream = AiConfig.streamEnabled,
        timeoutSeconds = AiConfig.timeoutSeconds,
        systemPrompt = AiConfig.systemPrompt,
        imageRecognition = AiConfig.recognizeImages,
        retryCount = AiConfig.retryCount,
        favoriteModels = loadFavoriteModels(),
        topP = AiConfig.topP,
        seed = AiConfig.seed,
        stop = AiConfig.stopSequences.joinToString(","),
        jsonMode = AiConfig.jsonMode,
        presencePenalty = AiConfig.presencePenalty,
        frequencyPenalty = AiConfig.frequencyPenalty,
    )

    /** 把档案写入全局配置（所有 AI 功能立即使用这一份）。 */
    fun apply(profile: Profile) {
        AiConfig.setConnection(profile.url, profile.apiKey, profile.model)
        AiConfig.setApiStyle(profile.apiStyle)
        AiConfig.setEndpointChoice(profile.endpoint)
        AiConfig.setExtraHeaders(profile.extraHeaders)
        AiConfig.setTemperature(profile.temperature)
        AiConfig.setMaxTokens(profile.maxTokens)
        AiConfig.setThinkMode(profile.thinkMode)
        AiConfig.setStreamEnabled(profile.stream)
        AiConfig.setTimeoutSeconds(profile.timeoutSeconds)
        AiConfig.setSystemPrompt(profile.systemPrompt)
        AiConfig.setRecognizeImages(profile.imageRecognition)
        AiConfig.setRetryCount(profile.retryCount)
        AiConfig.setTopP(profile.topP)
        AiConfig.setSeed(profile.seed)
        AiConfig.setStopSequences(profile.stop)
        AiConfig.setJsonMode(profile.jsonMode)
        AiConfig.setPresencePenalty(profile.presencePenalty)
        AiConfig.setFrequencyPenalty(profile.frequencyPenalty)
        saveFavoriteModels(profile.favoriteModels)
        setActiveId(profile.id)
        WeLogger.i(TAG, "已应用配置: ${profile.name}(${profile.provider}) model=${profile.model}")
    }

    // ── 收藏模型 ─────────────────────────────────────────────

    fun loadFavoriteModels(): List<String> = runCatching {
        val raw = WePrefs.getStringOrDef(KEY_FAVORITES, "")
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
    }.getOrElse { emptyList() }

    fun saveFavoriteModels(list: List<String>) {
        runCatching {
            val arr = JSONArray()
            list.distinct().forEach { arr.put(it) }
            WePrefs.putString(KEY_FAVORITES, arr.toString())
        }
    }

    // ── 导出 / 导入（剪贴板 JSON） ───────────────────────────

    /** 序列化成可粘贴的 JSON（不带收藏，导入时不覆盖收藏）。 */
    fun encodeForExport(p: Profile): String = toJson(p).toString()

    /** 从粘贴的 JSON 恢复档案；解析失败返回 null。 */
    fun decodeImported(raw: String): Profile? = runCatching {
        fromJson(JSONObject(raw.trim()))
    }.getOrNull()

    // ── JSON ─────────────────────────────────────────────────

    private fun toJson(p: Profile): JSONObject = JSONObject()
        .put("id", p.id)
        .put("name", p.name)
        .put("provider", p.provider)
        .put("apiStyle", p.apiStyle)
        .put("url", p.url)
        .put("apiKey", p.apiKey)
        .put("endpoint", p.endpoint)
        .put("model", p.model)
        .put("extraHeaders", p.extraHeaders)
        .put("temperature", p.temperature)
        .put("maxTokens", p.maxTokens)
        .put("thinkMode", p.thinkMode)
        .put("stream", p.stream)
        .put("timeoutSeconds", p.timeoutSeconds)
        .put("systemPrompt", p.systemPrompt)
        .put("imageRecognition", p.imageRecognition)
        .put("retryCount", p.retryCount)
        .also { o ->
            p.topP?.let { o.put("topP", it) }
            p.seed?.let { o.put("seed", it) }
            if (p.stop.isNotBlank()) o.put("stop", p.stop)
            if (p.jsonMode) o.put("jsonMode", true)
            p.presencePenalty?.let { o.put("presencePenalty", it) }
            p.frequencyPenalty?.let { o.put("frequencyPenalty", it) }
        }
        .put("favoriteModels", JSONArray().also { arr -> p.favoriteModels.forEach { arr.put(it) } })

    private fun fromJson(o: JSONObject): Profile {
        val favs = o.optJSONArray("favoriteModels")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } ?: emptyList()
        return Profile(
            id = o.optString("id"),
            name = o.optString("name", "配置"),
            provider = o.optString("provider", "自定义"),
            apiStyle = o.optString("apiStyle", AiConfig.STYLE_CHAT),
            url = o.optString("url"),
            apiKey = o.optString("apiKey"),
            endpoint = o.optString("endpoint", AiConfig.ENDPOINT_AUTO),
            model = o.optString("model"),
            extraHeaders = o.optString("extraHeaders"),
            temperature = o.optDouble("temperature", AiConfig.DEFAULT_TEMPERATURE),
            maxTokens = o.optInt("maxTokens", AiConfig.DEFAULT_MAX_TOKENS),
            thinkMode = o.optString("thinkMode", AiConfig.THINK_AUTO),
            stream = o.optBoolean("stream", false),
            timeoutSeconds = o.optInt("timeoutSeconds", AiConfig.DEFAULT_TIMEOUT_SECONDS),
            systemPrompt = o.optString("systemPrompt"),
            imageRecognition = o.optBoolean("imageRecognition", false),
            retryCount = o.optInt("retryCount", 0),
            favoriteModels = favs,
            topP = if (o.has("topP")) o.optDouble("topP").takeIf { !o.isNull("topP") } else null,
            seed = if (o.has("seed") && !o.isNull("seed")) o.optInt("seed") else null,
            stop = o.optString("stop"),
            jsonMode = o.optBoolean("jsonMode", false),
            presencePenalty = if (o.has("presencePenalty") && !o.isNull("presencePenalty")) o.optDouble("presencePenalty") else null,
            frequencyPenalty = if (o.has("frequencyPenalty") && !o.isNull("frequencyPenalty")) o.optDouble("frequencyPenalty") else null,
        )
    }
}
