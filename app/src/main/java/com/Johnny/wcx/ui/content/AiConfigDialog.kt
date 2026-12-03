package com.Johnny.wcx.ui.content

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Chevron_right
import com.Johnny.wcx.features.ai.AiConfig
import com.Johnny.wcx.features.ai.AiConfigProfiles
import com.Johnny.wcx.ui.style.SoftCard
import com.Johnny.wcx.ui.style.WxPalette
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.android.showToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─────────────────────────────────────────────────────────────────────────────
// 服务商预设
// ─────────────────────────────────────────────────────────────────────────────

/**
 * 常用服务商：点一下就把「协议 + 地址 + 端点 + 默认模型」整套预置好，之后仍可手改。
 * 地址统一填到 `/v1`（或等价 base），路径由 [AiConfig.chatUrlCandidates] 自动补齐。
 */
internal data class AiProviderPreset(
    val label: String,
    val url: String,
    val model: String,
    val visionModel: String = "",
    val apiStyle: String = AiConfig.STYLE_CHAT,
    val endpoint: String = AiConfig.ENDPOINT_AUTO,
)

internal val AI_PROVIDER_PRESETS = listOf(
    AiProviderPreset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
    AiProviderPreset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", "gpt-4o"),
    AiProviderPreset(
        "通义千问",
        "https://dashscope.aliyuncs.com/compatible-mode/v1",
        "qwen-plus",
        "qwen-vl-max",
    ),
    AiProviderPreset(
        "智谱GLM",
        "https://open.bigmodel.cn/api/paas/v4",
        "glm-4-flash",
        "glm-4v",
    ),
    AiProviderPreset("Kimi", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
    AiProviderPreset("硅基流动", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3"),
    AiProviderPreset("本地Ollama", "http://127.0.0.1:11434/v1", "llama3.1"),
    AiProviderPreset(
        "Anthropic",
        "https://api.anthropic.com/v1",
        "claude-3-5-sonnet-latest",
        apiStyle = AiConfig.STYLE_ANTHROPIC,
        endpoint = "messages",
    ),
    AiProviderPreset(
        "Gemini",
        "https://generativelanguage.googleapis.com/v1beta",
        "gemini-2.0-flash",
        apiStyle = AiConfig.STYLE_GEMINI,
    ),
)

/** 面板顶部状态灯。 */
private enum class PanelStatus(val label: String, val color: Color) {
    UNSAVED("未保存", WxPalette.Warning),
    TESTING("测试中…", WxPalette.Accent),
    OK("测试通过", WxPalette.Ok),
    FAIL("失败", WxPalette.Danger),
    SAVED("已保存", WxPalette.Ok),
}

private data class TestOutcome(
    val ok: Boolean,
    val message: String,
    val latencyMs: Long,
    val raw: String,
)

// ─────────────────────────────────────────────────────────────────────────────
// 主面板
// ─────────────────────────────────────────────────────────────────────────────

/**
 * AI 配置面板：模块内唯一实现。
 *
 * 结构（用户给定的设计）：顶栏状态灯 → 配置管理 → 接入来源 → 连接凭证 → 模型
 * → 选填微调 → 测试结果 → 底部按钮。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiConfigPanel(
    onDismiss: () -> Unit,
    onSaved: (AiConfig.Status) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val existingProfiles = remember { AiConfigProfiles.loadAll() }
    val initialActive = remember {
        existingProfiles.firstOrNull { it.id == AiConfigProfiles.activeId() }
            ?: existingProfiles.firstOrNull()
    }
    val seed = remember { initialActive ?: AiConfigProfiles.snapshot() }

    var profiles by remember { mutableStateOf(existingProfiles) }
    var currentId by remember { mutableStateOf(initialActive?.id ?: "") }
    var showManager by remember { mutableStateOf(false) }

    var name by remember { mutableStateOf(seed.name) }
    var provider by remember { mutableStateOf(seed.provider) }
    var url by remember { mutableStateOf(seed.url) }
    var key by remember { mutableStateOf(seed.apiKey) }
    var apiStyle by remember { mutableStateOf(seed.apiStyle) }
    var endpoint by remember { mutableStateOf(seed.endpoint) }
    var model by remember { mutableStateOf(seed.model) }
    var extraHeadersRaw by remember { mutableStateOf(seed.extraHeaders) }

    var temperature by remember { mutableStateOf(seed.temperature.toString()) }
    var maxTokens by remember { mutableStateOf(seed.maxTokens.toString()) }
    var thinkMode by remember { mutableStateOf(seed.thinkMode) }
    var stream by remember { mutableStateOf(seed.stream) }
    var timeout by remember { mutableStateOf(seed.timeoutSeconds.toString()) }
    var systemPrompt by remember { mutableStateOf(seed.systemPrompt) }
    var imageRecognition by remember { mutableStateOf(seed.imageRecognition) }
    var retryCount by remember { mutableStateOf(seed.retryCount.toString()) }
    var topPText by remember { mutableStateOf(seed.topP?.toString().orEmpty()) }
    var seedText by remember { mutableStateOf(seed.seed?.toString().orEmpty()) }
    var stopText by remember { mutableStateOf(seed.stop) }
    var presenceText by remember { mutableStateOf(seed.presencePenalty?.toString().orEmpty()) }
    var frequencyText by remember { mutableStateOf(seed.frequencyPenalty?.toString().orEmpty()) }
    var jsonMode by remember { mutableStateOf(seed.jsonMode) }

    var favorites by remember { mutableStateOf(AiConfigProfiles.loadFavoriteModels()) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelsFailed by remember { mutableStateOf(false) }
    var loadingModels by remember { mutableStateOf(false) }

    var showKey by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var detecting by remember { mutableStateOf(false) }
    var detectResults by remember { mutableStateOf<List<AiConfig.EndpointProbe>>(emptyList()) }
    var testResult by remember { mutableStateOf<TestOutcome?>(null) }
    var showRaw by remember { mutableStateOf(false) }

    var panelStatus by remember {
        mutableStateOf(
            if (initialActive != null || AiConfig.status.configured) PanelStatus.SAVED else PanelStatus.UNSAVED
        )
    }

    fun touch() {
        if (panelStatus == PanelStatus.SAVED || panelStatus == PanelStatus.OK || panelStatus == PanelStatus.FAIL) {
            panelStatus = PanelStatus.UNSAVED
        }
    }

    fun trimKey() {
        key = key.trim()
    }

    fun intOf(text: String, fallback: Int): Int =
        text.filter { it.isDigit() }.toIntOrNull() ?: fallback

    fun profileOf(): AiConfigProfiles.Profile = AiConfigProfiles.Profile(
        id = currentId.ifBlank { AiConfigProfiles.newId() },
        name = name.trim().ifBlank { "默认配置" },
        provider = provider,
        apiStyle = apiStyle,
        url = url.trim(),
        apiKey = key.trim(),
        endpoint = endpoint,
        model = model.trim(),
        extraHeaders = extraHeadersRaw,
        temperature = temperature.toDoubleOrNull()?.coerceIn(0.0, 2.0) ?: AiConfig.DEFAULT_TEMPERATURE,
        maxTokens = intOf(maxTokens, AiConfig.DEFAULT_MAX_TOKENS).coerceIn(0, 999_999),
        thinkMode = thinkMode,
        stream = stream,
        timeoutSeconds = intOf(timeout, AiConfig.DEFAULT_TIMEOUT_SECONDS).coerceIn(5, 180),
        systemPrompt = systemPrompt,
        imageRecognition = imageRecognition,
        retryCount = intOf(retryCount, 0).coerceIn(0, 3),
        favoriteModels = favorites,
        topP = topPText.toDoubleOrNull()?.takeIf { it in 0.0..1.0 },
        seed = seedText.toIntOrNull()?.takeIf { it >= 0 },
        stop = stopText.trim(),
        jsonMode = jsonMode,
        presencePenalty = presenceText.toDoubleOrNull()?.takeIf { it in -2.0..2.0 },
        frequencyPenalty = frequencyText.toDoubleOrNull()?.takeIf { it in -2.0..2.0 },
    )

    fun fillFrom(p: AiConfigProfiles.Profile?) {
        name = p?.name ?: "默认配置"
        provider = p?.provider ?: "自定义"
        url = p?.url.orEmpty()
        key = p?.apiKey.orEmpty()
        apiStyle = p?.apiStyle ?: AiConfig.STYLE_CHAT
        endpoint = p?.endpoint ?: AiConfig.ENDPOINT_AUTO
        model = p?.model.orEmpty()
        extraHeadersRaw = p?.extraHeaders.orEmpty()
        temperature = (p?.temperature ?: AiConfig.DEFAULT_TEMPERATURE).toString()
        maxTokens = (p?.maxTokens ?: AiConfig.DEFAULT_MAX_TOKENS).toString()
        thinkMode = p?.thinkMode ?: AiConfig.THINK_AUTO
        stream = p?.stream ?: false
        timeout = (p?.timeoutSeconds ?: AiConfig.DEFAULT_TIMEOUT_SECONDS).toString()
        systemPrompt = p?.systemPrompt.orEmpty()
        imageRecognition = p?.imageRecognition ?: false
        retryCount = (p?.retryCount ?: 0).toString()
        topPText = p?.topP?.toString().orEmpty()
        seedText = p?.seed?.toString().orEmpty()
        stopText = p?.stop.orEmpty()
        presenceText = p?.presencePenalty?.toString().orEmpty()
        frequencyText = p?.frequencyPenalty?.toString().orEmpty()
        jsonMode = p?.jsonMode ?: false
        testResult = null
        detectResults = emptyList()
    }

    fun save() {
        val profile = profileOf()
        AiConfigProfiles.apply(profile)
        AiConfigProfiles.upsert(profile)
        profiles = AiConfigProfiles.loadAll()
        currentId = profile.id
        panelStatus = PanelStatus.SAVED
        showToast("已保存")
        onSaved(AiConfig.status)
    }

    fun createProfile() {
        val profile = AiConfigProfiles.Profile(
            id = AiConfigProfiles.newId(),
            name = "配置 ${profiles.size + 1}",
        )
        AiConfigProfiles.upsert(profile)
        profiles = AiConfigProfiles.loadAll()
        currentId = profile.id
        fillFrom(profile)
        panelStatus = PanelStatus.UNSAVED
        showManager = true
    }

    fun switchTo(p: AiConfigProfiles.Profile) {
        currentId = p.id
        fillFrom(p)
        panelStatus = PanelStatus.SAVED
    }

    fun deleteCurrent() {
        if (currentId.isBlank()) {
            showToast("当前是未保存的配置")
            return
        }
        AiConfigProfiles.delete(currentId)
        profiles = AiConfigProfiles.loadAll()
        val next = profiles.firstOrNull()
        if (next != null) {
            switchTo(next)
        } else {
            currentId = ""
            fillFrom(AiConfigProfiles.Profile(id = "", name = "默认配置"))
        }
        showToast("已删除")
    }

    fun fetchModels() {
        if (loadingModels) return
        if (key.isBlank()) {
            modelsFailed = true
            return
        }
        loadingModels = true
        modelsFailed = false
        val target = url.trim()
        scope.launch(Dispatchers.IO) {
            val result = AiConfig.fetchModels(target, key.trim())
            withContext(Dispatchers.Main) {
                loadingModels = false
                if (result.ok && result.models.isNotEmpty()) {
                    models = result.models
                    if (model.isBlank()) model = result.models.first()
                } else {
                    modelsFailed = true
                }
            }
        }
    }

    fun detect() {
        if (detecting) return
        detecting = true
        detectResults = emptyList()
        val target = url.trim()
        val k = key.trim()
        val m = model.trim()
        scope.launch(Dispatchers.IO) {
            val list = AiConfig.detectEndpoints(target, k, m)
            withContext(Dispatchers.Main) {
                detectResults = list
                detecting = false
            }
        }
    }

    fun runTest() {
        val k = key.trim()
        if (k.isBlank()) {
            testResult = TestOutcome(false, "API Key 必须填写", 0, "")
            panelStatus = PanelStatus.FAIL
            return
        }
        if (url.isBlank()) {
            testResult = TestOutcome(false, "API 地址必须填写", 0, "")
            panelStatus = PanelStatus.FAIL
            return
        }
        val targetModel = model.trim().ifBlank { models.firstOrNull().orEmpty() }
        // 只测「通不通」：模型列表接口 + 一次最小探测请求，不消耗对话 token。
        AiConfig.setApiStyle(apiStyle)
        AiConfig.setEndpointChoice(endpoint)
        AiConfig.setExtraHeaders(extraHeadersRaw)
        AiConfig.setTimeoutSeconds(intOf(timeout, AiConfig.DEFAULT_TIMEOUT_SECONDS).coerceIn(5, 180))

        panelStatus = PanelStatus.TESTING
        testResult = null
        scope.launch(Dispatchers.IO) {
            val started = SystemClock.elapsedRealtime()
            val result = AiConfig.verify(url.trim(), k, targetModel)
            val elapsed = SystemClock.elapsedRealtime() - started
            withContext(Dispatchers.Main) {
                if (result.models.isNotEmpty()) models = result.models
                if (result.ok && model.isBlank() && targetModel.isNotBlank()) model = targetModel
                testResult = TestOutcome(result.ok, result.message, elapsed, AiConfig.lastRawBody)
                panelStatus = if (result.ok) PanelStatus.OK else PanelStatus.FAIL
            }
        }
    }

    fun applyPreset(preset: AiProviderPreset) {
        provider = preset.label
        url = preset.url
        apiStyle = preset.apiStyle
        endpoint = preset.endpoint
        model = preset.model
        if (name.isBlank() || name == "默认配置") name = preset.label
        panelStatus = PanelStatus.UNSAVED
        testResult = null
    }

    fun toggleFavorite(m: String) {
        favorites = if (favorites.contains(m)) favorites - m else favorites + m
        AiConfigProfiles.saveFavoriteModels(favorites)
    }

    // 打开时若能读模型就先读一次（只读、不消耗 token）
    LaunchedEffect(Unit) {
        if (seed.url.isNotBlank() && seed.apiKey.isNotBlank()) {
            val result = withContext(Dispatchers.IO) { AiConfig.fetchModels(seed.url, seed.apiKey) }
            if (result.ok && result.models.isNotEmpty()) models = result.models
        }
    }

    val suggestions = remember(models, favorites, model) {
        val pool = (favorites + models).distinct()
        if (model.isBlank()) pool.take(10)
        else pool.filter { it.contains(model, ignoreCase = true) && it != model }.take(10)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ── 顶栏 ──────────────────────────────────────────────
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("AI 配置", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = WxPalette.textPrimary())
            Spacer(Modifier.width(10.dp))
            StatusPill(panelStatus)
            Spacer(Modifier.weight(1f))
            Text(
                text = "×",
                fontSize = 20.sp,
                color = WxPalette.textSecondary(),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onDismiss() }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }

        // ── 配置管理 ─────────────────────────────────────────
        SoftCard(contentPadding = 14) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("当前配置", fontSize = 11.sp, color = WxPalette.textSecondary())
                    Text(
                        text = name.ifBlank { "未命名配置" },
                        fontSize = 15.sp,
                        color = WxPalette.textPrimary(),
                        fontWeight = FontWeight.Medium,
                    )
                }
                CfgTextAction("+ 新建", true) { createProfile() }
                CfgTextAction(if (showManager) "管理 ▴" else "管理 ▾", true) {
                    showManager = !showManager
                }
            }
            if (showManager) {
                Spacer(Modifier.size(6.dp))
                if (profiles.isEmpty()) {
                    Text(
                        "还没有保存过的配置，填好后点「保存」即可生成一份。",
                        fontSize = 12.sp,
                        color = WxPalette.textSecondary(),
                    )
                }
                profiles.forEach { p ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { switchTo(p); showManager = false }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (p.id == currentId) "● ${p.name}" else p.name,
                                fontSize = 13.sp,
                                color = if (p.id == currentId) WxPalette.Primary else WxPalette.textPrimary(),
                            )
                            Text(
                                text = "${p.provider} · ${p.model.ifBlank { "未填模型" }}",
                                fontSize = 11.sp,
                                color = WxPalette.textTertiary(),
                            )
                        }
                        if (p.id == currentId) {
                            CfgTextAction("删除", true) { deleteCurrent() }
                        }
                    }
                }
            }
        }

        // ── 接入来源 ─────────────────────────────────────────
        Text("接入来源", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WxPalette.textPrimary())
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AI_PROVIDER_PRESETS.forEach { preset ->
                ProviderCard(
                    label = preset.label,
                    selected = provider == preset.label,
                    onClick = { applyPreset(preset) },
                )
            }
            ProviderCard(
                label = "自定义",
                selected = AI_PROVIDER_PRESETS.none { it.label == provider },
                onClick = { provider = "自定义" },
            )
        }
        Text(
            "点选会自动预填协议、地址、端点与默认模型，之后仍可手动修改。",
            fontSize = 11.sp,
            color = WxPalette.textTertiary(),
        )

        // ── 接口协议 ─────────────────────────────────────────
        Text("接口协议", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WxPalette.textPrimary())
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CfgChip("Chat Completions", apiStyle == AiConfig.STYLE_CHAT) {
                apiStyle = AiConfig.STYLE_CHAT
                if (endpoint == AiConfig.ENDPOINT_RESPONSES || endpoint == "messages") {
                    endpoint = AiConfig.ENDPOINT_CHAT
                }
                panelStatus = PanelStatus.UNSAVED
            }
            CfgChip("Responses", apiStyle == AiConfig.STYLE_RESPONSES) {
                apiStyle = AiConfig.STYLE_RESPONSES
                endpoint = AiConfig.ENDPOINT_RESPONSES
                panelStatus = PanelStatus.UNSAVED
            }
            CfgChip("Anthropic", apiStyle == AiConfig.STYLE_ANTHROPIC) {
                apiStyle = AiConfig.STYLE_ANTHROPIC
                endpoint = "messages"
                panelStatus = PanelStatus.UNSAVED
            }
            CfgChip("Gemini", apiStyle == AiConfig.STYLE_GEMINI) {
                apiStyle = AiConfig.STYLE_GEMINI
                // Gemini 原生协议没有端点选择：地址填到 /v1beta，路径按模型自动拼
                endpoint = AiConfig.ENDPOINT_AUTO
                panelStatus = PanelStatus.UNSAVED
            }
        }
        Text(
            "切换协议会自动预置对应默认端点（Responses → /responses，Anthropic → /messages，Gemini 按模型拼路径）。",
            fontSize = 11.sp,
            color = WxPalette.textTertiary(),
        )

        // ── 连接凭证 ─────────────────────────────────────────
        Text("连接凭证 · 必填", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WxPalette.textPrimary())
        SoftCard(contentPadding = 14) {
            AiInputField(
                label = "API 基础地址",
                value = url,
                placeholder = "https://api.example.com/v1",
                onChange = { url = it; touch() },
            )
            Text(
                "填到 /v1 即可，路径自动补全；末尾加 # 表示完全按原文请求（不补任何路径）。",
                fontSize = 11.sp,
                color = WxPalette.textTertiary(),
                modifier = Modifier.padding(start = 2.dp, top = 2.dp),
            )
            Spacer(Modifier.size(6.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    CfgSecretField(
                        label = "API Key",
                        value = key,
                        placeholder = "sk-...",
                        visible = showKey,
                        onChange = { key = it; touch() },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                CfgTextAction(if (showKey) "隐藏" else "显示", true) { showKey = !showKey }
                CfgTextAction("粘贴", true) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)
                        ?.toString()?.trim().orEmpty()
                    if (text.isEmpty()) showToast("剪贴板里没有文本")
                    else {
                        key = text
                        touch()
                        showToast("已粘贴并去除首尾空格")
                    }
                }
                CfgTextAction("去空格", true) { trimKey(); showToast("已去除首尾空格") }
                Spacer(Modifier.weight(1f))
                Text("仅模块本地保存", fontSize = 11.sp, color = WxPalette.textTertiary())
            }
            Spacer(Modifier.size(6.dp))

            Text("端点", fontSize = 12.sp, color = WxPalette.textSecondary())
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CfgChip("自动", endpoint == AiConfig.ENDPOINT_AUTO) {
                    endpoint = AiConfig.ENDPOINT_AUTO
                    panelStatus = PanelStatus.UNSAVED
                }
                CfgChip("/chat/completions", endpoint == AiConfig.ENDPOINT_CHAT) {
                    endpoint = AiConfig.ENDPOINT_CHAT
                    apiStyle = AiConfig.STYLE_CHAT
                    panelStatus = PanelStatus.UNSAVED
                }
                CfgChip("/responses", endpoint == AiConfig.ENDPOINT_RESPONSES) {
                    endpoint = AiConfig.ENDPOINT_RESPONSES
                    apiStyle = AiConfig.STYLE_RESPONSES
                    panelStatus = PanelStatus.UNSAVED
                }
                CfgChip("/messages", endpoint == "messages") {
                    endpoint = "messages"
                    apiStyle = AiConfig.STYLE_ANTHROPIC
                    panelStatus = PanelStatus.UNSAVED
                }
                CfgChip(if (detecting) "识别中…" else "识别", false) { detect() }
            }
            if (detectResults.isNotEmpty()) {
                Spacer(Modifier.size(6.dp))
                detectResults.forEach { probe ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (probe.ok) "✓" else "✗",
                            fontSize = 13.sp,
                            color = if (probe.ok) WxPalette.Ok else WxPalette.Danger,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = probe.label + if (probe.ok) "  可用" else "  " + probe.message.take(40),
                            fontSize = 12.sp,
                            color = if (probe.ok) WxPalette.textPrimary() else WxPalette.textSecondary(),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = probe.ok) {
                                    if (probe.style == AiConfig.STYLE_ANTHROPIC) {
                                        endpoint = "messages"
                                    } else {
                                        endpoint = when (probe.style) {
                                            AiConfig.STYLE_RESPONSES -> AiConfig.ENDPOINT_RESPONSES
                                            else -> AiConfig.ENDPOINT_CHAT
                                        }
                                    }
                                    apiStyle = probe.style
                                    panelStatus = PanelStatus.UNSAVED
                                    showToast("已选用 ${probe.label}")
                                }
                                .padding(vertical = 4.dp),
                        )
                    }
                }
                Text(
                    "点可用的那一项即可选用（不可用的会附带原因，便于判断是 Key、地址还是模型问题）。",
                    fontSize = 11.sp,
                    color = WxPalette.textTertiary(),
                )
            }
        }

        // ── 模型 ─────────────────────────────────────────────
        Text("模型", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WxPalette.textPrimary())
        SoftCard(contentPadding = 14) {
            AiInputField(
                label = "模型名称",
                value = model,
                placeholder = "例如 deepseek-chat",
                onChange = { model = it; touch() },
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CfgTextAction(if (loadingModels) "读取中…" else "读取可用模型", !loadingModels) { fetchModels() }
                if (model.isNotBlank()) {
                    CfgTextAction(
                        if (favorites.contains(model)) "取消收藏" else "收藏",
                        true,
                    ) { toggleFavorite(model) }
                }
                Spacer(Modifier.weight(1f))
                if (models.isNotEmpty()) {
                    Text("${models.size} 个可用", fontSize = 11.sp, color = WxPalette.textTertiary())
                }
            }
            if (modelsFailed) {
                Text(
                    "该接口不支持模型列表，请手动填写。",
                    fontSize = 12.sp,
                    color = Color(0xFFB58B00),
                )
            }
            if (suggestions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    suggestions.forEach { m ->
                        CfgChip(
                            label = if (favorites.contains(m)) "★ $m" else m,
                            selected = m == model,
                            onClick = { model = m; touch() },
                        )
                    }
                }
            }
        }

        // ── 选填微调 ─────────────────────────────────────────
        Text("选填微调", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = WxPalette.textPrimary())
        SoftCard(contentPadding = 14) {
            AiInputField(
                label = "额外请求头（每行一个 Name: Value）",
                value = extraHeadersRaw,
                placeholder = "x-api-key: sk-xxx\nX-Token: abc",
                onChange = { extraHeadersRaw = it; touch() },
            )
            Text(
                "用于中转站/网关要求的自定义鉴权头；值不会出现在任何日志里。",
                fontSize = 11.sp,
                color = WxPalette.textTertiary(),
            )
            Spacer(Modifier.size(4.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { advanced = !advanced },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("高级参数", fontSize = 14.sp, color = WxPalette.textPrimary())
                    Text(
                        "温度、输出上限、思考模式、超时、重试、系统提示词",
                        fontSize = 11.sp,
                        color = WxPalette.textSecondary(),
                    )
                }
                Text(if (advanced) "收起" else "展开", fontSize = 12.sp, color = WxPalette.Accent)
                androidx.compose.material3.Icon(
                    imageVector = MaterialSymbols.Outlined.Chevron_right,
                    contentDescription = null,
                    tint = WxPalette.Accent,
                    modifier = Modifier.size(16.dp),
                )
            }

            if (advanced) {
                Spacer(Modifier.size(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "温度 0.0 ~ 2.0",
                            value = temperature,
                            placeholder = "0.9",
                            onChange = { text ->
                                temperature = text.filter { it.isDigit() || it == '.' }.take(5)
                                val value = temperature.toDoubleOrNull()
                                if (value != null) AiConfig.setTemperature(value.coerceIn(0.0, 2.0))
                                touch()
                            },
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "maxTokens（0 = 不传）",
                            value = maxTokens,
                            placeholder = "393216",
                            onChange = { text ->
                                maxTokens = text.filter { it.isDigit() }.take(7)
                                maxTokens.toIntOrNull()?.let { AiConfig.setMaxTokens(it) }
                                touch()
                            },
                        )
                    }
                }
                Text("思考模式", fontSize = 12.sp, color = WxPalette.textSecondary())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CfgChip("关闭", thinkMode == AiConfig.THINK_OFF) {
                        thinkMode = AiConfig.THINK_OFF
                        AiConfig.setThinkMode(thinkMode)
                        touch()
                    }
                    CfgChip("自动", thinkMode == AiConfig.THINK_AUTO) {
                        thinkMode = AiConfig.THINK_AUTO
                        AiConfig.setThinkMode(thinkMode)
                        touch()
                    }
                    CfgChip("强制", thinkMode == AiConfig.THINK_FORCE) {
                        thinkMode = AiConfig.THINK_FORCE
                        AiConfig.setThinkMode(thinkMode)
                        touch()
                    }
                }
                CfgSwitchRow(
                    title = "流式输出",
                    detail = "保存该偏好；当前模块统一按一次性返回汇总，部分服务商不支持流式。",
                    checked = stream,
                    onChange = {
                        stream = it
                        AiConfig.setStreamEnabled(it)
                        touch()
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "超时（秒，5~180）",
                            value = timeout,
                            placeholder = "60",
                            onChange = { text ->
                                timeout = text.filter { it.isDigit() }.take(3)
                                touch()
                            },
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "重试次数（0~3）",
                            value = retryCount,
                            placeholder = "0",
                            onChange = { text ->
                                retryCount = text.filter { it.isDigit() }.take(1)
                                touch()
                            },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "top_p（0~1，空 = 不传）",
                            value = topPText,
                            placeholder = "0.9",
                            onChange = { topPText = it.filter { c -> c.isDigit() || c == '.' }.take(5); touch() },
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "seed（随机种子，空 = 不传）",
                            value = seedText,
                            placeholder = "42",
                            onChange = { seedText = it.filter(Char::isDigit).take(9); touch() },
                        )
                    }
                }
                AiInputField(
                    label = "停止词（逗号分隔，最多 4 个）",
                    value = stopText,
                    placeholder = "END,STOP",
                    onChange = { stopText = it; touch() },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "重复惩罚 presence（-2~2）",
                            value = presenceText,
                            placeholder = "0",
                            onChange = { presenceText = it.filter { c -> c.isDigit() || c == '.' || c == '-' }.take(6); touch() },
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        AiInputField(
                            label = "频率惩罚 frequency（-2~2）",
                            value = frequencyText,
                            placeholder = "0",
                            onChange = { frequencyText = it.filter { c -> c.isDigit() || c == '.' || c == '-' }.take(6); touch() },
                        )
                    }
                }
                CfgSwitchRow(
                    title = "JSON 模式",
                    detail = "请求带 response_format=json_object（仅部分 OpenAI 兼容服务支持）",
                    checked = jsonMode,
                    onChange = { jsonMode = it; touch() },
                )
                AiInputField(
                    label = "系统提示词（可选，自动作为第一条 system）",
                    value = systemPrompt,
                    placeholder = "例如：你是我的聊天助理，回答尽量简短。",
                    onChange = { systemPrompt = it; touch() },
                )
                CfgSwitchRow(
                    title = "图片识别",
                    detail = "把聊天里的图片一并交给模型（需模型支持视觉输入）",
                    checked = imageRecognition,
                    onChange = {
                        imageRecognition = it
                        AiConfig.setRecognizeImages(it)
                        touch()
                    },
                )
            }
        }

        // ── 测试结果 ─────────────────────────────────────────
        testResult?.let { result ->
            SoftCard(contentPadding = 14) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (result.ok) "✓ 连接成功" else "✗ 连接失败",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (result.ok) WxPalette.Ok else WxPalette.Danger,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "延迟 ${result.latencyMs} ms" + if (result.ok && model.isNotBlank()) " · 模型 $model" else "",
                        fontSize = 12.sp,
                        color = WxPalette.textSecondary(),
                    )
                }
                Text(result.message, fontSize = 12.sp, color = WxPalette.textSecondary())
                if (!result.ok) {
                    Text(
                        text = "建议：" + suggestionFor(result.message),
                        fontSize = 12.sp,
                        color = WxPalette.textSecondary(),
                    )
                    if (result.raw.isNotBlank()) {
                        CfgTextAction(if (showRaw) "收起原始响应" else "查看原始响应", true) { showRaw = !showRaw }
                        if (showRaw) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(WxPalette.insetSurface())
                                    .padding(8.dp),
                            ) {
                                Text(
                                    result.raw.take(1500),
                                    fontSize = 11.sp,
                                    color = WxPalette.textSecondary(),
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── 导出 / 导入 ─────────────────────────────────────
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CfgTextAction("导出当前配置", true) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm == null) {
                    showToast("剪贴板不可用")
                } else {
                    cm.setPrimaryClip(
                        ClipData.newPlainText("wcx-ai-profile", AiConfigProfiles.encodeForExport(profileOf()))
                    )
                    showToast("已复制 JSON 到剪贴板")
                }
            }
            CfgTextAction("从剪贴板导入", true) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)
                    ?.toString()?.trim().orEmpty()
                val imported = if (text.isEmpty()) null else AiConfigProfiles.decodeImported(text)
                if (imported == null) {
                    showToast("剪贴板里没有可识别的配置 JSON")
                } else {
                    val newId = AiConfigProfiles.newId()
                    val withId = imported.copy(
                        id = newId,
                        name = imported.name.ifBlank { "导入的配置" },
                    )
                    AiConfigProfiles.upsert(withId)
                    profiles = AiConfigProfiles.loadAll()
                    currentId = newId
                    fillFrom(withId)
                    panelStatus = PanelStatus.UNSAVED
                    showToast("已导入，检查无误后点「保存」")
                }
            }
        }

        // ── 底部按钮 ─────────────────────────────────────────
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "删除当前配置",
                fontSize = 12.sp,
                color = if (currentId.isNotBlank()) WxPalette.Danger else WxPalette.textTertiary(),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = currentId.isNotBlank()) { deleteCurrent() }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
            )
            Spacer(Modifier.weight(1f))
            CfgTextAction("取消", true) { onDismiss() }
            CfgTextAction(
                if (panelStatus == PanelStatus.TESTING) "测试中…" else "测试链接",
                panelStatus != PanelStatus.TESTING,
            ) { runTest() }
        }
        CfgSaveButton(
            enabled = panelStatus != PanelStatus.TESTING,
            onClick = { save() },
        )
        Spacer(Modifier.size(4.dp))
    }
}

@Composable
fun AiConfigDialogContent(
    onDismiss: () -> Unit,
    onSaved: (AiConfig.Status) -> Unit = {},
) {
    AiConfigPanel(onDismiss = onDismiss, onSaved = onSaved)
}

/** 在任意 Context（设置页 / 功能弹窗）里打开全局 AI 配置对话框。 */
fun showAiConfigDialog(
    context: Context,
    onSaved: (AiConfig.Status) -> Unit = {},
) {
    showComposeDialog(context) {
        AiConfigDialogContent(
            onDismiss = { onDismiss() },
            onSaved = onSaved,
        )
    }
}

/** 失败时给一条能直接照做的建议。 */
private fun suggestionFor(message: String): String {
    val m = message.lowercase()
    return when {
        m.contains("401") || m.contains("403") || m.contains("unauthorized") || m.contains("key") ->
            "多半是 Key 不对：确认没有多余空格、没失效、没有把「Base URL」粘到 Key 里。"
        m.contains("404") || m.contains("405") || m.contains("not found") ->
            "地址或端点不对：地址填到 /v1，端点优先用「自动」或点「识别」选可用项。"
        m.contains("timeout") || m.contains("超时") || m.contains("connect") ->
            "网络不通或超时：检查网络/代理，本地模型确认服务已启动，也可把超时调大。"
        m.contains("model") ->
            "模型名不对或该 Key 无权限：点「读取可用模型」从列表里选。"
        m.contains("429") ->
            "被限流：稍等再试，或换一个 Key/服务商。"
        else -> "换端点再试一次，或点「识别」看哪个端点可用。"
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 「当前 AI 状态 + 配置入口」行
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun AiConfigStatusRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = AiConfig.status
    val active = status.verified
    val accent = if (active) WxPalette.Ok else WxPalette.Warning
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(WxPalette.insetSurface())
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(50))
                .background(accent),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = if (active) "AI 已激活" else "AI 未激活",
                fontSize = 14.sp,
                color = WxPalette.textPrimary(),
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = aiStatusSubtitle(status),
                fontSize = 11.sp,
                color = WxPalette.textSecondary(),
                maxLines = 2,
            )
        }
        Text("配置", fontSize = 12.sp, color = WxPalette.Accent)
        androidx.compose.material3.Icon(
            imageVector = MaterialSymbols.Outlined.Chevron_right,
            contentDescription = null,
            tint = WxPalette.Accent,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** 状态副标题：主页卡片与功能设置页共用同一套文案。 */
fun aiStatusSubtitle(status: AiConfig.Status): String = when {
    !status.readable -> "读不到配置"
    !status.configured -> "未配置"
    status.active -> status.model
    else -> status.detail?.takeIf { it.isNotBlank() }
        ?.let { "${status.model} · ${it.take(28)}" }
        ?: "${status.model} · 未激活"
}

// ─────────────────────────────────────────────────────────────────────────────
// 通用输入组件（其它页面也在用）
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun AiInputField(
    label: String,
    value: String,
    placeholder: String,
    onChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, color = WxPalette.textSecondary())
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(WxPalette.insetSurface())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, fontSize = 14.sp, color = WxPalette.textTertiary())
            }
            // 多行显示：长文本以前只能看到第一行开头，后面被截断又没法滑。
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = false,
                maxLines = 4,
                textStyle = TextStyle(fontSize = 14.sp, color = WxPalette.textPrimary()),
                cursorBrush = SolidColor(WxPalette.Primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 96.dp),
            )
        }
    }
}

/** 密码输入：可切换明文，默认密文。 */
@Composable
private fun CfgSecretField(
    label: String,
    value: String,
    placeholder: String,
    visible: Boolean,
    onChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, color = WxPalette.textSecondary())
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(WxPalette.insetSurface())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, fontSize = 14.sp, color = WxPalette.textTertiary())
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 14.sp, color = WxPalette.textPrimary()),
                cursorBrush = SolidColor(WxPalette.Primary),
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun StatusPill(status: PanelStatus) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(50))
                .background(status.color),
        )
        Spacer(Modifier.width(5.dp))
        Text(status.label, fontSize = 11.sp, color = status.color)
    }
}

/** 服务商卡片（横向滚动）。 */
@Composable
private fun ProviderCard(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) WxPalette.primarySoft() else WxPalette.insetSurface())
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            color = if (selected) WxPalette.Primary else WxPalette.textSecondary(),
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun CfgChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) WxPalette.primarySoft() else WxPalette.insetSurface())
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = if (selected) WxPalette.Primary else WxPalette.textSecondary(),
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun CfgSwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = WxPalette.textPrimary())
            if (detail.isNotEmpty()) {
                Text(detail, fontSize = 11.sp, color = WxPalette.textSecondary())
            }
        }
        CfgSwitch(checked = checked, onChange = onChange)
    }
}

@Composable
private fun CfgSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .width(44.dp)
            .heightIn(min = 26.dp)
            .clip(RoundedCornerShape(50))
            .background(if (checked) WxPalette.Ok else WxPalette.insetSurface())
            .clickable { onChange(!checked) }
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White),
        )
    }
}

@Composable
private fun CfgTextAction(text: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = text,
        fontSize = 12.sp,
        color = if (enabled) WxPalette.Accent else WxPalette.textTertiary(),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

/** 绿色主按钮（保存）。 */
@Composable
private fun CfgSaveButton(enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) WxPalette.Ok else WxPalette.Ok.copy(alpha = 0.35f))
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("保存", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White)
    }
}
