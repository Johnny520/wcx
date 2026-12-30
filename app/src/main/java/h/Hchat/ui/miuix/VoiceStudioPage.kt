package h.Hchat.ui.miuix

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.items.textspeech.TextSpeechEngineCatalog
import h.Hchat.hooks.items.textspeech.TextSpeechVoiceCatalog
import h.Hchat.hooks.items.textvoice.TextVoiceSettings
import h.Hchat.hooks.items.voicepanel.VoiceAdjustments
import h.Hchat.hooks.items.voicepanel.VoiceStudioSession
import h.Hchat.ui.miuix.AudioTransformSettingsPage.AudioTransformPreviewEditor
import h.Hchat.ui.miuix.AudioTransformSettingsPage.formatAudioTransformTime
import h.Hchat.utils.HLog
import java.io.File
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class VoiceStudioMode(val title: String) {
    RECORD("录制语音"), TTS("文本转语音"), TRIM("裁剪与调音"), PREVIEW("试听与编辑")
}

@Composable
internal fun VoiceStudioPage(
    activity: Activity,
    mode: VoiceStudioMode,
    input: File?,
    busy: Boolean,
    initialText: String,
    inputName: String,
    onSend: (VoiceStudioSession.Result) -> Unit,
    onSave: (File, String) -> Unit,
    onExport: (File, String) -> Unit,
    onTrim: () -> Unit,
    onBack: () -> Unit
) = key(activity, mode, input) {
    val scope = rememberCoroutineScope()
    val session = remember { VoiceStudioSession(activity.applicationContext, scope) }
    DisposableEffect(session) { onDispose { session.close() } }
    val active = rememberStudioActive(activity, session::stopRecording)
    val enabled = active && !busy && session.processing.isEmpty()
    val trimSource = session.trimSource
    val page = if (trimSource != null) VoiceStudioMode.TRIM else mode
    val back = if (trimSource != null) session::returnToSource else onBack
    RegisterSettingsBackHandler(if (trimSource != null && !busy) back else null)
    val result = if (mode == VoiceStudioMode.PREVIEW && input != null) {
        VoiceStudioSession.Result(input, inputName)
    } else session.result
    val scroll = rememberScrollState()
    LaunchedEffect(result) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                text = "返回",
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.CenterStart).clickable(enabled = !busy, onClick = back)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
            Text(page.title, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
            if (session.error.isNotBlank()) StudioHint(session.error)
            if (session.processing.isNotBlank() && session.recordingSince == 0L) StudioHint(session.processing)
            if (mode == VoiceStudioMode.TTS) {
                TextVoiceControls(activity, session, enabled, initialText)
            }
            if (page == VoiceStudioMode.RECORD) RecordControls(activity, session, enabled)
            if (page == VoiceStudioMode.TRIM) {
                TrimControls(trimSource?.file ?: input, session, enabled)
            }
            if (result != null) {
                AudioTransformPreviewEditor(
                    inputPath = result.file.absolutePath,
                    inputName = result.title,
                    clipEnabled = false,
                    clipStartMillis = 0L,
                    clipEndMillis = 0L,
                    enabled = enabled,
                    onRangeChange = { _, _, _ -> }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "存入语音包",
                        onClick = { onSave(result.file, result.title) },
                        modifier = Modifier.weight(1f),
                        enabled = enabled
                    )
                    TextButton(
                        text = "发送",
                        onClick = { onSend(result) },
                        modifier = Modifier.weight(1f),
                        enabled = enabled,
                        colors = ButtonDefaults.textButtonColorsPrimary()
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    if (page != VoiceStudioMode.TRIM) {
                        val edit = if (mode == VoiceStudioMode.PREVIEW) onTrim else session::editResult
                        Text("裁剪与调音", color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable(enabled = enabled, onClick = edit).padding(12.dp))
                    }
                    Text("保存到本地", color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable(enabled = enabled) { onExport(result.file, result.title) }.padding(12.dp))
                }
            }
        }
    }
}

@Composable
private fun RecordControls(activity: Activity, session: VoiceStudioSession, enabled: Boolean) {
    val start = session.recordingSince
    if (start > 0L) {
        var elapsed by remember(start) { mutableStateOf(0L) }
        LaunchedEffect(start) {
            while (true) {
                elapsed = SystemClock.elapsedRealtime() - start
                delay(250L)
            }
        }
        StudioAction("停止录音  " + formatAudioTransformTime(elapsed), true, session::stopRecording)
        return
    }
    var permissionHint by remember { mutableStateOf("") }
    var requested by remember { mutableStateOf(false) }
    var leftWindow by remember { mutableStateOf(false) }
    val focused = LocalWindowInfo.current.isWindowFocused
    // 仅恢复本次点击。切换页面或关闭面板会销毁这段状态。
    LaunchedEffect(requested, focused, enabled) {
        if (!requested) return@LaunchedEffect
        if (!focused || !enabled) {
            leftWindow = true
            return@LaunchedEffect
        }
        if (!leftWindow) delay(1000)
        requested = false
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            permissionHint = ""
            session.startRecording()
        } else permissionHint = "请允许微信使用麦克风后重试"
    }
    if (permissionHint.isNotBlank()) StudioHint(permissionHint)
    StudioAction(if (session.result == null) "开始录音" else "重新录制", enabled && !requested) {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            permissionHint = ""
            session.startRecording()
        } else {
            leftWindow = false
            requested = true
            permissionHint = "等待麦克风授权"
            runCatching { activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0x4843) }
                .onFailure {
                    requested = false
                    permissionHint = "申请麦克风权限失败"
                    HLog.e("[Hchat:VoiceStudio] 申请录音权限失败", it)
                }
        }
    }
}

@Composable
private fun TrimControls(input: File?, session: VoiceStudioSession, enabled: Boolean) {
    var start by remember { mutableStateOf(0L) }
    var end by remember { mutableStateOf(0L) }
    var adjustments by remember { mutableStateOf(VoiceAdjustments()) }
    if (input == null) {
        StudioHint("请先选择音频")
    } else if (session.result != null) {
        StudioAction("重新裁剪", enabled, session::reset)
    } else {
        AudioTransformPreviewEditor(
            inputPath = input.absolutePath,
            inputName = "拖动进度条后，点下方的开始或结束时间",
            clipEnabled = true,
            clipStartMillis = start,
            clipEndMillis = end,
            enabled = enabled,
            previewSpeed = adjustments.speed,
            onRangeChange = { _, from, to ->
                start = from
                end = to
            }
        )
        VoiceAdjustmentControls(adjustments, enabled) { adjustments = it }
        StudioAction("生成片段", enabled && end > start) { session.trim(input, start, end, adjustments) }
    }
}

@Composable
private fun TextVoiceControls(activity: Activity, session: VoiceStudioSession, enabled: Boolean, initialText: String) {
    var text by remember { mutableStateOf(initialText) }
    var rate by remember { mutableStateOf(TextVoiceSettings.selectedSpeechRate(activity)) }
    var engine by remember { mutableStateOf(TextVoiceSettings.selectedEngine(activity)) }
    var onlineVoice by remember { mutableStateOf(TextVoiceSettings.selectedVoiceKey(activity)) }
    var ttsVoice by remember {
        mutableStateOf(TextVoiceSettings.preferences(activity).getString(TextVoiceSettings.KEY_TTS_VOICE, "").orEmpty())
    }
    // 保留当前文字、音色和语速，退出裁剪后仍可修改合成参数。
    if (session.trimSource != null) return
    if (session.result != null) {
        StudioAction("修改文字和音色", enabled, session::reset)
        return
    }
    val focus = LocalFocusManager.current
    val engines = remember {
        buildList<PopupChoice<String>> {
            add(PopupChoice("在线语音", TextVoiceSettings.ENGINE_ONLINE))
            add(PopupChoice("系统默认 TTS", TextVoiceSettings.ENGINE_TTS_PREFIX))
            TextSpeechEngineCatalog.installed(activity).forEach {
                add(PopupChoice(it.label, TextVoiceSettings.ENGINE_TTS_PREFIX + it.packageName))
            }
            if (none { it.value == engine }) add(PopupChoice("已不可用", engine))
        }
    }
    BasicTextField(
        value = text,
        onValueChange = { text = it },
        minLines = 2,
        maxLines = 4,
        enabled = enabled,
        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 15.sp),
        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.secondaryVariant).padding(12.dp),
        decorationBox = { field ->
            Box {
                if (text.isEmpty()) Text("输入要合成的文字", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                field()
            }
        }
    )
    PopupChoiceRow(
        title = "合成引擎",
        summary = "",
        options = engines,
        currentValue = engine,
        enabled = enabled,
        onValueChanged = { selected ->
            if (selected != engine) ttsVoice = TextVoiceSettings.DEFAULT_TTS_VOICE
            engine = selected
        }
    )
    val useTts = TextVoiceSettings.isTtsEngine(engine)
    if (useTts) {
        StudioTtsVoicePicker(activity, engine, ttsVoice, enabled) { ttsVoice = it }
    } else {
        PopupChoiceRow(
            title = "音色",
            summary = "",
            options = remember { TextVoiceSettings.voiceOptions.map { PopupChoice(it.label, it.key) } },
            currentValue = onlineVoice,
            enabled = enabled,
            onValueChanged = { onlineVoice = it }
        )
    }
    Text("语速  $rate×", modifier = Modifier.padding(horizontal = 16.dp), fontSize = 14.sp)
    Slider(value = rate, onValueChange = { if (enabled) rate = TextVoiceSettings.normalizeSpeechRate(it) },
        valueRange = TextVoiceSettings.MIN_SPEECH_RATE..TextVoiceSettings.MAX_SPEECH_RATE,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
    StudioAction("生成语音", enabled && text.isNotBlank()) {
        focus.clearFocus()
        session.synthesize(text.trim(), engine, if (useTts) ttsVoice else onlineVoice, rate)
    }
}

@Composable
private fun StudioTtsVoicePicker(
    activity: Activity,
    engine: String,
    voice: String,
    enabled: Boolean,
    onSelect: (String) -> Unit
) {
    var options by remember(engine) { mutableStateOf<List<PopupChoice<String>>>(emptyList()) }
    var status by remember(engine) { mutableStateOf("读取音色中") }
    DisposableEffect(engine) {
        val request = TextSpeechVoiceCatalog.load(activity, TextVoiceSettings.ttsPackage(engine)) { result ->
            status = result.error
            options = buildList {
                add(PopupChoice("引擎默认", TextVoiceSettings.DEFAULT_TTS_VOICE))
                result.options.forEach { add(PopupChoice(it.label, it.name)) }
                if (none { it.value == voice }) add(PopupChoice("已不可用", voice))
            }
        }
        onDispose { request.cancel() }
    }
    if (options.isEmpty()) StudioHint(status) else PopupChoiceRow(
        title = "音色",
        summary = status,
        options = options,
        currentValue = voice,
        enabled = enabled,
        onValueChanged = onSelect
    )
}

@Composable
private fun StudioAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        text = label,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun StudioHint(message: String) {
    Text(
        message,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        fontSize = 13.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
    )
}

@Composable
private fun rememberStudioActive(activity: Activity, onPause: () -> Unit = {}): Boolean {
    var active by remember(activity) { mutableStateOf(true) }
    val pause by rememberUpdatedState(onPause)
    DisposableEffect(activity) {
        val observer = WeChatApis.lifecycle()?.subscribe { event ->
            if (event.activity !== activity) return@subscribe
            if (event.isResume) active = true
            if (event.isPause || event.isDestroy) {
                active = false
                pause()
            }
        }
        onDispose { observer?.unsubscribe() }
    }
    return active
}
