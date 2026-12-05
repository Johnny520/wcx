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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.api.ui.WeContactPrefsScreenApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.items.chat.GroupMemberBlock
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
import h.Hchat.hooks.items.groupleave.GroupLeaveMonitorSettings
import h.Hchat.preferences.HchatStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 群聊管理。
 *
 * - 功能列表 → 总配置页：批量应用到全部群，并维护全群共用的文案与参数；
 * - 群设置页 → 单个群的开关配置。
 *
 * 实际行为分别由「进退群监控」「关键词踢人」（KeywordKickMember）、
 * 「进群自动移出」（GroupAutoKick）、「群广告清理」（GroupAdKick）、
 * 「群签到」（GroupCheckIn）执行，本类只做集中配置与批量下发。
 */
@Feature(
    name = "群聊管理",
    categories = ["联系人与群组"],
    description = "群配置中心：进退群提醒、关键词踢人、进群自动移出、群广告清理、群签到，可一键应用到所有群"
)
object GroupChatManage : ClickableFeature(), WeContactPrefsScreenApi.IContactInfoProvider {

    private const val TAG = "GroupChatManage"

    /** 纯配置类功能，默认开启。 */
    override val defaultEnabled: Boolean = true

    private const val PREF_KEY = "wcx_group_chat_manage"

    // KeywordKickMember
    private const val GK_KEYWORDS = "group_kick_keywords"
    private const val GK_GROUPS = "group_kick_groups"

    // 其余按群开关
    private const val KEY_AUTOKICK = "group_autokick_groups"
    private const val KEY_ADKICK = "group_ad_kick_groups"
    private const val KEY_CHECKIN = "group_checkin_groups"

    // 各功能参数（全群共用）
    private const val KEY_AUTOKICK_WORDS = "group_autokick_keywords"
    private const val KEY_ADKICK_WARN_LIMIT = "group_ad_kick_warn_limit"
    private const val KEY_ADKICK_WARN_TEXT = "group_ad_kick_warn_text"
    private const val KEY_CHECKIN_WORDS = "group_checkin_words"
    private const val KEY_CHECKIN_REPLY = "group_checkin_reply"

    override fun onEnable() {
        WeContactPrefsScreenApi.addProvider(this)
    }

    override fun onDisable() {
        WeContactPrefsScreenApi.removeProvider(this)
    }

    // ==================== 群设置页注入 ====================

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
        showGroupDialog(activity, groupId)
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

    // ==================== 总配置页 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            val closeRoot: () -> Unit = onDismiss
            var allGroups by remember { mutableStateOf<List<String>>(emptyList()) }
            var noticeOn by remember { mutableStateOf(noticeEnabled(context)) }
            var kickOnState by remember { mutableStateOf(KeywordKickMember.isEnabled) }
            var autoKickOnState by remember { mutableStateOf(GroupAutoKick.isEnabled) }
            var adKickOnState by remember { mutableStateOf(GroupAdKick.isEnabled) }
            var checkInOnState by remember { mutableStateOf(GroupCheckIn.isEnabled) }
            var cmdOnState by remember { mutableStateOf(GroupAdminCommand.isEnabled) }
            var reminderGroups by remember { mutableStateOf(noticeGroups(context)) }
            var kickGroups by remember { mutableStateOf(kickSet()) }
            var autoKickGroups by remember { mutableStateOf(autoKickSet()) }
            var adKickGroups by remember { mutableStateOf(adKickSet()) }
            var checkInGroups by remember { mutableStateOf(checkInSet()) }

            var joinText by remember { mutableStateOf(htext(context, GroupLeaveMonitorSettings.KEY_INVITE_NOTICE_TEXT, GroupLeaveMonitorSettings.DEFAULT_INVITE_NOTICE_TEXT)) }
            var leaveText by remember { mutableStateOf(htext(context, GroupLeaveMonitorSettings.KEY_LEAVE_NOTICE_TEXT, GroupLeaveMonitorSettings.DEFAULT_LEAVE_NOTICE_TEXT)) }
            var inviteDetail by remember { mutableStateOf(hbool(context, GroupLeaveMonitorSettings.KEY_INVITE_DETAIL_ENABLE, false)) }
            var delayText by remember { mutableStateOf(hint(context, GroupLeaveMonitorSettings.KEY_DELAY_SECONDS, 0).toString()) }
            var kickWords by remember { mutableStateOf(pref(GK_KEYWORDS, "")) }
            var autoKickWords by remember { mutableStateOf(pref(KEY_AUTOKICK_WORDS, "")) }
            var adWarnLimit by remember { mutableStateOf(prefInt(KEY_ADKICK_WARN_LIMIT, 3).toString()) }
            var adWarnText by remember { mutableStateOf(pref(KEY_ADKICK_WARN_TEXT, "")) }
            var checkInWords by remember { mutableStateOf(pref(KEY_CHECKIN_WORDS, "签到")) }
            var checkInReply by remember { mutableStateOf(pref(KEY_CHECKIN_REPLY, "签到成功，本月第 %count% 次")) }

            LaunchedEffect(Unit) {
                allGroups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups().map { it.wxId } }.getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("群聊管理") },
                text = {
                    DefaultColumn(scrollable = true) {
                        Text(
                            "共 ${allGroups.size} 个群 · 提醒 ${if (noticeOn) "全部" else "${reminderGroups.size} 个"} · 踢人 ${kickGroups.size} · 自动移出 ${autoKickGroups.size} · 广告清理 ${adKickGroups.size} · 签到 ${checkInGroups.size}",
                            modifier = Modifier.padding(vertical = 4.dp)
                        )

                        SectionTitle("功能开关（没开的功能，勾了群也不会生效；点一下可直接开启）")
                        FeatureStateRow("进退群提醒", noticeOn) {
                            enableNoticeAll(context)
                            noticeOn = true
                            reminderGroups = allGroups.toSet()
                        }
                        FeatureStateRow("关键词踢人", kickOnState) {
                            runCatching { KeywordKickMember.applyToggle(true) }.onFailure {
                                WeLogger.e(TAG, "enable KeywordKickMember failed", it)
                            }
                            kickOnState = KeywordKickMember.isEnabled
                        }
                        FeatureStateRow("进群自动移出", autoKickOnState) {
                            runCatching { GroupAutoKick.applyToggle(true) }.onFailure {
                                WeLogger.e(TAG, "enable GroupAutoKick failed", it)
                            }
                            autoKickOnState = GroupAutoKick.isEnabled
                        }
                        FeatureStateRow(
                            "群广告清理",
                            adKickOnState,
                            if (adKickOnState && !GroupMemberBlock.isEnabled) {
                                "依赖「群内屏蔽指定成员」未开启，本地屏蔽不生效"
                            } else null
                        ) {
                            runCatching { GroupAdKick.applyToggle(true) }.onFailure {
                                WeLogger.e(TAG, "enable GroupAdKick failed", it)
                            }
                            adKickOnState = GroupAdKick.isEnabled
                        }
                        FeatureStateRow("群签到", checkInOnState) {
                            runCatching { GroupCheckIn.applyToggle(true) }.onFailure {
                                WeLogger.e(TAG, "enable GroupCheckIn failed", it)
                            }
                            checkInOnState = GroupCheckIn.isEnabled
                        }
                        FeatureStateRow("群管理命令", cmdOnState) {
                            runCatching { GroupAdminCommand.applyToggle(true) }.onFailure {
                                WeLogger.e(TAG, "enable GroupAdminCommand failed", it)
                            }
                            cmdOnState = GroupAdminCommand.isEnabled
                        }

                        ActionRow("配置体检（检查勾了群却没生效的情况）") { showConfigCheckDialog(context) }
                        ActionRow("查看处理记录") { showActionLogDialog(context) }

                        SectionTitle("批量应用到所有群")
                        ActionRow("进退群提醒：全部开启") {
                            enableNoticeAll(context)
                            noticeOn = true
                            reminderGroups = allGroups.toSet()
                            showToast(context, "已对所有群开启提醒")
                        }
                        ActionRow("关键词踢人：全部开启") {
                            kickGroups = allGroups.toSet()
                            WePrefs.putStringSet(GK_GROUPS, allGroups.toSet())
                            showToast(context, "已对 ${allGroups.size} 个群开启")
                        }
                        ActionRow("进群自动移出：全部开启") {
                            autoKickGroups = allGroups.toSet()
                            WePrefs.putStringSet(KEY_AUTOKICK, allGroups.toSet())
                            showToast(context, "已对 ${allGroups.size} 个群开启")
                        }
                        ActionRow("群广告清理：全部开启") {
                            adKickGroups = allGroups.toSet()
                            WePrefs.putStringSet(KEY_ADKICK, allGroups.toSet())
                            showToast(context, "已对 ${allGroups.size} 个群开启")
                        }
                        ActionRow("群签到：全部开启") {
                            checkInGroups = allGroups.toSet()
                            WePrefs.putStringSet(KEY_CHECKIN, allGroups.toSet())
                            showToast(context, "已对 ${allGroups.size} 个群开启")
                        }
                        ActionRow("全部关闭") {
                            disableNoticeAll(context)
                            noticeOn = false
                            reminderGroups = emptySet()
                            kickGroups = emptySet()
                            WePrefs.putStringSet(GK_GROUPS, emptySet())
                            autoKickGroups = emptySet()
                            WePrefs.putStringSet(KEY_AUTOKICK, emptySet())
                            adKickGroups = emptySet()
                            WePrefs.putStringSet(KEY_ADKICK, emptySet())
                            checkInGroups = emptySet()
                            WePrefs.putStringSet(KEY_CHECKIN, emptySet())
                            showToast(context, "已清空所有群的自动管理")
                        }

                        SectionTitle("提醒文案（全群共用）")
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
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        SectionTitle("关键词踢人（全群共用）")
                        OutlinedTextField(
                            value = kickWords,
                            onValueChange = { kickWords = it },
                            label = { Text("关键词（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        SectionTitle("进群自动移出（全群共用）")
                        OutlinedTextField(
                            value = autoKickWords,
                            onValueChange = { autoKickWords = it },
                            label = { Text("昵称关键词（逗号分隔，留空不执行）") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        SectionTitle("群广告清理（全群共用）")
                        OutlinedTextField(
                            value = adWarnLimit,
                            onValueChange = { v -> adWarnLimit = v.filter { it.isDigit() }.take(2) },
                            label = { Text("警告次数（0 为直接处理）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = adWarnText,
                            onValueChange = { adWarnText = it },
                            label = { Text("警告文案") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("%name% 昵称 · %kind% 类型 · %count% 次数 · %limit% 上限")

                        SectionTitle("群签到（全群共用）")
                        OutlinedTextField(
                            value = checkInWords,
                            onValueChange = { checkInWords = it },
                            label = { Text("签到词（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = checkInReply,
                            onValueChange = { checkInReply = it },
                            label = { Text("回复文案") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        SectionTitle("单个群")
                        ActionRow("选择一个群单独配置") {
                            onDismiss()
                            pickGroupThen(context) { gid ->
                                // 先关掉总览再打开单群页，避免「弹窗套弹窗」，返回时只需按一次
                                runCatching { closeRoot() }
                                runCatching {
                                    context.window?.decorView?.postDelayed({
                                        showGroupDialog(context, gid) { onClick(context) }
                                    }, 150L)
                                }.onFailure {
                                    showGroupDialog(context, gid) { onClick(context) }
                                }
                            }
                        }
                        ListItem(
                            headlineContent = { Text("也可以在「群设置 - 群聊管理」里配置") }
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        saveGlobal(
                            context,
                            joinText, leaveText, inviteDetail, delayText,
                            kickWords, autoKickWords, adWarnLimit, adWarnText,
                            checkInWords, checkInReply
                        )
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }

    /** 选一个群，选中后回调。 */
    private fun pickGroupThen(context: Context, onPicked: (String) -> Unit) {
        showComposeDialog(context) {
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }.getOrDefault(emptyList())
                }
            }

            ContactsSelector(
                title = "选择要单独配置的群",
                contacts = groups,
                initialSelectedWxIds = emptySet(),
                onDismiss = onDismiss,
                onConfirm = { selected ->
                    val gid = selected.firstOrNull()
                    onDismiss()
                    if (gid != null) onPicked(gid)
                }
            )
        }
    }

    // ==================== 单群配置页 ====================

    private fun showGroupDialog(ctx: Context, groupId: String, onBack: (() -> Unit)? = null) {
        showComposeDialog(ctx) {
            var remindOn by remember { mutableStateOf(groupInNotice(ctx, groupId)) }
            var kickOn by remember { mutableStateOf(groupId in kickSet()) }
            var autoKickOn by remember { mutableStateOf(groupId in autoKickSet()) }
            var adKickOn by remember { mutableStateOf(groupId in adKickSet()) }
            var checkInOn by remember { mutableStateOf(groupId in checkInSet()) }

            var joinText by remember { mutableStateOf(htext(ctx, GroupLeaveMonitorSettings.KEY_INVITE_NOTICE_TEXT, GroupLeaveMonitorSettings.DEFAULT_INVITE_NOTICE_TEXT)) }
            var leaveText by remember { mutableStateOf(htext(ctx, GroupLeaveMonitorSettings.KEY_LEAVE_NOTICE_TEXT, GroupLeaveMonitorSettings.DEFAULT_LEAVE_NOTICE_TEXT)) }
            var inviteDetail by remember { mutableStateOf(hbool(ctx, GroupLeaveMonitorSettings.KEY_INVITE_DETAIL_ENABLE, false)) }
            var delayText by remember { mutableStateOf(hint(ctx, GroupLeaveMonitorSettings.KEY_DELAY_SECONDS, 0).toString()) }
            var kickWords by remember { mutableStateOf(pref(GK_KEYWORDS, "")) }
            var autoKickWords by remember { mutableStateOf(pref(KEY_AUTOKICK_WORDS, "")) }
            var adWarnLimit by remember { mutableStateOf(prefInt(KEY_ADKICK_WARN_LIMIT, 3).toString()) }
            var checkInWords by remember { mutableStateOf(pref(KEY_CHECKIN_WORDS, "签到")) }

            val displayName = remember(groupId) { groupName(groupId) }

            AlertDialogContent(
                title = { Text("群聊管理") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ActionRow("‹ 返回") {
                            onDismiss()
                            onBack?.invoke()
                        }
                        ListItem(headlineContent = {
                            Text(displayName, fontWeight = FontWeight.Bold)
                        })

                        SectionTitle("提醒")
                        SwitchRow("进退群提醒", remindOn) { remindOn = it }
                        if (remindOn) {
                            OutlinedTextField(
                                value = joinText,
                                onValueChange = { joinText = it },
                                label = { Text("进群（全群共用）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = leaveText,
                                onValueChange = { leaveText = it },
                                label = { Text("退群（全群共用）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            SwitchRow("显示邀请人", inviteDetail) { inviteDetail = it }
                            OutlinedTextField(
                                value = delayText,
                                onValueChange = { v -> delayText = v.filter { it.isDigit() }.take(3) },
                                label = { Text("延迟（秒）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        SectionTitle("管理")
                        SwitchRow("关键词踢人", kickOn) { kickOn = it }
                        if (kickOn) {
                            OutlinedTextField(
                                value = kickWords,
                                onValueChange = { kickWords = it },
                                label = { Text("关键词（全群共用）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        SwitchRow("进群自动移出", autoKickOn) { autoKickOn = it }
                        if (autoKickOn) {
                            OutlinedTextField(
                                value = autoKickWords,
                                onValueChange = { autoKickWords = it },
                                label = { Text("昵称关键词（全群共用）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("指定成员名单在「进群自动移出」功能页里选择（全群共用）")
                        }
                        SwitchRow("群广告清理", adKickOn) { adKickOn = it }
                        if (adKickOn) {
                            OutlinedTextField(
                                value = adWarnLimit,
                                onValueChange = { v -> adWarnLimit = v.filter { it.isDigit() }.take(2) },
                                label = { Text("警告次数（全群共用）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            ActionRow("本群清理规则（识别类型 / 处理方式 / 次数）") {
                                val act = ctx as? ComponentActivity
                                if (act != null) {
                                    onDismiss()
                                    GroupAdKick.openGroupConfig(act, groupId)
                                } else {
                                    showToast(ctx, "当前页面无法打开配置")
                                }
                            }
                        }
                        SwitchRow("群签到", checkInOn) { checkInOn = it }
                        if (checkInOn) {
                            OutlinedTextField(
                                value = checkInWords,
                                onValueChange = { checkInWords = it },
                                label = { Text("签到词（全群共用）") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        saveGroup(
                            ctx, groupId,
                            remindOn, kickOn, autoKickOn, adKickOn, checkInOn,
                            joinText, leaveText, inviteDetail, delayText,
                            kickWords, autoKickWords, adWarnLimit, checkInWords
                        )
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }

    // ==================== Compose 小组件 ====================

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

    /**
     * 配置体检：把「勾了群但不会生效」的情况挑出来。
     *
     * 这些都不是微信能力问题，而是配置本身矛盾——之前用户只能靠猜。
     */
    private fun checkConfig(context: Context): List<String> {
        val issues = mutableListOf<String>()

        val adGroups = adKickSet()
        if (adGroups.isNotEmpty() && !GroupAdKick.isEnabled) {
            issues += "群广告清理：已勾选 ${adGroups.size} 个群，但功能总开关未开启，不会执行"
        }
        if (GroupAdKick.isEnabled && adGroups.isEmpty()) {
            issues += "群广告清理：功能已开启，但没选生效群，不会执行"
        }
        val adTypes = runCatching {
            WePrefs.getStringSetOrDef("group_ad_kick_types", emptySet())
        }.getOrDefault(emptySet())
        if (adGroups.isNotEmpty() && adTypes.isEmpty()) {
            issues += "群广告清理：没选识别类型，任何消息都不会命中"
        }
        val adMode = runCatching { WePrefs.getIntOrDef("group_ad_kick_mode", 1) }.getOrDefault(1)
        if (adGroups.isNotEmpty() && (adMode == 2 || adMode == 4) && !GroupMemberBlock.isEnabled) {
            // 移出模式依赖群权限，这个提示放在这里是为了提醒不是配置问题
            issues += "群广告清理：处理方式为「移出群聊」，需要你是群主/管理员，否则会失败"
        }

        val kickGroups = kickSet()
        if (kickGroups.isNotEmpty() && !KeywordKickMember.isEnabled) {
            issues += "关键词踢人：已勾选 ${kickGroups.size} 个群，但功能总开关未开启"
        }
        if (KeywordKickMember.isEnabled && kickGroups.isEmpty()) {
            issues += "关键词踢人：功能已开启，但没选生效群"
        }
        val kickWords = runCatching { WePrefs.getStringOrDef("group_kick_keywords", "") }
            .getOrDefault("")
        if (kickGroups.isNotEmpty() && kickWords.isBlank()) {
            issues += "关键词踢人：关键词为空，不会触发"
        }

        val autoKickGroups = autoKickSet()
        if (autoKickGroups.isNotEmpty() && !GroupAutoKick.isEnabled) {
            issues += "进群自动移出：已勾选 ${autoKickGroups.size} 个群，但功能总开关未开启"
        }
        val autoKickWords = runCatching {
            WePrefs.getStringOrDef("group_autokick_keywords", "")
        }.getOrDefault("")
        val autoKickMembers = runCatching {
            WePrefs.getStringSetOrDef("group_autokick_members", emptySet())
        }.getOrDefault(emptySet())
        if (autoKickGroups.isNotEmpty() && autoKickWords.isBlank() && autoKickMembers.isEmpty()) {
            issues += "进群自动移出：既没填昵称关键词也没选指定成员，不会触发"
        }

        val checkInGroups = checkInSet()
        if (checkInGroups.isNotEmpty() && !GroupCheckIn.isEnabled) {
            issues += "群签到：已勾选 ${checkInGroups.size} 个群，但功能总开关未开启"
        }
        val checkInWords = runCatching { WePrefs.getStringOrDef("group_checkin_words", "") }
            .getOrDefault("")
        if (checkInGroups.isNotEmpty() && checkInWords.isBlank()) {
            issues += "群签到：签到词为空，不会触发"
        }

        if (noticeGroups(context).isNotEmpty() && !noticeEnabled(context)) {
            issues += "进退群提醒：已指定 ${noticeGroups(context).size} 个群，但提醒总开关关闭"
        }

        val mods = GroupModerators.unifiedModerators()
        if (mods.isNotEmpty() && !GroupAdminCommand.isEnabled) {
            issues += "群协管：已设置 ${mods.size} 人统一名单，但「群管理命令」未开启，协管指令不会执行"
        }

        return issues
    }

    private fun showConfigCheckDialog(ctx: Context) {
        val issues = checkConfig(ctx)
        showComposeDialog(ctx) {
            AlertDialogContent(
                title = { Text("配置体检") },
                text = {
                    DefaultColumn(scrollable = true) {
                        if (issues.isEmpty()) {
                            Text("没有发现「勾了群却不会生效」的配置。")
                        } else {
                            Text("发现 ${issues.size} 处可能导致不生效的配置：")
                            issues.forEachIndexed { i, text ->
                                ListItem(
                                    headlineContent = { Text("${i + 1}. $text") }
                                )
                            }
                        }
                    }
                },
                confirmButton = { Button({ onDismiss() }) { Text("关闭") } }
            )
        }
    }

    /** 处理记录：回答「功能到底有没有在跑」 */
    private fun showActionLogDialog(ctx: Context) {
        showComposeDialog(ctx) {
            val list = remember { GroupActionLog.recent(100) }
            AlertDialogContent(
                title = { Text("群管理处理记录") },
                text = {
                    DefaultColumn(scrollable = true) {
                        if (list.isEmpty()) {
                            Text("暂无记录。处置动作（本地屏蔽 / 移出）触发后会出现在这里。")
                        } else {
                            list.forEach { e ->
                                ListItem(
                                    headlineContent = {
                                        Text("${e.timeText}  ${e.groupName.ifBlank { e.groupId }}")
                                    },
                                    supportingContent = {
                                        Text("${e.memberName} · ${e.action} · ${e.result}")
                                    }
                                )
                            }
                        }
                    }
                },
                confirmButton = { Button({ onDismiss() }) { Text("关闭") } },
                dismissButton = {
                    TextButton({
                        runCatching { GroupActionLog.clear() }
                        showToast(ctx, "已清空")
                        onDismiss()
                    }) { Text("清空") }
                }
            )
        }
    }

    @Composable
    private fun FeatureStateRow(
        title: String,
        on: Boolean,
        warning: String? = null,
        onEnable: (() -> Unit)? = null
    ) {
        val text: String? = when {
            warning != null -> warning
            !on && onEnable != null -> "未开启，点击开启"
            else -> null
        }
        ListItem(
            modifier = if (!on && onEnable != null) Modifier.clickable { onEnable() } else Modifier,
            headlineContent = { Text(title) },
            supportingContent = if (text != null) {
                { Text(text) }
            } else null,
            trailingContent = {
                Text(if (on) "已开启" else "未开启")
            }
        )
    }

    @Composable
    private fun ActionRow(title: String, onClick: () -> Unit) {
        ListItem(
            modifier = Modifier.clickable(onClick = onClick),
            headlineContent = { Text(title) },
            trailingContent = { Text("›") }
        )
    }

    // ==================== 存储读取 ====================

    private fun prefs(context: Context) =
        HchatStorage.preferences(context, GroupLeaveMonitorSettings.PREFS_NAME)

    // ── 提醒（GroupLeaveMonitor 真实键）────────────────────────────────────
    // 之前这里误用了「自动回复」的 KEY_LISTEN_GROUPS 和 KEY_JOIN_TEXT/KEY_LEFT_TEXT，
    // 结果是在群聊管理里勾了群、改了文案，实际提醒的关键（KEY_ENABLE / KEY_NOTICE_SCOPE /
    // KEY_NOTICE_GROUPS / KEY_LEAVE_NOTICE_TEXT / KEY_INVITE_NOTICE_TEXT）一个都没动。

    private fun monitorPrefs(context: Context) =
        HchatStorage.preferences(context, GroupLeaveMonitorSettings.PREFS_NAME)

    private fun noticeEnabled(context: Context): Boolean = runCatching {
        monitorPrefs(context).getBoolean(GroupLeaveMonitorSettings.KEY_ENABLE, false)
    }.getOrDefault(false)

    private fun noticeScope(context: Context): String = runCatching {
        monitorPrefs(context).getString(
            GroupLeaveMonitorSettings.KEY_NOTICE_SCOPE,
            GroupLeaveMonitorSettings.NOTICE_SCOPE_ALL
        ).orEmpty()
    }.getOrDefault(GroupLeaveMonitorSettings.NOTICE_SCOPE_ALL)

    private fun noticeGroups(context: Context): Set<String> = runCatching {
        monitorPrefs(context).getString(GroupLeaveMonitorSettings.KEY_NOTICE_GROUPS, "").orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }.getOrDefault(emptySet())

    /** 该群当前是否在提醒范围内 */
    private fun groupInNotice(context: Context, groupId: String): Boolean {
        if (!noticeEnabled(context)) return false
        if (noticeScope(context) == GroupLeaveMonitorSettings.NOTICE_SCOPE_ALL) return true
        return groupId in noticeGroups(context)
    }

    /** 单群开启/关闭提醒：开启会把范围切成「指定群」并确保总开关打开 */
    private fun setGroupNotice(context: Context, groupId: String, on: Boolean) {
        runCatching {
            val ed = monitorPrefs(context).edit()
            if (on) {
                ed.putBoolean(GroupLeaveMonitorSettings.KEY_ENABLE, true)
                ed.putString(
                    GroupLeaveMonitorSettings.KEY_NOTICE_SCOPE,
                    GroupLeaveMonitorSettings.NOTICE_SCOPE_SPECIFIC
                )
                ed.putString(
                    GroupLeaveMonitorSettings.KEY_NOTICE_GROUPS,
                    (noticeGroups(context) + groupId).joinToString(",")
                )
            } else {
                ed.putString(
                    GroupLeaveMonitorSettings.KEY_NOTICE_SCOPE,
                    GroupLeaveMonitorSettings.NOTICE_SCOPE_SPECIFIC
                )
                ed.putString(
                    GroupLeaveMonitorSettings.KEY_NOTICE_GROUPS,
                    (noticeGroups(context) - groupId).joinToString(",")
                )
            }
            ed.apply()
        }.onFailure { WeLogger.e(TAG, "setGroupNotice failed", it) }
    }

    /** 全部开启提醒 */
    private fun enableNoticeAll(context: Context) {
        runCatching {
            monitorPrefs(context).edit()
                .putBoolean(GroupLeaveMonitorSettings.KEY_ENABLE, true)
                .putString(
                    GroupLeaveMonitorSettings.KEY_NOTICE_SCOPE,
                    GroupLeaveMonitorSettings.NOTICE_SCOPE_ALL
                )
                .apply()
        }.onFailure { WeLogger.e(TAG, "enableNoticeAll failed", it) }
    }

    /** 全部关闭提醒 */
    private fun disableNoticeAll(context: Context) {
        runCatching {
            monitorPrefs(context).edit()
                .putBoolean(GroupLeaveMonitorSettings.KEY_ENABLE, false)
                .apply()
        }.onFailure { WeLogger.e(TAG, "disableNoticeAll failed", it) }
    }

    private fun listenGroupsOf(context: Context): Set<String> = runCatching {
        prefs(context).getString(GroupLeaveMonitorSettings.KEY_LISTEN_GROUPS, "")
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }.getOrDefault(emptySet())

    private fun writeListenGroups(context: Context, set: Set<String>) {
        runCatching {
            val editor = prefs(context).edit()
            editor.putString(GroupLeaveMonitorSettings.KEY_LISTEN_GROUPS, set.joinToString(","))
            if (set.isNotEmpty()) {
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_REPLY_ENABLE, true)
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_JOIN_REPLY_ENABLE, true)
                editor.putBoolean(GroupLeaveMonitorSettings.KEY_LEFT_REPLY_ENABLE, true)
            }
            editor.apply()
        }.onFailure { WeLogger.e(TAG, "写入监听群失败", it) }
    }

    private fun kickSet(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(GK_GROUPS, emptySet()) }.getOrDefault(emptySet())

    private fun autoKickSet(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_AUTOKICK, emptySet()) }.getOrDefault(emptySet())

    private fun adKickSet(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_ADKICK, emptySet()) }.getOrDefault(emptySet())

    private fun checkInSet(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_CHECKIN, emptySet()) }.getOrDefault(emptySet())

    private fun htext(context: Context, key: String, def: String): String =
        runCatching { prefs(context).getString(key, def) }.getOrNull() ?: def

    private fun hbool(context: Context, key: String, def: Boolean): Boolean =
        runCatching { prefs(context).getBoolean(key, def) }.getOrDefault(def)

    private fun hint(context: Context, key: String, def: Int): Int =
        runCatching { prefs(context).getInt(key, def) }.getOrDefault(def)

    private fun pref(key: String, def: String): String =
        runCatching { WePrefs.getStringOrDef(key, def) }.getOrDefault(def)

    private fun prefInt(key: String, def: Int): Int =
        runCatching { WePrefs.getIntOrDef(key, def) }.getOrDefault(def)

    // ==================== 保存 ====================

    private fun saveGlobal(
        context: Context,
        joinText: String, leaveText: String, inviteDetail: Boolean, delayText: String,
        kickWords: String, autoKickWords: String,
        adWarnLimit: String, adWarnText: String,
        checkInWords: String, checkInReply: String
    ) {
        runCatching {
            val editor = monitorPrefs(context).edit()
            // 提醒文案（真正决定群里那条提示长什么样）
            editor.putString(
                GroupLeaveMonitorSettings.KEY_INVITE_NOTICE_TEXT,
                joinText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_INVITE_NOTICE_TEXT }
            )
            editor.putString(
                GroupLeaveMonitorSettings.KEY_LEAVE_NOTICE_TEXT,
                leaveText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_LEAVE_NOTICE_TEXT }
            )
            editor.putBoolean(GroupLeaveMonitorSettings.KEY_INVITE_DETAIL_ENABLE, inviteDetail)
            // 自动回复的延迟仍然由 GroupLeaveMonitor 消费
            editor.putInt(GroupLeaveMonitorSettings.KEY_DELAY_SECONDS, (delayText.toIntOrNull() ?: 0).coerceIn(0, 600))
            editor.apply()

            WePrefs.putString(GK_KEYWORDS, kickWords.trim())
            WePrefs.putString(KEY_AUTOKICK_WORDS, autoKickWords.trim())
            WePrefs.putInt(KEY_ADKICK_WARN_LIMIT, adWarnLimit.toIntOrNull()?.coerceIn(0, 99) ?: 3)
            if (adWarnText.isNotBlank()) WePrefs.putString(KEY_ADKICK_WARN_TEXT, adWarnText.trim())
            WePrefs.putString(KEY_CHECKIN_WORDS, checkInWords.trim().ifBlank { "签到" })
            WePrefs.putString(KEY_CHECKIN_REPLY, checkInReply.trim().ifBlank { "签到成功，本月第 %count% 次" })

            showToast(context, "已保存")
        }.onFailure {
            WeLogger.e(TAG, "保存全局配置失败", it)
            showToast(context, "保存失败：" + it.message)
        }
    }

    private fun saveGroup(
        context: Context,
        groupId: String,
        remindOn: Boolean, kickOn: Boolean, autoKickOn: Boolean, adKickOn: Boolean, checkInOn: Boolean,
        joinText: String, leaveText: String, inviteDetail: Boolean, delayText: String,
        kickWords: String, autoKickWords: String, adWarnLimit: String, checkInWords: String
    ) {
        runCatching {
            setGroupNotice(context, groupId, remindOn)

            toggleSet(GK_GROUPS, groupId, kickOn)
            toggleSet(KEY_AUTOKICK, groupId, autoKickOn)
            toggleSet(KEY_ADKICK, groupId, adKickOn)
            toggleSet(KEY_CHECKIN, groupId, checkInOn)

            val editor = prefs(context).edit()
            editor.putString(
                GroupLeaveMonitorSettings.KEY_INVITE_NOTICE_TEXT,
                joinText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_INVITE_NOTICE_TEXT }
            )
            editor.putString(
                GroupLeaveMonitorSettings.KEY_LEAVE_NOTICE_TEXT,
                leaveText.ifBlank { GroupLeaveMonitorSettings.DEFAULT_LEAVE_NOTICE_TEXT }
            )
            editor.putBoolean(GroupLeaveMonitorSettings.KEY_INVITE_DETAIL_ENABLE, inviteDetail)
            editor.putInt(GroupLeaveMonitorSettings.KEY_DELAY_SECONDS, (delayText.toIntOrNull() ?: 0).coerceIn(0, 600))
            editor.apply()

            WePrefs.putString(GK_KEYWORDS, kickWords.trim())
            WePrefs.putString(KEY_AUTOKICK_WORDS, autoKickWords.trim())
            WePrefs.putInt(KEY_ADKICK_WARN_LIMIT, adWarnLimit.toIntOrNull()?.coerceIn(0, 99) ?: 3)
            WePrefs.putString(KEY_CHECKIN_WORDS, checkInWords.trim().ifBlank { "签到" })

            showToast(context, "已保存")
        }.onFailure {
            WeLogger.e(TAG, "保存群配置失败", it)
            showToast(context, "保存失败：" + it.message)
        }
    }

    private fun toggleSet(key: String, groupId: String, on: Boolean) {
        runCatching {
            val set = WePrefs.getStringSetOrDef(key, emptySet()).toMutableSet()
            if (on) set.add(groupId) else set.remove(groupId)
            WePrefs.putStringSet(key, set)
        }.onFailure { WeLogger.e(TAG, "toggle $key failed", it) }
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
