package com.Johnny.wcx.features.items.moments

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import android.os.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 朋友圈导出：把自己的朋友圈导出为 Markdown 或 JSON。
 *
 * 数据来源复用批量删除功能的枚举能力（SnsInfo 表 + TreeMap 解密后的 ContentDesc），
 * 导出文件写到模块目录的 moments_export/ 下，图片以链接形式保留。
 */
@Feature(
    name = "朋友圈导出",
    categories = ["朋友圈"],
    description = "把自己的朋友圈导出为 Markdown 或 JSON 文件"
)
object MomentsExport : ClickableFeature() {

    private const val TAG = "MomentsExport"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true

    private val RANGES = listOf("全部", "近一年", "近三年")

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var rangeIndex by remember { mutableStateOf(0) }
            var jsonFormat by remember { mutableStateOf(false) }

            AlertDialogContent(
                title = { Text("朋友圈导出") },
                text = {
                    DefaultColumn(scrollable = true) {
                        RANGES.forEachIndexed { i, label ->
                            ListItem(
                                modifier = Modifier.clickable { rangeIndex = i },
                                headlineContent = { Text(label) },
                                trailingContent = {
                                    if (rangeIndex == i) Text("已选") else Text("")
                                }
                            )
                        }
                        ListItem(
                            modifier = Modifier.clickable { jsonFormat = !jsonFormat },
                            headlineContent = { Text("导出为 JSON") },
                            trailingContent = { Switch(checked = jsonFormat, onCheckedChange = null) }
                        )
                        Text("图片保留链接；文件位置：WCX/moments_export")
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val range = rangeIndex
                        val asJson = jsonFormat
                        onDismiss()
                        exportAsync(context, range, asJson)
                    }) { Text("开始导出") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }

    private fun exportAsync(context: Activity, rangeIndex: Int, asJson: Boolean) {
        showToast(context, "开始导出…")
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val yearTo = Calendar.getInstance().get(Calendar.YEAR)
                val yearFrom = when (rangeIndex) {
                    1 -> yearTo - 1
                    2 -> yearTo - 3
                    else -> 2014
                }
                val items = BatchDeleteMoments.loadMyMoments(
                    BatchDeleteMoments.DeleteOptions(
                        mode = BatchDeleteMoments.FilterMode.BY_YEAR,
                        yearFrom = yearFrom,
                        yearTo = yearTo,
                        limit = 5000,
                    )
                )
                if (items.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        showToast(context, "没有读取到朋友圈数据；若确认有内容，可能是当前微信版本的数据层未适配")
                    }
                    return@launch
                }

                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "WCX"
                )
                dir.mkdirs()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                val name = "朋友圈_$stamp" + if (asJson) ".json" else ".md"
                val file = File(dir, name)
                val content = if (asJson) buildJson(items) else buildMarkdown(items)
                file.writeText(content, Charsets.UTF_8)

                WeLogger.i(TAG, "exported ${items.size} -> ${file.absolutePath}")
                withContext(Dispatchers.Main) {
                    showToast(context, "已导出 ${items.size} 条 → ${file.absolutePath}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WeLogger.e(TAG, "export failed", e)
                withContext(Dispatchers.Main) { showToast(context, "导出失败：" + e.message) }
            }
        }
    }

    private fun buildMarkdown(items: List<BatchDeleteMoments.MomentItem>): String {
        val sb = StringBuilder()
        sb.append("# 朋友圈导出\n\n")
        sb.append("导出时间：")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date()))
            .append("\n\n共 ").append(items.size).append(" 条\n")
        var lastMonth = ""
        for (item in items) {
            if (item.yearMonth != lastMonth) {
                lastMonth = item.yearMonth
                sb.append("\n## ").append(lastMonth).append("\n\n")
            }
            sb.append("### ").append(item.createTimeText)
            if (item.kind.isNotBlank()) sb.append(" · ").append(item.kind)
            sb.append("\n\n")
            if (item.preview.isNotBlank()) {
                sb.append(item.preview.trim()).append("\n\n")
            }
            item.images.forEachIndexed { i, url ->
                sb.append("![图片").append(i + 1).append("](").append(url).append(")\n")
            }
            if (item.images.isNotEmpty()) sb.append("\n")
        }
        return sb.toString()
    }

    private fun buildJson(items: List<BatchDeleteMoments.MomentItem>): String {
        val arr = JSONArray()
        for (item in items) {
            val obj = JSONObject()
            obj.put("snsId", item.snsId.toString())
            obj.put("localId", item.localId)
            obj.put("createTime", item.createTime)
            obj.put("createTimeText", item.createTimeText)
            obj.put("yearMonth", item.yearMonth)
            obj.put("type", item.type)
            obj.put("kind", item.kind)
            obj.put("text", item.preview)
            obj.put("imageCount", item.imageCount)
            val imgs = JSONArray()
            item.images.forEach { imgs.put(it) }
            obj.put("images", imgs)
            arr.put(obj)
        }
        val root = JSONObject()
        root.put("exportedAt", System.currentTimeMillis())
        root.put("total", items.size)
        root.put("moments", arr)
        return root.toString(2)
    }
}
