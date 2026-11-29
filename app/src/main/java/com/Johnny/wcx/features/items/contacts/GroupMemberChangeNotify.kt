package com.Johnny.wcx.features.items.contacts

import android.content.ContentValues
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.api.net.models.protobuf.ChatRoomDataProto
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.SingleContactSelector
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.style.WxPalette
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.collections.LruCache
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 群成员变动提醒。
 *
 * 只做一件事：群里有人进群 / 退群 / 被踢 / 改群昵称时，**用我自己的账号**在那个群发一条文字。
 *
 * 微信原生的「谁加入了群聊 / 谁退出了群聊」绿色提示本来就有，不需要这个功能去做，
 * 这里也不会插入任何伪造的系统消息，只发出可见的普通文本。
 *
 * 生效范围：只在我勾选的群里发（默认不勾任何群 = 不发），避免全群刷屏。
 */
@Feature(
    name = "群成员变动提醒",
    categories = ["联系人与群组"],
    description = "有人进群/退群/被踢/改群昵称时，用我的账号在我选的群里发一条文字提醒"
)
object GroupMemberChangeNotify : ClickableFeature(),
    WeDatabaseListenerApi.IInsertListener,
    WeDatabaseListenerApi.IUpdateListener {

    private const val TAG = "GroupMemberChangeNotify"
    private const val MAX_HANDLED = 256

    /** 总开关：默认关。 */
    private var masterEnabled by WePrefs.prefOption("group_notify_master", false)

    // 四类事件各自独立开关
    private var notifyJoin by WePrefs.prefOption("group_notify_join", true)
    private var notifyLeave by WePrefs.prefOption("group_notify_leave", true)
    private var notifyKick by WePrefs.prefOption("group_notify_kick", true)
    private var notifyNicknameChange by WePrefs.prefOption("group_notify_nickname_change", true)

    // 各自要发的话
    private var joinTemplate by WePrefs.prefOption("group_notify_join_tpl", "{nickname} 加入了群聊")
    private var leaveTemplate by WePrefs.prefOption("group_notify_leave_tpl", "{nickname} 退出了群聊")
    private var kickTemplate by WePrefs.prefOption("group_notify_kick_tpl", "{nickname} 被移出了群聊")

    /** 只在这些群里发；空集合 = 不发。 */
    private var selectedGroups by WePrefs.prefOption("group_notify_groups", emptySet<String>())

    private val sendGate = Semaphore(2)
    private var scope: CoroutineScope? = null

    private val handledLock = Any()
    private val handledKeys = LruCache<String, Boolean>(32, 0.75f, MAX_HANDLED)

    private var lastUnparsedLogAt = 0L

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        synchronized(handledLock) { handledKeys.clear() }
        WeLogger.i(TAG, "disabled")
    }

    // ==================== 事件一：系统消息（进群 / 退群 / 被踢） ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        if (!masterEnabled) return

        val typeCode = values.getAsInteger("type") ?: return
        if (!GroupSystemMsgParser.isSystemMessage(typeCode)) return

        val talker = values.getAsString("talker") ?: return
        if (!talker.isGroupChatWxId) return
        if (talker !in selectedGroups) return

        val rawContent = values.getAsString("content")
        val event = GroupSystemMsgParser.parse(rawContent) ?: run {
            logUnparsedSystemMessage(talker, rawContent)
            return
        }
        if (event.targets.isEmpty()) return

        val (allowed, template) = when (event.kind) {
            GroupSystemEventKind.JOIN -> notifyJoin to joinTemplate
            GroupSystemEventKind.LEAVE -> notifyLeave to leaveTemplate
            GroupSystemEventKind.KICK -> notifyKick to kickTemplate
        }
        if (!allowed) return

        val msgSvrId = values.getAsLong("msgSvrId") ?: 0L
        if (!markHandled("$talker|$msgSvrId|${event.kind}|${event.displayNames}")) return

        val groupName = obtainGroupName(talker)
        val text = renderTemplate(
            template = template,
            nickname = event.displayNames,
            groupName = groupName,
            action = event.actionText,
            operatorName = event.operator ?: ""
        )
        sendText(talker, text)
    }

    // ==================== 事件二：chatroom 表（退群 / 改群昵称） ====================

    override fun onUpdate(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<String>?,
        conflictAlgorithm: Int
    ) {
        if (table != "chatroom") return
        if (!masterEnabled) return

        val group = values.getAsString("chatroomname") ?: return
        if (group !in selectedGroups) return

        val newMemberCount = values.getAsInteger("memberCount")
        val newRawMembers = values.getAsString("memberlist")
        val newRoomData = values.getAsByteArray("roomdata")

        val cursor = runCatching {
            WeDatabaseApi.rawQuery(
                "SELECT memberlist,memberCount,roomdata FROM chatroom WHERE chatroomname = ?",
                arrayOf(group)
            )
        }.getOrNull() ?: return

        runCatching {
            cursor.use { c ->
                if (!c.moveToFirst()) return

                val origRawMembers = c.getString(c.getColumnIndex("memberlist"))
                if (origRawMembers.isNullOrEmpty()) return
                val origMembers = origRawMembers.split(';')
                val origRoomData = c.getBlob(c.getColumnIndex("roomdata"))
                val origNames = parseRoomData(origRoomData)
                val origMemberCount = c.getInt(c.getColumnIndex("memberCount"))
                val groupName = obtainGroupName(group)

                if (notifyLeave && newRawMembers != null && newMemberCount != null &&
                    origMemberCount > 0 && newMemberCount < origMemberCount
                ) {
                    val newMembers = newRawMembers.split(';').toSet()
                    (origMembers - newMembers).forEach { wxId ->
                        val name = origNames[wxId].orEmpty().ifEmpty {
                            runCatching { WeDatabaseApi.getDisplayName(wxId) }.getOrDefault("")
                        }
                        val display = if (name.isNotEmpty()) "$name ($wxId)" else wxId
                        if (!markHandled("$group|leave|$wxId|${System.currentTimeMillis() / 60_000}")) return@forEach
                        sendText(
                            group,
                            renderTemplate(
                                template = leaveTemplate,
                                nickname = display,
                                groupName = groupName,
                                action = "退出",
                                operatorName = ""
                            )
                        )
                    }
                }

                if (notifyNicknameChange && newRoomData != null) {
                    val newNames = parseRoomData(newRoomData)
                    if (newNames.isNotEmpty()) {
                        newNames.forEach { (wxId, newName) ->
                            val oldName = origNames[wxId] ?: return@forEach
                            if (oldName == newName) return@forEach
                            if (!markHandled("$group|nick|$wxId|$oldName|$newName")) return@forEach
                            val display = runCatching { WeDatabaseApi.getDisplayName(wxId) }
                                .getOrDefault("").ifEmpty { wxId }
                            sendText(
                                group,
                                "$display ($wxId) 修改群昵称：${oldName.ifEmpty { "(无)" }} → ${newName.ifEmpty { "(无)" }}"
                            )
                        }
                    }
                }
            }
        }.onFailure { WeLogger.e(TAG, "处理群成员变动失败", it) }
    }

    // ==================== 发送 ====================

    private fun sendText(group: String, text: String) {
        if (text.isBlank()) return
        val currentScope = scope ?: return
        currentScope.launch {
            val ok = runCatching {
                sendGate.withPermit { WeMessageApi.sendText(group, text) }
            }.getOrDefault(false)
            if (ok) {
                WeLogger.i(TAG, "已发送提醒：${text.take(30)}…")
            } else {
                WeLogger.e(TAG, "发送提醒失败：group=$group text=${text.take(30)}")
            }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun parseRoomData(blob: ByteArray?): Map<String, String> {
        if (blob == null || blob.isEmpty()) return emptyMap()
        return runCatching {
            ProtoBuf.decodeFromByteArray<ChatRoomDataProto>(blob)
                .members.associate { it.wxId to it.displayName }
        }.getOrElse { emptyMap() }
    }

    private fun obtainGroupName(group: String): String =
        runCatching { WeDatabaseApi.getDisplayName(group) }.getOrDefault("").ifBlank { group }

    private fun renderTemplate(
        template: String,
        nickname: String,
        groupName: String,
        action: String,
        operatorName: String
    ): String = template
        .replace("{nickname}", nickname)
        .replace("{group}", groupName)
        .replace("{action}", action)
        .replace("{operator}", operatorName)
        .replace("{time}", SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()))

    private fun markHandled(key: String): Boolean = synchronized(handledLock) {
        if (handledKeys.containsKey(key)) {
            false
        } else {
            handledKeys[key] = true
            true
        }
    }

    private fun logUnparsedSystemMessage(talker: String, content: String?) {
        val now = System.currentTimeMillis()
        if (now - lastUnparsedLogAt < 60_000L) return
        lastUnparsedLogAt = now
        val sample = content?.take(80)?.replace('\n', ' ')
        WeLogger.d(TAG, "群系统消息未识别（已跳过）：${talker.take(8)}… 内容=$sample")
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var masterState by remember { mutableStateOf(masterEnabled) }
            var joinOn by remember { mutableStateOf(notifyJoin) }
            var leaveOn by remember { mutableStateOf(notifyLeave) }
            var kickOn by remember { mutableStateOf(notifyKick) }
            var nickOn by remember { mutableStateOf(notifyNicknameChange) }
            var joinText by remember { mutableStateOf(joinTemplate) }
            var leaveText by remember { mutableStateOf(leaveTemplate) }
            var kickText by remember { mutableStateOf(kickTemplate) }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var selected by remember { mutableStateOf(selectedGroups) }

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }
                        .onFailure { WeLogger.e(TAG, "load groups failed", it) }
                        .getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("群成员变动提醒") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable { masterState = !masterState },
                            trailingContent = { Switch(checked = masterState, onCheckedChange = null) },
                            headlineContent = { Text("开启") },
                            supportingContent = { Text("只在你选的群里，用你的账号发一条文字") }
                        )

                        Text("要发哪几种（框里写什么，群里就发什么）")
                        EventRow("有人进群", joinOn, { joinOn = !joinOn }, joinText, { joinText = it }, "{nickname} 加入了群聊")
                        EventRow("有人退群", leaveOn, { leaveOn = !leaveOn }, leaveText, { leaveText = it }, "{nickname} 退出了群聊")
                        EventRow("有人被踢", kickOn, { kickOn = !kickOn }, kickText, { kickText = it }, "{nickname} 被移出了群聊")
                        ListItem(
                            modifier = Modifier.clickable { nickOn = !nickOn },
                            trailingContent = { Switch(checked = nickOn, onCheckedChange = null) },
                            headlineContent = { Text("有人改群昵称") },
                            supportingContent = { Text("发：成员 修改群昵称：旧 → 新") }
                        )

                        Text("可用变量：{nickname} 成员昵称、{group} 群名、{time} 时间")

                        Text("在哪些群生效")
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "选择要提醒的群",
                                        contacts = groups,
                                        initialSelectedWxIds = selected,
                                        onDismiss = onDismiss,
                                        onConfirm = { picked ->
                                            selected = picked
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("选择群") },
                            supportingContent = {
                                Text(
                                    if (selected.isEmpty()) {
                                        "还没选群 —— 现在不会发任何消息，点这里选"
                                    } else {
                                        "已选 ${selected.size} 个群（点这里修改）"
                                    }
                                )
                            }
                        )
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    SingleContactSelector(
                                        title = "快速加一个群",
                                        contacts = groups.filter { it.wxId !in selected },
                                        initialSelectedWxId = null,
                                        onDismiss = onDismiss,
                                        onConfirm = { wxId ->
                                            if (wxId.isNotBlank()) selected = selected + wxId
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("＋ 只盯一个群") },
                            supportingContent = { Text("点一次就把它加进名单，不用进列表找") }
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        masterEnabled = masterState
                        notifyJoin = joinOn
                        notifyLeave = leaveOn
                        notifyKick = kickOn
                        notifyNicknameChange = nickOn
                        joinTemplate = joinText.ifBlank { "{nickname} 加入了群聊" }
                        leaveTemplate = leaveText.ifBlank { "{nickname} 退出了群聊" }
                        kickTemplate = kickText.ifBlank { "{nickname} 被移出了群聊" }
                        this@GroupMemberChangeNotify.selectedGroups = selected
                        WeLogger.i(TAG, "settings saved: master=$masterState groups=${selected.size}")
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }

    /** 一行开关 + 选中时展开输入框与「群里会发」预览。 */
    @Composable
    private fun EventRow(
        label: String,
        checked: Boolean,
        onToggle: () -> Unit,
        text: String,
        onTextChange: (String) -> Unit,
        hint: String
    ) {
        ListItem(
            modifier = Modifier.clickable(onClick = onToggle),
            trailingContent = { Switch(checked = checked, onCheckedChange = null) },
            headlineContent = { Text(label) }
        )
        if (checked) {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                placeholder = { Text(hint) },
                modifier = Modifier.fillMaxWidth()
            )
            val preview = text.ifBlank { hint }
                .replace("{nickname}", "张三")
                .replace("{group}", "示例群")
                .replace("{action}", label)
                .replace("{operator}", "李四")
                .replace("{time}", "20:00")
            Text(
                "群里会发：$preview",
                fontSize = 12.sp,
                color = WxPalette.textSecondary(),
                modifier = Modifier.padding(start = 16.dp, bottom = 6.dp)
            )
        }
    }
}
