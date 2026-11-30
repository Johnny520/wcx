package com.Johnny.wcx.features.items.contacts

import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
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
import com.Johnny.wcx.features.api.core.WeGroupApi
import com.Johnny.wcx.features.api.core.models.IWeContact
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
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 群广告清理：群内出现指定类型的消息时，本地屏蔽发送者，可选移出发送者。
 *
 * 对应微X 的防炸群 / 群管软件的「按消息类型踢人」。
 *
 * ## 为什么不是「撤回」
 * 微信的撤回接口只能撤自己发出的、2 分钟内的消息，**无法撤回他人消息**，
 * 群主/管理员也没有这个能力。所以这里只能做「本地屏蔽」（消息落库前拦掉，
 * 只对自己生效），以及在不违反微信规则的前提下「移出发送者」。
 *
 * ## 安全护栏
 * 1. 默认关闭，只对已选群生效；
 * 2. 默认只本地屏蔽，踢人需要单独打开；
 * 3. 每个群每分钟最多处理 5 条，避免误伤；
 * 4. 自己发的消息不处理。
 */
@Feature(
    name = "群广告清理",
    categories = ["联系人与群组"],
    description = "群内出现链接/小程序/名片/文件/图片时本地屏蔽发送者，可同时移出发送者"
)
object GroupAdKick : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "GroupAdKick"

    private const val KEY_GROUPS = "group_ad_kick_groups"
    private const val KEY_TYPES = "group_ad_kick_types"
    private const val KEY_BLOCK = "group_ad_kick_block"
    private const val KEY_KICK = "group_ad_kick_kick"
    private const val KEY_NOTIFY = "group_ad_kick_notify"
    private const val KEY_EXCLUDE = "group_manage_exclude_members"

    /** 消息大类：0 链接 / 1 小程序 / 2 名片 / 3 文件 / 4 图片 */
    private val TYPE_LABELS = listOf("链接", "小程序", "名片", "文件", "图片")
    private val DEFAULT_TYPES = setOf("0")

    private const val MSG_TYPE_TEXT = 1
    private const val MSG_TYPE_IMAGE = 3
    private const val MSG_TYPE_APP = 49

    private const val MAX_PER_MINUTE = 5

    private var scope: CoroutineScope? = null
    private val handleTimes = HashMap<String, ArrayDeque<Long>>()

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        synchronized(handleTimes) { handleTimes.clear() }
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

        val enabled = enabledTypes()
        if (enabled.isEmpty()) return

        val msgType = values.getAsInteger("type") ?: return
        val raw = values.getAsString("content") ?: return

        val category = when {
            msgType == MSG_TYPE_IMAGE && "4" in enabled -> 4
            msgType == MSG_TYPE_APP -> {
                val sub = appMsgType(raw)
                when (sub) {
                    5 -> 0
                    33, 36 -> 1
                    42 -> 2
                    6 -> 3
                    else -> null
                }
            }
            msgType == MSG_TYPE_TEXT -> null
            else -> null
        } ?: return

        if (category.toString() !in enabled) return

        val sender = raw.substringBefore(':', "").trim()
        if (sender.isEmpty() || sender.length > 64 || sender.any { it == ' ' || it == '\n' }) return
        if (sender in excludedMembers()) return

        val createTime = runCatching { values.getAsLong("createTime") }.getOrNull()
        if (createTime != null && System.currentTimeMillis() / 1000 - createTime > 60) return

        if (!tryConsumeQuota(talker)) return

        currentScope.launch {
            runCatching {
                if (blockEnabled()) {
                    GroupMemberBlock.blockMember(talker, sender, hide = true)
                }
                if (kickEnabled()) {
                    withContext(Dispatchers.IO) { WeGroupApi.delMember(talker, sender) }
                }
                if (notifyEnabled()) {
                    val label = TYPE_LABELS.getOrNull(category) ?: "违规消息"
                    withContext(Dispatchers.IO) {
                        WeMessageApi.sendText(talker, "〔自动清理〕$label")
                    }
                }
                WeLogger.i(TAG, "handled type=$category sender=$sender group=$talker")
            }.onFailure { WeLogger.e(TAG, "handle failed", it) }
        }
    }

    private fun appMsgType(content: String): Int? =
        runCatching {
            Regex("<type>(\\d+)</type>").find(content)?.groupValues?.get(1)?.toIntOrNull()
        }.getOrNull()

    private fun enabledGroups(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_GROUPS, emptySet()) }.getOrDefault(emptySet())

    private fun enabledTypes(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_TYPES, DEFAULT_TYPES) }.getOrDefault(DEFAULT_TYPES)

    private fun blockEnabled(): Boolean =
        runCatching { WePrefs.getBoolOrDef(KEY_BLOCK, true) }.getOrDefault(true)

    private fun kickEnabled(): Boolean =
        runCatching { WePrefs.getBoolOrDef(KEY_KICK, false) }.getOrDefault(false)

    private fun excludedMembers(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_EXCLUDE, emptySet()) }.getOrDefault(emptySet())

    private fun notifyEnabled(): Boolean =
        runCatching { WePrefs.getBoolOrDef(KEY_NOTIFY, true) }.getOrDefault(true)

    private fun tryConsumeQuota(groupId: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(handleTimes) {
            val q = handleTimes.getOrPut(groupId) { ArrayDeque() }
            while (q.isNotEmpty() && now - q.first() > 60_000L) q.removeFirst()
            if (q.size >= MAX_PER_MINUTE) return false
            q.addLast(now)
            return true
        }
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var typesState by remember { mutableStateOf(enabledTypes()) }
            var blockState by remember { mutableStateOf(blockEnabled()) }
            var kickState by remember { mutableStateOf(kickEnabled()) }
            var notifyState by remember { mutableStateOf(notifyEnabled()) }
            var groupsState by remember { mutableStateOf(enabledGroups()) }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }
                        .onFailure { WeLogger.e(TAG, "load groups failed", it) }
                        .getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("群广告清理") },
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
                        TYPE_LABELS.forEachIndexed { i, label ->
                            val key = i.toString()
                            ListItem(
                                modifier = Modifier.clickable {
                                    typesState = if (key in typesState) typesState - key else typesState + key
                                },
                                headlineContent = { Text(label) },
                                trailingContent = { Switch(checked = key in typesState, onCheckedChange = null) }
                            )
                        }
                        ListItem(
                            modifier = Modifier.clickable { blockState = !blockState },
                            headlineContent = { Text("本地屏蔽发送者") },
                            supportingContent = { Text("本机生效，对方无感") },
                            trailingContent = { Switch(checked = blockState, onCheckedChange = null) }
                        )
                        ListItem(
                            modifier = Modifier.clickable { kickState = !kickState },
                            headlineContent = { Text("移出发送者") },
                            trailingContent = { Switch(checked = kickState, onCheckedChange = null) }
                        )
                        ListItem(
                            modifier = Modifier.clickable { notifyState = !notifyState },
                            headlineContent = { Text("群内提示") },
                            trailingContent = { Switch(checked = notifyState, onCheckedChange = null) }
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        runCatching {
                            WePrefs.putStringSet(KEY_GROUPS, groupsState)
                            WePrefs.putStringSet(KEY_TYPES, typesState)
                            WePrefs.putBool(KEY_BLOCK, blockState)
                            WePrefs.putBool(KEY_KICK, kickState)
                            WePrefs.putBool(KEY_NOTIFY, notifyState)
                            showToast(
                                context,
                                if (groupsState.isEmpty()) "未选择生效群，不会执行" else "已保存"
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
