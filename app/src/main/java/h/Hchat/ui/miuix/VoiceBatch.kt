package h.Hchat.ui.miuix

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import h.Hchat.hooks.items.selectedmessages.ForwardSendPolicy
import h.Hchat.hooks.items.voicepanel.VoiceClip
import h.Hchat.hooks.items.voicepanel.voiceFileDurationMs
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton

internal suspend fun checkVoiceFiles(files: List<File>): List<Int> = withContext(Dispatchers.IO) {
    files.mapIndexed { index, file ->
        ensureActive()
        val duration = if (file.isFile && file.canRead() && file.length() > 0L) voiceFileDurationMs(file) else 0L
        require(duration in 1L..Int.MAX_VALUE.toLong()) { "第 " + (index + 1) + " 条语音不可用，请检查文件" }
        duration.toInt()
    }
}

@Composable
internal fun VoiceBatch(
    state: VoiceBrowserState,
    globalSeconds: Int,
    onBack: () -> Unit,
    onSend: (Long) -> Unit,
    onMerge: (Int) -> Unit
) {
    val clips = state.selected
    val minimum = maxOf(ForwardSendPolicy.MIN_SEND_INTERVAL_MS, globalSeconds * 1000L)
    var interval by remember { mutableStateOf(minimum) }
    var gap by remember { mutableStateOf(0) }
    fun move(clip: VoiceClip, offset: Int) {
        val list = state.selected.toMutableList()
        val index = list.indexOf(clip)
        if (index < 0 || index + offset !in list.indices) return
        list.add(index + offset, list.removeAt(index))
        state.selected = list
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PanelAction("返回", onBack)
            Text("发送顺序（" + clips.size + " 条）")
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(clips, key = { _, clip -> clip.id }) { index, clip ->
                Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text((index + 1).toString() + ". " + clip.name, Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (index > 0) PanelAction("上移") { move(clip, -1) }
                    if (index < clips.lastIndex) PanelAction("下移") { move(clip, 1) }
                    if (clips.size > 1) VoiceIcon(NavIcons.Close, "移除" + clip.name) { state.select(clip) }
                }
            }
            if (clips.size > 1) {
                item {
                    val intervals = listOf(minimum, 1000L, 2000L, 3000L, 5000L, 10000L)
                        .filter { it >= minimum }.distinct()
                    PopupChoiceRow(
                        title = "逐条发送间隔",
                        summary = if (globalSeconds > 0) "全局间隔至少为 $globalSeconds 秒" else "",
                        options = intervals.map { PopupChoice(if (it < 1000) "$it 毫秒" else "${it / 1000} 秒", it.toString()) },
                        currentValue = interval.toString(), onValueChanged = { interval = it.toLong() }
                    )
                }
                item {
                    PopupChoiceRow(
                        title = "合并时插入静音",
                        summary = "",
                        options = listOf(0, 100, 250, 500, 1000, 2000).map {
                            PopupChoice(if (it == 0) "无" else "$it 毫秒", it.toString())
                        },
                        currentValue = gap.toString(), onValueChanged = { gap = it.toInt() }
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (clips.size > 1) TextButton(text = "合并试听", modifier = Modifier.weight(1f), onClick = { onMerge(gap) })
            TextButton(text = "发送 " + clips.size + " 条", enabled = clips.isNotEmpty(), modifier = Modifier.weight(1f),
                onClick = { onSend(interval) })
        }
    }
}
