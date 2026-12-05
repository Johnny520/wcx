package com.Johnny.wcx.features.items.contacts

import android.os.Environment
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
import java.io.File
import java.io.FileWriter

/**
 * 群成员导出：把指定群的成员名单导出为 CSV。
 */
@Feature(
    name = "群成员导出",
    categories = ["联系人与群组"],
    description = "把指定群的成员名单导出为 CSV 文件"
)
object GroupMemberExport : ClickableFeature() {

    private const val TAG = "GroupMemberExport"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var groups by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
            var busy by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()

            LaunchedEffect(Unit) {
                groups = withContext(Dispatchers.IO) {
                    runCatching { WeDatabaseApi.getGroups() }
                        .onFailure { WeLogger.e(TAG, "load groups failed", it) }
                        .getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("群成员导出") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable {
                                if (busy) return@clickable
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "选择要导出的群",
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
                                                    val message = withContext(Dispatchers.IO) {
                                                        runCatching { export(target) }
                                                            .onFailure { WeLogger.e(TAG, "export failed", it) }
                                                            .getOrElse { "导出失败：" + it.message }
                                                    }
                                                    showToast(context, message)
                                                    busy = false
                                                }
                                            }
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("选择群") },
                            supportingContent = { Text("导出到 Download/WCX") }
                        )
                        if (busy) Text("导出中…")
                    }
                },
                confirmButton = { Button({ onDismiss() }) { Text("关闭") } }
            )
        }
    }

    private fun export(groupId: String): String {
        val members = WeDatabaseApi.getGroupMembers(groupId)
        if (members.isEmpty()) return "该群没有成员数据"
        val groupName = runCatching { WeDatabaseApi.getDisplayName(groupId) }.getOrDefault(groupId)
        val groupNicknames = runCatching { WeDatabaseApi.getGroupMemberDisplayNames(groupId) }
            .getOrDefault(emptyMap())

        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "WCX"
        )
        dir.mkdirs()
        val safeName = groupName.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(24)
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault())
            .format(java.util.Date())
        val file = File(dir, "wcx_group_${safeName}_$stamp.csv")

        FileWriter(file, Charsets.UTF_8).use { writer ->
            writer.write("微信ID,昵称,群昵称,微信号,备注\n")
            members.forEach { m ->
                val groupNick = groupNicknames[m.wxId].orEmpty()
                writer.write(
                    listOf(m.wxId, m.nickname, groupNick, m.customWxId, m.remarkName)
                        .joinToString(",") { csv(it) }
                )
                writer.write("\n")
            }
        }
        return "已导出 ${members.size} 人 → ${file.absolutePath}"
    }

    private fun csv(value: String?): String {
        val v = value.orEmpty()
        return if (v.any { it == ',' || it == '"' || it == '\n' }) {
            "\"" + v.replace("\"", "\"\"") + "\""
        } else {
            v
        }
    }
}
