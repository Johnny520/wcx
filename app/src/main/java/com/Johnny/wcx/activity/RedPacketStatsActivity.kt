package com.Johnny.wcx.activity

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.Keep
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.Johnny.wcx.activity.settings.MiuixListScaffold
import com.Johnny.wcx.features.items.payment.stats.RedPacketRecordEntity
import com.Johnny.wcx.features.items.payment.stats.RedPacketStatsManager
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.utils.theme.ModuleTheme
import com.Johnny.wcx.utils.android.showToast
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import top.yukonga.miuix.kmp.basic.Card

/**
 * 抢红包金额统计详情页。
 *
 * 数据加载/清空/导出均在 IO 协程完成；页面销毁时 Compose 作用域自动取消
 * 未完成任务，不持有 Activity 长生命周期引用。
 */
@Keep
class RedPacketStatsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ModuleTheme {
                RedPacketStatsScreen(onBack = { finish() })
            }
        }
    }
}

@Composable
private fun RedPacketStatsScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()

    var refreshKey by remember { mutableIntStateOf(0) }
    var selectedYear by remember { mutableStateOf<Int?>(null) }
    var report by remember { mutableStateOf(RedPacketStatsManager.YearReport()) }
    var summary by remember { mutableStateOf(RedPacketStatsManager.Summary()) }

    // refreshKey / 年份变化时重新加载（挂起函数内部切 IO 线程，主线程只等结果）
    LaunchedEffect(refreshKey, selectedYear) {
        report = RedPacketStatsManager.loadReport(selectedYear)
        summary = RedPacketStatsManager.loadSummary()
    }

    MiuixListScaffold(
        title = "抢红包金额统计",
        navigationIcon = {
            Box(
                modifier = Modifier.size(40.dp).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "\u2039", fontSize = 30.sp, fontWeight = FontWeight.Medium)
            }
        }
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                YearFilterRow(
                    years = report.years,
                    selectedYear = selectedYear,
                    onSelect = { selectedYear = it },
                )
                SummaryCard(report, summary)
                if (selectedYear != null && report.months.isNotEmpty()) {
                    MonthlyCard(report.months)
                }
                ActionButtons(
                    onClear = {
                        scope.launch {
                            val ok = RedPacketStatsManager.clearAll()
                            showToast(if (ok) "已清空全部记录" else "清空失败，请重试")
                            refreshKey++
                        }
                    },
                    onExport = {
                        scope.launch {
                            val result = RedPacketStatsManager.exportText()
                            showToast(result.message)
                        }
                    },
                )
                if (report.records.isEmpty()) {
                    Text(
                        text = "暂无记录",
                        fontSize = 14.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        if (report.records.isNotEmpty()) {
            items(report.records.size, key = { report.records[it].id }) { index ->
                RecordRow(report.records[index])
            }
        }
    }
}

/** 年份筛选：全部 / 2026 年 / 2025 年 …（与微信账单一样可按年回看）。 */
@Composable
private fun YearFilterRow(
    years: List<Int>,
    selectedYear: Int?,
    onSelect: (Int?) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        YearChip(label = "全部", selected = selectedYear == null) { onSelect(null) }
        years.forEach { year ->
            YearChip(label = "$year 年", selected = selectedYear == year) { onSelect(year) }
        }
    }
}

@Composable
private fun YearChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val background = if (selected) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.secondaryVariant
    }
    val foreground = if (selected) Color.White else MiuixTheme.colorScheme.onSecondaryVariant
    Text(
        text = label,
        fontSize = 13.sp,
        color = foreground,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
private fun SummaryCard(
    report: RedPacketStatsManager.YearReport,
    summary: RedPacketStatsManager.Summary,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatItem("范围", report.selectedYear?.let { "$it 年" } ?: "全部")
            StatItem("累计总额", formatMoney(report.totalAmount))
            StatItem("累计数量", "${report.totalCount} 笔")
            StatItem("单个平均", formatMoney(report.avgAmount))
            StatItem("未抢到", "${report.failedCount} 次")
            // 「全部」视图额外给出今日/本周；选中年份时只看该年
            if (report.selectedYear == null) {
                StatItem("今日", "${formatMoney(summary.todayAmount)}（${summary.todayCount} 笔）")
                StatItem("本周", formatMoney(summary.weekAmount))
            }
        }
    }
}

@Composable
private fun MonthlyCard(months: List<RedPacketStatsManager.MonthStat>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = "按月", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            months.forEach { month ->
                StatItem(
                    "${month.month} 月",
                    "${formatMoney(month.total)}（${month.count} 笔）",
                )
            }
        }
    }
}

@Composable
private fun StatItem(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ActionButtons(onClear: () -> Unit, onExport: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = onClear,
            modifier = Modifier.weight(1f),
        ) { Text("清空全部记录") }
        Button(
            onClick = onExport,
            modifier = Modifier.weight(1f),
        ) { Text("导出文本记录") }
    }
}

@Composable
private fun RecordRow(record: RedPacketRecordEntity) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = record.chatName.ifBlank { "未知会话" },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "¥${formatMoney(record.money)}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = "发送人：${record.senderName.ifBlank { "未知" }}　${record.msgType}",
                fontSize = 13.sp,
            )
            Text(
                text = formatTime(record.timestamp),
                fontSize = 12.sp,
            )
        }
    }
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
