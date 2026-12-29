package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.app.Application
import android.content.ContentValues
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Switch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.Johnny.wcx.ai.GalgameEngine
import com.Johnny.wcx.features.ai.AiConfig
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.models.MessageInfo
import com.Johnny.wcx.features.api.ui.WeCurrentConversationApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.AiConfigPanel
import com.Johnny.wcx.ui.content.AiConfigStatusRow
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.style.SoftCard
import com.Johnny.wcx.ui.style.WxPalette
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.getTopMostActivity
import com.tencent.mm.pluginsdk.ui.chat.ChatFooter
import dev.ujhhgtg.reflekt.reflekt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Galgame-Wechat（Galgame 模式）。
 *
 * 开启并配置 AI 模型后：在私聊 / 群聊页面收到新消息（或进入会话）时，
 * 自动读取最近 n 句对话交给 AI 生成 3 条简短回复，以卡片悬浮在输入框上方。
 *
 * - 点击卡片中某条回复：默认填入输入框（由用户自行点发送）；
 * - 设置里勾选「直接发送」后，点击即发送；
 * - n 与「直接发送」在功能设置对话框里修改；
 * - AI 接口沿用全局「AI 助手 → 设置 → AI 配置」。
 */
@Feature(
    name = "Galgame-Wechat",
    categories = ["聊天"],
    description = "Galgame 模式：私聊/群聊自动联想前 n 句对话，由 AI 生成 3 条简短回复卡片悬浮在输入框上方，点击填充（或直接发送）"
)
object GalgameWechat : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "GalgameWechat"

    private const val KEY_HISTORY_COUNT = "galgame_history_count"
    private const val KEY_SEND_DIRECTLY = "galgame_send_directly"
    private const val KEY_FLOATING_BALL = "galgame_floating_ball_enabled"

    private const val DEFAULT_HISTORY_COUNT = 6
    private const val MIN_HISTORY_COUNT = 1
    private const val MAX_HISTORY_COUNT = 50

    /** 收到消息后的防抖：对方连发几条时只在最后一条之后生成一次。 */
    private const val DEBOUNCE_MS = 1000L

    /** 进入会话后的延迟：等页面 / 消息列表稳定。 */
    private const val OPEN_DELAY_MS = 700L

    private var historyCountPref by prefOption(KEY_HISTORY_COUNT, DEFAULT_HISTORY_COUNT)
    private var sendDirectlyPref by prefOption(KEY_SEND_DIRECTLY, false)
    private var floatingBallPref by prefOption(KEY_FLOATING_BALL, true)

    /** 联想最近多少句对话（n）。 */
    val historyCount: Int
        get() = historyCountPref.coerceIn(MIN_HISTORY_COUNT, MAX_HISTORY_COUNT)

    /** 点击卡片回复后是否直接发送；false = 只填入输入框。 */
    val sendDirectly: Boolean
        get() = sendDirectlyPref

    /** 悬浮球模式：开启后不再自动读取会话内容，改为聊天页显示悬浮球，点击后才推演。 */
    val floatingBallEnabled: Boolean
        get() = floatingBallPref

    fun setHistoryCount(count: Int) {
        historyCountPref = count.coerceIn(MIN_HISTORY_COUNT, MAX_HISTORY_COUNT)
    }

    fun setSendDirectly(enabled: Boolean) {
        sendDirectlyPref = enabled
    }

    fun setFloatingBall(enabled: Boolean) {
        floatingBallPref = enabled
        // 切换模式时立即同步悬浮球：开启→显示；关闭→移除。
        runCatching {
            val activity = getTopMostActivity()
            if (enabled) {
                if (activity != null) syncFloatingBall(activity)
            } else {
                GalgameFloatingBall.dismiss()
            }
        }.onFailure { WeLogger.w(TAG, "同步悬浮球失败：${it.message}") }
    }

    val minHistoryCount: Int get() = MIN_HISTORY_COUNT
    val maxHistoryCount: Int get() = MAX_HISTORY_COUNT

    /** 每个会话的待生成任务：同一会话只保留最后一个。 */
    private val pending = ConcurrentHashMap<String, Job>()
    private val generation = ConcurrentHashMap<String, Long>()
    private var scope = newScope()

    private fun newScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onEnable() {
        scope = newScope()
        WeDatabaseListenerApi.addListener(this)
        hookConversationSwitch()
        // 悬浮球模式默认开：开启后由悬浮球点击触发，不再自动推演。
        registerLifecycle()
        ensureOverlayDismissListener()
        // 如果开启时已经在聊天页，resume 已经过去，主动同步一次悬浮球。
        if (floatingBallEnabled) {
            runCatching {
                val activity = getTopMostActivity()
                if (activity != null) syncFloatingBall(activity)
            }
        }
        WeLogger.i(TAG, "Galgame-Wechat 已开启")
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        pending.values.forEach { it.cancel() }
        pending.clear()
        scope.cancel()
        GalgameOverlay.dismiss()
        runCatching { GalgameFloatingBall.dismiss() }
            .onFailure { WeLogger.w(TAG, "移除悬浮球失败：${it.message}") }
        unregisterLifecycle()
        WeLogger.i(TAG, "Galgame-Wechat 已关闭")
    }

    // ── 生命周期：聊天页进出时同步悬浮球 ────────────────────────────────────

    private var lifecycleCallbacks: Application.ActivityLifecycleCallbacks? = null

    private fun registerLifecycle() {
        if (lifecycleCallbacks != null) return
        val cb = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                runCatching { syncFloatingBall(activity) }
            }

            override fun onActivityPaused(activity: Activity) {
                runCatching { GalgameFloatingBall.dismiss() }
            }

            override fun onActivityDestroyed(activity: Activity) {
                if (activity.window?.decorView === GalgameFloatingBall.hostDecor()) {
                    runCatching { GalgameFloatingBall.dismiss() }
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        }
        runCatching { HostInfo.application.registerActivityLifecycleCallbacks(cb) }
            .onSuccess { lifecycleCallbacks = cb }
            .onFailure { WeLogger.w(TAG, "注册生命周期回调失败：${it.message}") }
    }

    private fun unregisterLifecycle() {
        lifecycleCallbacks?.let {
            runCatching { HostInfo.application.unregisterActivityLifecycleCallbacks(it) }
        }
        lifecycleCallbacks = null
    }

    /**
     * 以当前前台 Activity 为准同步悬浮球（只在悬浮球模式且 Galgame 开启时显示）。
     *
     * - 没有前台 Activity / 不在聊天页 → 移除；
     * - 在聊天页且卡片没有显示 → 确保悬浮球显示。
     */
    private fun syncFloatingBall(activity: Activity) {
        if (!isEnabled || !floatingBallEnabled || !AiConfig.isConfigured) {
            GalgameFloatingBall.dismiss()
            return
        }
        if (activity.isFinishing || activity.isDestroyed) {
            GalgameFloatingBall.dismiss()
            return
        }
        val footer = WeCurrentConversationApi.chatFooter
        if (footer == null || !footer.isShown || footer.height <= 0) {
            GalgameFloatingBall.dismiss()
            return
        }
        if (GalgameOverlay.isShowing()) {
            GalgameFloatingBall.dismiss()
            return
        }
        val decor = activity.window?.decorView
        if (decor == null || footer.rootView !== decor) {
            GalgameFloatingBall.dismiss()
            return
        }
        val talker = WeCurrentConversationApi.value.ifBlank { lastTalker }
        if (talker.isBlank()) {
            GalgameFloatingBall.dismiss()
            return
        }
        if (!GalgameFloatingBall.isShowing()) {
            GalgameFloatingBall.show(activity, footer)
        }
    }

    // ── 触发入口：新消息 / 切换会话 ────────────────────────────────────────

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        if (!isEnabled) return
        if (!AiConfig.isConfigured) return
        // 悬浮球模式：不自动读取聊天内容，只有点击悬浮球才推演。
        if (floatingBallEnabled) return

        val talker = values.getAsString("talker").orEmpty()
        if (talker.isBlank() || talker.startsWith("gh_")) return
        // 只对当前打开的会话生效：别的会话来消息不弹卡片。
        val current = WeCurrentConversationApi.value.ifBlank { lastTalker }
        if (talker != current) return

        val message = runCatching { MessageInfo.fromContentValues(values) }.getOrNull() ?: run {
            WeLogger.d(TAG, "onInsert: MessageInfo 解析失败 talker=$talker")
            return
        }
        val typeCode = message.typeCode
        // 系统消息 / 拍一拍不触发。
        if (typeCode == 9999 || typeCode == 10000 || typeCode == 10002) return

        if (message.isSelfSender) {
            // 用户自己发了消息：收起卡片并取消待生成（避免对方已经回完还弹旧建议）。
            GalgameOverlay.dismissFor(talker)
            invalidate(talker)
            return
        }
        WeLogger.d(TAG, "onInsert: 收到对方消息 talker=${mask(talker)} type=$typeCode，进入防抖")
        schedule(talker, DEBOUNCE_MS)
    }

    private fun hookConversationSwitch() {
        runCatching {
            ChatFooter::class.reflekt()
                .firstMethod { name = "setUserName" }
                .hookAfter {
                    val conv = args.getOrNull(0) as? String ?: return@hookAfter
                    if (conv.isBlank()) return@hookAfter
                    lastTalker = conv
                    GalgameOverlay.dismissIfNot(conv)
                    if (!isEnabled) return@hookAfter
                    WeLogger.d(TAG, "setUserName: 切换会话 ${mask(conv)}")
                    if (floatingBallEnabled) {
                        // 悬浮球模式：切换会话只刷新悬浮球，不自动推演。
                        val activity = getTopMostActivity()
                        if (activity != null) syncFloatingBall(activity)
                        return@hookAfter
                    }
                    schedule(conv, OPEN_DELAY_MS)
                }
        }.onFailure { WeLogger.w(TAG, "setUserName hook 失败：${it.message}") }
    }

    /** 最近一次 setUserName 记录的会话（WeCurrentConversationApi 未命中时的兜底）。 */
    @Volatile
    private var lastTalker: String = ""

    /** 防抖计时：同一会话的新消息会取消上一个任务并重新计时。 */
    private fun schedule(talker: String, delayMs: Long) {
        val seq = invalidate(talker)
        pending[talker] = scope.launch {
            try {
            delay(delayMs)
            if (generation[talker] != seq) return@launch
            if (!isEnabled) return@launch
            if (!AiConfig.isConfigured) {
                WeLogger.d(TAG, "schedule: AI 未配置，跳过")
                return@launch
            }
            val current = WeCurrentConversationApi.value.ifBlank { lastTalker }
            if (current != talker) {
                WeLogger.d(TAG, "schedule: 会话已切换（当前=${mask(current)} 目标=${mask(talker)}），放弃")
                return@launch
            }
            if (!GalgameEngine.hasRecentMessages(talker)) {
                WeLogger.d(TAG, "schedule: 会话无可用记录，跳过")
                return@launch
            }
            val footer = WeCurrentConversationApi.chatFooter ?: run {
                WeLogger.d(TAG, "schedule: chatFooter 为空，跳过")
                return@launch
            }
            val activity = getTopMostActivity() ?: run {
                WeLogger.d(TAG, "schedule: 无前台 Activity，跳过")
                return@launch
            }
            val title = runCatching { WeDatabaseApi.getDisplayName(talker) }.getOrDefault(talker)
                .ifBlank { talker }
            Handler(Looper.getMainLooper()).post {
                if (!isEnabled) return@post
                if (activity.isFinishing || activity.isDestroyed) return@post
                val decor = activity.window?.decorView
                if (footer.rootView !== decor) {
                    WeLogger.d(TAG, "schedule: footer 不在当前 decor，跳过")
                    return@post
                }
                if (!footer.isShown || footer.height <= 0) {
                    WeLogger.d(TAG, "schedule: footer 不可见，跳过")
                    return@post
                }
                WeLogger.d(TAG, "schedule: 弹出卡片 ${mask(talker)}")
                GalgameOverlay.show(activity, talker, title, footer)
            }
            } finally {
                pending.remove(talker, coroutineContext[Job])
            }
        }
    }

    private fun mask(talker: String): String =
        if (talker.length <= 8) talker else talker.take(4) + "…" + talker.takeLast(2)

    /**
     * 悬浮球点击入口：触发一次 AI 推演并弹出卡片。
     * 悬浮球被隐藏，卡片关闭后由 [GalgameOverlay.setOnDismissed] 恢复。
     */
    fun triggerFromFloatingBall() {
        if (!isEnabled) return
        if (!AiConfig.isConfigured) {
            WeLogger.d(TAG, "悬浮球触发：AI 未配置，跳过")
            return
        }
        val talker = WeCurrentConversationApi.value.ifBlank { lastTalker }
        if (talker.isBlank()) {
            WeLogger.d(TAG, "悬浮球触发：没有当前会话")
            return
        }
        val footer = WeCurrentConversationApi.chatFooter ?: return
        val activity = getTopMostActivity() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        WeLogger.d(TAG, "悬浮球触发推演 ${mask(talker)}")
        GalgameFloatingBall.dismiss()
        Handler(Looper.getMainLooper()).post {
            if (!isEnabled) return@post
            val decor = activity.window?.decorView
            if (decor == null || footer.rootView !== decor) return@post
            if (!footer.isShown || footer.height <= 0) return@post
            // 主线程不做数据库查询，标题以会话 ID 兜底
            GalgameOverlay.show(activity, talker, talker, footer)
        }
    }

    /** 悬浮球 -> 卡片显示期间隐藏，关闭后恢复。 */
    private fun ensureOverlayDismissListener() {
        GalgameOverlay.setOnDismissed {
            if (!isEnabled || !floatingBallEnabled) return@setOnDismissed
            val activity = getTopMostActivity() ?: return@setOnDismissed
            // 延后到下一轮消息：show() 内部也会 dismiss 一次，必须等新卡片就位后再判断是否恢复悬浮球。
            Handler(Looper.getMainLooper()).post { syncFloatingBall(activity) }
        }
    }

    private fun invalidate(talker: String): Long {
        pending.remove(talker)?.cancel()
        return generation.merge(talker, 1L, Long::plus) ?: 1L
    }

    // ── 功能设置对话框 ──────────────────────────────────────────────────────

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var showConfig by remember { mutableStateOf(false) }
            if (showConfig) {
                AlertDialogContent(
                    title = { Text("AI 配置") },
                    text = {
                        AiConfigPanel(
                            modifier = Modifier.heightIn(max = 520.dp),
                            onDismiss = { showConfig = false },
                            onSaved = { showConfig = false },
                        )
                    },
                    confirmButton = {
                        TextButton({ showConfig = false }) { Text("关闭") }
                    },
                )
            } else {
                GalgameSettingsDialog(
                    onOpenConfig = { showConfig = true },
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun GalgameSettingsDialog(
    onOpenConfig: () -> Unit,
    onDismiss: () -> Unit,
) {
    var count by remember { mutableStateOf(GalgameWechat.historyCount) }
    var direct by remember { mutableStateOf(GalgameWechat.sendDirectly) }
    var floatingBall by remember { mutableStateOf(GalgameWechat.floatingBallEnabled) }

    AlertDialogContent(
        title = { Text("Galgame-Wechat") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SoftCard(contentPadding = 0) {
                    AiConfigStatusRow(onClick = onOpenConfig)
                }
                SoftCard(contentPadding = 12) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable {
                            floatingBall = !floatingBall
                            GalgameWechat.setFloatingBall(floatingBall)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "悬浮球模式",
                                fontSize = 15.sp,
                                color = WxPalette.textPrimary(),
                            )
                            Text(
                                text = if (floatingBall) {
                                    "聊天页右侧显示悬浮球，点击后才推演；不再自动读取聊天内容"
                                } else {
                                    "收到新消息时自动联想并弹出卡片"
                                },
                                fontSize = 11.sp,
                                color = WxPalette.textSecondary(),
                            )
                        }
                        Switch(
                            checked = floatingBall,
                            onCheckedChange = {
                                floatingBall = it
                                GalgameWechat.setFloatingBall(it)
                            },
                        )
                    }
                }
                SoftCard(contentPadding = 12) {
                    Text(
                        text = "联想前 $count 句对话",
                        fontSize = 15.sp,
                        color = WxPalette.textPrimary(),
                    )
                    Text(
                        text = "生成回复前读取当前会话最近 $count 句对话（1–${GalgameWechat.maxHistoryCount}）",
                        fontSize = 11.sp,
                        color = WxPalette.textSecondary(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StepperButton("−") {
                            if (count > 1) {
                                count -= 1
                                GalgameWechat.setHistoryCount(count)
                            }
                        }
                        Text(
                            text = "$count",
                            fontSize = 18.sp,
                            color = WxPalette.textPrimary(),
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                        StepperButton("+") {
                            if (count < GalgameWechat.maxHistoryCount) {
                                count += 1
                                GalgameWechat.setHistoryCount(count)
                            }
                        }
                    }
                }
                SoftCard(contentPadding = 12) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable {
                            direct = !direct
                            GalgameWechat.setSendDirectly(direct)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "点击后直接发送",
                                fontSize = 15.sp,
                                color = WxPalette.textPrimary(),
                            )
                            Text(
                                text = if (direct) "点卡片回复立即发出" else "点卡片回复只填入输入框，由你手动发送",
                                fontSize = 11.sp,
                                color = WxPalette.textSecondary(),
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = direct,
                            onCheckedChange = {
                                direct = it
                                GalgameWechat.setSendDirectly(it)
                            },
                        )
                    }
                }
                Text(
                    text = if (floatingBall) {
                        "当前为悬浮球模式：聊天页右侧显示悬浮球，点击后才进行 AI 推演并弹出卡片（不自动读取聊天内容）。"
                    } else {
                        "当前为自动模式：私聊和群聊收到新消息时会自动联想最近 $count 句对话，在输入框上方显示 3 条 AI 简短回复卡片。"
                    },
                    fontSize = 11.sp,
                    color = WxPalette.textTertiary(),
                )
            }
        },
        confirmButton = {
            TextButton(onDismiss) { Text("完成") }
        },
    )
}

@Composable
private fun StepperButton(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(WxPalette.insetSurface())
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 18.sp, color = WxPalette.Primary)
    }
}