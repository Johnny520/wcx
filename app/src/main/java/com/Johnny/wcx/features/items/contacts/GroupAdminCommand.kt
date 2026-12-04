package com.Johnny.wcx.features.items.contacts

import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.SelfProfileField
import com.Johnny.wcx.features.api.core.models.WeContact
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
 * 群管理命令：在群里发一条指令，直接对成员执行管理动作。
 *
 * 对应微X 的 `mod_cmd_enable`（群管理命令）。微X 的做法是由群主/管理员在群内发送指令，
 * 模块拦截后执行，从而不用进设置页就能处理违规成员。
 *
 * ## 指令（前缀可在设置里改，默认 #）
 * - `#踢 @昵称`     移出该成员（要求**我**是群主/管理员，否则微信会拒绝）
 * - `#警告 @昵称`   发送一条警告（群内提示会 @ 到目标）
 * - `#拉黑 @昵称`   加入广告清理黑名单（之后该成员再发言会被规则处理）
 * - `#白名单 @昵称` 从排除名单里移除
 * - `#查 @昵称`     查看该成员的违规累计次数
 *
 * @ 目标支持三种写法：`#踢 @张三` / `#踢@张三` / `#踢 张三`（后者按昵称匹配）。
 *
 * ## 权限
 * 1. 自己发的指令直接执行；
 * 2. 「群协管」名单里的成员发指令也由**我**执行 —— 协管自己不需要是群主/管理员，
 *    指令能否成功取决于我在该群的身份（踢人要求群主/管理员）；
 * 3. 昵称完全匹配优先，模糊匹配命中多人时拒绝执行并提示；
 * 4. 移出失败（无管理权限）会回显原因，不会静默。
 */
@Feature(
    name = "群管理命令",
    categories = ["联系人与群组"],
    description = "在群里发「#踢 @昵称 / #警告 @昵称 / #拉黑 @昵称 / #白名单 @昵称 / #查 @昵称」直接管理成员，协管发的指令由我执行"
)
object GroupAdminCommand : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "GroupAdminCmd"

    private const val KEY_PREFIX = "group_admin_cmd_prefix"
    private const val KEY_ALLOW_MOD = "group_admin_cmd_allow_moderator"
    private const val DEFAULT_PREFIX = "#"

    private const val KEY_BLACKLIST = "group_ad_kick_blacklist"
    private const val KEY_WARN_DATA = "group_ad_kick_warn_data"
    private const val KEY_EXCLUDE = "group_manage_exclude_members"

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

    // ==================== 指令拦截 ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val currentScope = scope ?: return

        val talker = values.getAsString("talker") ?: return
        if (!talker.isGroupChatWxId) return
        if ((values.getAsInteger("type") ?: 1) != 1) return

        val rawContent = values.getAsString("content")?.trim() ?: return
        val isSelf = (values.getAsInteger("isSend") ?: 0) == 1
        if (!isSelf) {
            // 别人发的：只有「群协管」名单里的成员才执行
            if (!allowModeratorCommands()) return
            val sender = rawContent.substringBefore(':', "").trim()
            if (sender.isEmpty() || sender.length > 64) return
            if (!GroupModerators.isModerator(talker, sender)) return
        }

        // 自己发的是纯文本；别人发的是 "wxid:\n正文"
        val raw = if (isSelf) rawContent else {
            val idx = rawContent.indexOf(":\n")
            if (idx >= 0) rawContent.substring(idx + 2).trim() else rawContent
        }
        val prefix = prefix()
        if (prefix.isEmpty() || !raw.startsWith(prefix)) return

        val body = raw.removePrefix(prefix).trim()
        if (body.isEmpty()) return
        // 支持「指令 @昵称」「指令@昵称」「指令 昵称」三种写法：
        // @ 可以是半角 @ 或全角 ＠，@后允许紧贴昵称（微信 @ 完选人就是这个形态）
        val atIdx = body.indexOfFirst { it == '@' || it == '＠' }
        val cmd: String
        val arg: String
        if (atIdx >= 0) {
            cmd = body.substring(0, atIdx).trim()
            arg = body.substring(atIdx + 1)
                .trimStart('@', '＠').trim()
                .replace("\u200b", "").replace("\u200c", "").replace("\ufeff", "").trim()
        } else {
            val parts = body.split(Regex("\\s+"), limit = 2)
            cmd = parts[0]
            arg = parts.getOrNull(1)?.trim().orEmpty()
        }
        if (cmd.isEmpty()) return

        currentScope.launch {
            runCatching { dispatch(talker, cmd, arg) }
                .onFailure { WeLogger.e(TAG, "command failed: $raw", it) }
        }
    }

    private suspend fun dispatch(groupId: String, cmd: String, arg: String) {
        when (cmd) {
            "踢", "kick" -> {
                if (arg.isEmpty()) return reply(groupId, "用法：${prefix()}踢 @昵称")
                val member = findMember(groupId, arg)
                    ?: return reply(groupId, "未找到成员：$arg（可在群成员列表确认昵称）")
                if (member.wxId == selfWxId()) return reply(groupId, "不能对自己执行")
                // delMember 只是把请求发出去，必须回查群成员才能确认结果
                val result = GroupMemberOps.kickAndVerify(groupId, member.wxId)
                val groupName = withContext(Dispatchers.IO) {
                    runCatching { com.Johnny.wcx.features.api.core.WeDatabaseApi.getDisplayName(groupId) }
                        .getOrDefault("")
                }
                GroupActionLog.record(groupId, groupName, member.nickname, "指令移出", result.message)
                reply(groupId, "${member.nickname}：${result.message}")
                WeLogger.i(TAG, "kick ${member.wxId} from $groupId -> ${result.message}")
            }

            "警告", "warn" -> {
                if (arg.isEmpty()) return reply(groupId, "用法：${prefix()}警告 @昵称")
                val member = findMember(groupId, arg)
                    ?: return reply(groupId, "未找到成员：$arg")
                val times = warnTimes(groupId, member.wxId)
                reply(groupId, "〔警告〕@${member.nickname} 请注意群规，已记录 $times 次违规")
            }

            "拉黑", "ban" -> {
                if (arg.isEmpty()) return reply(groupId, "用法：${prefix()}拉黑 @昵称")
                val member = findMember(groupId, arg)
                    ?: return reply(groupId, "未找到成员：$arg")
                runCatching {
                    val cur = WePrefs.getStringSetOrDef(KEY_BLACKLIST, emptySet()).toMutableSet()
                    if (cur.add(member.wxId)) WePrefs.putStringSet(KEY_BLACKLIST, cur)
                }
                reply(groupId, "已加入黑名单：${member.nickname}")
            }

            "白名单", "white" -> {
                if (arg.isEmpty()) return reply(groupId, "用法：${prefix()}白名单 @昵称")
                val member = findMember(groupId, arg)
                    ?: return reply(groupId, "未找到成员：$arg")
                runCatching {
                    val cur = WePrefs.getStringSetOrDef(KEY_EXCLUDE, emptySet()).toMutableSet()
                    if (cur.add(member.wxId)) WePrefs.putStringSet(KEY_EXCLUDE, cur)
                }
                reply(groupId, "已加入排除名单：${member.nickname}")
            }

            "查", "info" -> {
                if (arg.isEmpty()) return reply(groupId, "用法：${prefix()}查 @昵称")
                val member = findMember(groupId, arg)
                    ?: return reply(groupId, "未找到成员：$arg")
                val times = warnTimes(groupId, member.wxId)
                val black = runCatching {
                    member.wxId in WePrefs.getStringSetOrDef(KEY_BLACKLIST, emptySet())
                }.getOrDefault(false)
                reply(
                    groupId,
                    "${member.nickname}：违规 $times 次" + if (black) "，在黑名单中" else ""
                )
            }

            else -> Unit
        }
    }

    // ==================== 工具 ====================

    private suspend fun reply(groupId: String, text: String) {
        withContext(Dispatchers.IO) { runCatching { WeMessageApi.sendText(groupId, text) } }
    }

    private suspend fun findMember(groupId: String, name: String): WeContact? = withContext(Dispatchers.IO) {
        val members = runCatching { WeDatabaseApi.getGroupMembers(groupId) }.getOrDefault(emptyList())
        if (members.isEmpty()) return@withContext null

        // 1. 昵称/备注完全一致
        members.firstOrNull {
            it.nickname == name || it.remarkName == name || it.displayName == name
        }?.let { return@withContext it }

        // 2. 群昵称完全一致
        members.firstOrNull {
            runCatching { WeDatabaseApi.getGroupMemberDisplayName(groupId, it.wxId) == name }
                .getOrDefault(false)
        }?.let { return@withContext it }

        // 3. 模糊匹配，唯一命中才采用
        val fuzzy = members.filter {
            it.nickname.contains(name, ignoreCase = true) || it.remarkName.contains(name, ignoreCase = true)
        }
        if (fuzzy.size == 1) fuzzy.first() else null
    }

    private fun warnTimes(groupId: String, wxId: String): Int = runCatching {
        val root = org.json.JSONObject(WePrefs.getStringOrDef(KEY_WARN_DATA, "{}"))
        root.optJSONObject("$groupId|$wxId")?.optInt("c", 0) ?: 0
    }.getOrDefault(0)

    private fun selfWxId(): String = runCatching {
        WeDatabaseApi.getSelfProfileField(SelfProfileField.WXID) as? String
    }.getOrNull().orEmpty()

    private fun allowModeratorCommands(): Boolean =
        runCatching { WePrefs.getBoolOrDef(KEY_ALLOW_MOD, true) }.getOrDefault(true)

    private fun prefix(): String =
        runCatching { WePrefs.getStringOrDef(KEY_PREFIX, DEFAULT_PREFIX) }.getOrDefault(DEFAULT_PREFIX)

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var prefixState by remember { mutableStateOf(prefix()) }
            var allowModState by remember { mutableStateOf(allowModeratorCommands()) }
            val selfId = remember { selfWxId() }

            AlertDialogContent(
                title = { Text("群管理命令") },
                text = {
                    DefaultColumn(scrollable = true) {
                        Text("在群里发送指令即可管理成员：自己发的直接执行；协管名单里的成员发的也由我执行。")
                        Text("${prefixState}踢 @昵称")
                        Text("${prefixState}警告 @昵称")
                        Text("${prefixState}拉黑 @昵称")
                        Text("${prefixState}白名单 @昵称")
                        Text("${prefixState}查 @昵称")
                        OutlinedTextField(
                            value = prefixState,
                            onValueChange = { prefixState = it.take(3) },
                            label = { Text("指令前缀") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("当前账号：${selfId.ifBlank { "未知" }}")
                        ListItem(
                            modifier = Modifier.clickable { allowModState = !allowModState },
                            headlineContent = { Text("允许群协管发指令") },
                            supportingContent = { Text("开启后，协管名单里的成员发指令也由我执行（协管不需要是群主/管理员）") },
                            trailingContent = { androidx.compose.material3.Switch(checked = allowModState, onCheckedChange = null) }
                        )
                        ListItem(
                            headlineContent = { Text("提示") },
                            supportingContent = { Text("移出要求我是群主或管理员；失败时会回显具体原因") }
                        )
                    }
                },
                confirmButton = {
                    Button({
                        runCatching {
                            WePrefs.putString(KEY_PREFIX, prefixState.ifBlank { DEFAULT_PREFIX })
                            WePrefs.putBool(KEY_ALLOW_MOD, allowModState)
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
