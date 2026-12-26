package com.Johnny.wcx.ai

import com.Johnny.wcx.ai.group.GroupTranscript
import com.Johnny.wcx.features.ai.AiConfig
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.models.WeMessage
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Galgame-Wechat 的 AI 引擎。
 *
 * 读取当前会话（单聊 / 群聊）最近 n 句对话，交给全局 AI 接口生成 3 条简短回复选项。
 *
 * - 只读：不写任何数据库 / 档案，只做「读最近 n 句 -> 请求模型 -> 解析 JSON」；
 * - 模型配置复用 [AiConfig]：与 AI 自动回复 / 智能建议同一份接口配置；
 * - 阻塞调用：查库与 HTTP 都在当前线程完成，调用方必须放在 IO 线程 / 协程里；
 * - 解析容错：模型返回 JSON 对象 / JSON 数组 / 多行纯文本都能兜底取出 3 条回复。
 */
object GalgameEngine {

    private const val TAG = "GalgameEngine"

    /** 一次最多读取的历史句数上限。 */
    private const val MAX_HISTORY_COUNT = 100

    /** 单条回复展示上限：模型偶尔写长，截断避免卡片过高。 */
    private const val MAX_REPLY_CHARS = 60

    data class Result(
        val replies: List<String> = emptyList(),
        val error: String? = null,
    )

    /** 会话最近是否有可用的聊天消息（避免在没有记录的会话弹空卡片）。 */
    fun hasRecentMessages(talker: String): Boolean = loadLines(talker, 1, talker.isGroupChatWxId).isNotEmpty()

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 生成 3 条回复选项。
     *
     * @param talker 会话 id（单聊 wxid / 群聊 xxx@chatroom）
     * @param historyCount 联想最近多少句对话（n）
     * @param shouldStop 调用方是否已不需要结果：在请求前后各查一次，命中则丢弃结果。
     */
    fun generate(
        talker: String,
        historyCount: Int,
        shouldStop: () -> Boolean = { false },
    ): Result {
        if (talker.isBlank()) return Result(error = "会话为空")
        // 不检查 AI 助手总开关：Galgame-Wechat 是独立功能，开关在功能本身，
        // 只要配置了 AI 接口就应该可用；请求侧用 ignoreMaster = true 放行。
        if (!AiConfig.isConfigured) {
            return Result(error = "AI 接口未配置，请到「AI 助手 -> 设置 -> AI 配置」填写")
        }
        val count = historyCount.coerceIn(1, MAX_HISTORY_COUNT)
        val isGroup = talker.isGroupChatWxId
        val lines = loadLines(talker, count, isGroup)
        if (lines.isEmpty()) return Result(error = "最近没有可用的聊天记录")

        val transcript = lines.joinToString("\n") { line ->
            "[${line.time}] ${line.speaker}: ${line.text}"
        }
        val peerLabel = if (isGroup) "群聊（${displayName(talker)}）" else displayName(talker)
        val messages = listOf(
            AiConfig.ChatMessage(role = "system", content = systemPrompt()),
            AiConfig.ChatMessage(role = "user", content = userPrompt(peerLabel, count, transcript)),
        )
        if (shouldStop()) return Result()

        val result = AiConfig.chatWithTools(
            messages = messages,
            tools = null,
            temperature = AiConfig.temperature,
            readTimeoutMs = 45_000,
            thinking = null,
            affectStatus = false,
            // 总开关关着时也要能发请求：Galgame-Wechat 只受自己的开关控制。
            ignoreMaster = true,
        )
        if (shouldStop()) return Result()
        if (result.error != null) return Result(error = result.error)
        val replies = parseReplies(result.text.orEmpty())
        if (replies.isEmpty()) return Result(error = "模型没有返回可用的回复")
        return Result(replies = replies)
    }

    // ── 提示词 ──────────────────────────────────────────────────────────────

    /**
     * 系统提示词 = 用户「AI 配置 → 系统提示词」+ 内置回复格式约束。
     *
     * 用户全局系统提示词只有在调用方不带 system 消息时才会被 AiConfig.chatWithTools
     * 注入；GalgameEngine 自带格式约束 system，所以这里手动合并，保证用户设置生效。
     */
    private fun systemPrompt(): String = buildString {
        val custom = AiConfig.systemPrompt.trim()
        if (custom.isNotEmpty()) {
            appendLine(custom)
            appendLine()
        }
        appendLine("你是微信聊天里的一个普通聊天对象，正在看一段对话，需要给出 3 条可直接发送的候选回复。")
        appendLine("要求：")
        appendLine("1. 每条回复简短自然，像真人发的微信消息，通常 3~25 个字，最多不超过 40 个字；")
        appendLine("2. 3 条回复给出不同方向或不同语气，让用户可以挑选；")
        appendLine("3. 不要复述或总结对方的话，不要使用书面连接词，不要分点分段；")
        appendLine("4. 不要编造对话里没有的信息，不要承诺做不到的事；")
        appendLine("5. 只输出一个 JSON 对象，不要代码块，不要解释：")
        append("{\"replies\":[\"回复1\",\"回复2\",\"回复3\"]}")
    }

    private fun userPrompt(peerLabel: String, count: Int, transcript: String): String = buildString {
        appendLine("当前会话：$peerLabel")
        appendLine("下面是最近的 $count 句对话（按时间从旧到新）：")
        appendLine(transcript)
        appendLine()
        append("请给出你接下来可以发送的 3 条回复，只输出 JSON。")
    }

    // ── 对话读取 ────────────────────────────────────────────────────────────

    private data class Line(
        val time: String,
        val speaker: String,
        val text: String,
    )

    /**
     * 取最近 [count] 句对话（时间正序，最旧在前、最新在后）。
     *
     * 先按 newestFirst = true 多取一倍再过滤渲染失败的消息（XML、系统消息），
     * 保证过滤后仍能凑满 n 句。
     */
    private fun loadLines(talker: String, count: Int, isGroup: Boolean): List<Line> {
        if (!WeDatabaseApi.isReady) return emptyList()
        val raw = runCatching {
            WeDatabaseApi.getMessagesBetween(
                convId = talker,
                fromSec = 0L,
                toSec = AiChatHistory.tomorrowStart(),
                limit = (count * 2).coerceAtMost(400),
                typeCodes = if (isGroup) MessageRendering.GROUP_CHAT_TYPES else MessageRendering.CHAT_TYPES,
                newestFirst = true,
            )
        }.getOrElse { error ->
            WeLogger.w(TAG, "读取聊天记录失败：${error.message}")
            return emptyList()
        }
        if (raw.isEmpty()) return emptyList()

        val names = if (isGroup) groupMemberNames(talker) else emptyMap()
        val format = SimpleDateFormat("HH:mm", Locale.US)
        val lines = raw.asReversed().mapNotNull { message ->
            renderLine(message, isGroup, names, format)
        }
        return lines.takeLast(count)
    }

    private fun renderLine(
        message: WeMessage,
        isGroup: Boolean,
        names: Map<String, String>,
        format: SimpleDateFormat,
    ): Line? {
        val type = message.typeCode
        if (type == 9999 || type == 10000) return null
        val fromMe = message.isSend == 1
        val speaker: String
        val body: String
        if (isGroup) {
            val (senderId, content) = GroupTranscript.splitSender(message.content)
            speaker = if (fromMe) "我" else names[senderId] ?: "群成员"
            body = content
        } else {
            speaker = if (fromMe) "我" else "对方"
            body = message.content
        }
        val text = MessageRendering.render(type, body) ?: return null
        return Line(
            time = format.format(Date(MessageRendering.toSeconds(message.createTime) * 1000L)),
            speaker = speaker,
            text = text,
        )
    }

    private fun groupMemberNames(groupId: String): Map<String, String> {
        val contacts = runCatching { WeDatabaseApi.getGroupMembers(groupId) }.getOrDefault(emptyList())
        if (contacts.isEmpty()) return emptyMap()
        val cards = runCatching { WeDatabaseApi.getGroupMemberDisplayNames(groupId) }
            .getOrDefault(emptyMap())
        return contacts.associate { contact ->
            val name = contact.remarkName
                .ifBlank { cards[contact.wxId].orEmpty() }
                .ifBlank { contact.nickname }
                .ifBlank { "群成员" }
            contact.wxId to name
        }
    }

    private fun displayName(talker: String): String =
        runCatching { WeDatabaseApi.getDisplayName(talker) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: talker

    // ── 解析 ────────────────────────────────────────────────────────────────

    /** 把回复压成一行（微信自己会折行，带 \n 会多发一个空行）。 */
    fun oneLineReply(text: String): String = AiSuggestEngine.oneLine(text).trim()

    /**
     * 解析 3 条回复：
     * 1. JSON 对象 `{"replies":[...]}`；
     * 2. JSON 数组 `["...","...","..."]`；
     * 3. 纯文本按行拆（去掉序号前缀 / 引号 / 代码块围栏）。
     * 最多取 3 条，每条压成一行并截断到 [MAX_REPLY_CHARS]。
     */
    fun parseReplies(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val stripped = stripFence(trimmed)

        val candidates = listOf(trimmed, stripped, substringObject(trimmed), substringArray(trimmed))
            .filter { it.isNotBlank() }
            .distinct()

        for (candidate in candidates) {
            val parsed = runCatching { json.parseToJsonElement(candidate) }.getOrNull()
                ?: continue
            val array = runCatching {
                when {
                    parsed is kotlinx.serialization.json.JsonObject ->
                        parsed["replies"]?.jsonArray
                    parsed is kotlinx.serialization.json.JsonArray -> parsed
                    else -> null
                }
            }.getOrNull()
            if (array != null) {
                val list = array.mapNotNull { elem ->
                    elem.jsonPrimitive.contentOrNull
                        ?.let(::cleanReply)
                        ?.takeIf { it.isNotEmpty() }
                }.distinct().take(3)
                if (list.isNotEmpty()) return list
            }
        }

        // 纯文本兜底：逐行清洗，去掉序号与引号。
        val lines = stripped.lines()
            .mapNotNull { line -> cleanReply(line)?.takeIf { it.isNotEmpty() } }
            .filterNot { it.startsWith("```") }
            .distinct()
            .take(3)
        return lines
    }

    private fun cleanReply(raw: String): String? {
        var text = raw.trim()
        text = text.removePrefix("-").removePrefix("•").trim()
        // 去掉「1.」「1、」（1) 这类序号前缀
        text = text.replace(Regex("^\\d{1,2}\\s*[.、:：)）]\\s*"), "")
        text = text.trim().trim('"', '\'', '“', '”', '‘', '’', '「', '」')
        text = AiSuggestEngine.oneLine(text)
        if (text.isEmpty()) return null
        return if (text.length > MAX_REPLY_CHARS) text.take(MAX_REPLY_CHARS) + "…" else text
    }

    private fun stripFence(raw: String): String = raw.trim()
        .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
        .removeSuffix("```").trim()

    private fun substringObject(raw: String): String {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start in 0 until end) raw.substring(start, end + 1) else ""
    }

    private fun substringArray(raw: String): String {
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        return if (start in 0 until end) raw.substring(start, end + 1) else ""
    }
}
