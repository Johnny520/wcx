package com.Johnny.wcx.features.items.payment.stats

import android.content.Context
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.fs.KnownPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Calendar
import java.util.Locale
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeText

/**
 * 抢红包金额统计的本地数据管理。
 *
 * 线程约束：所有数据库读写/文件导出都在 IO 协程执行，严禁主线程 IO。
 * 容错：全部逻辑 try-catch；任一环节异常仅记日志，不影响抢红包核心流程与微信稳定性。
 */
object RedPacketStatsManager {

    private const val TAG = "RedPacketStatsManager"


    /** 最近记录列表展示条数上限（避免一次性加载过多数据）。 */
    private const val RECENT_LIMIT = 200

    /** 进程级 IO 作用域：写库/导出都是短任务，随进程存活，不持有 Activity 引用。 */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 统计是否启用。
     *
     * v349 把「抢红包金额统计」从功能列表移除、统计卡片并入自动抢红包页之后，
     * 原来那个独立开关（SP 键与 @Feature name 同名）再也没有 UI 可以打开，
     * 旧用户默认就是 false —— 抢到红包也不记录，用户看到的就是「抢完没有统计数据」。
     * 统计只是本地记录、无任何副作用，这里直接恒开。
     */
    fun isEnabled(): Boolean = true

    /**
     * 抢到红包成功后写入一条记录（非阻塞，内部切 IO 线程）。
     * [money] 为元；金额 <= 0 或异常直接跳过，不入库。
     * [redPacketId] 为微信的 sendId：同一红包的重复回调会被唯一索引挡掉，不会重复计金额。
     */
    fun addSuccessRecord(
        senderName: String?,
        chatName: String?,
        money: Double,
        msgType: String,
        timestamp: Long,
        redPacketId: String? = null,
    ) {
        if (money <= 0) return
        insertRecord(
            RedPacketRecordEntity(
                timestamp = timestamp,
                senderName = senderName.orEmpty(),
                chatName = chatName.orEmpty(),
                money = money,
                msgType = msgType,
                redPacketId = redPacketId?.takeIf { it.isNotBlank() },
                success = true,
            )
        )
    }

    /**
     * 未抢到 / 接口失败：写一条 money=0 的失败记录，统计页能看到「错过多少」。
     * [reason] 写进 msgType 列（如「未抢到（被别人先抢）」）。
     */
    fun addMissedRecord(
        senderName: String?,
        chatName: String?,
        reason: String,
        redPacketId: String? = null,
    ) {
        insertRecord(
            RedPacketRecordEntity(
                timestamp = System.currentTimeMillis(),
                senderName = senderName.orEmpty(),
                chatName = chatName.orEmpty(),
                money = 0.0,
                msgType = reason.take(40),
                redPacketId = redPacketId?.takeIf { it.isNotBlank() },
                success = false,
            )
        )
    }

    private fun insertRecord(entity: RedPacketRecordEntity) {
        val db = runCatching { RedPacketStatsDatabase.get(HostInfo.application) }
            .onFailure { WeLogger.e(TAG, "failed to open stats database", it) }
            .getOrNull() ?: return

        ioScope.launch {
            runCatching {
                val rowId = db.dao().insert(entity)
                if (rowId == -1L) {
                    // 唯一索引命中：同一红包的重复回调，忽略即可
                    WeLogger.i(TAG, "duplicate red packet callback ignored: ${entity.redPacketId}")
                }
            }.onFailure { WeLogger.e(TAG, "failed to insert red packet record", it) }
        }
    }

    /** 统计汇总：累计/今日/本周/平均金额。 */
    data class Summary(
        val totalCount: Long = 0L,
        val totalAmount: Double = 0.0,
        val todayCount: Long = 0L,
        val todayAmount: Double = 0.0,
        val weekAmount: Double = 0.0,
        val avgAmount: Double = 0.0,
        val failedTotal: Long = 0L,
        val failedToday: Long = 0L,
    )

    suspend fun loadSummary(): Summary = withContext(Dispatchers.IO) {
        runCatching {
            val now = System.currentTimeMillis()
            val db = RedPacketStatsDatabase.get(HostInfo.application)
            val total = db.dao().totalStats()
            val today = db.dao().sinceStats(dayStartMillis(now))
            val failedTotal = db.dao().failedTotal()
            val failedToday = db.dao().failedSince(dayStartMillis(now))
            val week = db.dao().sinceStats(weekStartMillis(now))
            Summary(
                totalCount = total.count,
                totalAmount = total.total,
                failedTotal = failedTotal,
                failedToday = failedToday,
                todayCount = today.count,
                todayAmount = today.total,
                weekAmount = week.total,
                avgAmount = if (total.count > 0) total.total / total.count else 0.0,
            )
        }.onFailure { WeLogger.e(TAG, "failed to load stats summary", it) }
            .getOrDefault(Summary())
    }

    suspend fun loadRecentRecords(): List<RedPacketRecordEntity> = withContext(Dispatchers.IO) {
        runCatching {
            RedPacketStatsDatabase.get(HostInfo.application).dao().recentRecords(RECENT_LIMIT)
        }.onFailure { WeLogger.e(TAG, "failed to load recent records", it) }
            .getOrDefault(emptyList())
    }

    /** 某一年内某个月的汇总（与微信账单的「按月」视图一致）。 */
    data class MonthStat(
        val month: Int,
        val count: Long,
        val total: Double,
    )

    /**
     * 统计页的年份报表：可看「全部」或指定某一年（2025/2026/2027…）。
     * 指定年份时额外给出按月汇总，方便像微信账单那样按年、按月回看。
     */
    data class YearReport(
        val years: List<Int> = emptyList(),
        val selectedYear: Int? = null,
        val totalCount: Long = 0L,
        val totalAmount: Double = 0.0,
        val avgAmount: Double = 0.0,
        val failedCount: Long = 0L,
        val months: List<MonthStat> = emptyList(),
        val records: List<RedPacketRecordEntity> = emptyList(),
    )

    /**
     * 按年份（或全部）汇总。selectedYear = null 表示全部年份。
     * 红包记录量级很小（几百~几千条），一次读出后在内存里聚合，避免为每种维度加 SQL。
     */
    suspend fun loadReport(selectedYear: Int?): YearReport = withContext(Dispatchers.IO) {
        runCatching {
            val all = RedPacketStatsDatabase.get(HostInfo.application).dao().allRecords()
            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            val earliestYear = all.minOfOrNull { yearOf(it.timestamp) } ?: currentYear
            val years = (currentYear downTo minOf(earliestYear, currentYear)).toList()
            val filtered = if (selectedYear == null) {
                all
            } else {
                all.filter { yearOf(it.timestamp) == selectedYear }
            }
            val success = filtered.filter { it.success }
            val totalAmount = success.sumOf { it.money }
            val months = if (selectedYear == null) {
                emptyList()
            } else {
                (1..12).mapNotNull { month ->
                    val inMonth = success.filter { monthOf(it.timestamp) == month }
                    if (inMonth.isEmpty()) {
                        null
                    } else {
                        MonthStat(month, inMonth.size.toLong(), inMonth.sumOf { it.money })
                    }
                }
            }
            YearReport(
                years = years,
                selectedYear = selectedYear,
                totalCount = success.size.toLong(),
                totalAmount = totalAmount,
                avgAmount = if (success.isEmpty()) 0.0 else totalAmount / success.size,
                failedCount = filtered.count { !it.success }.toLong(),
                months = months,
                records = RedPacketNameResolver.decorate(filtered.take(RECENT_LIMIT)),
            )
        }.onFailure { WeLogger.e(TAG, "failed to load year report", it) }
            .getOrDefault(YearReport())
    }

    private fun yearOf(millis: Long): Int =
        Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.YEAR)

    private fun monthOf(millis: Long): Int =
        Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.MONTH) + 1

    suspend fun clearAll(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            RedPacketStatsDatabase.get(HostInfo.application).dao().clearAll()
            true
        }.onFailure { WeLogger.e(TAG, "failed to clear red packet records", it) }
            .getOrDefault(false)
    }

    data class ExportResult(val success: Boolean, val message: String)

    /**
     * 导出全部记录为文本，写入模块数据目录（应用私有路径，无需存储权限）。
     * 捕获 IOException / SecurityException，不崩溃。
     */
    suspend fun exportText(): ExportResult = withContext(Dispatchers.IO) {
        try {
            val db = RedPacketStatsDatabase.get(HostInfo.application)
            val records = RedPacketNameResolver.decorate(db.dao().allRecords())
            val total = db.dao().totalStats()
            val now = System.currentTimeMillis()

            val text = buildString {
                appendLine("抢红包金额统计导出")
                appendLine("导出时间：${formatTime(now)}")
                appendLine("累计：${total.count} 笔，总额 ¥${formatMoney(total.total)}")
                appendLine("平均：¥${formatMoney(if (total.count > 0) total.total / total.count else 0.0)}")
                appendLine("----------------------------------------")
                if (records.isEmpty()) {
                    appendLine("（暂无记录）")
                } else {
                    records.forEach { record ->
                        appendLine(
                            "${formatTime(record.timestamp)} | " +
                                "${record.senderName} | ${record.chatName} | " +
                                "¥${formatMoney(record.money)} | ${record.msgType}"
                        )
                    }
                }
            }

            val targetDir = runCatching { KnownPaths.moduleData }
                .onFailure { WeLogger.e(TAG, "failed to resolve export directory", it) }
                .getOrNull() ?: return@withContext ExportResult(false, "导出目录不可用")

            runCatching { targetDir.createDirectories() }
                .onFailure { WeLogger.e(TAG, "failed to create export directory", it) }
                .getOrNull() ?: return@withContext ExportResult(false, "创建导出目录失败")

            val fileName = "red_packet_stats_export_${formatFileStamp(now)}.txt"
            val targetFile = targetDir / fileName
            targetFile.writeText(text, Charsets.UTF_8)
            ExportResult(true, targetFile.toString())
        } catch (e: IOException) {
            WeLogger.e(TAG, "failed to export red packet stats (IOException)", e)
            ExportResult(false, "导出失败：${e.message.orEmpty()}")
        } catch (e: SecurityException) {
            WeLogger.e(TAG, "failed to export red packet stats (SecurityException)", e)
            ExportResult(false, "导出失败：存储权限不足")
        } catch (e: Exception) {
            WeLogger.e(TAG, "failed to export red packet stats", e)
            ExportResult(false, "导出失败：${e.message.orEmpty()}")
        }
    }

    /** 今日 00:00:00.000 的时间戳。 */
    private fun dayStartMillis(now: Long): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return calendar.timeInMillis
    }

    /** 本周一 00:00:00.000 的时间戳（周一为一周起始，符合国内习惯）。 */
    private fun weekStartMillis(now: Long): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            // DAY_OF_WEEK: SUNDAY=1 ... SATURDAY=7；换算为距本周一的天数
            val daysSinceMonday = (get(Calendar.DAY_OF_WEEK) + 5) % 7
            add(Calendar.DAY_OF_MONTH, -daysSinceMonday)
        }
        return calendar.timeInMillis
    }

    private fun formatMoney(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun formatTime(millis: Long): String {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d %02d:%02d:%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND),
        )
    }

    private fun formatFileStamp(millis: Long): String {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        return String.format(
            Locale.US,
            "%04d%02d%02d_%02d%02d%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND),
        )
    }
}
