package com.Johnny.wcx.features.items.beautify

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

/**
 * 美化活动过渡动画：从点击的控件位置展开遮罩，模拟元素级共享过渡。
 *
 * 只在「点击触发的页面切换」时接管系统过渡；按主题 windowBackground 取色，
 * 深浅色自适应；所有 hook 均做空值与边界保护，动画结束或超时后移除遮罩。
 */
@Feature(name = "美化活动过渡动画", categories = ["界面美化"], description = "将部分活动过渡动画替换为元素级共享过渡动画")
object BeautifyActivityTransitionAnimation : SwitchFeature() {

    private const val TAG = "BeautifyActivityTransitionAnimation"
    private const val ORIGIN_MAX_AGE_MS = 800L
    private const val ANIM_DURATION_MS = 420L

    private data class Origin(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val at: Long
    )

    @Volatile
    private var enabled = false

    /** 最近一次有效点击的源视图位置；仅用于本次 Activity 切换，消费后即清空。 */
    @Volatile
    private var origin: Origin? = null

    override fun onEnable() {
        enabled = true
        origin = null
        installHooks()
    }

    override fun onDisable() {
        enabled = false
        origin = null
    }

    private fun installHooks() {
        // 采集触发源：只记录可见且有尺寸的点击控件，不做逐次日志、不做无效坐标保存
        View::class.reflekt()
            .firstMethod { name = "performClick" }
            .hookBefore {
                if (!enabled) return@hookBefore
                val view = thisObject as? View ?: return@hookBefore
                if (!view.isShown || view.width <= 0 || view.height <= 0) return@hookBefore
                runCatching {
                    val loc = intArrayOf(0, 0)
                    view.getLocationOnScreen(loc)
                    origin = Origin(loc[0], loc[1], view.width, view.height, System.currentTimeMillis())
                }.onFailure { WeLogger.w(TAG, "读取点击源位置失败：${it.message}") }
            }

        // 只接管由点击触发的过渡；后台/推送/定时启动的页面不干涉
        runCatching {
            Activity::class.reflekt()
                .firstMethod { name = "overridePendingTransition"; parameters(Int::class, Int::class) }
                .hookBefore { if (enabled && hasFreshOrigin()) result = null }
        }.onFailure { WeLogger.w(TAG, "hook overridePendingTransition(2) 失败：${it.message}") }
        runCatching {
            Activity::class.reflekt()
                .firstMethod { name = "overridePendingTransition"; parameters(Int::class, Int::class, Int::class) }
                .hookBefore { if (enabled && hasFreshOrigin()) result = null }
        }.onFailure { WeLogger.d(TAG, "hook overridePendingTransition(3) 跳过：${it.message}") }

        Activity::class.reflekt()
            .firstMethod { name = "onPostCreate" }
            .hookBefore {
                if (!enabled) return@hookBefore
                val src = origin?.takeIf { System.currentTimeMillis() - it.at <= ORIGIN_MAX_AGE_MS }
                    ?: return@hookBefore
                origin = null
                val activity = thisObject as? Activity ?: return@hookBefore
                if (activity.isFinishing) return@hookBefore
                val decor = runCatching { activity.window?.decorView as? ViewGroup }.getOrNull()
                    ?: return@hookBefore
                // 取主题窗口背景色，保证深色模式不会白闪；透明则安全降级
                val bg = runCatching {
                    val ta = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
                    try {
                        ta.getColor(0, Color.TRANSPARENT)
                    } finally {
                        ta.recycle()
                    }
                }.getOrDefault(Color.TRANSPARENT)
                if (bg == Color.TRANSPARENT) return@hookBefore

                decor.post {
                    if (!enabled || activity.isFinishing || activity.isDestroyed) return@post
                    runCatching {
                        val decorLoc = intArrayOf(0, 0)
                        decor.getLocationOnScreen(decorLoc)
                        val screenW = decor.width.toFloat()
                        val screenH = decor.height.toFloat()
                        if (screenW <= 0f || screenH <= 0f) return@post
                        val mask = View(activity).apply {
                            setBackgroundColor(bg)
                            isClickable = false
                            isFocusable = false
                            elevation = 1000f
                            layoutParams = FrameLayout.LayoutParams(src.width, src.height)
                            x = src.x - decorLoc[0].toFloat()
                            y = src.y - decorLoc[1].toFloat()
                            pivotX = 0f
                            pivotY = 0f
                        }
                        decor.addView(mask)
                        val remove = {
                            if (mask.parent === decor) decor.removeView(mask)
                        }
                        // 动画被中断/取消时的兜底清理，防止遮罩残留挡住界面
                        mask.postDelayed(remove, ANIM_DURATION_MS + 400L)
                        mask.animate()
                            .x(0f)
                            .y(0f)
                            .scaleX(screenW / src.width)
                            .scaleY(screenH / src.height)
                            .setDuration(ANIM_DURATION_MS)
                            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
                            .withEndAction(remove)
                            .start()
                    }.onFailure { WeLogger.w(TAG, "播放共享过渡动画失败：${it.message}") }
                }
            }
    }

    private fun hasFreshOrigin(): Boolean {
        val o = origin ?: return false
        return System.currentTimeMillis() - o.at <= ORIGIN_MAX_AGE_MS
    }
}
