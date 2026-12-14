package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger

/**
 * 发送图片时自动勾选「实况」（Live Photo）。
 *
 * 行为仿照「自动启用发送原图」：相册预览页 resume 后分三轮扫视图树，按文案
 * 找到「实况」勾选项并点一下；命中一次即停，避免重复点击把勾选取消。
 *
 * 默认关闭（实况会显著增大发送体积，且只在对方也支持时才有意义），在功能列表里手动开启。
 */
@Feature(
    name = "自动勾选实况照片",
    categories = ["聊天"],
    description = "发图时自动勾选「实况」，默认关闭",
)
object AutoSelectLivePhotoOnSend : SwitchFeature() {

    private const val TAG = "AutoSelectLivePhoto"

    override val defaultEnabled: Boolean = false

    private const val PREVIEW_CLASS_ALBUM = "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI"
    private const val PREVIEW_CLASS_IMAGE = "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI"

    private val PREVIEW_CLASSES = listOf(PREVIEW_CLASS_ALBUM, PREVIEW_CLASS_IMAGE)

    /** 实况选项的文案（中英文 + 常见变体）。运行时是资源字符串，dex 里没有中文常量。 */
    private val LIVE_KEYWORDS = listOf("实况", "Live Photo", "LivePhoto", "动态照片")

    private var callbacks: Application.ActivityLifecycleCallbacks? = null

    override fun onEnable() {
        if (callbacks != null) return
        val created = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                val name = activity.javaClass.name
                if (PREVIEW_CLASSES.none { it == name }) return
                val decor = activity.window?.decorView ?: return
                val clicked = java.util.concurrent.atomic.AtomicBoolean(false)
                val handler = Handler(Looper.getMainLooper())
                for ((index, delay) in longArrayOf(300L, 1000L, 2500L).withIndex()) {
                    handler.postDelayed({
                        if (clicked.get()) return@postDelayed
                        runCatching {
                            if (checkLive(decor)) clicked.set(true)
                        }.onFailure { WeLogger.w(TAG, "勾选实况失败（第${index + 1}轮）", it) }
                    }, delay)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        runCatching { HostInfo.application.registerActivityLifecycleCallbacks(created) }
            .onSuccess { callbacks = created }
            .onFailure { WeLogger.w(TAG, "注册生命周期失败", it) }
    }

    override fun onDisable() {
        callbacks?.let { runCatching { HostInfo.application.unregisterActivityLifecycleCallbacks(it) } }
        callbacks = null
    }

    /**
     * 扫视图树找「实况」勾选项并点它。
     *
     * 只点「可见 + 可点击（或父容器可点击）+ 文本精确命中关键字」的 View：
     * 文案用精确匹配而不是包含，避免误点到「实况照片说明」之类的长文本。
     */
    private fun checkLive(root: View): Boolean {
        var clicked = false

        fun matchText(t: String?): Boolean {
            if (t.isNullOrBlank()) return false
            val text = t.trim()
            return LIVE_KEYWORDS.any { kw -> text.equals(kw, ignoreCase = true) }
        }

        fun walk(view: View, depth: Int) {
            if (clicked || depth > 20) return
            val text = (view as? TextView)?.text?.toString()
            if (view.isShown && matchText(text) && view.isEnabled) {
                // 文本本身可能不可点，点击其父容器（微信这类开关常是 TextView + 外层 FrameLayout）
                val target = if (view.isClickable) view else view.parent as? View
                if (target != null && target.isClickable) {
                    target.performClick()
                    clicked = true
                    WeLogger.i(TAG, "已自动勾选「实况」：text=$text")
                    return
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i), depth + 1)
            }
        }

        walk(root, 0)
        return clicked
    }
}
