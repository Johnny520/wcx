package h.Hchat.ui.miuix

import androidx.compose.runtime.Composable
import h.Hchat.hooks.items.voicepanel.VoiceAdjustments
import java.util.Locale

@Composable
internal fun VoiceAdjustmentControls(value: VoiceAdjustments, enabled: Boolean, onChange: (VoiceAdjustments) -> Unit) {
    val speed = value.speed.coerceIn(0.5f, 2f)
    val gain = value.gainDb.coerceIn(-12f, 12f)
    val fadeIn = value.fadeInMillis.coerceIn(0, 10_000)
    val fadeOut = value.fadeOutMillis.coerceIn(0, 10_000)
    PopupChoiceRow(
        title = "速度（随速变调）",
        summary = "调快或调慢时音调会同步改变",
        options = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { PopupChoice(formatVoiceSpeed(it), it.toString()) },
        currentValue = speed.toString(),
        onValueChanged = { it.toFloatOrNull()?.let { v -> onChange(value.copy(speed = v)) } },
        enabled = enabled
    )
    PopupChoiceRow(
        title = "增益",
        summary = "调整整体音量，范围 -12 dB 到 +12 dB",
        options = listOf(-12f, -6f, -3f, 0f, 3f, 6f, 12f).map { PopupChoice(formatDb(it), it.toString()) },
        currentValue = gain.toString(),
        onValueChanged = { it.toFloatOrNull()?.let { v -> onChange(value.copy(gainDb = v)) } },
        enabled = enabled
    )
    PopupChoiceRow(
        title = "淡入",
        summary = "从静音逐渐恢复到正常音量",
        options = listOf(0, 100, 300, 500, 1000, 2000, 5000, 10000).map { PopupChoice(formatMillis(it), it.toString()) },
        currentValue = fadeIn.toString(),
        onValueChanged = { it.toIntOrNull()?.let { v -> onChange(value.copy(fadeInMillis = v)) } },
        enabled = enabled
    )
    PopupChoiceRow(
        title = "淡出",
        summary = "结尾逐渐降低到静音",
        options = listOf(0, 100, 300, 500, 1000, 2000, 5000, 10000).map { PopupChoice(formatMillis(it), it.toString()) },
        currentValue = fadeOut.toString(),
        onValueChanged = { it.toIntOrNull()?.let { v -> onChange(value.copy(fadeOutMillis = v)) } },
        enabled = enabled
    )
    SwitchRow(
        checked = value.trimSilence,
        title = "去除首尾静音",
        summary = "按固定阈值裁掉语音开头和结尾的静音",
        enabled = enabled,
        onCheckedChange = { onChange(value.copy(trimSilence = it)) }
    )
}

internal fun formatVoiceSpeed(value: Float): String =
    String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.') + "x"
private fun formatDb(value: Float): String {
    if (value == 0f) return "0 dB"
    val sign = if (value > 0f) "+" else ""
    return "${sign}${value.toInt()} dB"
}
private fun formatMillis(value: Int): String = if (value == 0) "关闭" else "${value} ms"
