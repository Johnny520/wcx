package h.Hchat.hooks.items.groupmanage

import android.database.Cursor
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.model.WeChatContact
import h.Hchat.utils.HLog
import kotlinx.coroutines.CancellationException

internal object InvalidGroups {
    fun scan(account: String): List<WeChatContact> =
        readGroupCandidates(account, GroupMembership.INVALID)

    fun validate(account: String, ids: Set<String>): Boolean {
        if (ids.isEmpty() || account.isBlank() || account != currentGroupAccount()) return false
        val groups = readGroupCandidates(account, GroupMembership.INVALID, ids)
        return groups.mapTo(hashSetOf()) { it.wxId } == ids
    }

    suspend fun delete(
        account: String,
        id: String,
        deleteChatRecords: Boolean = false,
        canContinue: () -> Boolean
    ): GroupBatchStep {
        if (account.isBlank() || account != currentGroupAccount() || !canContinue()) return GroupBatchStep.FAILED
        val ids = setOf(id)
        fun current() = readGroups(account, GroupMembership.INVALID, ids)
            .singleOrNull()?.takeIf { it.contact.wxId == id }

        suspend fun remove(group: GroupRow): Boolean {
            if (account != currentGroupAccount() || !canContinue()) return false
            val remaining = if (group.saved) {
                if (!SaveGroups.unsave(account, id, canContinue)) return false
                // 确认微信已取消通讯录保存，再移除会话。
                current()?.takeUnless { it.saved } ?: return false
            } else {
                group
            }
            if (!remaining.hasConversation) return true
            return account == currentGroupAccount() && canContinue() &&
                WeChatApis.conversations()?.deleteConversation(id) == true
        }

        val group = current() ?: return GroupBatchStep.FAILED
        if (!deleteChatRecords) {
            return if (remove(group)) GroupBatchStep.SUBMITTED else GroupBatchStep.FAILED
        }
        if ((!group.saved && !group.hasConversation) || account != currentGroupAccount() || !canContinue()) {
            return GroupBatchStep.FAILED
        }
        // 先提交清理，提交失败时保留群聊入口，方便重新扫描后重试。
        val clearSubmitted = try {
            WeChatApis.messageStore()?.clearConversationMessages(id) == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            HLog.e("[Hchat:GroupManagement] 聊天记录清理请求提交失败", error)
            false
        }
        if (!clearSubmitted) return GroupBatchStep.CHAT_CLEAR_FAILED
        return try {
            val refreshed = if (account == currentGroupAccount() && canContinue()) current() else null
            if (refreshed != null && remove(refreshed)) GroupBatchStep.SUBMITTED else GroupBatchStep.CHAT_CLEAR_ONLY
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: GroupAccountChangedException) {
            GroupBatchStep.CHAT_CLEAR_ONLY
        } catch (error: Exception) {
            HLog.e("[Hchat:GroupManagement] 聊天记录清理提交后，群聊移除失败", error)
            GroupBatchStep.CHAT_CLEAR_ONLY
        }
    }
}

internal enum class GroupMembership { ACTIVE, INVALID, UNKNOWN }

private data class GroupRow(val contact: WeChatContact, val hasConversation: Boolean) {
    val saved: Boolean get() = contact.type and 1 != 0
}

internal fun readGroupCandidates(
    account: String,
    membership: GroupMembership,
    ids: Set<String>? = null
): List<WeChatContact> = readGroups(account, membership, ids).mapNotNull { group ->
    when (membership) {
        GroupMembership.ACTIVE -> group.contact.takeUnless { group.saved }
        GroupMembership.INVALID -> group.contact.takeIf { group.saved || group.hasConversation }
        GroupMembership.UNKNOWN -> null
    }
}

private fun readGroups(account: String, membership: GroupMembership, ids: Set<String>?): List<GroupRow> {
    if (account.isBlank() || ';' in account || account != currentGroupAccount()) throw GroupAccountChangedException()
    val database = checkNotNull(WeChatApis.database()) { "微信数据库尚未就绪" }
    val groups = mutableListOf<GroupRow>()
    val batches = ids?.chunked(200) ?: listOf(emptyList())
    for (batch in batches) {
        val filter = if (batch.isEmpty()) "" else "AND g.chatroomname IN (${batch.joinToString { "?" }})"
        val sql = """
            SELECT g.chatroomname, r.type, g.chatroomStatus, g.memberlist, g.memberCount,
                   c.username AS conversationId, r.nickname, r.alias, r.conRemark,
                   i.reserved1, i.reserved2, r.encryptUsername, g.chatroomnick, r.username AS contactId
            FROM chatroom g
            LEFT JOIN rcontact r ON r.username = g.chatroomname
            LEFT JOIN rconversation c ON c.username = g.chatroomname
            LEFT JOIN img_flag i ON i.username = g.chatroomname
            WHERE (g.chatroomname LIKE '%@chatroom' OR g.chatroomname LIKE '%@im.chatroom')
              AND g.chatroomname != 'medianote@chatroom' $filter
        """.trimIndent()
        val args = batch.takeIf { it.isNotEmpty() }?.toTypedArray()
        val cursor = checkNotNull(database.rawQuery(sql, args)) { "读取微信群聊失败" }
        cursor.use {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                if (id.startsWith('@') || id.count { it == '@' } != 1 ||
                    id.any { it.isWhitespace() || it.isISOControl() }
                ) continue
                val hasConversation = !cursor.isNull(5)
                val type = if (membership == GroupMembership.INVALID && hasConversation && cursor.isNull(13)) {
                    0
                } else {
                    cursor.getString(1)?.toIntOrNull() ?: continue
                }
                if (membership == GroupMembership.ACTIVE && type and 1 != 0) continue
                if (cursor.membership(account) != membership) continue
                val contact = WeChatContact(
                    wxId = id,
                    nickname = cursor.getString(6)?.takeIf { it.isNotBlank() } ?: cursor.getString(12),
                    customWxId = cursor.getString(7),
                    remarkName = cursor.getString(8),
                    avatarUrl = cursor.getString(9),
                    avatarBackupUrl = cursor.getString(10),
                    encryptedUsername = cursor.getString(11),
                    province = "", city = "", gender = 0, type = type
                )
                if (contact.isGroup()) groups.add(GroupRow(contact, hasConversation))
            }
        }
    }
    if (account != currentGroupAccount()) throw GroupAccountChangedException()
    return groups
}

private fun Cursor.membership(account: String): GroupMembership {
    val status = getString(2)?.toIntOrNull() ?: return GroupMembership.UNKNOWN
    // 最高位也是微信的有效标志。继续排除全位为 1 的异常值。
    if (status == -1) return GroupMembership.UNKNOWN
    if (status and 2 != 0) return GroupMembership.INVALID
    val members = getString(3)?.takeIf { it.isNotBlank() } ?: return GroupMembership.UNKNOWN
    if (members.splitToSequence(';').any { it == account }) return GroupMembership.ACTIVE

    // 退群后微信可保留旧群主。按宿主的分号分隔规则读名单，再核对人数和成员唯一性。
    val count = getString(4)?.toIntOrNull() ?: return GroupMembership.UNKNOWN
    val ids = members.trimEnd(';').split(';')
    if (ids.size != count || ids.any { member ->
            member.isEmpty() || member.any { it.isWhitespace() || it.isISOControl() }
        }) {
        return GroupMembership.UNKNOWN
    }
    return if (ids.toSet().size == count) GroupMembership.INVALID else GroupMembership.UNKNOWN
}
