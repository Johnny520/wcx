package com.Johnny.wcx.features.api.core

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexConstructor
import com.Johnny.wcx.features.api.core.WeContactApi.deleteContact
import com.Johnny.wcx.features.api.net.WeNetSceneApi
import com.Johnny.wcx.features.api.net.WePacketHelper
import com.Johnny.wcx.features.api.net.models.protobuf.BlockContactProto
import com.Johnny.wcx.features.api.net.models.protobuf.DelContactProto
import com.Johnny.wcx.features.api.net.models.protobuf.OpLog
import com.Johnny.wcx.features.api.net.models.protobuf.UserNameProto
import com.Johnny.wcx.features.core.ApiFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.utils.WeLogger
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

@Feature(name = "联系人服务", categories = ["API"], description = "提供联系人管理能力")
object WeContactApi : ApiFeature(), IResolveDex {

    private const val TAG = "WeContactApi"

    /** How aggressively [deleteContact] should remove a contact. */
    enum class DeleteMode {
        /** Remove the contact only. */
        DELETE_ONLY,

        /** Block the contact (add to blacklist), then remove it. */
        BLOCK_AND_DELETE
    }

    /**
     * Delete (and optionally block) a contact via the `oplog` CGI.
     *
     * Modern WeChat has no standalone `deletecontact` CGI; contact removal is funneled through
     * the generic oplog endpoint as [OpLog.CMD_DELETE_CONTACT] (and [OpLog.CMD_BLOCK_CONTACT]
     * for blocking). [DeleteMode.BLOCK_AND_DELETE] packs both operations into a single oplog request.
     *
     * Suspends until the server responds, returning `true` on success and `false` on failure.
     * Callers that delete in bulk should space out invocations themselves, as WeChat's server
     * rate-limits these requests.
     */
    suspend fun deleteContact(wxId: String, mode: DeleteMode = DeleteMode.DELETE_ONLY): Boolean =
        suspendCancellableCoroutine { cont ->
            try {
                val operations = buildList {
                    if (mode == DeleteMode.BLOCK_AND_DELETE) {
                        add(OpLog.operation(OpLog.CMD_BLOCK_CONTACT, BlockContactProto(UserNameProto(wxId))))
                    }
                    add(OpLog.operation(OpLog.CMD_DELETE_CONTACT, DelContactProto(UserNameProto(wxId))))
                }

                WePacketHelper.sendCgiRaw(
                    "/cgi-bin/micromsg-bin/oplog", 681, 0, 0, OpLog.encodeRequest(operations)
                ) {
                    onSuccess { _ -> if (cont.isActive) cont.resume(true) }
                    onFailure { errType, errCode, errMsg ->
                        WeLogger.w(TAG, "deleteContact $wxId failed: $errType, $errCode, $errMsg")
                        if (cont.isActive) cont.resume(false)
                    }
                }
            } catch (e: Exception) {
                WeLogger.e(TAG, "deleteContact $wxId failed", e)
                if (cont.isActive) cont.resume(false)
            }
        }

    /**
     * NetSceneVerifyUser 的构造器。
     *
     * 微信 8.0.81 起这个类被整体混淆（实际落在 kg5.r3，`com.tencent.mm.pluginsdk.model`
     * 包下已经没有任何相关串），沿用 searchPackages 过滤会 0 命中 —— 而这个委托失败
     * 又会被逐委托容错吞掉，结果是：每次启动缓存都缺 key、每次都弹「DEX 适配」、
     * 点重启又弹，无限循环。这里只保留两个特征串做唯一约束（实测全 dex 唯一命中）。
     */
    private val ctorNetSceneVerifyUser by dexConstructor {
        matcher {
            usingEqStrings("MicroMsg.NetSceneVerifyUser.dkverify", "getLabelIdList, %s")
        }
    }

    fun verifyUser(userId: String, ticket: String, scene: Int, privacy: Int = 0) {
        try {
            val ctor = ctorNetSceneVerifyUser.constructor
            // 8.0.81 的构造器是 8 参 (int, String, String, int, String, int, List, 回调)，
            // 旧版本是 6 参；按实际参数个数补齐，避免 IllegalArgumentException 直接失败。
            val args: Array<Any?> = when (ctor.parameterCount) {
                6 -> arrayOf(3, userId, ticket, scene, "", privacy)
                8 -> arrayOf(3, userId, ticket, scene, "", privacy, emptyList<Any?>(), null)
                else -> {
                    WeLogger.w(TAG, "unexpected NetSceneVerifyUser ctor arity: ${ctor.parameterCount}")
                    arrayOf(3, userId, ticket, scene, "", privacy)
                }
            }
            val netScene = ctor.newInstance(*args)
            WeNetSceneApi.sendNetScene(netScene)
        } catch (e: Exception) {
            WeLogger.e(TAG, "verifyUser failed", e)
        }
    }
}
