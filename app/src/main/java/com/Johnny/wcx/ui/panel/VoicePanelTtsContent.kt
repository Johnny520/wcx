package com.Johnny.wcx.ui.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Close
import com.composables.icons.materialsymbols.outlined.Play_arrow
import com.composables.icons.materialsymbols.outlined.Send
import com.Johnny.wcx.features.items.chat.EDGE_TTS_VOICES
import com.Johnny.wcx.features.items.chat.panel.CloneVoice

internal enum class TtsMode { SYSTEM, EDGE, CLONE, ONLINE }

@Composable
internal fun TtsContent(
    mode: TtsMode,
    text: String,
    converted: Boolean,
    selectedClone: CloneVoice?,
    selectedEdgeVoice: String,
    onModeChange: (TtsMode) -> Unit,
    onTextChange: (String) -> Unit,
    onSelectEdgeVoice: (String) -> Unit,
    onChooseOrManage: () -> Unit,
    onConvert: () -> Unit,
    onPreviewConverted: () -> Unit,
    onSendConverted: () -> Unit,
    onSynthesize: () -> Unit,
    studioContent: @Composable () -> Unit,
) {
    if (mode == TtsMode.ONLINE) {
        Column(modifier = Modifier.fillMaxSize()) {
            TtsModeSelector(mode = mode, onModeChange = onModeChange)
            studioContent()
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { TtsModeSelector(mode = mode, onModeChange = onModeChange) }
        item {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                label = { Text("转换的文字") },
                supportingText = { Text("${text.codePointCount(0, text.length)}/256") },
                trailingIcon = if (text.isNotEmpty()) ({
                    IconButton(onClick = { onTextChange("") }) {
                        Icon(MaterialSymbols.Outlined.Close, "清除文字")
                    }
                }) else null,
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (mode == TtsMode.EDGE) {
            item { Text("选择音色", style = MaterialTheme.typography.titleSmall) }
            items(EDGE_TTS_VOICES) { (id, title) ->
                ListItem(
                    modifier = Modifier.clickable { onSelectEdgeVoice(id) },
                    colors = panelListItemColors(),
                    headlineContent = { Text(title) },
                    leadingContent = {
                        RadioButton(
                            selected = selectedEdgeVoice == id,
                            onClick = { onSelectEdgeVoice(id) },
                        )
                    },
                )
            }
        } else if (mode == TtsMode.CLONE) {
            item {
                Column {
                    Text("当前音色", style = MaterialTheme.typography.titleSmall)
                    Text(selectedClone?.name ?: "无", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(onClick = onChooseOrManage) { Text("选择或管理音色") }
                }
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (converted) {
                    OutlinedButton(onClick = onPreviewConverted, modifier = Modifier.weight(1f)) {
                        Icon(MaterialSymbols.Outlined.Play_arrow, null, Modifier.size(18.dp))
                        Text("预览", Modifier.padding(start = 8.dp))
                    }
                    Button(onClick = onSendConverted, modifier = Modifier.weight(1f)) {
                        Icon(MaterialSymbols.Outlined.Send, null, Modifier.size(18.dp))
                        Text("发送", Modifier.padding(start = 8.dp))
                    }
                } else {
                    OutlinedButton(onClick = onConvert, modifier = Modifier.weight(1f)) {
                        Text("转换")
                    }
                    Button(onClick = onSynthesize, modifier = Modifier.weight(1f)) {
                        Icon(MaterialSymbols.Outlined.Send, null, Modifier.size(18.dp))
                        Text("转换并发送", Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TtsModeSelector(
    mode: TtsMode,
    onModeChange: (TtsMode) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { TtsModeOption("系统 TTS", mode == TtsMode.SYSTEM) { onModeChange(TtsMode.SYSTEM) } }
        item { TtsModeOption("Edge TTS", mode == TtsMode.EDGE) { onModeChange(TtsMode.EDGE) } }
        item { TtsModeOption("克隆语音", mode == TtsMode.CLONE) { onModeChange(TtsMode.CLONE) } }
        item { TtsModeOption("文本转语音", mode == TtsMode.ONLINE) { onModeChange(TtsMode.ONLINE) } }
    }
}

@Composable
private fun TtsModeOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(onClick = onClick)) {
        RadioButton(selected, onClick)
        Text(label)
    }
}
