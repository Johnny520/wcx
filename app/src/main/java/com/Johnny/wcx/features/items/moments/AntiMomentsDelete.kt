package com.Johnny.wcx.features.items.moments

import android.content.ContentValues
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.net.WeProtoData
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

/**
 * 朋友圈防撤回。
 *
 * 两条路径都要拦，缺一个就会「有时拦得住、有时拦不住」：
 * 1. **update**：微信回写 SnsInfo 把 sourceType 置 1（相当于标记删除）→ 移除 sourceType 并注入标记；
 *    旧实现只做这一条，服务端直接删行的场景就完全漏掉。
 * 2. **delete**：微信收到「朋友删除动态」后直接 `DELETE FROM SnsInfo WHERE snsId=?` →
 *    通过 [WeDatabaseListenerApi.IDeleteFilter] 在删除前查这一行的作者，他人内容直接拦下
 *    （result 置 0，行留在库里）；自己手动删自己的动态照常放过。
 */
@Feature(name = "朋友圈防撤回", categories = ["朋友圈"], description = "拦截他人朋友圈删除并添加标记")
object AntiMomentsDelete : SwitchFeature(),
    WeDatabaseListenerApi.IUpdateListener,
    WeDatabaseListenerApi.IDeleteFilter {

    private const val TAG = "AntiMomentsDelete"
    private const val TBL_SNS_INFO = "SnsInfo"
    const val INTERCEPT_MARKER = "[拦截删除]"

    /** 同一条删除的重复日志节流（微信会重试删除）。 */
    private val deleteLoggedAt = mutableMapOf<String, Long>()

    override fun onEnable() {
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled（update + delete 双路拦截）")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        deleteLoggedAt.clear()
    }

    // ── update 路径 ───────────────────────────────────────────

    override fun onUpdate(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<String>?,
        conflictAlgorithm: Int
    ) {
        try {
            when (table) {
                TBL_SNS_INFO -> handleSnsRecord(values)
            }
        } catch (ex: Throwable) {
            WeLogger.e(TAG, "拦截处理异常", ex)
        }
    }

    private fun handleSnsRecord(values: ContentValues) {
        val typeVal = values.get("type") as? Int
        // sourceType 缺失时按 0（服务端下发/他人内容）处理：
        // 之前要求它必须存在，微信只回写部分列时整类删除就被漏掉了。
        val sourceVal = values.get("sourceType") as? Int ?: 0
        WeLogger.d(TAG, "update SnsInfo: type=$typeVal sourceType=$sourceVal keys=${values.keySet()}")

        if (typeVal == null) return
        if (!MomentsContentType.allTypeIds.contains(typeVal)) {
            WeLogger.i(TAG, "未处理 type=$typeVal（不在已知内容类型表，sourceType=$sourceVal）")
            return
        }
        if (sourceVal != 0) return

        val kindName = MomentsContentType.fromId(typeVal)?.displayName ?: "Unknown[$typeVal]"

        // 移除来源
        values.remove("sourceType")

        // 注入水印
        val contentBytes = values.getAsByteArray("content")
        if (contentBytes != null) {
            try {
                val proto = WeProtoData.fromMessageBytes(contentBytes)
                if (appendWatermark(proto, 5)) {
                    values.put("content", proto.toMessageBytes())
                    WeLogger.i(TAG, "intercepted: [$kindName], marker injected")
                }
            } catch (e: Exception) {
                WeLogger.e(TAG, "failed to handle moments protobuf", e)
            }
        }
    }

    // ── delete 路径 ───────────────────────────────────────────

    /**
     * 删除前判定：只有「他人内容」才拦。
     *
     * whereClause 为空（整表清空 / 库重建）一律放过——拦下来会直接影响登录与缓存清理。
     * 查不到作者时也放过（宁可漏拦，不能把用户正常删除卡死）。
     */
    override fun allowDelete(table: String, whereClause: String?, whereArgs: Array<String>?): Boolean {
        if (table != TBL_SNS_INFO) return true
        if (whereClause.isNullOrBlank()) return true
        if (!runCatching { WeDatabaseApi.isReady }.getOrDefault(false)) return true

        val selfWxId = currentWxId()
        if (selfWxId.isEmpty()) return true

        val authors = queryAuthors(whereClause, whereArgs)
        if (authors.isEmpty()) {
            logThrottled("unknown:$whereClause:${whereArgs?.joinToString()}", "delete SnsInfo 查不到作者，放过: where=$whereClause args=${whereArgs?.joinToString()}")
            return true
        }
        if (authors.all { it == selfWxId }) {
            logThrottled("self:$whereClause:${whereArgs?.joinToString()}", "delete SnsInfo 自己的动态，放过: where=$whereClause")
            return true
        }
        logThrottled(
            "other:$whereClause:${whereArgs?.joinToString()}",
            "拦截他人朋友圈删除: where=$whereClause args=${whereArgs?.joinToString()} authors=$authors"
        )
        return false
    }

    private fun queryAuthors(whereClause: String, whereArgs: Array<String>?): List<String> = runCatching {
        val args = (whereArgs ?: emptyArray()) as Array<Any>
        WeDatabaseApi.rawQuery("SELECT userId FROM $TBL_SNS_INFO WHERE $whereClause", args).use { c ->
            val idx = c.getColumnIndex("userId")
            if (idx < 0) {
                WeLogger.w(TAG, "SnsInfo 没有 userId 列，无法判定作者")
                return@use emptyList<String>()
            }
            val out = mutableListOf<String>()
            while (c.moveToNext()) {
                c.getString(idx)?.takeIf { it.isNotBlank() }?.let { out += it }
            }
            out.distinct()
        }
    }.getOrElse {
        WeLogger.w(TAG, "查询 SnsInfo 作者失败: ${it.message}")
        emptyList()
    }

    private fun currentWxId(): String = runCatching {
        WeDatabaseApi.rawQuery("SELECT username FROM userinfo LIMIT 1", arrayOf<Any>()).use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }
    }.getOrDefault("")

    /** 同一条删除微信会反复重试，日志按 60 秒节流。 */
    private fun logThrottled(key: String, message: String) {
        val now = System.currentTimeMillis()
        val last = deleteLoggedAt[key] ?: 0L
        if (now - last < 60_000L) return
        deleteLoggedAt[key] = now
        if (deleteLoggedAt.size > 200) deleteLoggedAt.clear()
        WeLogger.i(TAG, message)
    }

    private fun appendWatermark(proto: WeProtoData, fieldNumber: Int): Boolean {
        try {
            val json = proto.toJsonObject()
            val key = fieldNumber.toString()

            if (!json.has(key)) return false

            val currentVal = json.get(key)

            if (currentVal is String) {
                if (currentVal.contains(INTERCEPT_MARKER)) {
                    return false
                }
                val newVal = "$INTERCEPT_MARKER $currentVal "
                proto.setLenUtf8(fieldNumber, 0, newVal)
                return true
            }
        } catch (e: Exception) {
            WeLogger.e(TAG, "注入标记失败", e)
        }
        return false
    }
}
