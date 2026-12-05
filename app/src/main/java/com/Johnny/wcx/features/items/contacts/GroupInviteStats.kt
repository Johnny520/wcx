package com.Johnny.wcx.features.items.contacts

import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 群邀请统计：统计每个群里「谁拉了多少人」，用于运营考核。
 *
 * 对应微X 的 `FKZ_WX_ChatroomMsg` 表（USERNAME=_INVITE_COUNT_，COUNT=人数，LASTMESSAGE=最近被邀请人）。
 * 微X 把邀请关系落到 sqlite；这里用一份 JSON 落 prefs，避免额外建表。
 *
 * 数据来源：群系统消息（type=10000）里的入群事件，解析出「邀请人 + 被邀请人」。
 */
@Feature(
    name = "群邀请统计",
    categories = ["联系人与群组"],
    description = "统计每个群里谁邀请了多少人，可指定群查看排行榜，用于运营考核"
)
object GroupInviteStats : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "GroupInviteStats"

    private const val KEY_DATA = "group_invite_stats"
    private const val KEY_GROUPS = "group_invite_stats_groups"

    private const val MAX_INVITERS_PER_GROUP = 300

    override fun onEnable() {
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        WeLogger.i(TAG, "disabled")
    }

    // ==================== 记录 ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val talker = values.getAsString("talker") ?: return
        if (!talker.isGroupChatWxId) return
        if (talker !in watchedGroups()) return
        val msgType = values.getAsInteger("type") ?: return
        if (msgType != GroupSystemMsgParser.SYSTEM_MSG_TYPE) return
        if ((values.getAsInteger("isSend") ?: 0) != 0) return

        val content = values.getAsString("content") ?: return
        val event = GroupSystemMsgParser.parse(content) ?: return
        if (event.kind != GroupSystemEventKind.JOIN) return

        val inviter = event.operator?.takeIf { it.isNotBlank() } ?: return
        val count = event.targets.size.coerceAtLeast(1)
        record(talker, inviter, count)
        WeLogger.i(TAG, "invite +$count by $inviter in $talker")
    }

    private fun record(groupId: String, inviter: String, add: Int) = synchronized(this) {
        runCatching {
            val root = JSONObject(WePrefs.getStringOrDef(KEY_DATA, "{}"))
            val group = root.optJSONObject(groupId) ?: JSONObject()
            val entry = group.optJSONObject(inviter) ?: JSONObject()
            val total = entry.optInt("c", 0) + add
            entry.put("c", total)
            entry.put("t", System.currentTimeMillis())
            group.put(inviter, entry)
            if (group.length() > MAX_INVITERS_PER_GROUP) {
                // 超出上限时按时间清掉最旧的
                val keys = group.keys().asSequence()
                    .sortedBy { group.optJSONObject(it)?.optLong("t", 0) ?: 0 }
                    .toList()
                keys.take(group.length() - MAX_INVITERS_PER_GROUP).forEach { group.remove(it) }
            }
            root.put(groupId, group)
            WePrefs.putString(KEY_DATA, root.toString())
        }.onFailure { WeLogger.e(TAG, "record failed", it) }
    }

    private fun watchedGroups(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_GROUPS, emptySet()) }.getOrDefault(emptySet())

    /** 某群的邀请排行（次数降序） */
    private fun ranking(groupId: String): List<Pair<String, Int>> = runCatching {
        val root = JSONObject(WePrefs.getStringOrDef(KEY_DATA, "{}"))
        val group = root.optJSONObject(groupId) ?: return emptyList()
        group.keys().asSequence()
            .map { it to (group.optJSONObject(it)?.optInt("c", 0) ?: 0) }
            .sortedByDescending { it.second }
            .toList()
    }.getOrDefault(emptyList())

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var groupsState by remember { mutableStateOf(watchedGroups()) }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var selected by remember { mutableStateOf<String?>(null) }
            var rankingState by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
            var nameOfGroup by remember { mutableStateOf("") }
            var tops by remember { mutableStateOf<Map<String, Pair<String, Int>?>>(emptyMap()) }

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }.getOrDefault(emptyList())
                }
            }
            LaunchedEffect(groupsState, groups) {
                val snapshot = groupsState
                tops = withContext(Dispatchers.IO) {
                    snapshot.associateWith { gid -> ranking(gid).firstOrNull() }
                }
            }
            LaunchedEffect(selected) {
                val id = selected
                if (id != null) {
                    rankingState = withContext(Dispatchers.IO) { ranking(id) }
                    nameOfGroup = groups.firstOrNull { it.wxId == id }?.nickname ?: id
                }
            }

            AlertDialogContent(
                title = { Text("群邀请统计") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "选择要统计的群",
                                        contacts = groups,
                                        initialSelectedWxIds = groupsState,
                                        onDismiss = onDismiss,
                                        onConfirm = { sel ->
                                            groupsState = sel
                                            runCatching { WePrefs.putStringSet(KEY_GROUPS, sel) }
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("统计的群") },
                            supportingContent = {
                                Text(if (groupsState.isEmpty()) "未选择（不会统计）" else "${groupsState.size} 个群")
                            }
                        )

                        Text("选择群查看排行")
                        groups.filter { it.wxId in groupsState }.take(40).forEach { g ->
                            ListItem(
                                modifier = Modifier.clickable { selected = g.wxId },
                                headlineContent = { Text(g.nickname.ifBlank { g.wxId }) },
                                supportingContent = {
                                    val top = tops[g.wxId]
                                    Text(
                                        if (top == null) "暂无记录"
                                        else "第一：${top.first} ${top.second} 人"
                                    )
                                }
                            )
                        }

                        val id = selected
                        if (id != null) {
                            Text("—— $nameOfGroup 邀请排行 ——")
                            if (rankingState.isEmpty()) {
                                Text("暂无记录。开启后，群内新人进群会自动记录邀请人。")
                            } else {
                                rankingState.take(30).forEachIndexed { index, (name, count) ->
                                    ListItem(
                                        headlineContent = { Text("${index + 1}. $name") },
                                        trailingContent = { Text("$count 人") }
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button({
                        if (groupsState.isEmpty()) {
                            showToast(context, "未选择统计的群")
                        } else {
                            showToast(context, "已保存")
                        }
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = {
                    TextButton({
                        runCatching {
                            val root = JSONObject(WePrefs.getStringOrDef(KEY_DATA, "{}"))
                            val id = selected
                            if (id != null) {
                                root.remove(id)
                                WePrefs.putString(KEY_DATA, root.toString())
                                rankingState = emptyList()
                                showToast(context, "已清空该群记录")
                            } else {
                                showToast(context, "先选一个群再清空")
                            }
                        }.onFailure { WeLogger.e(TAG, "clear failed", it) }
                    }) { Text("清空记录") }
                }
            )
        }
    }
}
