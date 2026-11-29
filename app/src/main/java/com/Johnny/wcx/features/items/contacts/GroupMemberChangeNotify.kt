package com.Johnny.wcx.features.items.contacts

import com.Johnny.wcx.utils.strings.isGroupChatWxId
import android.content.ContentValues
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.TextView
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
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.api.core.WeApi
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.api.core.models.MessageType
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
import com.Johnny.wcx.utils.hookBeforeDirectly
import com.Johnny.wcx.utils.reflection.BString
import com.Johnny.wcx.utils.reflection.ClassLoaders
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.Modifiers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 群成员变动通知。
 *
 * 两条事件来源合并自原「群成员变动通知」与「群成员行为监控」：
 *
 * 1. message 表插入的群系统消息 —— 成员加入 / 退出 / 被移出（GroupSystemMsgParser 解析）；
 * 2. chatroom 表更新 —— 成员退群（memberlist 减少）、成员修改群昵称（roomdata 里 displayName 变化）。
 *
 * 输出有三种，可任意组合：
 * - 往「发生变动的那个群」发一条普通文本（模板可改）；
 * - 往「发生变动的那个群」插一条系统消息（绿色可点昵称，样式与微信原生一致）；
 * - 额外汇总推送到一个指定的通知群。
 *
 * 生效范围支持 全部群 / 白名单 / 黑名单。
 */
@Feature(
    name = "群成员变动提醒",
    categories = ["联系人与群组"],
    description = "成员加入 / 退出 / 被移出 / 修改群昵称时，用我的账号在群里发一条文字（可另插一条可点的系统提示）"
)
object GroupMemberChangeNotify : ClickableFeature(),
    IResolveDex,
    WeDatabaseListenerApi.IInsertListener,
    WeDatabaseListenerApi.IUpdateListener {

    private const val TAG = "GroupMemberChangeNotify"

    private const val MAX_HANDLED = 256
    private const val SEND_TIMEOUT_MS = 30_000L

    private const val SCOPE_ALL = 0
    private const val SCOPE_WHITELIST = 1
    private const val SCOPE_BLACKLIST = 2

    private const val PROFILE_LINK_PREFIX = "weixin://weixinhongbao/wekit/chatroom_userinfo/"
    private const val LINK_TAG = "<_wc_custom_link_"
    private const val DEFAULT_LINK_COLOR = 0xFF28C445.toInt()

    // ── 输出方式 ────────────────────────────────────────────────────────────────
    private var toCurrentGroup by WePrefs.prefOption("group_notify_to_current", true)
    // 默认关：微信原生本来就会显示「谁退出了群」，这里只是额外插一条自己造的，非必需
    private var asSystemMessage by WePrefs.prefOption("group_notify_system_msg", false)
    private var extraEnabled by WePrefs.prefOption("group_notify_extra_enabled", false)
    private var extraGroup by WePrefs.prefOption("group_notify_extra_group", "")

    // ── 事件开关 ────────────────────────────────────────────────────────────────
    private var notifyNicknameChange by WePrefs.prefOption("group_notify_nickname_change", true)

    // ── 生效范围 ────────────────────────────────────────────────────────────────
    // 默认「仅白名单」：用户打开功能却没选群时，任何群都不会发，避免在所有群里刷屏
    private var scopeMode by WePrefs.prefOption("group_notify_scope_mode", SCOPE_WHITELIST)
    private var scopeGroups by WePrefs.prefOption("group_notify_scope_groups", emptySet<String>())

    // ── 模板 ────────────────────────────────────────────────────────────────────
    private var joinTemplate by WePrefs.prefOption("group_notify_join_tpl", "【群动态】{nickname} 加入了 {group}")
    private var leaveTemplate by WePrefs.prefOption("group_notify_leave_tpl", "【群动态】{nickname} 退出了 {group}")
    private var kickTemplate by WePrefs.prefOption("group_notify_kick_tpl", "【群动态】{nickname} 被移出了 {group}")

    private val sendGate = Semaphore(2)

    private var scope: CoroutineScope? = null

    private val handledLock = Any()
    private val handledKeys = LruCache<String, Boolean>(32, 0.75f, MAX_HANDLED)

    private var lastUnparsedLogAt = 0L

    // ── 已安装的渲染兜底 ────────────────────────────────────────────────────────
    @Volatile
    private var linkRenderingInstalled = false

    private val LINK_REGEX = Regex("""<_wc_custom_link_[^>]*>([\s\S]*?)</_wc_custom_link_>""")
    private val ATTR_REGEX = Regex("""(\w+)="([^"]*)"""")

    /**
     * 点击自定义链接 → 打开成员资料页。
     * 微信自己的 URISpanHandlerSet 不认识我们伪造的 scheme，必须自己接一手。
     */
    private val methodHandleSpanClick by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = $$"com.tencent.mm.app.plugin.URISpanHandlerSet$LuckyMoneyUriSpanHandler"
            usingEqStrings(
                "MicroMsg.URISpanHandlerSet",
                "LuckyMoneyUriSpanHandler handleSpanClick() clickCallback == null"
            )
        }
    }

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
        // 渲染兜底会 hook 全局 TextView.setText，只有真的插系统消息时才需要，避免无谓开销
        if (asSystemMessage) {
            installSpanClickHook()
            installLinkRenderingFallback()
        }
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        synchronized(handledLock) { handledKeys.clear() }
        WeLogger.i(TAG, "disabled")
    }

    // ==================== 事件来源一：群系统消息（加入 / 退出 / 被移出） ====================

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val currentScope = scope ?: return

        val typeCode = values.getAsInteger("type") ?: return
        if (!GroupSystemMsgParser.isSystemMessage(typeCode)) return

        val talker = values.getAsString("talker") ?: return
        if (!talker.isGroupChatWxId) return
        if (!isGroupAllowed(talker)) return

        val rawContent = values.getAsString("content")
        val event = GroupSystemMsgParser.parse(rawContent) ?: run {
            logUnparsedSystemMessage(talker, rawContent)
            return
        }
        if (event.targets.isEmpty()) return
        if (!hasAnyOutputTarget(talker)) return

        val msgSvrId = values.getAsLong("msgSvrId") ?: 0L
        if (!markHandled("$talker|$msgSvrId|${event.kind}|${event.displayNames}")) return

        val templateSnapshot = when (event.kind) {
            GroupSystemEventKind.JOIN -> joinTemplate
            GroupSystemEventKind.LEAVE -> leaveTemplate
            GroupSystemEventKind.KICK -> kickTemplate
        }

        currentScope.launch {
            try {
                withTimeoutOrNull(SEND_TIMEOUT_MS) {
                    val groupName = obtainGroupName(talker)
                    val text = renderTemplate(
                        templateText = templateSnapshot,
                        nickname = event.displayNames,
                        groupName = groupName,
                        action = event.actionText,
                        operatorName = event.operator ?: ""
                    )
                    emit(talker = talker, wxId = event.targets.firstOrNull(), groupName = groupName, text = text)
                } ?: WeLogger.w(TAG, "notify task timeout: group=$talker")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WeLogger.e(TAG, "notify task failed: group=$talker", e)
            }
        }
    }

    // ==================== 事件来源二：chatroom 表（退群 / 改群昵称） ====================

    override fun onUpdate(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<String>?,
        conflictAlgorithm: Int
    ) {
        if (table != "chatroom") return
        val group = values.getAsString("chatroomname") ?: return
        if (!isGroupAllowed(group)) return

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

                if (newRawMembers != null && newMemberCount != null &&
                    origMemberCount > 0 && newMemberCount < origMemberCount
                ) {
                    handleMemberLeave(group, origMembers, origNames, newRawMembers)
                }
                if (notifyNicknameChange && newRoomData != null) {
                    handleNicknameChange(group, origNames, newRoomData)
                }
            }
        }.onFailure { WeLogger.e(TAG, "处理群成员变动失败", it) }
    }

    private fun handleMemberLeave(
        group: String,
        origMembers: List<String>,
        origNames: Map<String, String>,
        newRawMembers: String
    ) {
        if (!hasAnyOutputTarget(group)) return
        val newMembers = newRawMembers.split(';').toSet()
        val leavers = origMembers - newMembers

        leavers.forEach { wxId ->
            val name = origNames[wxId].orEmpty().ifEmpty { runCatching { WeDatabaseApi.getDisplayName(wxId) }.getOrDefault("") }
            val display = if (name.isNotEmpty()) "$name ($wxId)" else wxId
            if (!markHandled("$group|leave|$wxId|${System.currentTimeMillis() / 60_000}")) return@forEach
            val text = "$display 退出了群组"
            emit(talker = group, wxId = wxId, groupName = runCatching { obtainGroupName(group) }.getOrDefault(group), text = text)
        }
    }

    private fun handleNicknameChange(group: String, origNames: Map<String, String>, newRoomData: ByteArray) {
        if (!hasAnyOutputTarget(group)) return
        val newNames = parseRoomData(newRoomData)
        if (origNames.isEmpty() || newNames.isEmpty()) return

        newNames.forEach { (wxId, newName) ->
            val oldName = origNames[wxId] ?: return@forEach
            if (oldName == newName) return@forEach
            if (!markHandled("$group|nick|$wxId|$oldName|$newName")) return@forEach

            val display = runCatching { WeDatabaseApi.getDisplayName(wxId) }.getOrDefault("")
                .ifEmpty { wxId }
            val oldShow = oldName.ifEmpty { "(无)" }
            val newShow = newName.ifEmpty { "(无)" }
            val text = "$display ($wxId) 修改群昵称：$oldShow → $newShow"
            emit(talker = group, wxId = wxId, groupName = obtainGroupName(group), text = text)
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

    // ==================== 输出 ====================

    /** 是否有任何输出目标（避免没配目标还去查库/拼串）。 */
    private fun hasAnyOutputTarget(group: String): Boolean {
        if (asSystemMessage) return true
        if (toCurrentGroup) return true
        val extra = extraGroup.trim()
        return extraEnabled && extra.isGroupChatWxId && extra != group
    }

    private fun emit(talker: String, wxId: String?, groupName: String, text: String) {
        if (asSystemMessage) {
            insertSystemNotice(talker, wxId, text)
        }
        val targets = mutableListOf<String>()
        if (toCurrentGroup) targets += talker
        val extra = extraGroup.trim()
        if (extraEnabled && extra.isGroupChatWxId && extra != talker) targets += extra
        if (targets.isEmpty()) return

        val currentScope = scope ?: return
        currentScope.launch {
            for (target in targets) {
                val payload = if (target == talker) text else "[$groupName] $text"
                val ok = runCatching { sendGate.withPermit { WeMessageApi.sendText(target, payload) } }
                    .getOrDefault(false)
                if (ok) {
                    WeLogger.i(TAG, "notify sent to $target")
                } else {
                    WeLogger.e(TAG, "notify send failed: group=$target")
                }
            }
        }
    }

    /** 往群里插一条系统消息（绿色可点昵称，和微信原生「xxx 加入了群聊」同款）。 */
    private fun insertSystemNotice(group: String, wxId: String?, text: String) {
        val content = if (wxId.isNullOrBlank()) {
            escapeXml(text)
        } else {
            """<_wc_custom_link_ color="#28C445" href="$PROFILE_LINK_PREFIX$wxId">${escapeXml(text)}</_wc_custom_link_>"""
        }
        runCatching {
            WeMessageApi.createSimpleMsgInfoAndInsert(
                type = MessageType.SYSTEM.code,
                talker = group,
                content = content,
                currentTime = System.currentTimeMillis()
            )
        }.onFailure { WeLogger.e(TAG, "插入系统消息失败: ${it.message}", it) }
    }

    private fun obtainGroupName(group: String): String =
        runCatching { WeDatabaseApi.getDisplayName(group) }.getOrDefault("").ifBlank { group }

    private fun renderTemplate(
        templateText: String,
        nickname: String,
        groupName: String,
        action: String,
        operatorName: String
    ): String = templateText
        .replace("{nickname}", nickname)
        .replace("{group}", groupName)
        .replace("{action}", action)
        .replace("{operator}", operatorName)
        .replace("{time}", SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()))

    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun isGroupAllowed(group: String): Boolean = when (scopeMode) {
        SCOPE_WHITELIST -> group in scopeGroups
        SCOPE_BLACKLIST -> group !in scopeGroups
        else -> true
    }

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

    // ==================== 渲染兜底（防标签源码外露 + 点链接看资料） ====================

    private fun installSpanClickHook() {
        if (methodHandleSpanClick.isPlaceholder) {
            WeLogger.w(TAG, "URISpanHandlerSet 锚点失效，自定义链接点击将走微信默认处理")
            return
        }
        runCatching {
            methodHandleSpanClick.hookBefore {
                runCatching {
                    val url = args.getOrNull(1)?.reflekt()
                        ?.firstField {
                            type = BString
                            modifiers(Modifiers.FINAL)
                        }?.get() as? String ?: return@hookBefore
                    if (!url.startsWith(PROFILE_LINK_PREFIX)) return@hookBefore
                    val wxId = url.substringAfterLast('/')
                    val context = (args.getOrNull(0) as? View)?.context ?: return@hookBefore
                    WeApi.openContact(context, wxId, WeApi.OpenContactDestination.HOMEPAGE)
                }.onFailure { WeLogger.w(TAG, "处理自定义链接点击失败: ${it.message}") }
            }
        }.onFailure { WeLogger.e(TAG, "安装自定义链接点击 hook 失败", it) }
    }

    private fun installLinkRenderingFallback() {
        if (linkRenderingInstalled) return
        runCatching {
            val bufType = Class.forName("android.widget.TextView\$BufferType", false, ClassLoaders.HOST)
            TextView::class.java.getDeclaredMethod("setText", CharSequence::class.java, bufType)
                .hookBeforeDirectly {
                    runCatching {
                        val original = args.getOrNull(0) as? CharSequence ?: return@hookBeforeDirectly
                        val raw = original.toString()
                        if (!raw.contains(LINK_TAG)) return@hookBeforeDirectly
                        val rendered = renderCustomLinks(raw) ?: return@hookBeforeDirectly
                        // 宿主的 NeatTextView 在 setText 之后还会用「替换前」的长度做 setSpan，
                        // 直接把参数换成更短的文本会抛 setSpan 越界把主线程带走。
                        // 这里用零宽空格补齐到原长度。
                        args[0] = padToSameLength(rendered, raw.length)
                        (thisObject as? TextView)?.let { tv ->
                            if (tv.movementMethod == null) {
                                tv.movementMethod = LinkMovementMethod.getInstance()
                            }
                        }
                    }.onFailure { WeLogger.w(TAG, "自定义链接渲染失败，本条按原文显示：${it.message}") }
                }
            linkRenderingInstalled = true
            WeLogger.i(TAG, "自定义链接渲染兜底已安装")
        }.onFailure { WeLogger.e(TAG, "自定义链接渲染兜底安装失败", it) }
    }

    private fun padToSameLength(rendered: CharSequence, target: Int): CharSequence {
        if (rendered.length >= target) return rendered
        val builder = SpannableStringBuilder(rendered)
        while (builder.length < target) builder.append('\u200B')
        return builder
    }

    private fun renderCustomLinks(raw: String): CharSequence? {
        val matches = LINK_REGEX.findAll(raw).toList()
        if (matches.isEmpty()) return null
        val builder = SpannableStringBuilder()
        var cursor = 0
        for (match in matches) {
            val range = match.range
            if (range.first > cursor) builder.append(raw, cursor, range.first)
            val attrs = ATTR_REGEX.findAll(match.value)
                .associate { it.groupValues[1] to it.groupValues[2] }
            val color = attrs["color"]
                ?.let { runCatching { Color.parseColor(it) }.getOrNull() }
                ?: DEFAULT_LINK_COLOR
            val href = attrs["href"].orEmpty()
            val start = builder.length
            builder.append(match.groupValues[1])
            val end = builder.length
            builder.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val wxId = href.takeIf { it.startsWith(PROFILE_LINK_PREFIX) }?.substringAfterLast('/')
            if (!wxId.isNullOrEmpty()) {
                builder.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            runCatching {
                                WeApi.openContact(
                                    widget.context,
                                    wxId,
                                    WeApi.OpenContactDestination.HOMEPAGE
                                )
                            }.onFailure { WeLogger.w(TAG, "打开成员资料失败: ${it.message}") }
                        }

                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = color
                            ds.isUnderlineText = false
                        }
                    },
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            cursor = range.last + 1
        }
        if (cursor < raw.length) builder.append(raw, cursor, raw.length)
        return builder
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var toCurrentState by remember { mutableStateOf(toCurrentGroup) }
            var systemState by remember { mutableStateOf(asSystemMessage) }
            var extraEnabledState by remember { mutableStateOf(extraEnabled) }
            var extraGroupState by remember { mutableStateOf(extraGroup) }
            var nickState by remember { mutableStateOf(notifyNicknameChange) }
            var scopeModeState by remember { mutableStateOf(scopeMode) }
            var scopeGroupsState by remember { mutableStateOf(scopeGroups) }
            var joinState by remember { mutableStateOf(joinTemplate) }
            var leaveState by remember { mutableStateOf(leaveTemplate) }
            var kickState by remember { mutableStateOf(kickTemplate) }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }

            // 群列表查询是数据库 IO，不能放主线程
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
                            modifier = Modifier.clickable { toCurrentState = !toCurrentState },
                            trailingContent = { Switch(checked = toCurrentState, onCheckedChange = null) },
                            headlineContent = { Text("用我的账号发一条文字消息") },
                            supportingContent = {
                                Text(
                                    "谁退群/进群/被踢时，在「发生变动的那个群」里用我自己发一条文本。" +
                                        "只对下面生效范围里的群生效，不会全群都发。"
                                )
                            }
                        )
                        ListItem(
                            modifier = Modifier.clickable { systemState = !systemState },
                            trailingContent = { Switch(checked = systemState, onCheckedChange = null) },
                            headlineContent = { Text("额外插一条系统消息") },
                            supportingContent = {
                                Text("只给自己看：在群里插一条和微信原生同款的提示，昵称可点击看资料。一般不用开")
                            }
                        )
                        ListItem(
                            modifier = Modifier.clickable { extraEnabledState = !extraEnabledState },
                            trailingContent = { Switch(checked = extraEnabledState, onCheckedChange = null) },
                            headlineContent = { Text("额外推送到指定通知群") },
                            supportingContent = { Text("把多个群的变动汇总到一个管理群；发的是文本，前缀带原群名") }
                        )
                        if (extraEnabledState) {
                            ListItem(
                                modifier = Modifier.clickable {
                                    showComposeDialog(context) {
                                        SingleContactSelector(
                                            title = "选择接收通知的群聊",
                                            contacts = groups,
                                            initialSelectedWxId = extraGroupState.takeIf { it.isNotBlank() },
                                            onDismiss = onDismiss,
                                            onConfirm = { selected ->
                                                extraGroupState = selected
                                                onDismiss()
                                            }
                                        )
                                    }
                                },
                                headlineContent = { Text("选择通知群") },
                                supportingContent = {
                                    Text(
                                        if (extraGroupState.isBlank()) {
                                            "尚未选择（共 ${groups.size} 个群可选）"
                                        } else {
                                            groups.firstOrNull { it.wxId == extraGroupState }?.displayName
                                                ?: extraGroupState
                                        }
                                    )
                                }
                            )
                        }

                        ListItem(
                            modifier = Modifier.clickable { nickState = !nickState },
                            trailingContent = { Switch(checked = nickState, onCheckedChange = null) },
                            headlineContent = { Text("群昵称变更也通知") },
                            supportingContent = { Text("成员修改群昵称时同样提示：旧昵称 → 新昵称") }
                        )

                        Text("生效范围（发文本 / 插系统消息都按这里过滤）")
                        listOf(
                            Triple(SCOPE_WHITELIST, "只在我选的群里发", "推荐：只有下面选中的群会发，其它群完全不动"),
                            Triple(SCOPE_BLACKLIST, "除了我选的群，其它群都发", "适合只有少数几个群不想打扰"),
                            Triple(SCOPE_ALL, "所有群都发", "不建议：所有群都会冒出这条消息")
                        ).forEach { (mode, label, hint) ->
                            ListItem(
                                modifier = Modifier.clickable { scopeModeState = mode },
                                trailingContent = {
                                    Switch(checked = scopeModeState == mode, onCheckedChange = null)
                                },
                                headlineContent = { Text(label) },
                                supportingContent = { Text(hint) }
                            )
                        }
                        if (scopeModeState != SCOPE_ALL) {
                            val pickerTitle = if (scopeModeState == SCOPE_WHITELIST) "选择白名单群" else "选择黑名单群"
                            ListItem(
                                modifier = Modifier.clickable {
                                    showComposeDialog(context) {
                                        ContactsSelector(
                                            title = pickerTitle,
                                            contacts = groups,
                                            initialSelectedWxIds = scopeGroupsState,
                                            onDismiss = onDismiss,
                                            onConfirm = { selected ->
                                                scopeGroupsState = selected
                                                onDismiss()
                                            }
                                        )
                                    }
                                },
                                headlineContent = { Text(pickerTitle) },
                                supportingContent = {
                                    Text(
                                        if (scopeGroupsState.isEmpty()) {
                                            "还没选群 —— 现在不会在任何群发消息，点这里选择"
                                        } else {
                                            "已选 ${scopeGroupsState.size} 个群：点这里修改"
                                        }
                                    )
                                }
                            )
                            // 单选快捷入口：只想盯一个群时不用进多选列表
                            if (scopeModeState == SCOPE_WHITELIST) {
                                ListItem(
                                    modifier = Modifier.clickable {
                                        showComposeDialog(context) {
                                            SingleContactSelector(
                                                title = "快速加一个群",
                                                contacts = groups.filter { it.wxId !in scopeGroupsState },
                                                initialSelectedWxId = null,
                                                onDismiss = onDismiss,
                                                onConfirm = { selected ->
                                                    if (selected.isNotBlank()) {
                                                        scopeGroupsState = scopeGroupsState + selected
                                                    }
                                                    onDismiss()
                                                }
                                            )
                                        }
                                    },
                                    headlineContent = { Text("＋ 快速加一个群") },
                                    supportingContent = { Text("只盯一个群时用这个，点一次就加进名单") }
                                )
                            }
                        }

                        Text("要发什么话（群里就发这条文字）")
                        Text("可用变量：{nickname} 成员昵称、{group} 群名、{action} 动作、{operator} 操作者、{time} 时间")
                        OutlinedTextField(
                            value = joinState,
                            onValueChange = { joinState = it },
                            label = { Text("有人进群时发") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        TemplatePreview(joinState, "【群动态】{nickname} 加入了 {group}")
                        OutlinedTextField(
                            value = leaveState,
                            onValueChange = { leaveState = it },
                            label = { Text("有人退群时发") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        TemplatePreview(leaveState, "【群动态】{nickname} 退出了 {group}")
                        OutlinedTextField(
                            value = kickState,
                            onValueChange = { kickState = it },
                            label = { Text("有人被踢时发") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        TemplatePreview(kickState, "【群动态】{nickname} 被移出了 {group}")
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        toCurrentGroup = toCurrentState
                        asSystemMessage = systemState
                        extraEnabled = extraEnabledState
                        extraGroup = extraGroupState
                        notifyNicknameChange = nickState
                        scopeMode = scopeModeState
                        scopeGroups = scopeGroupsState
                        joinTemplate = joinState.ifBlank { "【群动态】{nickname} 加入了 {group}" }
                        leaveTemplate = leaveState.ifBlank { "【群动态】{nickname} 退出了 {group}" }
                        kickTemplate = kickState.ifBlank { "【群动态】{nickname} 被移出了 {group}" }
                        // 刚打开「插系统消息」时把渲染兜底补上（onEnable 时它是关的）
                        if (systemState) {
                            scope?.launch {
                                runCatching {
                                    installSpanClickHook()
                                    installLinkRenderingFallback()
                                }.onFailure { WeLogger.e(TAG, "补装渲染兜底失败", it) }
                            }
                        }
                        WeLogger.i(TAG, "settings saved")
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }

    /** 「群里会发：张三 退出了 示例群」——让用户不用猜模板效果。 */
    @Composable
    private fun TemplatePreview(text: String, fallback: String) {
        val preview = text.ifBlank { fallback }
            .replace("{nickname}", "张三")
            .replace("{group}", "示例群")
            .replace("{action}", "退出")
            .replace("{operator}", "李四")
            .replace("{time}", "20:00")
        Text(
            "群里会发：$preview",
            fontSize = 12.sp,
            color = WxPalette.textSecondary(),
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp)
        )
    }
}
