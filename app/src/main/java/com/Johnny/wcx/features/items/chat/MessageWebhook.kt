package com.Johnny.wcx.features.items.chat

import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 消息推送：把收到的消息以 JSON POST 到自建 Webhook。
 *
 * 用于接入自己的机器人 / 工单系统 / 消息归档服务。
 * 只出站，不修改任何微信行为；失败只记日志，不重试，避免堆积。
 */
@Feature(
    name = "消息推送",
    categories = ["聊天"],
    description = "把收到的消息以 JSON POST 到自建 Webhook"
)
object MessageWebhook : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "MessageWebhook"

    private const val KEY_URL = "webhook_url"
    private const val KEY_ENABLE = "webhook_enable"
    private const val KEY_GROUP = "webhook_include_group"
    private const val KEY_SELF = "webhook_include_self"
    private const val KEY_KEYWORDS = "webhook_keywords"

    private const val TIMEOUT_MS = 8000
    private const val MAX_PER_SECOND = 5

    private val sendTimes = ArrayDeque<Long>()

    private var scope: CoroutineScope? = null

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        WeLogger.i(TAG, "disabled")
    }

    private fun url(): String = runCatching { WePrefs.getStringOrDef(KEY_URL, "") }.getOrDefault("")

    private fun enabled(): Boolean = runCatching { WePrefs.getBoolOrDef(KEY_ENABLE, false) }.getOrDefault(false)

    private fun includeGroup(): Boolean = runCatching { WePrefs.getBoolOrDef(KEY_GROUP, true) }.getOrDefault(true)

    private fun includeSelf(): Boolean = runCatching { WePrefs.getBoolOrDef(KEY_SELF, false) }.getOrDefault(false)

    private fun keywords(): List<String> =
        runCatching { WePrefs.getStringOrDef(KEY_KEYWORDS, "") }.getOrDefault("")
            .split(',', '，', ';', '；', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        if (!enabled()) return
        val target = url()
        if (target.isBlank()) return
        val currentScope = scope ?: return

        val isSend = values.getAsInteger("isSend") ?: 0
        if (isSend != 0 && !includeSelf()) return

        val talker = values.getAsString("talker") ?: return
        if (talker.isBlank()) return
        val isGroup = talker.isGroupChatWxId
        if (isGroup && !includeGroup()) return

        val content = values.getAsString("content").orEmpty()
        val body = if (isGroup) content.substringAfter(':', content) else content
        val sender = if (isSend != 0) "self" else content.substringBefore(':', "").trim()

        val kw = keywords()
        if (kw.isNotEmpty() && kw.none { body.contains(it, ignoreCase = true) }) return

        val type = values.getAsInteger("type") ?: 0
        val createTime = runCatching { values.getAsLong("createTime") }.getOrNull() ?: 0L

        if (!tryConsumeRate()) return

        currentScope.launch {
            runCatching {
                val payload = JSONObject()
                payload.put("talker", talker)
                payload.put("isGroup", isGroup)
                payload.put("sender", sender)
                payload.put("type", type)
                payload.put("content", body)
                payload.put("createTime", createTime)
                payload.put("timestamp", System.currentTimeMillis())
                val ok = postJson(target, payload.toString())
                WeLogger.d(TAG, "webhook ${if (ok) "ok" else "failed"} talker=$talker")
            }.onFailure { WeLogger.e(TAG, "webhook failed", it) }
        }
    }

    /** 每条消息一个协程，高频会话可能瞬间打出几十个连接，这里做秒级限流。 */
    private fun tryConsumeRate(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(sendTimes) {
            while (sendTimes.isNotEmpty() && now - sendTimes.first() > 1000L) sendTimes.removeFirst()
            if (sendTimes.size >= MAX_PER_SECOND) return false
            sendTimes.addLast(now)
            return true
        }
    }

    private fun postJson(target: String, body: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(target).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            val out: OutputStream = conn.outputStream
            out.use { it.write(bytes) }
            val code = conn.responseCode
            code in 200..299
        } catch (e: Exception) {
            WeLogger.e(TAG, "post failed", e)
            false
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var enableState by remember { mutableStateOf(enabled()) }
            var urlState by remember { mutableStateOf(url()) }
            var groupState by remember { mutableStateOf(includeGroup()) }
            var selfState by remember { mutableStateOf(includeSelf()) }
            var kwState by remember {
                mutableStateOf(runCatching { WePrefs.getStringOrDef(KEY_KEYWORDS, "") }.getOrDefault(""))
            }

            AlertDialogContent(
                title = { Text("消息推送") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable { enableState = !enableState },
                            headlineContent = { Text("启用") },
                            trailingContent = { Switch(checked = enableState, onCheckedChange = null) }
                        )
                        OutlinedTextField(
                            value = urlState,
                            onValueChange = { urlState = it },
                            label = { Text("Webhook 地址") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = kwState,
                            onValueChange = { kwState = it },
                            label = { Text("关键词（留空推送全部）") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        ListItem(
                            modifier = Modifier.clickable { groupState = !groupState },
                            headlineContent = { Text("包含群消息") },
                            trailingContent = { Switch(checked = groupState, onCheckedChange = null) }
                        )
                        ListItem(
                            modifier = Modifier.clickable { selfState = !selfState },
                            headlineContent = { Text("包含自己发送") },
                            trailingContent = { Switch(checked = selfState, onCheckedChange = null) }
                        )
                        Text("POST JSON：talker / sender / type / content / createTime")
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        runCatching {
                            val u = urlState.trim()
                            if (enableState && u.isNotBlank() && !u.startsWith("http")) {
                                showToast(context, "地址需要以 http 开头")
                                return@runCatching
                            }
                            if (enableState && u.startsWith("http://")) {
                                showToast(context, "Android 9+ 默认禁止明文 HTTP，建议改成 https")
                            }
                            WePrefs.putBool(KEY_ENABLE, enableState)
                            WePrefs.putString(KEY_URL, u)
                            WePrefs.putBool(KEY_GROUP, groupState)
                            WePrefs.putBool(KEY_SELF, selfState)
                            WePrefs.putString(KEY_KEYWORDS, kwState.trim())
                            showToast(context, "已保存")
                            onDismiss()
                        }.onFailure {
                            WeLogger.e(TAG, "save failed", it)
                            showToast(context, "保存失败：" + it.message)
                        }
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }
}
