package com.Johnny.wcx.features.items.moments

import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

@Feature(name = "朋友圈查询增强", categories = ["朋友圈"], description = "显示历史撤回以及缓存过的朋友圈内容")
object EnhanceQuery : SwitchFeature(), WeDatabaseListenerApi.IQueryListener {

    private const val TAG = "EnhanceQuery"

    override fun onEnable() {
        WeDatabaseListenerApi.addListener(this)
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
    }

    override fun onQuery(sql: String): String? {
        val rewritten = rewriteSql(sql)

        if (rewritten != sql) {
            WeLogger.d(TAG, "enhanced moments SQL query")
            return rewritten
        }

        return null
    }

    private fun rewriteSql(sql: String): String {
        if (!sql.contains("select *,rowid from SnsInfo", false)) return sql
        // 幂等守卫：rawQuery 现在有两个入口（compat + wcdb.database），同一条 SQL
        // 可能被两个 hook 依次改写，重复替换会拼出多余的 "(1=1 or ..."。
        if (sql.contains("(1=1 or snsId >= ", false)) return sql

        var newSql = sql

        if (sql.contains("WHERE SnsInfo.userName=", false)) {
            newSql = sql
                .replace(SOURCE_TYPE_FILTER, SOURCE_TYPE_FILTER_ENHANCED)
                .replace("(snsId >= ", "(1=1 or snsId >= ")
        }

        return newSql.replace("(sourceType & 2 != 0 )", "(1=1)")
    }

    private const val SOURCE_TYPE_FILTER =
        "(sourceType in (8,264,10,266,12,268,14,270,24,280,26,282,28,284,30,286,72,328,74,330,76,332,78,334,88,344,90,346,92,348,94,350,136,392,138,394,140,396,142,398,152,408,154,410,156,412,158,414,200,456,202,458,204,460,206,462,216,472,218,474,220,476,222,478))"

    private const val SOURCE_TYPE_FILTER_ENHANCED =
        "(sourceType in (0,2,8,264,10,266,12,268,14,270,24,280,26,282,28,284,30,286,72,328,74,330,76,332,78,334,88,344,90,346,92,348,94,350,136,392,138,394,140,396,142,398,152,408,154,410,156,412,158,414,200,456,202,458,204,460,206,462,216,472,218,474,220,476,222,478))"
}
