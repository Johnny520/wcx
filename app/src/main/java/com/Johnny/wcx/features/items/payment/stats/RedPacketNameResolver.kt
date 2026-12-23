package com.Johnny.wcx.features.items.payment.stats

import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import java.util.concurrent.ConcurrentHashMap

/**
 * 抢红包统计的名称补全：数据库里只存 wxid / @chatroom，展示时补成可读昵称与群名。
 *
 * 所有查询都在调用方的 IO 线程执行，并做有限缓存，避免每条记录重复查库；
 * 不回写数据库，老记录也能自动显示已存在的群名/群名片。
 */
object RedPacketNameResolver {

    private const val TAG = "RedPacketNameResolver"
    private val nameCache = ConcurrentHashMap<String, String>()
    private val groupNickCache = ConcurrentHashMap<String, Map<String, String>>()

    /** 把记录里的原始 ID 补成可读名称，返回新对象，不修改数据库。 */
    fun decorate(records: List<RedPacketRecordEntity>): List<RedPacketRecordEntity> {
        if (records.isEmpty()) return records
        clearIfOversized()
        return records.map { record ->
            val chatId = record.chatName.trim()
            val chatDisplay = formatChat(chatId)
            val senderDisplay = formatSender(record.senderName.trim(), chatId)
            record.copy(senderName = senderDisplay, chatName = chatDisplay)
        }
    }

    /** 群聊显示为「群名（群ID）」，查不到群名时仍保留群 ID。 */
    private fun formatChat(chatId: String): String {
        if (chatId.isEmpty()) return ""
        val name = displayName(chatId)
        return if (name.isEmpty() || name == chatId) chatId else "$name（$chatId）"
    }

    /**
     * 发送人优先取群名片，其次联系人备注/昵称，最后保留原始 wxid。
     * 这样新记录不会再出现「未知」，历史记录若没存发送人则仍无法凭空还原。
     */
    private fun formatSender(raw: String, chatId: String): String {
        if (raw.isEmpty() || raw.isGroupChatWxId) return ""
        val groupNick = if (chatId.isGroupChatWxId) {
            groupNickCache.getOrPut(chatId) {
                runCatching { WeDatabaseApi.getGroupMemberDisplayNames(chatId) }
                    .onFailure { WeLogger.w(TAG, "读取群名片失败：$chatId", it) }
                    .getOrDefault(emptyMap())
            }[raw].orEmpty()
        } else ""
        val resolved = groupNick.ifBlank { displayName(raw) }
        return resolved.ifBlank { raw }
    }

    private fun displayName(id: String): String {
        if (id.isEmpty()) return ""
        return nameCache[id] ?: runCatching { WeDatabaseApi.getDisplayName(id) }
            .onFailure { WeLogger.w(TAG, "读取名称失败：$id", it) }
            .getOrDefault(id)
            .also { if (nameCache.size < 512) nameCache[id] = it }
    }

    private fun clearIfOversized() {
        if (nameCache.size >= 512) nameCache.clear()
        if (groupNickCache.size >= 64) groupNickCache.clear()
    }
}
