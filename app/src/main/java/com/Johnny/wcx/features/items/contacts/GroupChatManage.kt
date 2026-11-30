package com.Johnny.wcx.features.items.contacts

import android.app.Activity
import android.content.Context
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
import androidx.activity.ComponentActivity
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.ui.WeContactPrefsScreenApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import h.Hchat.hooks.items.groupleave.GroupLeaveMonitorSettings
import h.Hchat.preferences.HchatStorage

/**
 * 群聊管理：注入到「群设置」页的一个入口。
 *
 * 目前包含：本群的进退群提醒（复用 Hchat 的进退群监控，按群开关 + 文案）。
 */
@Feature(
    name = "群聊管理",
    categories = ["联系人与群组"],
    description = "群设置页里的管理入口"
)
object GroupChatManage : ClickableFeature(), WeContactPrefsScreenApi.IContactInfoProvider {

    private const val TAG = "GroupChatManage"
    private const val PREF_KEY = "wcx_group_chat_manage"

    override fun onEnable() {
        WeContactPrefsScreenApi.addProvider(this)
    }

    override fun onDisable() {
        WeContactPrefsScreenApi.removeProvider(this)
    }

    override fun onClick(context: ComponentActivity) {
        // 功能列表里点进来没有群上下文，给个提示即可
        showToast("在群聊的「聊天信息」页里使用")
    }

    // ── 群设置页注入 ──────────────────────────────────────────────────────────

    override fun getContactInfoItem(activity: Activity): List<WeContactPrefsScreenApi.PreferenceItem> {
        val groupId = resolveGroupId(activity) ?: return emptyList()
        return listOf(
            WeContactPrefsScreenApi.PreferenceItem(
                key = PREF_KEY,
                title = "群聊管理",
                summary = groupName(groupId),
                position = WeContactPrefsScreenApi.POSITION_TOP_OF_INJECTED
            )
        )
    }

    override fun onItemClick(activity: Activity, key: String): Boolean {
        if (key != PREF_KEY) return false
        val groupId = resolveGroupId(activity) ?: return false
        showManageDialog(activity, groupId)
        return true
    }

    private fun resolveGroupId(activity: Activity): String? {
        if (!activity.javaClass.name.contains("ChatroomInfoUI")) return null
        val intent = runCatching { activity.intent }.getOrNull() ?: return null
        for (k in GROUP_ID_KEYS) {
            val v = runCatching { intent.getStringExtra(k) }.getOrNull()
            if (!v.isNullOrBlank() && v.endsWith("@chatroom")) return v
        }
        return null
    }

    private fun groupName(groupId: String): String =
        runCatching { WeDatabaseApi.getDisplayName(groupId) }.getOrDefault("").ifBlank { groupId }

    // ── 设置页 ────────────────────────────────────────────────────────────────

    private fun showManageDialog(activity: Activity, groupId: String) {
        showComposeDialog(activity) {
            var remindOn by remember { mutableStateOf(isRemindOn(activity, groupId)) }
            var joinText by remember { mutableStateOf(joinTemplate(activity)) }
            var leaveText by remember { mutableStateOf(leaveTemplate(activity)) }

            AlertDialogContent(
                title = { Text("群聊管理") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            headlineContent = { Text(groupName(groupId)) }
                        )
                        ListItem(
                            modifier = Modifier.clickable { remindOn = !remindOn },
                            trailingContent = { Switch(checked = remindOn, onCheckedChange = null) },
                            headlineContent = { Text("进退群提醒") }
                        )
                        if (remindOn) {
                            OutlinedTextField(
                                value = joinText,
                                onValueChange = { joinText = it },
                                label = { Text("进群") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = leaveText,
                                onValueChange = { leaveText = it },
                                label = { Text("退群") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("变量：%userName% 昵称、%userWxid% 微信号、%time% 时间")
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        save(
                            activity,
                            groupId,
                            remindOn,
                            joinText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_JOIN_TEXT },
                            leaveText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_LEFT_TEXT }
                        )
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton({ onDismiss() }) { Text("取消") } }
            )
        }
    }

    // ── Hchat 进退群监控配置（按群） ──────────────────────────────────────────

    private fun prefs(context: Context) =
        HchatStorage.preferences(context, GroupLeaveMonitorSettings.PREFS_NAME)

    private fun listenSet(context: Context): MutableSet<String> =
        prefs(context).getString(GroupLeaveMonitorSettings.KEY_LISTEN_GROUPS, "")
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()

    private fun isRemindOn(context: Context, groupId: String): Boolean =
        runCatching {
            groupId in listenSet(context) &&
                prefs(context).getBoolean(GroupLeaveMonitorSettings.KEY_REPLY_ENABLE, false)
        }.getOrDefault(false)

    private fun joinTemplate(context: Context): String =
        runCatching {
            prefs(context).getString(GroupLeaveMonitorSettings.KEY_JOIN_TEXT, null)
                ?: GroupLeaveMonitorSettings.DEFAULT_JOIN_TEXT
        }.getOrDefault(GroupLeaveMonitorSettings.DEFAULT_JOIN_TEXT)

    private fun leaveTemplate(context: Context): String =
        runCatching {
            prefs(context).getString(GroupLeaveMonitorSettings.KEY_LEFT_TEXT, null)
                ?: GroupLeaveMonitorSettings.DEFAULT_LEFT_TEXT
        }.getOrDefault(GroupLeaveMonitorSettings.DEFAULT_LEFT_TEXT)

    private fun save(
        context: Context,
        groupId: String,
        remindOn: Boolean,
        joinText: String,
        leaveText: String
    ) {
        runCatching {
            val set = listenSet(context)
            val editor = prefs(context).edit()
            if (remindOn) {
                set.add(groupId)
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_REPLY_ENABLE, true)
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_JOIN_REPLY_ENABLE, true)
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_LEFT_REPLY_ENABLE, true)
            } else {
                set.remove(groupId)
            }
            editor.putString(GroupLeaveMonitorSettings.KEY_LISTEN_GROUPS, set.joinToString(","))
            editor.putString(GroupLeaveMonitorSettings.KEY_JOIN_TEXT, joinText)
            editor.putString(GroupLeaveMonitorSettings.KEY_LEFT_TEXT, leaveText)
            editor.apply()
            showToast(if (remindOn) "本群提醒已开启" else "本群提醒已关闭")
        }.onFailure {
            WeLogger.e(TAG, "保存群聊管理配置失败", it)
            showToast("保存失败")
        }
    }

    private val GROUP_ID_KEYS = listOf(
        "Chat_User",
        "RoomInfo_Username",
        "chatroom_name",
        "ChatroomName",
    )
}
