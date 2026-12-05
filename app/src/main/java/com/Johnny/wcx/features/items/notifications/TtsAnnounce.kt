package com.Johnny.wcx.features.items.notifications

import android.content.ContentValues
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 消息语音播报（对应微X 的 auto_tts_enable 系列）。
 *
 * 收到文本消息 → 用系统 TTS 朗读「发送者：内容」。
 * TTS 引擎不可用（部分 ROM 未装中文语音包）时静默降级，只记日志，不影响收发消息。
 */
@Feature(
    name = "消息语音播报",
    categories = ["通知"],
    description = "收到消息时朗读发送者与内容"
)
object TtsAnnounce : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "TtsAnnounce"

    private const val KEY_ENABLE = "tts_announce_enable"
    private const val KEY_GROUP = "tts_announce_group"
    private const val KEY_MIN_INTERVAL = "tts_announce_min_interval"
    private const val KEY_MAX_LENGTH = "tts_announce_max_length"

    private const val TEXT_MSG_TYPE = 1

    private var enable by prefOption(KEY_ENABLE, false)
    private var announceGroup by prefOption(KEY_GROUP, false)
    private var minInterval by prefOption(KEY_MIN_INTERVAL, 3)
    private var maxLength by prefOption(KEY_MAX_LENGTH, 60)

    private val mainHandler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private val ttsReady = AtomicBoolean(false)
    private val pending = ArrayDeque<String>()

    private var lastSpeakAt = 0L

    override fun onEnable() {
        WeDatabaseListenerApi.addListener(this)
        mainHandler.post { ensureTts() }
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        mainHandler.post {
            runCatching { tts?.stop(); tts?.shutdown() }
            tts = null
            ttsReady.set(false)
            synchronized(pending) { pending.clear() }
        }
        WeLogger.i(TAG, "disabled")
    }

    // ==================== 消息监听 ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message" || !enable) return

        val type = values.getAsInteger("type") ?: return
        if (type != TEXT_MSG_TYPE) return
        if ((values.getAsInteger("isSend") ?: 0) != 0) return

        val talker = values.getAsString("talker") ?: return
        if (talker.isBlank()) return

        val isGroup = talker.isGroupChatWxId
        if (isGroup && !announceGroup) return

        val createTime = runCatching { values.getAsLong("createTime") }.getOrNull()
        if (createTime != null && System.currentTimeMillis() / 1000 - createTime > 60) return

        val raw = values.getAsString("content") ?: return
        val body = if (isGroup) raw.substringAfter(':', raw) else raw
        val text = clean(body).take(maxLength.coerceIn(10, 200))
        if (text.isBlank()) return

        val now = System.currentTimeMillis()
        if (now - lastSpeakAt < minInterval.coerceIn(0, 60) * 1000L) return
        lastSpeakAt = now

        val speaker = runCatching { WeDatabaseApi.getDisplayName(talker) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: if (isGroup) "群消息" else talker

        val sentence = if (isGroup) "$speaker 群消息：$text" else "$speaker 说：$text"
        mainHandler.post { speak(sentence) }
    }

    private fun clean(raw: String): String =
        raw.replace(Regex("<[^>]{0,200}>"), " ")
            .replace("\n", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    // ==================== TTS ====================

    private fun ensureTts() {
        if (tts != null) return
        runCatching {
            val engine = TextToSpeech(HostInfo.application) { status ->
                ttsReady.set(status == TextToSpeech.SUCCESS)
                val t = tts
                if (status == TextToSpeech.SUCCESS && t != null) {
                    runCatching { t.language = Locale.SIMPLIFIED_CHINESE }
                    synchronized(pending) {
                        while (pending.isNotEmpty()) {
                            t.speak(pending.removeFirst(), TextToSpeech.QUEUE_ADD, null, "wcx_tts")
                        }
                    }
                    WeLogger.i(TAG, "tts ready")
                } else {
                    WeLogger.w(TAG, "tts init failed: status=$status")
                }
            }
            tts = engine
        }.onFailure {
            WeLogger.e(TAG, "create tts failed", it)
        }
    }

    private fun speak(text: String) {
        ensureTts()
        val t = tts
        if (t == null) {
            WeLogger.w(TAG, "tts unavailable")
            return
        }
        if (ttsReady.get()) {
            runCatching { t.speak(text, TextToSpeech.QUEUE_ADD, null, "wcx_tts") }
                .onFailure { WeLogger.e(TAG, "speak failed", it) }
        } else {
            synchronized(pending) {
                if (pending.size >= 8) pending.removeFirst()
                pending.addLast(text)
            }
        }
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var enableState by remember { mutableStateOf(enable) }
            var groupState by remember { mutableStateOf(announceGroup) }
            var intervalState by remember { mutableStateOf(minInterval.toString()) }
            var lengthState by remember { mutableStateOf(maxLength.toString()) }

            AlertDialogContent(
                title = { Text("消息语音播报") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable { enableState = !enableState },
                            headlineContent = { Text("播报新消息") },
                            trailingContent = { Switch(checked = enableState, onCheckedChange = null) }
                        )
                        ListItem(
                            modifier = Modifier.clickable { groupState = !groupState },
                            headlineContent = { Text("播报群消息") },
                            trailingContent = { Switch(checked = groupState, onCheckedChange = null) }
                        )
                        OutlinedTextField(
                            value = intervalState,
                            onValueChange = { v -> intervalState = v.filter { it.isDigit() }.take(2) },
                            label = { Text("最短间隔（秒）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = lengthState,
                            onValueChange = { v -> lengthState = v.filter { it.isDigit() }.take(3) },
                            label = { Text("最长朗读字数") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("依赖系统语音引擎，未安装中文语音包时不会播报")
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        runCatching {
                            enable = enableState
                            announceGroup = groupState
                            minInterval = intervalState.toIntOrNull()?.coerceIn(0, 60) ?: 3
                            maxLength = lengthState.toIntOrNull()?.coerceIn(10, 200) ?: 60
                            showToast(context, "已保存")
                            if (enableState) mainHandler.post { ensureTts() }
                        }.onFailure {
                            WeLogger.e(TAG, "save failed", it)
                            showToast(context, "保存失败：" + it.message)
                        }
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }
}
