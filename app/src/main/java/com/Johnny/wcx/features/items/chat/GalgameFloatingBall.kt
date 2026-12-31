package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.Johnny.wcx.ui.utils.LifecycleOwnerProvider
import com.Johnny.wcx.ui.utils.XposedLifecycleOwner
import com.Johnny.wcx.ui.utils.setLifecycleOwner
import com.Johnny.wcx.ui.utils.theme.ModuleTheme
import com.Johnny.wcx.utils.WeLogger
import kotlin.math.max

/**
 * Galgame-Wechat 悬浮球。
 *
 * 挂在 decorView 上、位于输入栏（ChatFooter）上方右侧的一枚小圆球；
 * 点击触发一次 AI 推演并弹出卡片。只在「悬浮球模式」且 Galgame 开启时出现，
 * 离开聊天页 / 卡片显示期间自动收起。
 */
object GalgameFloatingBall {

    private const val TAG = "GalgameFloatingBall"

    private val lock = Any()

    private var ballView: ComposeView? = null
    private var host: Activity? = null
    private var observer: LifecycleEventObserver? = null
    private var lifecycleOwner: XposedLifecycleOwner? = null
    private var preDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var footer: View? = null
    private var hostDecor: ViewGroup? = null
    private var footerDetachListener: View.OnAttachStateChangeListener? = null

    fun isShowing(): Boolean = synchronized(lock) { ballView != null }

    /** 当前悬浮球所在窗口的 decorView（Activity 销毁时用于判断）。 */
    fun hostDecor(): ViewGroup? = synchronized(lock) { hostDecor }

    /** 显示悬浮球（若已显示则只更新锚点/位置）。 */
    fun show(activity: Activity, footer: View) {
        if (isShowing()) {
            updateFooter(footer)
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
        val ball = ComposeView(activity).apply {
            isSaveEnabled = false
            setLifecycleOwner(owner)
            setContent {
                ModuleTheme {
                    FloatingBall(onClick = { GalgameWechat.triggerFromFloatingBall() })
                }
            }
        }
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        ).apply {
            marginEnd = dip(activity, 12)
        }

        // 悬浮球贴在 ChatFooter 上沿上方 8dp：用 translationY 贴，避免每帧改 layoutParams 引起重排。
        // 每次读取字段而不是捕获局部 footer：footer 被复用时 updateFooter 会换掉它。
        //
        // 同时兜底「离开聊天页」：微信聊天页是 LauncherUI 里的 Fragment，返回主界面时
        // Activity 不会 pause，ON_PAUSE/ON_STOP 收不到；ChatFooter 被摘出视图树才是可靠的信号。
        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            val f = this.footer
            if (f == null || !f.isAttachedToWindow || !f.isShown || f.height <= 0) {
                if (isShowing()) {
                    Handler(Looper.getMainLooper()).post { dismiss() }
                }
                return@OnPreDrawListener true
            }
            val decorLoc = IntArray(2)
            val footLoc = IntArray(2)
            decor.getLocationInWindow(decorLoc)
            f.getLocationInWindow(footLoc)
            val targetY = max(0, footLoc[1] - decorLoc[1] - ball.height - dip(activity, 8)).toFloat()
            if (ball.translationY != targetY) {
                ball.translationY = targetY
            }
            true
        }
        ball.viewTreeObserver.addOnPreDrawListener(preDrawListener)

        // ChatFooter detach 时立刻收起悬浮球（返回主界面 / 切换会话）。
        val detachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                Handler(Looper.getMainLooper()).post { dismiss() }
            }
        }
        footer.addOnAttachStateChangeListener(detachListener)

        synchronized(lock) {
            decor.addView(ball, params)
            this.ballView = ball
            this.host = activity
            this.observer = obs
            this.lifecycleOwner = owner
            this.preDraw = preDrawListener
            this.footer = footer
            this.hostDecor = decor
            this.footerDetachListener = detachListener
        }
    }

    private fun updateFooter(footer: View) {
        synchronized(lock) {
            val old = this.footer
            val detach = this.footerDetachListener
            if (old != null && detach != null) {
                runCatching { old.removeOnAttachStateChangeListener(detach) }
            }
            this.footer = footer
            if (detach != null) footer.addOnAttachStateChangeListener(detach)
        }
    }

    fun dismiss() {
        val snapshot = synchronized(lock) {
            val current = Snapshot(
                ballView, host, observer, lifecycleOwner, preDraw, footer, hostDecor, footerDetachListener,
            )
            ballView = null
            host = null
            observer = null
            lifecycleOwner = null
            preDraw = null
            footer = null
            hostDecor = null
            footerDetachListener = null
            current
        }
        val action = Runnable {
            runCatching { snapshot.ball?.let { (it.parent as? ViewGroup)?.removeView(it) } }
            runCatching {
                val listener = snapshot.preDraw
                if (listener != null) snapshot.ball?.viewTreeObserver?.removeOnPreDrawListener(listener)
            }
            runCatching {
                val owner = snapshot.activity as? LifecycleOwner
                if (owner != null && snapshot.observer != null) {
                    owner.lifecycle.removeObserver(snapshot.observer)
                }
            }
            runCatching {
                val detach = snapshot.footerDetachListener
                if (detach != null) snapshot.footer?.removeOnAttachStateChangeListener(detach)
            }
            runCatching { snapshot.owner?.onDestroy() }
        }
        runOnMain(action)
    }

    private class Snapshot(
        val ball: ComposeView?,
        val activity: Activity?,
        val observer: LifecycleEventObserver?,
        val owner: XposedLifecycleOwner?,
        val preDraw: ViewTreeObserver.OnPreDrawListener?,
        val footer: View?,
        val decor: ViewGroup?,
        val footerDetachListener: View.OnAttachStateChangeListener?,
    )

    private fun dip(activity: Activity, value: Int): Int =
        (activity.resources.displayMetrics.density * value).toInt()

    private fun runOnMain(action: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run()
        else Handler(Looper.getMainLooper()).post(action)
    }
}

/** 悬浮球本体：一枚渐变圆球，中间写 Galgame 的「G」。 */
@Composable
private fun FloatingBall(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .padding(4.dp)
            .size(48.dp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF00D4A0), Color(0xFF3D7EFF)),
                ),
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "G",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}
