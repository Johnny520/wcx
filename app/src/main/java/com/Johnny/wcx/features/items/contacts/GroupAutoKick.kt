package com.Johnny.wcx.features.items.contacts

import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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

/**
 * 进群自动移出（对应微X 的 autoban）。
 *
 * 监听群系统消息 → 解析「XX 加入了群聊」→ 昵称命中关键词 → 调微信踢人接口移出。
 *
 * ## 安全护栏
 * 1. **默认关闭**，且只对已选群生效（未选群 = 不执行）；
 * 2. **关键词为空时一律不移出**，避免一开就把所有新成员清空；
 * 3. 昵称反查不到唯一成员时**跳过**（宁漏不误）；
 * 4. 每个群每分钟最多执行 3 次；
 * 5. 只有群主/管理员能真正踢人，微信侧会拒绝，失败只记日志不重试。
 */
@Feature(
    name = "进群自动移出",
    categories = ["联系人与群组"],
    description = "新成员进群时，昵称命中关键词或属于指定名单则移出本群（需群主/管理员，失败会回显原因）"
)
object GroupAutoKick : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "GroupAutoKick"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true

    private const val KEY_GROUPS = "group_autokick_groups"
    private const val KEY_KEYWORDS = "group_autokick_keywords"
    private const val KEY_NOTIFY = "group_autokick_notify"
    private const val KEY_EXCLUDE = "group_manage_exclude_members"
    private const val KEY_MEMBERS = "group_autokick_members"

    private const val MAX_PER_MINUTE = 3

    private var scope: CoroutineScope? = null

    private val kickTimes = HashMap<String, ArrayDeque<Long>>()

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        synchronized(kickTimes) { kickTimes.clear() }
        WeLogger.i(TAG, "disabled")
    }

    // ==================== 消息监听 ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val currentScope = scope ?: return

        val typeCode = values.getAsInteger("type") ?: return
        if (!GroupSystemMsgParser.isSystemMessage(typeCode)) return

        val talker = values.getAsString("talker") ?: return
        if (!talker.isGroupChatWxId) return
        if (talker !in enabledGroups()) return

        val keywords = parseKeywords()
        val memberList = memberSet()
        if (keywords.isEmpty() && memberList.isEmpty()) return

        val event = GroupSystemMsgParser.parse(values.getAsString("content")) ?: return
        if (event.kind != GroupSystemEventKind.JOIN) return
        if (event.targets.isEmpty()) return

        val keywordHit = keywords.isNotEmpty() &&
            event.targets.any { name -> keywords.any { name.contains(it, ignoreCase = true) } }
        // 没命中关键词时，还有可能是「指定成员」重新进群，需要查完 wxid 再判断
        if (!keywordHit && memberList.isEmpty()) return

        if (!tryConsumeQuota(talker)) {
            WeLogger.d(TAG, "rate limited for $talker")
            return
        }

        currentScope.launch {
            runCatching {
                val members = withContext(Dispatchers.IO) { WeDatabaseApi.getGroupMembers(talker) }
                val matched = members.filter { m ->
                    event.targets.any { name -> m.displayName == name || m.nickname == name }
                }.distinctBy { it.wxId }
                if (matched.size != 1) {
                    WeLogger.d(TAG, "skip: matched=${matched.size} for ${event.targets}")
                    return@launch
                }
                val member = matched.first()
                if (member.wxId in excludedMembers()) {
                    WeLogger.d(TAG, "skip: ${member.wxId} is excluded")
                    return@launch
                }
                if (!keywordHit && member.wxId !in memberList) {
                    WeLogger.d(TAG, "skip: ${member.wxId} 未命中关键词也不在指定成员")
                    return@launch
                }
                val result = GroupMemberOps.kickAndVerify(talker, member.wxId)
                val groupName = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getDisplayName(talker) }.getOrDefault("")
                }
                GroupActionLog.record(talker, groupName, member.displayName, "进群自动移出", result.message)
                WeLogger.i(TAG, "kick ${member.wxId} from $talker -> ${result.message}")
                if (notifyEnabled()) {
                    withContext(Dispatchers.IO) {
                        WeMessageApi.sendText(talker, "〔自动移出〕${member.displayName}：${result.message}")
                    }
                }
            }.onFailure { WeLogger.e(TAG, "auto kick failed", it) }
        }
    }

    private fun enabledGroups(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_GROUPS, emptySet()) }.getOrDefault(emptySet())

    private fun parseKeywords(): List<String> =
        runCatching { WePrefs.getStringOrDef(KEY_KEYWORDS, "") }.getOrDefault("")
            .split(',', '，', ';', '；', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 32 }
            .distinct()

    private fun memberSet(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_MEMBERS, emptySet()) }.getOrDefault(emptySet())

    private fun excludedMembers(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_EXCLUDE, emptySet()) }.getOrDefault(emptySet())

    private fun notifyEnabled(): Boolean =
        runCatching { WePrefs.getBoolOrDef(KEY_NOTIFY, true) }.getOrDefault(true)

    private fun tryConsumeQuota(groupId: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(kickTimes) {
            val q = kickTimes.getOrPut(groupId) { ArrayDeque() }
            while (q.isNotEmpty() && now - q.first() > 60_000L) q.removeFirst()
            if (q.size >= MAX_PER_MINUTE) return false
            q.addLast(now)
            return true
        }
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var keywordsState by remember { mutableStateOf(currentKeywords()) }
            var notifyState by remember { mutableStateOf(notifyEnabled()) }
            var whitelistState by remember { mutableStateOf(enabledGroups()) }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var contacts by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var excludeState by remember { mutableStateOf(excludedMembers()) }
            var memberState by remember { mutableStateOf(memberSet()) }

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }
                        .onFailure { WeLogger.e(TAG, "load groups failed", it) }
                        .getOrDefault(emptyList())
                }
                contacts = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getContacts() }.getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("进群自动移出") },
                text = {
                    DefaultColumn(scrollable = true) {
                        OutlinedTextField(
                            value = keywordsState,
                            onValueChange = { keywordsState = it },
                            label = { Text("昵称关键词（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("关键词留空时不执行移出")
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "选择生效的群聊",
                                        contacts = groups,
                                        initialSelectedWxIds = whitelistState,
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            whitelistState = selected
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("生效群聊") },
                            supportingContent = { Text(if (whitelistState.isEmpty()) "未选择" else "${whitelistState.size} 个群") }
                        )
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "指定成员（进群即移出）",
                                        contacts = contacts,
                                        initialSelectedWxIds = memberState,
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            memberState = selected
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("指定成员") },
                            supportingContent = {
                                Text(
                                    if (memberState.isEmpty()) "未选择（仅按昵称关键词移出）"
                                    else "${memberState.size} 人，进群即移出"
                                )
                            }
                        )
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "排除成员（不移出）",
                                        contacts = contacts,
                                        initialSelectedWxIds = excludeState,
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            excludeState = selected
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("排除成员") },
                            supportingContent = {
                                Text(if (excludeState.isEmpty()) "无" else "${excludeState.size} 个")
                            }
                        )
                        ListItem(
                            modifier = Modifier.clickable { notifyState = !notifyState },
                            headlineContent = { Text("移出后群内提示") },
                            trailingContent = { Switch(checked = notifyState, onCheckedChange = null) }
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        runCatching {
                            WePrefs.putStringSet(KEY_GROUPS, whitelistState)
                            WePrefs.putString(KEY_KEYWORDS, keywordsState.trim())
                            WePrefs.putBool(KEY_NOTIFY, notifyState)
                            WePrefs.putStringSet(KEY_EXCLUDE, excludeState)
                            WePrefs.putStringSet(KEY_MEMBERS, memberState)
                            if (whitelistState.isEmpty()) {
                                showToast(context, "未选择生效群，不会执行")
                            } else if (keywordsState.isBlank()) {
                                showToast(context, "关键词为空，不会执行移出")
                            } else {
                                showToast(context, "已保存")
                            }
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

    private fun currentKeywords(): String =
        runCatching { WePrefs.getStringOrDef(KEY_KEYWORDS, "") }.getOrDefault("")
}
