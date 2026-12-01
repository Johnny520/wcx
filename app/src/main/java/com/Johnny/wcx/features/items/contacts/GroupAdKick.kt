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
import com.Johnny.wcx.features.items.chat.GroupMemberBlock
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
import org.json.JSONObject

/**
 * 群广告清理（群规执行）：识别群内指定类型的推广内容，按「警告 → 累计 → 处置」的流程处理。
 *
 * 对齐微X 的群管理模型（autoban_enable / ban_timelimited / permaban / max_mod_ban）：
 * 先按群规警告，累计到上限后执行处置动作；处置动作可选「本地屏蔽」或「移出群聊」。
 *
 * ## 为什么不是「撤回」
 * 微信撤回接口只能撤自己发的、2 分钟内的消息，**无法撤回他人消息**，群主/管理员也没有这个能力。
 * 所以这里走「警告 → 累计 → 本地屏蔽 / 移出群聊」。
 *
 * ## 配置层级
 * 1. 全局：识别类型、处理方式、警告次数、文案、生效群；
 * 2. 单群覆盖：某个群可以单独指定识别类型 / 处理方式 / 次数（不设则继承全局）。
 */
@Feature(
    name = "群广告清理",
    categories = ["联系人与群组"],
    description = "识别链接/公众号/小程序/名片/文件/手机号/关键词等推广内容，先警告 N 次再本地屏蔽或移出群聊，支持逐群单独配置"
)
object GroupAdKick : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "GroupAdKick"

    // ---------- 全局配置 ----------
    private const val KEY_GROUPS = "group_ad_kick_groups"
    private const val KEY_TYPES = "group_ad_kick_types"
    private const val KEY_MODE = "group_ad_kick_mode"
    private const val KEY_WARN_LIMIT = "group_ad_kick_warn_limit"
    private const val KEY_WARN_TEXT = "group_ad_kick_warn_text"
    private const val KEY_RESET_HOURS = "group_ad_kick_reset_hours"
    private const val KEY_WARN_DATA = "group_ad_kick_warn_data"
    private const val KEY_KEYWORDS = "group_ad_kick_keywords"
    private const val KEY_WHITELIST = "group_ad_kick_whitelist"
    private const val KEY_MAX_LEN = "group_ad_kick_max_length"
    private const val KEY_BURST_COUNT = "group_ad_kick_burst_count"
    private const val KEY_BURST_SEC = "group_ad_kick_burst_seconds"
    private const val KEY_ADD_BLACKLIST = "group_ad_kick_add_blacklist"
    private const val KEY_BLACKLIST = "group_ad_kick_blacklist"

    // ---------- 单群覆盖（suffix: types / mode / limit） ----------
    private const val KEY_GROUP_PREFIX = "group_ad_kick_g_"

    private const val DEFAULT_WARN_LIMIT = 3
    private const val DEFAULT_WARN_TEXT =
        "%name% 请注意：群内禁止发送此类内容（%count%/%limit%），达到上限将被处理"
    private const val DEFAULT_RESET_HOURS = 72
    private const val MAX_WARN_ENTRIES = 500
    private const val MAX_PER_MINUTE = 5

    /** 识别类型下标 */
    private const val C_LINK = 0
    private const val C_MP_ARTICLE = 1
    private const val C_MINI_PROGRAM = 2
    private const val C_CARD = 3
    private const val C_FILE = 4
    private const val C_IMAGE = 5
    private const val C_PHONE = 6
    private const val C_WXID = 7
    private const val C_KEYWORD = 8
    private const val C_FLOOD_LONG = 9
    private const val C_FLOOD_BURST = 10
    /** 内部类型：命中黑名单，不参与类型勾选 */
    private const val C_BLACKLIST = 99

    private val TYPE_LABELS = listOf(
        "网页链接",
        "公众号文章",
        "小程序",
        "名片",
        "文件",
        "图片",
        "手机号",
        "微信号 / QQ 号",
        "自定义关键词",
        "超长消息（炸群）",
        "连续刷屏"
    )

    /** 处理方式下标 */
    private const val MODE_WARN_ONLY = 0
    private const val MODE_WARN_THEN_BLOCK = 1
    private const val MODE_WARN_THEN_KICK = 2
    private const val MODE_BLOCK = 3
    private const val MODE_KICK = 4

    private val MODE_LABELS = listOf(
        "仅提醒（不处理）",
        "警告 N 次后本地屏蔽",
        "警告 N 次后移出群聊",
        "直接本地屏蔽",
        "直接移出群聊"
    )

    private val DEFAULT_TYPES = setOf(
        C_LINK.toString(), C_MP_ARTICLE.toString(), C_MINI_PROGRAM.toString(),
        C_CARD.toString(), C_FILE.toString()
    )

    private const val MSG_TYPE_TEXT = 1
    private const val MSG_TYPE_IMAGE = 3
    private const val MSG_TYPE_APP = 49

    private val PHONE_REGEX = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
    private val WXID_REGEX = Regex("""(?i)(wxid_[a-z0-9]{6,}|qq\s*[:：]?\s*\d{5,11}|vx\s*[:：]?\s*[a-z0-9_-]{5,20}|微信\s*[:：]?\s*[a-z0-9_-]{5,20})""")

    private var scope: CoroutineScope? = null
    private val handleTimes = HashMap<String, ArrayDeque<Long>>()
    private val burstTimes = HashMap<String, ArrayDeque<Long>>()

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

        val types = typesFor(talker)
        if (types.isEmpty()) return

        val msgType = values.getAsInteger("type") ?: return
        val raw = values.getAsString("content") ?: return

        val sender = raw.substringBefore(':', "").trim()
        if (sender.isEmpty() || sender.length > 64 || sender.any { it == ' ' || it == '\n' }) return
        if (sender in excludedMembers()) return

        // 白名单词命中：不处理
        val content = textBody(raw)
        val whitelist = splitWords(WePrefs.getStringOrDef(KEY_WHITELIST, ""))
        if (whitelist.isNotEmpty() && whitelist.any { content.contains(it, ignoreCase = true) }) return

        val black = blacklist().contains(sender)
        val category = if (black) {
            C_BLACKLIST
        } else {
            detectCategory(msgType, raw) ?: detectFlood(talker, sender, raw)
        } ?: return

        // 黑名单成员不看类型开关，其余按本群启用的类型过滤
        if (category != C_BLACKLIST && category.toString() !in types) return

        val createTime = runCatching { values.getAsLong("createTime") }.getOrNull()
        if (createTime != null && System.currentTimeMillis() / 1000 - createTime > 60) return
        if (!tryConsumeQuota(talker)) return

        val mode = modeFor(talker)
        val limit = limitFor(talker)
        val count = bumpWarn(talker, sender)
        val typeLabel = if (category == C_BLACKLIST) "在黑名单中" else TYPE_LABELS.getOrNull(category) ?: "违规消息"

        // 判定是否到达处置点（limit = 0 表示首次即处置）
        val overLimit = limit <= 0 || count >= limit
        val willPunish = when (mode) {
            MODE_WARN_ONLY -> false
            MODE_WARN_THEN_BLOCK, MODE_WARN_THEN_KICK -> overLimit
            MODE_BLOCK, MODE_KICK -> true
            else -> false
        }

        currentScope.launch {
            runCatching {
                if (!willPunish) {
                    if (mode != MODE_WARN_ONLY || count <= 1) {
                        sendWarn(talker, sender, typeLabel, count, limit)
                    }
                    WeLogger.i(TAG, "warn ${count}/${limit} mode=$mode sender=$sender group=$talker")
                    return@runCatching
                }
                val blocked = mode == MODE_WARN_THEN_BLOCK || mode == MODE_BLOCK
                val outcome = if (blocked) {
                    // 本地屏蔽实际由「群内屏蔽指定成员」执行；那个功能没开的时候，
                    // 这里写进去的规则永远不会生效，必须先把依赖打开，否则就是假屏蔽。
                    if (!GroupMemberBlock.isEnabled) {
                        runCatching { GroupMemberBlock.applyToggle(true) }
                            .onFailure { WeLogger.e(TAG, "enable GroupMemberBlock failed", it) }
                    }
                    if (GroupMemberBlock.isEnabled) {
                        val ok = GroupMemberBlock.blockMember(talker, sender, hide = true)
                        if (ok) "已在本机屏蔽（只有自己看不到他的消息）" else "本机屏蔽写入失败"
                    } else {
                        "本机屏蔽未生效：请先开启「群内屏蔽指定成员」"
                    }
                } else {
                    GroupMemberOps.kickAndVerify(talker, sender).message
                }
                if (addToBlacklist()) blacklistAdd(sender)
                val memberName = displayName(talker, sender)
                val groupName = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getDisplayName(talker) }.getOrDefault("")
                }
                GroupActionLog.record(talker, groupName, memberName, typeLabel, outcome)
                withContext(Dispatchers.IO) {
                    WeMessageApi.sendText(talker, "〔群规处理〕$memberName 因$typeLabel $outcome")
                }
                resetWarn(talker, sender)
                WeLogger.i(TAG, "handled mode=$mode type=$category sender=$sender group=$talker")
            }.onFailure { WeLogger.e(TAG, "handle failed", it) }
        }
    }

    /**
     * 炸群 / 刷屏判定（对应微X 的防炸群 bomb_prevention）：
     * 1. 单条消息长度超过阈值；
     * 2. 窗口期内连续发送达到阈值。
     */
    private fun detectFlood(groupId: String, sender: String, raw: String): Int? {
        val body = textBody(raw)
        val maxLen = maxLength()
        if (maxLen in 1..20000 && body.length > maxLen) return C_FLOOD_LONG

        val count = burstCount()
        val seconds = burstSeconds()
        if (count in 2..50 && seconds in 1..600) {
            val key = "$groupId|$sender"
            val now = System.currentTimeMillis()
            val queue = synchronized(burstTimes) {
                burstTimes.getOrPut(key) { ArrayDeque() }
            }
            synchronized(queue) {
                while (queue.isNotEmpty() && now - queue.first() > seconds * 1000L) queue.removeFirst()
                queue.addLast(now)
                if (queue.size >= count) {
                    queue.clear()
                    return C_FLOOD_BURST
                }
            }
        }
        return null
    }

    // ==================== 识别 ====================

    private fun detectCategory(msgType: Int, raw: String): Int? {
        // 这里只做「这是什么类型」，是否启用由调用方的 typesFor(talker) 判断，
        // 否则单群覆盖（某群单独启用手机号/图片）会被全局开关挡掉。
        if (msgType == MSG_TYPE_IMAGE) return C_IMAGE
        if (msgType == MSG_TYPE_APP) {
            val sub = appMsgType(raw)
            val type = when (sub) {
                5 -> if (raw.contains("mp.weixin.qq.com", ignoreCase = true)) C_MP_ARTICLE else C_LINK
                33, 36 -> C_MINI_PROGRAM
                42 -> C_CARD
                6, 74 -> C_FILE
                else -> return null
            }
            return type
        }
        if (msgType != MSG_TYPE_TEXT) return null
        val body = textBody(raw)
        if (body.isBlank()) return null
        if (PHONE_REGEX.containsMatchIn(body)) return C_PHONE
        if (WXID_REGEX.containsMatchIn(body)) return C_WXID
        val words = splitWords(WePrefs.getStringOrDef(KEY_KEYWORDS, ""))
        if (words.any { body.contains(it, ignoreCase = true) }) return C_KEYWORD
        return null
    }

    /** "wxid_xxx:\n正文" → 正文 */
    private fun textBody(raw: String): String {
        val idx = raw.indexOf(":\n")
        return if (idx >= 0) raw.substring(idx + 2) else raw.substringAfter(':', raw)
    }

    private fun appMsgType(content: String): Int? =
        runCatching { Regex("<type>(\\d+)</type>").find(content)?.groupValues?.get(1)?.toIntOrNull() }
            .getOrNull()

    private fun splitWords(raw: String): List<String> =
        raw.split(',', '，', '\n', '|')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 32 }

    private suspend fun displayName(groupId: String, wxId: String): String =
        withContext(Dispatchers.IO) {
            runCatching { WeDatabaseApi.getGroupMemberDisplayName(groupId, wxId) }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: wxId
        }

    private suspend fun sendWarn(groupId: String, sender: String, kind: String, count: Int, limit: Int) {
        val template = warnText()
        if (template.isBlank()) return
        val text = template
            .replace("%name%", displayName(groupId, sender))
            .replace("%kind%", kind)
            .replace("%count%", if (limit <= 0) count.toString() else count.toString())
            .replace("%limit%", limit.toString())
        withContext(Dispatchers.IO) { WeMessageApi.sendText(groupId, text) }
    }

    // ==================== 违规计数 ====================

    private fun bumpWarn(groupId: String, sender: String): Int = synchronized(this) {
        val now = System.currentTimeMillis()
        val resetMs = resetHours().coerceIn(1, 24 * 30) * 3_600_000L
        val root = runCatching { JSONObject(WePrefs.getStringOrDef(KEY_WARN_DATA, "{}")) }
            .getOrDefault(JSONObject())

        val keys = root.keys().asSequence().toList()
        for (k in keys) {
            val rec = root.optJSONObject(k) ?: continue
            if (now - rec.optLong("t", 0) > resetMs) root.remove(k)
        }
        if (root.length() > MAX_WARN_ENTRIES) {
            val sorted = root.keys().asSequence().sortedBy { root.optJSONObject(it)?.optLong("t", 0) ?: 0 }
            sorted.take(root.length() - MAX_WARN_ENTRIES).forEach { root.remove(it) }
        }

        val key = "$groupId|$sender"
        val rec = root.optJSONObject(key)
        var count = 0
        if (rec != null && now - rec.optLong("t", 0) <= resetMs) count = rec.optInt("c", 0)
        count++
        root.put(key, JSONObject().put("c", count).put("t", now))
        runCatching { WePrefs.putString(KEY_WARN_DATA, root.toString()) }
            .onFailure { WeLogger.e(TAG, "save warn data failed", it) }
        count
    }

    private fun resetWarn(groupId: String, sender: String) = synchronized(this) {
        runCatching {
            val root = JSONObject(WePrefs.getStringOrDef(KEY_WARN_DATA, "{}"))
            root.remove("$groupId|$sender")
            WePrefs.putString(KEY_WARN_DATA, root.toString())
        }.onFailure { WeLogger.e(TAG, "reset warn failed", it) }
    }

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

    // ==================== 配置读取 ====================

    private fun gKey(groupId: String, suffix: String) = KEY_GROUP_PREFIX + groupId + "_" + suffix

    private fun enabledGroups(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_GROUPS, emptySet()) }.getOrDefault(emptySet())

    private fun enabledTypes(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_TYPES, DEFAULT_TYPES) }.getOrDefault(DEFAULT_TYPES)

    private fun excludedMembers(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef("group_manage_exclude_members", emptySet()) }
            .getOrDefault(emptySet())

    private fun warnText(): String =
        runCatching { WePrefs.getStringOrDef(KEY_WARN_TEXT, DEFAULT_WARN_TEXT) }.getOrDefault(DEFAULT_WARN_TEXT)

    private fun resetHours(): Int =
        runCatching { WePrefs.getIntOrDef(KEY_RESET_HOURS, DEFAULT_RESET_HOURS) }.getOrDefault(DEFAULT_RESET_HOURS)

    private fun maxLength(): Int =
        runCatching { WePrefs.getIntOrDef(KEY_MAX_LEN, 800) }.getOrDefault(800)

    private fun burstCount(): Int =
        runCatching { WePrefs.getIntOrDef(KEY_BURST_COUNT, 6) }.getOrDefault(6)

    private fun burstSeconds(): Int =
        runCatching { WePrefs.getIntOrDef(KEY_BURST_SEC, 10) }.getOrDefault(10)

    private fun addToBlacklist(): Boolean =
        runCatching { WePrefs.getBoolOrDef(KEY_ADD_BLACKLIST, true) }.getOrDefault(true)

    private fun blacklist(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_BLACKLIST, emptySet()) }.getOrDefault(emptySet())

    private fun blacklistAdd(wxId: String) {
        runCatching {
            val cur = blacklist().toMutableSet()
            if (cur.size > 2000) cur.clear()
            if (cur.add(wxId)) WePrefs.putStringSet(KEY_BLACKLIST, cur)
        }.onFailure { WeLogger.e(TAG, "blacklist add failed", it) }
    }

    private fun globalMode(): Int =
        runCatching { WePrefs.getIntOrDef(KEY_MODE, MODE_WARN_THEN_BLOCK) }.getOrDefault(MODE_WARN_THEN_BLOCK)

    private fun globalLimit(): Int =
        runCatching { WePrefs.getIntOrDef(KEY_WARN_LIMIT, DEFAULT_WARN_LIMIT) }.getOrDefault(DEFAULT_WARN_LIMIT)

    /** 单群覆盖优先，未设置（-1）则继承全局 */
    private fun modeFor(groupId: String): Int {
        val v = runCatching { WePrefs.getIntOrDef(gKey(groupId, "mode"), -1) }.getOrDefault(-1)
        return (if (v >= 0) v else globalMode()).coerceIn(MODE_WARN_ONLY, MODE_KICK)
    }

    private fun limitFor(groupId: String): Int {
        val v = runCatching { WePrefs.getIntOrDef(gKey(groupId, "limit"), -1) }.getOrDefault(-1)
        return (if (v >= 0) v else globalLimit()).coerceIn(0, 20)
    }

    private fun typesFor(groupId: String): Set<String> {
        val v = runCatching { WePrefs.getStringSetOrDef(gKey(groupId, "types"), emptySet()) }
            .getOrDefault(emptySet())
        return if (v.isEmpty()) enabledTypes() else v
    }

    private fun hasGroupOverride(groupId: String): Boolean =
        runCatching { WePrefs.getIntOrDef(gKey(groupId, "mode"), -1) }.getOrDefault(-1) >= 0

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        val activity: ComponentActivity = context
        showComposeDialog(activity) {
            val closeRoot: () -> Unit = onDismiss
            var typesState by remember { mutableStateOf(enabledTypes()) }
            var modeState by remember { mutableStateOf(globalMode()) }
            var groupsState by remember { mutableStateOf(enabledGroups()) }
            var limitState by remember { mutableStateOf(globalLimit().toString()) }
            var warnTextState by remember { mutableStateOf(warnText()) }
            var resetState by remember { mutableStateOf(resetHours().toString()) }
            var keywordsState by remember { mutableStateOf(WePrefs.getStringOrDef(KEY_KEYWORDS, "")) }
            var whitelistState by remember { mutableStateOf(WePrefs.getStringOrDef(KEY_WHITELIST, "")) }
            var maxLenState by remember { mutableStateOf(maxLength().toString()) }
            var burstCountState by remember { mutableStateOf(burstCount().toString()) }
            var burstSecState by remember { mutableStateOf(burstSeconds().toString()) }
            var addBlackState by remember { mutableStateOf(addToBlacklist()) }
            var blackState by remember { mutableStateOf(blacklist()) }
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
                                showComposeDialog(activity) {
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
                                Text(if (groupsState.isEmpty()) "未选择（不会执行）" else "${groupsState.size} 个群")
                            }
                        )

                        Text("识别哪些内容")
                        TYPE_LABELS.forEachIndexed { index, label ->
                            val key = index.toString()
                            ListItem(
                                modifier = Modifier.clickable {
                                    typesState = if (key in typesState) typesState - key else typesState + key
                                },
                                headlineContent = { Text(label) },
                                supportingContent = {
                                    Text(
                                        when (index) {
                                            C_PHONE -> "匹配 11 位手机号"
                                            C_WXID -> "匹配 wxid_ / QQ / 微信：xxx，误判偏高"
                                            C_KEYWORD -> "匹配下方自定义关键词"
                                            C_IMAGE -> "所有图片，误判最高，建议不选"
                                            else -> ""
                                        }
                                    )
                                },
                                trailingContent = { Switch(checked = key in typesState, onCheckedChange = null) }
                            )
                        }

                        OutlinedTextField(
                            value = keywordsState,
                            onValueChange = { keywordsState = it },
                            label = { Text("自定义关键词（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = whitelistState,
                            onValueChange = { whitelistState = it },
                            label = { Text("白名单词（命中不处理，逗号分隔）") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = maxLenState,
                            onValueChange = { maxLenState = it.filter { c -> c.isDigit() }.take(5) },
                            label = { Text("单条超长判定（字符数，0 关闭）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = burstCountState,
                            onValueChange = { burstCountState = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("刷屏判定：窗口内消息条数（0 关闭）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = burstSecState,
                            onValueChange = { burstSecState = it.filter { c -> c.isDigit() }.take(3) },
                            label = { Text("刷屏判定：窗口秒数") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        ListItem(
                            modifier = Modifier.clickable { addBlackState = !addBlackState },
                            headlineContent = { Text("处置后加入黑名单") },
                            supportingContent = { Text("拉黑后该成员再发言/进群会直接按规则处理") },
                            trailingContent = { Switch(checked = addBlackState, onCheckedChange = null) }
                        )
                        ListItem(
                            modifier = Modifier.clickable {
                                if (blackState.isNotEmpty()) {
                                    blackState = emptySet()
                                    runCatching { WePrefs.putStringSet(KEY_BLACKLIST, emptySet()) }
                                    showToast(context, "已清空黑名单")
                                } else {
                                    showToast(context, "黑名单为空")
                                }
                            },
                            headlineContent = { Text("黑名单") },
                            supportingContent = { Text("${blackState.size} 人，点击清空") }
                        )

                        Text("怎么处理")
                        MODE_LABELS.forEachIndexed { index, label ->
                            ListItem(
                                modifier = Modifier.clickable { modeState = index },
                                headlineContent = { Text(label) },
                                supportingContent = {
                                    Text(
                                        when (index) {
                                            MODE_WARN_ONLY -> "每次命中都发提醒，不移出也不屏蔽"
                                            MODE_WARN_THEN_BLOCK -> "未达次数先提醒，达到后本机屏蔽（对方无感）"
                                            MODE_WARN_THEN_KICK -> "未达次数先提醒，达到后移出群聊（需群主/管理员）"
                                            MODE_BLOCK -> "命中即本机屏蔽，不发提醒"
                                            else -> "命中即移出群聊（需群主/管理员）"
                                        }
                                    )
                                },
                                trailingContent = { if (modeState == index) Text("✓") }
                            )
                        }
                        OutlinedTextField(
                            value = limitState,
                            onValueChange = { limitState = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("警告次数（达到后处置，0 为首次即处置）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = warnTextState,
                            onValueChange = { warnTextState = it },
                            label = { Text("警告文案") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("%name% 昵称 · %kind% 类型 · %count% 次数 · %limit% 上限")

                        OutlinedTextField(
                            value = resetState,
                            onValueChange = { resetState = it.filter { c -> c.isDigit() }.take(3) },
                            label = { Text("违规记录清零（小时）") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(activity) {
                                    ContactsSelector(
                                        title = "排除成员（不处理）",
                                        contacts = groups.flatMap { g ->
                                            runCatching { WeDatabaseApi.getGroupMembers(g.wxId) }.getOrDefault(emptyList())
                                        }.distinctBy { it.wxId },
                                        initialSelectedWxIds = excludedMembers(),
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            runCatching { WePrefs.putStringSet("group_manage_exclude_members", selected) }
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("排除成员") },
                            supportingContent = { Text("白名单成员，发言不处理") }
                        )

                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(activity) {
                                    ContactsSelector(
                                        title = "选择群，单独配置",
                                        contacts = groups,
                                        initialSelectedWxIds = emptySet(),
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            onDismiss()
                                            val gid = selected.firstOrNull()
                                            if (gid != null) {
                                                // 先关主面板，再打开单群规则，避免多层弹窗后退不出去
                                                runCatching { closeRoot() }
                                                runCatching {
                                                    activity.window?.decorView?.postDelayed({
                                                        openGroupConfig(activity, gid) { onClick(activity) }
                                                    }, 150L)
                                                }.onFailure { openGroupConfig(activity, gid) { onClick(activity) } }
                                            }
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("单群单独配置") },
                            supportingContent = { Text("某个群单独设置识别类型 / 处理方式 / 次数，不设则跟随全局") }
                        )
                    }
                },
                confirmButton = {
                    Button({
                        runCatching {
                            WePrefs.putStringSet(KEY_GROUPS, groupsState)
                            WePrefs.putStringSet(KEY_TYPES, typesState)
                            WePrefs.putInt(KEY_MODE, modeState.coerceIn(MODE_WARN_ONLY, MODE_KICK))
                            WePrefs.putInt(KEY_WARN_LIMIT, limitState.toIntOrNull()?.coerceIn(0, 20) ?: DEFAULT_WARN_LIMIT)
                            WePrefs.putString(KEY_WARN_TEXT, warnTextState.ifBlank { DEFAULT_WARN_TEXT })
                            WePrefs.putInt(KEY_RESET_HOURS, resetState.toIntOrNull()?.coerceIn(1, 720) ?: DEFAULT_RESET_HOURS)
                            WePrefs.putString(KEY_KEYWORDS, keywordsState)
                            WePrefs.putString(KEY_WHITELIST, whitelistState)
                            WePrefs.putInt(KEY_MAX_LEN, maxLenState.toIntOrNull()?.coerceIn(0, 20000) ?: 800)
                            WePrefs.putInt(KEY_BURST_COUNT, burstCountState.toIntOrNull()?.coerceIn(0, 50) ?: 6)
                            WePrefs.putInt(KEY_BURST_SEC, burstSecState.toIntOrNull()?.coerceIn(1, 600) ?: 10)
                            WePrefs.putBool(KEY_ADD_BLACKLIST, addBlackState)
                            showToast(context, if (groupsState.isEmpty()) "未选择生效群，不会执行" else "已保存")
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

    /**
     * 单群单独配置。供「群聊管理」单群页直接跳转。
     */
    fun openGroupConfig(context: ComponentActivity, groupId: String, onBack: (() -> Unit)? = null) {
        val activity: ComponentActivity = context
        showComposeDialog(activity) {
            var custom by remember { mutableStateOf(hasGroupOverride(groupId)) }
            var modeState by remember { mutableStateOf(modeFor(groupId)) }
            var limitState by remember { mutableStateOf(limitFor(groupId).toString()) }
            var typesState by remember { mutableStateOf(typesFor(groupId)) }

            AlertDialogContent(
                title = { Text("本群规则") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable {
                                onDismiss()
                                onBack?.invoke()
                            },
                            headlineContent = { Text("‹ 返回群广告清理") }
                        )
                        ListItem(
                            modifier = Modifier.clickable { custom = !custom },
                            headlineContent = { Text("本群单独配置") },
                            supportingContent = { Text(if (custom) "已启用，不跟随全局" else "跟随全局设置") },
                            trailingContent = { Switch(checked = custom, onCheckedChange = null) }
                        )
                        if (!custom) {
                            Text("关闭后本群将使用全局的识别类型、处理方式与警告次数。")
                            Text("群：$groupId")
                        } else {
                        Text("识别哪些内容")
                        TYPE_LABELS.forEachIndexed { index, label ->
                            val key = index.toString()
                            ListItem(
                                modifier = Modifier.clickable {
                                    typesState = if (key in typesState) typesState - key else typesState + key
                                },
                                headlineContent = { Text(label) },
                                trailingContent = { Switch(checked = key in typesState, onCheckedChange = null) }
                            )
                        }
                        Text("处理方式")
                        MODE_LABELS.forEachIndexed { index, label ->
                            ListItem(
                                modifier = Modifier.clickable { modeState = index },
                                headlineContent = { Text(label) },
                                trailingContent = { if (modeState == index) Text("✓") }
                            )
                        }
                        OutlinedTextField(
                            value = limitState,
                            onValueChange = { limitState = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("警告次数（0 为首次即处置）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        }
                    }
                },
                confirmButton = {
                    Button({
                        runCatching {
                            if (custom) {
                                WePrefs.putInt(gKey(groupId, "mode"), modeState.coerceIn(MODE_WARN_ONLY, MODE_KICK))
                                WePrefs.putInt(
                                    gKey(groupId, "limit"),
                                    limitState.toIntOrNull()?.coerceIn(0, 20) ?: DEFAULT_WARN_LIMIT
                                )
                                WePrefs.putStringSet(gKey(groupId, "types"), typesState)
                                showToast(context, "已保存本群规则")
                            } else {
                                // 用 -1 / 空集合表示继承全局
                                WePrefs.putInt(gKey(groupId, "mode"), -1)
                                WePrefs.putInt(gKey(groupId, "limit"), -1)
                                WePrefs.putStringSet(gKey(groupId, "types"), emptySet())
                                showToast(context, "已改为跟随全局")
                            }
                        }.onFailure {
                            WeLogger.e(TAG, "save group config failed", it)
                            showToast(context, "保存失败：" + it.message)
                        }
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }

    private fun Modifier.fillMaxWidth(): Modifier = this.then(Modifier)
}
