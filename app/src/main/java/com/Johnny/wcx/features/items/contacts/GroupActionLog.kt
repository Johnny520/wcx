package com.Johnny.wcx.features.items.contacts

import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.utils.WeLogger
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 群管理处理记录：谁在哪个群、因为什么、被怎么处理了、结果如何。
 *
 * 为什么要这个：本地屏蔽、踢人这些动作要么只影响本机、要么依赖群权限，
 * 用户很难判断「功能到底有没有在工作」。把每一次处置都记下来，至少能回答三个问题：
 * 1. 有没有触发过；
 * 2. 触发后是不是真的生效了（结果列）；
 * 3. 失败的原因是什么（无权限 / 成员列表读不到 等）。
 *
 * 只写本地 prefs，不涉及任何微信能力。
 */
object GroupActionLog {

    private const val TAG = "GroupActionLog"

    private const val KEY_LOG = "group_action_log"
    private const val MAX_ENTRIES = 300

    data class Entry(
        val time: Long,
        val groupId: String,
        val groupName: String,
        val memberName: String,
        val action: String,
        val result: String
    ) {
        val timeText: String
            get() = runCatching {
                SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(time))
            }.getOrDefault("")
    }

    fun record(
        groupId: String,
        groupName: String,
        memberName: String,
        action: String,
        result: String
    ) = synchronized(this) {
        runCatching {
            val arr = runCatching { JSONArray(WePrefs.getStringOrDef(KEY_LOG, "[]")) }
                .getOrDefault(JSONArray())
            val obj = JSONObject()
                .put("t", System.currentTimeMillis())
                .put("g", groupId)
                .put("gn", groupName.take(60))
                .put("m", memberName.take(60))
                .put("a", action.take(40))
                .put("r", result.take(80))

            val next = JSONArray()
            next.put(obj)
            for (i in 0 until minOf(arr.length(), MAX_ENTRIES - 1)) {
                next.put(arr.opt(i))
            }
            WePrefs.putString(KEY_LOG, next.toString())
        }.onFailure { WeLogger.e(TAG, "record failed", it) }
    }

    fun recent(limit: Int = 50): List<Entry> = runCatching {
        val arr = JSONArray(WePrefs.getStringOrDef(KEY_LOG, "[]"))
        (0 until minOf(arr.length(), limit)).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Entry(
                time = o.optLong("t", 0),
                groupId = o.optString("g"),
                groupName = o.optString("gn"),
                memberName = o.optString("m"),
                action = o.optString("a"),
                result = o.optString("r")
            )
        }
    }.getOrDefault(emptyList())

    fun clear() = synchronized(this) {
        runCatching { WePrefs.putString(KEY_LOG, "[]") }
            .onFailure { WeLogger.e(TAG, "clear failed", it) }
    }
}
