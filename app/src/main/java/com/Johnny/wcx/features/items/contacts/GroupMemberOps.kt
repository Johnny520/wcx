package com.Johnny.wcx.features.items.contacts

import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeGroupApi
import com.Johnny.wcx.utils.WeLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 群成员操作 + 结果校验。
 *
 * ## 为什么需要这个
 * `WeGroupApi.delMember` 只是构造微信自己的踢人 NetScene 并发出去，
 * **发出去 ≠ 踢成功**：
 * - 自己不是群主/管理员 → 微信服务端直接拒绝，本地没有任何异常；
 * - 对方是群主 → 同样失败；
 * - 网络异常 → 失败。
 *
 * 所以任何「移出群聊」都必须回查群成员列表来确认结果，
 * 不能把「请求发出去了」当成「已经踢掉了」。
 */
object GroupMemberOps {

    private const val TAG = "GroupMemberOps"

    sealed class KickResult {
        /** 已确认不在群里 */
        data object Removed : KickResult()

        /** 请求发出后仍在群里（无权限 / 对方是群主 / 网络失败） */
        data object StillInside : KickResult()

        /** 无法确认（成员列表读取失败） */
        data object Unknown : KickResult()

        val message: String
            get() = when (this) {
                Removed -> "已移出群聊"
                StillInside -> "移出失败：可能你不是群主/管理员，或对方是群主"
                Unknown -> "已发送移出请求，但无法确认结果（请到群里核对）"
            }
    }

    /**
     * 发送移出请求并校验结果。
     *
     * @param timeoutMs 最长等待时间，超过后按 Unknown 返回
     */
    suspend fun kickAndVerify(
        groupId: String,
        wxId: String,
        timeoutMs: Long = 6000L
    ): KickResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || wxId.isBlank()) return@withContext KickResult.Unknown

        val before = memberIds(groupId)
        if (before.isEmpty()) {
            // 连成员列表都读不到，不能承诺任何结果
            WeLogger.w(TAG, "kick aborted: member list unavailable for $groupId")
            return@withContext KickResult.Unknown
        }
        if (wxId !in before) {
            // 本来就不在群里
            return@withContext KickResult.Removed
        }

        runCatching { WeGroupApi.delMember(groupId, wxId) }
            .onFailure { WeLogger.e(TAG, "delMember send failed", it) }

        val step = 800L
        var waited = 0L
        while (waited < timeoutMs) {
            delay(step)
            waited += step
            val now = memberIds(groupId)
            if (now.isEmpty()) continue
            if (wxId !in now) {
                WeLogger.i(TAG, "kick verified: $wxId left $groupId after ${waited}ms")
                return@withContext KickResult.Removed
            }
        }
        WeLogger.w(TAG, "kick not confirmed for $wxId in $groupId after ${timeoutMs}ms")
        KickResult.StillInside
    }

    private fun memberIds(groupId: String): Set<String> =
        runCatching { WeDatabaseApi.getGroupMembers(groupId).map { it.wxId }.toSet() }
            .getOrDefault(emptySet())

    /** 当前是否在群里（用于「进群自动移出」等场景的前置判断） */
    fun isMember(groupId: String, wxId: String): Boolean =
        runCatching { WeDatabaseApi.getGroupMembers(groupId).any { it.wxId == wxId } }
            .getOrDefault(false)
}
