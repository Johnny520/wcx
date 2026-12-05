package com.Johnny.wcx.features.items.chat

import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 拍一拍自动回复：别人拍我时自动回一句。
 *
 * 对应微X 的 `auto_respond_nudging` + `custom_nudging_msg_enable`。
 *
 * 拍一拍在微信里是一条系统消息（type = 10000），内容形如
 * `"张三" 拍了拍我`，所以监听系统消息即可，不需要 hook 原生组件。
 *
 * ## 护栏
 * 1. 默认关闭；
 * 2. 只响应「拍我」，自己拍别人不触发；
 * 3. 同一会话冷却（默认 20 秒），避免被连续拍时刷屏；
 * 4. 群聊可按需关闭（只回私聊）。
 */
@Feature(
    name = "拍一拍自动回复",
    categories = ["聊天"],
    description = "别人拍一拍你时自动回一句，可设置文案、是否在群聊生效、冷却时间"
)
object NudgeAutoReply : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "NudgeAutoReply"

    private const val KEY_TEXT = "nudge_reply_text"
    private const val KEY_GROUP = "nudge_reply_in_group"
    private const val KEY_COOLDOWN = "nudge_reply_cooldown"

    private const val DEFAULT_TEXT = "别拍啦，直接说事~"
    private const val SYSTEM_MSG_TYPE = 10000

    private var scope: CoroutineScope? = null
    private val lastReplyAt = HashMap<String, Long>()

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        synchronized(lastReplyAt) { lastReplyAt.clear() }
        WeLogger.i(TAG, "disabled")
    }

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val currentScope = scope ?: return

        val talker = values.getAsString("talker") ?: return
        if ((values.getAsInteger("isSend") ?: 0) != 0) return
        if ((values.getAsInteger("type") ?: 0) != SYSTEM_MSG_TYPE) return

        val isGroup = talker.isGroupChatWxId
        if (isGroup && !inGroupEnabled()) return

        val content = values.getAsString("content") ?: return
        if (!isNudgeToMe(content)) return

        val now = System.currentTimeMillis()
        val cooldown = cooldownSeconds() * 1000L
        synchronized(lastReplyAt) {
            val last = lastReplyAt[talker] ?: 0L
            if (now - last < cooldown) return
            lastReplyAt[talker] = now
        }

        val text = replyText()
        if (text.isBlank()) return

        // 群聊时回复到群里，私聊时回复给该联系人
        val target = if (isGroup) talker else talker
        currentScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { WeMessageApi.sendText(target, text) }
                WeLogger.i(TAG, "replied to nudge in $target")
            }.onFailure { WeLogger.e(TAG, "reply failed", it) }
        }
    }

    /**
     * 判断是不是「别人拍我」。
     *
     * 微信的系统消息有几种写法：
     * - 私聊/群聊：`"张三" 拍了拍我`
     * - 带后缀：`"张三" 拍了拍我的肩膀`
     * - 自己拍别人：`我拍了拍"李四"`（不能用 contains("拍了拍") 直接放行）
     * - 自己拍自己：`"我" 拍了拍自己`
     * - 群里别人互拍：`"张三" 拍了拍 "李四"`（不能误判）
     */
    private fun isNudgeToMe(content: String): Boolean {
        if (!content.contains("拍了拍")) return false
        if (content.contains("我拍了拍")) return false
        if (content.contains("拍了拍自己")) return false
        return content.contains("拍了拍我") || content.contains("拍了拍我的")
    }

    private fun replyText(): String =
        runCatching { WePrefs.getStringOrDef(KEY_TEXT, DEFAULT_TEXT) }.getOrDefault(DEFAULT_TEXT)

    private fun inGroupEnabled(): Boolean =
        runCatching { WePrefs.getBoolOrDef(KEY_GROUP, true) }.getOrDefault(true)

    private fun cooldownSeconds(): Int =
        runCatching { WePrefs.getIntOrDef(KEY_COOLDOWN, 20) }.getOrDefault(20)

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var textState by remember { mutableStateOf(replyText()) }
            var groupState by remember { mutableStateOf(inGroupEnabled()) }
            var cooldownState by remember { mutableStateOf(cooldownSeconds().toString()) }

            AlertDialogContent(
                title = { Text("拍一拍自动回复") },
                text = {
                    DefaultColumn(scrollable = true) {
                        OutlinedTextField(
                            value = textState,
                            onValueChange = { textState = it },
                            label = { Text("回复内容") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = cooldownState,
                            onValueChange = { cooldownState = it.filter { c -> c.isDigit() }.take(3) },
                            label = { Text("同一会话冷却（秒）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        ListItem(
                            modifier = Modifier.clickable { groupState = !groupState },
                            headlineContent = { Text("群聊内也回复") },
                            supportingContent = { Text("关闭后只回复私聊里的拍一拍") },
                            trailingContent = { Switch(checked = groupState, onCheckedChange = null) }
                        )
                    }
                },
                confirmButton = {
                    Button({
                        runCatching {
                            WePrefs.putString(KEY_TEXT, textState.ifBlank { DEFAULT_TEXT })
                            WePrefs.putInt(KEY_COOLDOWN, cooldownState.toIntOrNull()?.coerceIn(0, 600) ?: 20)
                            WePrefs.putBool(KEY_GROUP, groupState)
                            showToast(context, "已保存")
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
