package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.Johnny.wcx.ai.GalgameEngine
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.ui.WeCurrentConversationApi
import com.Johnny.wcx.ui.style.WxPalette
import com.Johnny.wcx.ui.utils.LifecycleOwnerProvider
import com.Johnny.wcx.ui.utils.XposedLifecycleOwner
import com.Johnny.wcx.ui.utils.setLifecycleOwner
import com.Johnny.wcx.ui.utils.theme.ModuleTheme
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import dev.ujhhgtg.reflekt.reflekt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Galgame-Wechat 悬浮卡片。
 *
 * 位置：输入框（ChatFooter）正上方，随键盘弹起 / 收起由 preDraw 重新贴合。
 * 不使用 Dialog / Scrim：只挂一层 WRAP_CONTENT 的 ComposeView 在 decorView 上，
 * 卡片之外的触摸事件照常穿透到微信聊天页。
 */
object GalgameOverlay {

    private const val TAG = "GalgameOverlay"

    private val lock = Any()

    private var cardView: ComposeView? = null
    private var controller: Controller? = null
    private var host: Activity? = null
    private var observer: LifecycleEventObserver? = null
    private var lifecycleOwner: XposedLifecycleOwner? = null
    private var preDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var footer: View? = null
    private var footerDetachListener: View.OnAttachStateChangeListener? = null
    private var currentTalker: String? = null
    private var viewToken = 0

    /** 卡片关闭后的回调（用于恢复悬浮球显示）。 */
    @Volatile
    private var onDismissed: (() -> Unit)? = null

    fun isShowing(): Boolean = synchronized(lock) { cardView != null }

    fun setOnDismissed(listener: (() -> Unit)?) {
        onDismissed = listener
    }

    /** 卡片内容状态：Compose 订阅，外部刷新只改 attempt。 */
    class Controller {
        var loading by mutableStateOf(true)
        var replies by mutableStateOf<List<String>>(emptyList())
        var error by mutableStateOf<String?>(null)
        var attempt by mutableIntStateOf(0)
    }

    fun isShowingFor(talker: String): Boolean = synchronized(lock) { currentTalker } == talker

    fun dismissFor(talker: String) {
        if (synchronized(lock) { currentTalker } == talker) dismiss()
    }

    /** 当前显示的不是 [talker] 时收起（切换会话时用）。 */
    fun dismissIfNot(talker: String) {
        val current = synchronized(lock) { currentTalker } ?: return
        if (current != talker) dismiss()
    }

    /** 同一会话已在显示：只刷新内容，不重建 View。 */
    fun refreshFor(talker: String) {
        val ctrl = synchronized(lock) {
            if (currentTalker == talker) controller else null
        } ?: return
        val action = Runnable {
            ctrl.replies = emptyList()
            ctrl.error = null
            ctrl.loading = true
            ctrl.attempt++
        }
        runOnMain(action)
    }

    fun dismiss() {
        val hadCard = synchronized(lock) {
            viewToken++
            val current = Snapshot(
                cardView, controller, lifecycleOwner, observer, host, preDraw, footer,
                footerDetachListener, currentTalker,
            )
            cardView = null
            controller = null
            lifecycleOwner = null
            observer = null
            host = null
            preDraw = null
            footer = null
            footerDetachListener = null
            currentTalker = null
            current
        }
        val action = Runnable {
            runCatching { hadCard.card?.let { (it.parent as? ViewGroup)?.removeView(it) } }
            runCatching {
                val listener = hadCard.preDraw
                if (listener != null) hadCard.card?.viewTreeObserver?.removeOnPreDrawListener(listener)
            }
            runCatching {
                val owner = hadCard.activity as? LifecycleOwner
                if (owner != null && hadCard.observer != null) {
                    owner.lifecycle.removeObserver(hadCard.observer)
                }
            }
            runCatching {
                val detach = hadCard.footerDetachListener
                if (detach != null) hadCard.footer?.removeOnAttachStateChangeListener(detach)
            }
            runCatching { hadCard.owner?.onDestroy() }
            if (hadCard.card != null) {
                runCatching { onDismissed?.invoke() }
            }
        }
        runOnMain(action)
    }

    private class Snapshot(
        val card: ComposeView?,
        val controller: Controller?,
        val owner: XposedLifecycleOwner?,
        val observer: LifecycleEventObserver?,
        val activity: Activity?,
        val preDraw: ViewTreeObserver.OnPreDrawListener?,
        val footer: View?,
        val footerDetachListener: View.OnAttachStateChangeListener?,
        val talker: String?,
    )

    /**
     * 显示（或刷新）当前会话的卡片。
     *
     * @param activity 当前聊天页所在 Activity
     * @param talker 会话 id
     * @param title 会话显示名
     * @param footer 当前聊天页的 ChatFooter（悬浮位置以它为锚点）
     */
    fun show(activity: Activity, talker: String, title: String, footer: View?) {
        if (isShowingFor(talker)) {
            refreshFor(talker)
            return
        }
        dismiss()

        val decor = activity.window?.decorView as? ViewGroup ?: return
        runCatching { decor.setLifecycleOwner(LifecycleOwnerProvider.getOrCreate(activity)) }
        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) dismiss()
        }.also { lifecycle?.addObserver(it) }

        val owner = XposedLifecycleOwner.create()
        val ctrl = Controller()
        val card = ComposeView(activity).apply {
            isSaveEnabled = false
            isFocusable = false
            isFocusableInTouchMode = false
            setLifecycleOwner(owner)
            setContent {
                ModuleTheme {
                    GalgamePanel(
                        talker = talker,
                        title = title,
                        controller = ctrl,
                        onSelect = { reply -> onSelectReply(activity, talker, reply) },
                        onDismiss = { dismiss() },
                        onRefresh = {
                            ctrl.replies = emptyList()
                            ctrl.error = null
                            ctrl.loading = true
                            ctrl.attempt++
                        },
                    )
                }
            }
        }
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP,
        )
        // 位置用 translationY 贴到 ChatFooter 上沿：只改绘制位置，不触发 requestLayout。
        // 直接改 layoutParams.topMargin 会每帧 requestLayout，键盘动画期间容易抖/掉帧。
        //
        // 同时兜底「离开聊天页」：微信聊天页是 LauncherUI 里的 Fragment，返回主界面时
        // Activity 不会 pause，ON_PAUSE/ON_STOP 收不到；ChatFooter 被摘出视图树才是可靠的信号。
        val dismissPosted = java.util.concurrent.atomic.AtomicBoolean(false)
        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            val f = footer
            if (f == null || !f.isAttachedToWindow || !f.isShown || f.height <= 0) {
                // 视图树正在遍历：post 出去再移除，避免在 onPreDraw 中改视图树；只排队一次。
                if (dismissPosted.compareAndSet(false, true)) {
                    Handler(Looper.getMainLooper()).post { dismiss() }
                }
                return@OnPreDrawListener true
            }
            val decorLoc = IntArray(2)
            val footLoc = IntArray(2)
            decor.getLocationInWindow(decorLoc)
            f.getLocationInWindow(footLoc)
            val targetY = max(0, footLoc[1] - decorLoc[1] - card.height).toFloat()
            if (card.translationY != targetY) {
                card.translationY = targetY
            }
            true
        }
        card.viewTreeObserver.addOnPreDrawListener(preDrawListener)

        // ChatFooter detach 时立刻收起卡片（返回主界面 / 切换会话）。
        // post 出去再移除：onViewDetachedFromWindow 里直接改视图树不安全。
        val detachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                Handler(Looper.getMainLooper()).post { dismiss() }
            }
        }
        footer?.addOnAttachStateChangeListener(detachListener)

        synchronized(lock) {
            viewToken++
            decor.addView(card, params)
            this.cardView = card
            this.controller = ctrl
            this.lifecycleOwner = owner
            this.observer = obs
            this.host = activity
            this.preDraw = preDrawListener
            this.footer = footer
            this.footerDetachListener = detachListener
            this.currentTalker = talker
        }
    }

    /** 选中一条回复：按「直接发送」开关决定填充输入框还是发送。 */
    private fun onSelectReply(activity: Activity, talker: String, reply: String) {
        val sendDirectly = GalgameWechat.sendDirectly
        val clean = GalgameEngine.oneLineReply(reply)
        if (clean.isEmpty()) return
        if (sendDirectly) {
            val sendScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            sendScope.launch {
                try {
                    val ok = runCatching { WeMessageApi.sendText(talker, clean) }.getOrDefault(false)
                    if (ok) {
                        dismiss()
                    } else {
                        WeLogger.w(TAG, "Galgame 直接发送失败")
                        showToast("Galgame 回复发送失败，请重试")
                    }
                } finally {
                    sendScope.cancel()
                }
            }
        } else {
            val footer = WeCurrentConversationApi.chatFooter
            if (footer == null) {
                WeLogger.w(TAG, "填充失败：找不到 ChatFooter")
                showToast("填充输入框失败，请手动发送")
                return
            }
            runOnMain {
                runCatching { footer.lastText = clean }
                // 填入后唤起键盘，用户可直接点发送（参考 QuickRevokeAndEdit 的做法）。
                runCatching {
                    val toSendEt = footer.reflekt().invokeMethod("getToSendEt") ?: return@runCatching
                    val etView = toSendEt.reflekt().firstMethod {
                        returnType = View::class
                    }.invoke() as? View ?: return@runCatching
                    etView.requestFocus()
                    val im = etView.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    etView.post { im?.showSoftInput(etView, 0) }
                }
            }
            dismiss()
        }
    }

    private fun runOnMain(action: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run()
        else Handler(Looper.getMainLooper()).post(action)
    }
}

/**
 * 悬浮在输入框上方的三选项卡片。
 *
 * - 加载中：显示会话名 + 三点动画；
 * - 成功：3 条回复卡片，点一下填充输入框（或按开关直接发送）；
 * - 失败：错误文案 + 重试；
 * - 右上角：刷新 / 关闭。
 */
@Composable
private fun GalgamePanel(
    talker: String,
    title: String,
    controller: GalgameOverlay.Controller,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
) {
    val alive = remember(controller.attempt) { AtomicBoolean(true) }
    DisposableEffect(alive) {
        onDispose { alive.set(false) }
    }

    LaunchedEffect(controller.attempt) {
        controller.loading = true
        controller.error = null
        val result = withContext(Dispatchers.IO) {
            GalgameEngine.generate(
                talker = talker,
                historyCount = GalgameWechat.historyCount,
                shouldStop = { !alive.get() },
            )
        }
        controller.loading = false
        controller.replies = result.replies
        controller.error = result.error
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(WxPalette.cardBackground())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = WxPalette.textPrimary(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
                Text(
                    text = "· Galgame",
                    fontSize = 11.sp,
                    color = WxPalette.textTertiary(),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "↻",
                    fontSize = 14.sp,
                    color = WxPalette.textSecondary(),
                    modifier = Modifier
                        .clickable { onRefresh() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "✕",
                    fontSize = 13.sp,
                    color = WxPalette.textTertiary(),
                    modifier = Modifier
                        .clickable { onDismiss() }
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                )
            }

            when {
                controller.loading -> Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    InlineDots()
                }

                controller.error != null -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "生成失败：" + controller.error,
                        fontSize = 12.sp,
                        color = WxPalette.Danger,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "重试",
                        fontSize = 12.sp,
                        color = WxPalette.Primary,
                        modifier = Modifier
                            .clickable { onRefresh() }
                            .padding(start = 10.dp),
                    )
                }

                else -> controller.replies.forEach { reply ->
                    ReplyOption(reply = reply, onSelect = { onSelect(reply) })
                }
            }
        }
    }
}

@Composable
private fun ReplyOption(reply: String, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(WxPalette.insetSurface())
            .clickable { onSelect() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = reply,
            fontSize = 14.sp,
            color = WxPalette.textPrimary(),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun InlineDots() {
    val transition = rememberInfiniteTransition(label = "galgame-dots")
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val scale by transition.animateFloat(
                initialValue = 0.55f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(460, delayMillis = index * 120),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "galgame-dot$index",
            )
            Box(
                Modifier
                    .size(6.dp)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(CircleShape)
                    .background(WxPalette.Primary.copy(alpha = 0.85f))
            )
            if (index < 2) Spacer(Modifier.width(5.dp))
        }
    }
}