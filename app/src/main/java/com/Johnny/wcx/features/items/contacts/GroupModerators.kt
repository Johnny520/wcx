package com.Johnny.wcx.features.items.contacts

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeDatabaseApi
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 群协管：给群指定「协助管理者」，协管发的群管理指令同样生效。
 *
 * 对应微X 的 `FKZ_WX_ChatroomMod` 表（TYPE = 0 为协管）与 `unify_modlist`（跨群统一名单）。
 * 微X 把协管落到 sqlite；这里用 prefs 的 JSON 存「每群名单」，另有一份「统一名单」跨群共享。
 *
 * 与「群管理命令」联动：GroupAdminCommand 收到指令时会调 [isModerator] 判断发送者权限。
 */
@Feature(
    name = "群协管",
    categories = ["联系人与群组"],
    description = "给群指定协管成员，协管在群里发管理指令（#踢/#警告/#拉黑）同样生效，可设统一名单跨群共享"
)
object GroupModerators : ClickableFeature() {

    private const val TAG = "GroupModerators"

    private const val KEY_PER_GROUP = "group_moderators_per_group"
    private const val KEY_UNIFY = "group_moderators_unify"

    // ==================== 数据 ====================

    /** 统一名单（所有群都算协管） */
    fun unifiedModerators(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_UNIFY, emptySet()) }.getOrDefault(emptySet())

    /** 某群的协管（不含统一名单） */
    fun moderatorsOf(groupId: String): Set<String> = runCatching {
        val root = JSONObject(WePrefs.getStringOrDef(KEY_PER_GROUP, "{}"))
        val arr = root.optJSONArray(groupId) ?: return emptySet()
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.toSet()
    }.getOrDefault(emptySet())

    /** 是否是协管（统一名单 ∪ 本群名单） */
    fun isModerator(groupId: String, wxId: String): Boolean {
        if (wxId.isBlank()) return false
        return wxId in unifiedModerators() || wxId in moderatorsOf(groupId)
    }

    private fun saveModerators(groupId: String, members: Set<String>) = synchronized(this) {
        runCatching {
            val root = JSONObject(WePrefs.getStringOrDef(KEY_PER_GROUP, "{}"))
            if (members.isEmpty()) {
                root.remove(groupId)
            } else {
                val arr = JSONArray()
                members.forEach { arr.put(it) }
                root.put(groupId, arr)
            }
            WePrefs.putString(KEY_PER_GROUP, root.toString())
        }.onFailure { WeLogger.e(TAG, "save failed", it) }
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var unifyState by remember { mutableStateOf(unifiedModerators()) }
            var perGroupMap by remember { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var friends by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            val scope = rememberCoroutineScope()

            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) {
                    groups = runCatching { WeDatabaseApi.getGroups() }.getOrDefault(emptyList())
                    perGroupMap = groups.associate { it.wxId to moderatorsOf(it.wxId) }
                    friends = runCatching { WeDatabaseApi.getFriends() }.getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("群协管") },
                text = {
                    DefaultColumn(scrollable = true) {
                        Text("协管可以在群里发 #踢 / #警告 / #拉黑 指令（需自己也是群主或管理员才有实际权限）。")

                        ListItem(
                            modifier = Modifier.clickable {
                                if (friends.isEmpty()) {
                                    showToast(context, "好友列表未加载完成")
                                } else {
                                    showComposeDialog(context) {
                                        ContactsSelector(
                                            title = "统一名单（所有群生效）",
                                            contacts = friends,
                                            initialSelectedWxIds = unifyState,
                                            onDismiss = onDismiss,
                                            onConfirm = { sel ->
                                                unifyState = sel
                                                runCatching { WePrefs.putStringSet(KEY_UNIFY, sel) }
                                                onDismiss()
                                            }
                                        )
                                    }
                                }
                            },
                            headlineContent = { Text("统一名单") },
                            supportingContent = {
                                Text(
                                    if (unifyState.isEmpty()) "未设置（对所有群生效）"
                                    else "${unifyState.size} 人，对所有群生效"
                                )
                            }
                        )

                        Text("按群设置")
                        groups.take(80).forEach { g ->
                            val current = perGroupMap[g.wxId].orEmpty()
                            ListItem(
                                modifier = Modifier.clickable {
                                    val gid = g.wxId
                                    scope.launch {
                                        val mem = withContext(Dispatchers.IO) {
                                            runCatching { WeDatabaseApi.getGroupMembers(gid) }
                                                .getOrDefault(emptyList())
                                        }
                                        if (mem.isEmpty()) {
                                            showToast(context, "该群成员读取失败，请重试")
                                            return@launch
                                        }
                                        showComposeDialog(context) {
                                            ContactsSelector(
                                            title = "${g.nickname.ifBlank { gid }} 的协管",
                                            contacts = mem,
                                            initialSelectedWxIds = current,
                                            onDismiss = onDismiss,
                                            onConfirm = { sel ->
                                                saveModerators(gid, sel)
                                                perGroupMap = perGroupMap + (gid to sel)
                                                onDismiss()
                                            }
                                        )
                                        }
                                    }
                                },
                                headlineContent = { Text(g.nickname.ifBlank { g.wxId }) },
                                supportingContent = {
                                    Text(if (current.isEmpty()) "未设置" else "${current.size} 名协管")
                                }
                            )
                        }
                    }
                },
                confirmButton = {
                    Button({ onDismiss() }) { Text("完成") }
                },
                dismissButton = {
                    TextButton({
                        runCatching {
                            WePrefs.putString(KEY_PER_GROUP, "{}")
                            WePrefs.putStringSet(KEY_UNIFY, emptySet())
                            perGroupMap = emptyMap()
                            unifyState = emptySet()
                            showToast(context, "已清空全部协管设置")
                        }.onFailure { WeLogger.e(TAG, "clear failed", it) }
                    }) { Text("清空") }
                }
            )
        }
    }
}
