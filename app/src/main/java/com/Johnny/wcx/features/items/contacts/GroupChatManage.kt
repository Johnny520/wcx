package com.Johnny.wcx.features.items.contacts

import android.app.Activity
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.ui.WeContactPrefsScreenApi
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
import h.Hchat.hooks.items.groupleave.GroupLeaveMonitorSettings
import h.Hchat.preferences.HchatStorage

/**
 * 群聊管理：注入到「群设置」页的入口；功能列表里点开是全部群的总览。
 *
 * 页面结构对齐微X：每个群一份配置，配置项全部落到已有实现上
 * - 提醒：进退群提醒、进群文案、退群文案、显示邀请人、延迟 → Hchat 进退群监控
 * - 管理：关键词踢人、关键词、踢出后提示 → KeywordKickMember
 */
@Feature(
    name = "群聊管理",
    categories = ["联系人与群组"],
    description = "群设置页里的管理入口"
)
object GroupChatManage : ClickableFeature(), WeContactPrefsScreenApi.IContactInfoProvider {

    private const val TAG = "GroupChatManage"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true
    private const val PREF_KEY = "wcx_group_chat_manage"

    // KeywordKickMember 的存储键
    private const val GK_KEYWORDS = "group_kick_keywords"
    private const val GK_GROUPS = "group_kick_groups"
    private const val GK_NOTIFY = "group_kick_notify"

    // 其他群管理功能的按群开关
    private const val KEY_AUTOKICK = "group_autokick_groups"
    private const val KEY_ADKICK = "group_ad_kick_groups"
    private const val KEY_CHECKIN = "group_checkin_groups"

    override fun onEnable() {
        WeContactPrefsScreenApi.addProvider(this)
    }

    override fun onDisable() {
        WeContactPrefsScreenApi.removeProvider(this)
    }

    override fun onClick(context: ComponentActivity) {
        showOverviewDialog(context)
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

    // ── 总览：功能列表入口 ────────────────────────────────────────────────────

    private fun showOverviewDialog(activity: Activity) {
        showComposeDialog(activity) {
            // 群名要查库，只算一次；重组时直接用缓存，避免每帧查 DB 卡顿
            var groups by remember {
                mutableStateOf(listenSet(activity).map { it to groupName(it) })
            }

            AlertDialogContent(
                title = { Text("群聊管理") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(headlineContent = { Text("已开启进退群提醒的群") })
                        if (groups.isEmpty()) {
                            ListItem(headlineContent = { Text("暂无") })
                        } else {
                            groups.forEach { (g, name) ->
                                ListItem(
                                    modifier = Modifier.clickable {
                                        val set = listenSet(activity)
                                        set.remove(g)
                                        writeListenGroups(activity, set)
                                        groups = groups.filterNot { it.first == g }
                                        showToast("已移出" + name)
                                    },
                                    headlineContent = { Text(name) },
                                    supportingContent = { Text("点击移出") }
                                )
                            }
                        }
                        ListItem(headlineContent = { Text("单个群的配置在「群设置 - 群聊管理」里") })
                    }
                },
                confirmButton = { Button({ onDismiss() }) { Text("关闭") } }
            )
        }
    }

    // ── 单群设置页 ────────────────────────────────────────────────────────────

    private fun showManageDialog(activity: Activity, groupId: String) {
        showComposeDialog(activity) {
            var remindOn by remember { mutableStateOf(isRemindOn(activity, groupId)) }
            var joinText by remember { mutableStateOf(joinTemplate(activity)) }
            var leaveText by remember { mutableStateOf(leaveTemplate(activity)) }
            var inviteDetail by remember { mutableStateOf(inviteDetailOn(activity)) }
            var delayText by remember { mutableStateOf(delaySeconds(activity).toString()) }
            var kickOn by remember { mutableStateOf(isKickOn(activity, groupId)) }
            var kickWords by remember { mutableStateOf(kickKeywords(activity)) }
            var kickNotify by remember { mutableStateOf(kickNotifyOn(activity)) }
            var autoKickOn by remember { mutableStateOf(isInSet(KEY_AUTOKICK, groupId)) }
            var adKickOn by remember { mutableStateOf(isInSet(KEY_ADKICK, groupId)) }
            var checkInOn by remember { mutableStateOf(isInSet(KEY_CHECKIN, groupId)) }
            val displayName = remember(groupId) { groupName(groupId) }

            AlertDialogContent(
                title = { Text("群聊管理") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(headlineContent = {
                            Text(displayName, fontWeight = FontWeight.Bold)
                        })

                        SectionTitle("提醒")
                        SwitchRow("进退群提醒", remindOn) { remindOn = it }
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
                            Text("%userName% 昵称 · %userWxid% 微信号 · %time% 时间")
                            SwitchRow("显示邀请人", inviteDetail) { inviteDetail = it }
                            OutlinedTextField(
                                value = delayText,
                                onValueChange = { v -> delayText = v.filter { it.isDigit() }.take(3) },
                                label = { Text("延迟（秒）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        SectionTitle("管理")
                        SwitchRow("关键词踢人", kickOn) { kickOn = it }
                        if (kickOn) {
                            OutlinedTextField(
                                value = kickWords,
                                onValueChange = { kickWords = it },
                                label = { Text("关键词（逗号分隔）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            SwitchRow("踢出后提示", kickNotify) { kickNotify = it }
                        }

                        SectionTitle("自动管理")
                        SwitchRow("进群自动移出", autoKickOn) { autoKickOn = it }
                        SwitchRow("群广告清理", adKickOn) { adKickOn = it }
                        SwitchRow("群签到", checkInOn) { checkInOn = it }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        saveAll(
                            activity, groupId,
                            remindOn, joinText, leaveText, inviteDetail, delayText,
                            kickOn, kickWords, kickNotify
                        )
                        toggleSet(KEY_AUTOKICK, groupId, autoKickOn)
                        toggleSet(KEY_ADKICK, groupId, adKickOn)
                        toggleSet(KEY_CHECKIN, groupId, checkInOn)
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton({ onDismiss() }) { Text("取消") } }
            )
        }
    }

    @Composable
    private fun SectionTitle(text: String) {
        Text(
            text = text,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, top = 12.dp, bottom = 4.dp),
            fontWeight = FontWeight.Medium
        )
    }

    @Composable
    private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        ListItem(
            modifier = Modifier.clickable { onChange(!checked) },
            headlineContent = { Text(title) },
            trailingContent = { Switch(checked = checked, onCheckedChange = null) }
        )
    }

    // ── 进退群监控配置（按群） ────────────────────────────────────────────────

    private fun prefs(context: Context) =
        HchatStorage.preferences(context, GroupLeaveMonitorSettings.PREFS_NAME)

    private fun listenSet(context: Context): MutableSet<String> =
        prefs(context).getString(GroupLeaveMonitorSettings.KEY_LISTEN_GROUPS, "")
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()

    private fun writeListenGroups(context: Context, set: Set<String>) {
        runCatching {
            prefs(context).edit()
                .putString(GroupLeaveMonitorSettings.KEY_LISTEN_GROUPS, set.joinToString(","))
                .apply()
        }.onFailure { WeLogger.e(TAG, "写入监听群失败", it) }
    }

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

    private fun inviteDetailOn(context: Context): Boolean =
        runCatching {
            prefs(context).getBoolean(
                GroupLeaveMonitorSettings.KEY_INVITE_DETAIL_ENABLE,
                GroupLeaveMonitorSettings.DEFAULT_INVITE_DETAIL_ENABLE
            )
        }.getOrDefault(false)

    private fun delaySeconds(context: Context): Int =
        runCatching {
            prefs(context).getInt(
                GroupLeaveMonitorSettings.KEY_DELAY_SECONDS,
                GroupLeaveMonitorSettings.DEFAULT_DELAY_SECONDS
            )
        }.getOrDefault(0)

    // ── 关键词踢人（按群） ────────────────────────────────────────────────────

    private fun isInSet(key: String, groupId: String): Boolean =
        runCatching { groupId in WePrefs.getStringSetOrDef(key, emptySet()) }.getOrDefault(false)

    private fun toggleSet(key: String, groupId: String, on: Boolean) {
        runCatching {
            val set = WePrefs.getStringSetOrDef(key, emptySet()).toMutableSet()
            if (on) set.add(groupId) else set.remove(groupId)
            WePrefs.putStringSet(key, set)
        }.onFailure { WeLogger.e(TAG, "toggle $key failed", it) }
    }

    private fun isKickOn(context: Context, groupId: String): Boolean =
        runCatching { groupId in WePrefs.getStringSetOrDef(GK_GROUPS, emptySet()) }.getOrDefault(false)

    private fun kickKeywords(context: Context): String =
        runCatching { WePrefs.getStringOrDef(GK_KEYWORDS, "") }.getOrDefault("")

    private fun kickNotifyOn(context: Context): Boolean =
        runCatching { WePrefs.getBoolOrDef(GK_NOTIFY, true) }.getOrDefault(true)

    // ── 保存 ──────────────────────────────────────────────────────────────────

    private fun saveAll(
        context: Context,
        groupId: String,
        remindOn: Boolean,
        joinText: String,
        leaveText: String,
        inviteDetail: Boolean,
        delayText: String,
        kickOn: Boolean,
        kickWords: String,
        kickNotify: Boolean
    ) {
        runCatching {
            val set = listenSet(context)
            if (remindOn) set.add(groupId) else set.remove(groupId)

            val editor = prefs(context).edit()
            editor.putString(GroupLeaveMonitorSettings.KEY_LISTEN_GROUPS, set.joinToString(","))
            if (remindOn) {
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_REPLY_ENABLE, true)
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_JOIN_REPLY_ENABLE, true)
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_LEFT_REPLY_ENABLE, true)
            }
            editor.putString(
                GroupLeaveMonitorSettings.KEY_JOIN_TEXT,
                joinText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_JOIN_TEXT }
            )
            editor.putString(
                GroupLeaveMonitorSettings.KEY_LEFT_TEXT,
                leaveText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_LEFT_TEXT }
            )
            editor.putBoolean(GroupLeaveMonitorSettings.KEY_INVITE_DETAIL_ENABLE, inviteDetail)
            editor.putInt(
                GroupLeaveMonitorSettings.KEY_DELAY_SECONDS,
                (delayText.toIntOrNull() ?: 0).coerceIn(0, 600)
            )
            editor.apply()

            val kickGroups = WePrefs.getStringSetOrDef(GK_GROUPS, emptySet()).toMutableSet()
            if (kickOn) kickGroups.add(groupId) else kickGroups.remove(groupId)
            WePrefs.putStringSet(GK_GROUPS, kickGroups)
            WePrefs.putString(GK_KEYWORDS, kickWords.trim())
            WePrefs.putBool(GK_NOTIFY, kickNotify)

            showToast("已保存")
            WeLogger.i(TAG, "saved group=$groupId remind=$remindOn kick=$kickOn")
        }.onFailure {
            WeLogger.e(TAG, "保存群聊管理配置失败", it)
            showToast("保存失败：" + it.message)
        }
    }

    private val GROUP_ID_KEYS = listOf(
        "Chat_User",
        "RoomInfo_Username",
        "RoomInfo_UserName",
        "chatroom_name",
        "ChatroomName",
        "Chatroom_Username",
        "Room_Username",
    )
}
