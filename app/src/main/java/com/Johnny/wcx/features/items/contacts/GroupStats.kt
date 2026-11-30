package com.Johnny.wcx.features.items.contacts

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeApi
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 群活跃统计：统计指定群在一段时间内的消息量、活跃成员、发言排行与进退群数量。
 *
 * 纯数据库聚合，不做 hook，不影响收发消息。
 */
@Feature(
    name = "群活跃统计",
    categories = ["联系人与群组"],
    description = "统计群消息量、活跃成员、发言排行与进退群数量"
)
object GroupStats : ClickableFeature() {

    private const val TAG = "GroupStats"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true

    private val RANGES = listOf(7, 30, 90)
    private const val SYSTEM_MSG_TYPE = 10000
    private const val MAX_MESSAGES = 50000

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var days by remember { mutableStateOf(7) }
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var result by remember { mutableStateOf<String?>(null) }
            var busy by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }
                        .onFailure { WeLogger.e(TAG, "load groups failed", it) }
                        .getOrDefault(emptyList())
                }
            }

            val currentResult = result
            if (currentResult != null) {
                AlertDialogContent(
                    title = { Text("群活跃统计") },
                    text = {
                        DefaultColumn(scrollable = true) {
                            Text(currentResult)
                        }
                    },
                    confirmButton = { Button({ onDismiss() }) { Text("关闭") } },
                    dismissButton = {
                        TextButton({
                            result = null
                            busy = false
                        }) { Text("重新统计") }
                    }
                )
            } else {
                AlertDialogContent(
                    title = { Text("群活跃统计") },
                    text = {
                        DefaultColumn(scrollable = true) {
                            RANGES.forEach { d ->
                                ListItem(
                                    modifier = Modifier.clickable { days = d },
                                    headlineContent = { Text("近 $d 天") },
                                    trailingContent = { if (days == d) Text("已选") else Text("") }
                                )
                            }
                            ListItem(
                                modifier = Modifier.clickable {
                                    if (busy) return@clickable
                                    showComposeDialog(context) {
                                        ContactsSelector(
                                            title = "选择要统计的群",
                                            contacts = groups,
                                            initialSelectedWxIds = emptySet(),
                                            onDismiss = onDismiss,
                                            onConfirm = { selected ->
                                                val target = selected.firstOrNull()
                                                onDismiss()
                                                if (target == null) {
                                                    showToast(context, "未选择群")
                                                } else {
                                                    busy = true
                                                    scope.launch {
                                                        val text = withContext(Dispatchers.IO) {
                                                            runCatching { compute(target, days) }
                                                                .onFailure { WeLogger.e(TAG, "compute failed", it) }
                                                                .getOrElse { "统计失败：" + it.message }
                                                        }
                                                        result = text
                                                        busy = false
                                                    }
                                                }
                                            }
                                        )
                                    }
                                },
                                headlineContent = { Text("选择群") },
                                supportingContent = { Text("点击开始统计") }
                            )
                            if (busy) Text("统计中…")
                        }
                    },
                    confirmButton = { Button({ onDismiss() }) { Text("关闭") } }
                )
            }
        }
    }

    private fun compute(groupId: String, days: Int): String {
        val now = System.currentTimeMillis() / 1000
        val from = now - days * 86_400L
        val messages = WeDatabaseApi.getMessagesBetween(
            groupId, from, now,
            limit = MAX_MESSAGES,
            newestFirst = true,
        )
        if (messages.isEmpty()) return "近 $days 天没有消息"

        val names = runCatching { WeDatabaseApi.getGroupMemberDisplayNames(groupId) }
            .getOrDefault(emptyMap())
        val self = runCatching { WeApi.selfWxId }.getOrNull()

        val counter = HashMap<String, Int>()
        var joins = 0
        var leaves = 0
        val truncated = messages.size >= MAX_MESSAGES

        for (m in messages) {
            if (m.typeCode == SYSTEM_MSG_TYPE) {
                val c = m.content.orEmpty()
                when {
                    c.contains("退出了群聊") || c.contains("移出了群聊") -> leaves++
                    c.contains("加入了群聊") || c.contains("加入群聊") -> joins++
                }
                continue
            }
            val sender = if (m.isSend == 1) {
                self ?: "我"
            } else {
                m.content.orEmpty().substringBefore(':', "").trim()
                    .takeIf { it.startsWith("wxid_") } ?: continue
            }
            counter[sender] = (counter[sender] ?: 0) + 1
        }

        val sb = StringBuilder()
        sb.append("近 ").append(days).append(" 天\n")
        sb.append("消息 ").append(messages.size)
        if (truncated) sb.append("+")
        sb.append(" 条 · 活跃 ").append(counter.size).append(" 人\n")
        sb.append("入群 ").append(joins).append(" · 退群 ").append(leaves).append("\n\n")
        sb.append("发言排行\n")

        counter.entries.sortedByDescending { it.value }.take(10).forEachIndexed { index, entry ->
            val name = if (entry.key == self) "我" else names[entry.key] ?: entry.key
            sb.append(index + 1).append(". ").append(name)
                .append("  ").append(entry.value).append(" 条\n")
        }
        return sb.toString()
    }
}
