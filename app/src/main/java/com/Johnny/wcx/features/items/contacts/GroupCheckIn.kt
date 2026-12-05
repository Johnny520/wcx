package com.Johnny.wcx.features.items.contacts

import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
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
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 群签到：群成员发送关键词即可打卡，每月计次。
 *
 * 对应微X 的 ChatroomCheckIn 表能力。数据按月保存在本地，跨月自动归零。
 */
@Feature(
    name = "群签到",
    categories = ["联系人与群组"],
    description = "群成员发送关键词打卡，自动回复本月签到次数"
)
object GroupCheckIn : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "GroupCheckIn"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true

    private const val KEY_GROUPS = "group_checkin_groups"
    private const val KEY_WORDS = "group_checkin_words"
    private const val KEY_REPLY = "group_checkin_reply"
    private const val KEY_DATA = "group_checkin_data"

    private const val TEXT_MSG_TYPE = 1
    private const val DEFAULT_WORDS = "签到"
    private const val DEFAULT_REPLY = "签到成功，本月第 %count% 次"

    private var scope: CoroutineScope? = null

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        WeLogger.i(TAG, "disabled")
    }

    // ==================== 消息监听 ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val currentScope = scope ?: return

        val talker = values.getAsString("talker") ?: return
        if (!talker.isGroupChatWxId) return
        if (talker !in enabledGroups()) return
        if ((values.getAsInteger("isSend") ?: 0) != 0) return
        if ((values.getAsInteger("type") ?: 0) != TEXT_MSG_TYPE) return

        val raw = values.getAsString("content") ?: return
        val sender = raw.substringBefore(':', "").trim()
        if (sender.isEmpty() || sender.length > 64) return
        val body = raw.substringAfter(':', raw).trim()
        if (body.isEmpty() || body.length > 32) return

        val words = parseWords()
        if (words.isEmpty() || body !in words) return

        val createTime = runCatching { values.getAsLong("createTime") }.getOrNull()
        if (createTime != null && System.currentTimeMillis() / 1000 - createTime > 120) return

        currentScope.launch {
            runCatching {
                val count = bump(talker, sender)
                val template = replyTemplate()
                val reply = template.replace("%count%", count.toString())
                    .replace("%name%", sender)
                if (reply.isNotBlank()) {
                    withContext(Dispatchers.IO) { WeMessageApi.sendText(talker, reply) }
                }
                WeLogger.i(TAG, "checkin $sender in $talker -> $count")
            }.onFailure { WeLogger.e(TAG, "checkin failed", it) }
        }
    }

    private fun monthKey(): String =
        SimpleDateFormat("yyyyMM", Locale.getDefault()).format(Date())

    private fun bump(groupId: String, wxId: String): Int = synchronized(this) {
        val month = monthKey()
        val root = runCatching { JSONObject(WePrefs.getStringOrDef(KEY_DATA, "{}")) }
            .getOrDefault(JSONObject())
        // 清理其他月份的数据，避免无限增长
        val keys = root.keys().asSequence().toList()
        keys.forEach { k ->
            if (!k.endsWith("|$month")) root.remove(k)
        }
        val key = "$groupId|$wxId|$month"
        val count = root.optInt(key, 0) + 1
        root.put(key, count)
        WePrefs.putString(KEY_DATA, root.toString())
        count
    }

    private fun enabledGroups(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_GROUPS, emptySet()) }.getOrDefault(emptySet())

    private fun parseWords(): Set<String> =
        runCatching { WePrefs.getStringOrDef(KEY_WORDS, DEFAULT_WORDS) }.getOrDefault(DEFAULT_WORDS)
            .split(',', '，', ';', '；', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 16 }
            .toSet()

    private fun replyTemplate(): String =
        runCatching { WePrefs.getStringOrDef(KEY_REPLY, DEFAULT_REPLY) }.getOrDefault(DEFAULT_REPLY)

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var wordsState by remember {
                mutableStateOf(runCatching { WePrefs.getStringOrDef(KEY_WORDS, DEFAULT_WORDS) }.getOrDefault(DEFAULT_WORDS))
            }
            var replyState by remember {
                mutableStateOf(runCatching { WePrefs.getStringOrDef(KEY_REPLY, DEFAULT_REPLY) }.getOrDefault(DEFAULT_REPLY))
            }
            var groupsState by remember {
                mutableStateOf(runCatching { WePrefs.getStringSetOrDef(KEY_GROUPS, emptySet()) }.getOrDefault(emptySet()))
            }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }
                        .onFailure { WeLogger.e(TAG, "load groups failed", it) }
                        .getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("群签到") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "选择生效的群聊",
                                        contacts = groups,
                                        initialSelectedWxIds = groupsState,
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            groupsState = selected
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("生效群聊") },
                            supportingContent = {
                                Text(if (groupsState.isEmpty()) "未选择" else "${groupsState.size} 个群")
                            }
                        )
                        OutlinedTextField(
                            value = wordsState,
                            onValueChange = { wordsState = it },
                            label = { Text("签到词（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = replyState,
                            onValueChange = { replyState = it },
                            label = { Text("回复文案") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("%count% 本月次数 · %name% 签到人")
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        runCatching {
                            WePrefs.putStringSet(KEY_GROUPS, groupsState)
                            WePrefs.putString(KEY_WORDS, wordsState.trim().ifBlank { DEFAULT_WORDS })
                            WePrefs.putString(KEY_REPLY, replyState.trim().ifBlank { DEFAULT_REPLY })
                            showToast(
                                context,
                                if (groupsState.isEmpty()) "未选择生效群，不会响应" else "已保存"
                            )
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
