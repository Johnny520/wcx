package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.toClass
import dev.ujhhgtg.reflekt.utils.toClassOrNull

/**
 * 自动启用发送原图：选完图片进入预览页时，把「原图」勾上。
 *
 * ## 之前为什么失效
 *
 * 旧实现只在 `AlbumPreviewUI` / `ImagePreviewUI` 的 onCreate **之前**往 Intent 里塞
 * `send_raw_img=true`。这条路在 8.0.80 上不可靠：
 * - 两个类都是直接 `toClass()`，任何一个类改名就抛 ClassNotFoundException，整个功能装不上；
 * - 微信进页面后会自己初始化勾选状态，早塞的 extra 常常被覆盖。
 *
 * ## 现在怎么做
 *
 * 1. 保留原来的 intent extra（老版本仍然吃这一套）；
 * 2. 8.0.78+ 半屏相册选择器（灰度 clicfg_local_media_picker_chatting_opt）不再从
 *    预览页 Intent extra 读初始原图状态，而是由 ChattingLocalMediaPickerFeatureArguments
 *    提供；hook getInitialSendOriginal() 并给内嵌的 MediaTabAlbumUI.initView 补 extra。
 * 3. 额外挂 ActivityLifecycleCallbacks：预览页 / 半屏选择器 resume 后分三轮扫视图树，
 *    按 **控件资源名**（含 origin / raw）找那个勾选项，没勾就点一下。
 *    资源名在微信里一直保留，比按文本或按类型找稳得多。
 */
@Feature(
    name = "自动启用发送原图",
    categories = ["聊天"],
    description = "发送图片/视频时自动勾选「原图」，不再被压缩",
)
object AutoEnableNoCompressOnSendMedia : SwitchFeature() {

    /** 装上即生效：这个功能的语义就是「默认帮我勾上原图」，不需要用户再手动开一次。 */
    override val defaultEnabled: Boolean = true

    private const val TAG = "AutoEnableNoCompress"

    private const val PREVIEW_CLASS_ALBUM = "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI"
    private const val PREVIEW_CLASS_IMAGE = "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI"
    private const val PREVIEW_CLASS_GALLERY_ENTRY = "com.tencent.mm.plugin.gallery.ui.GalleryEntryUI"
    private const val PREVIEW_CLASS_MEDIA_TAB_PICKER =
        "com.tencent.mm.plugin.gallery.picker.tab.MediaTabPickerUI"

    /** 8.0.78+ 半屏选择器的初始勾选状态对象与内嵌相册页 */
    private const val LOCAL_PICKER_ARGUMENTS =
        "com.tencent.mm.plugin.picker.scene.chatting.ChattingLocalMediaPickerFeatureArguments"
    private const val MEDIA_TAB_ALBUM_UI = "com.tencent.mm.plugin.gallery.ui.MediaTabAlbumUI"

    private val PREVIEW_CLASSES = listOf(
        PREVIEW_CLASS_ALBUM, PREVIEW_CLASS_IMAGE, PREVIEW_CLASS_MEDIA_TAB_PICKER
    )
    private val EXTRA_STAGE_CLASSES = listOf(
        PREVIEW_CLASS_GALLERY_ENTRY,
        PREVIEW_CLASS_ALBUM,
        PREVIEW_CLASS_IMAGE,
    )

    private var callbacks: Application.ActivityLifecycleCallbacks? = null

    override fun onEnable() {
        // 1) onCreate 前塞 extra：微信在预览页 initView 里读这几个键决定原图状态，
        //    实测 8.0.80 会分别读 key_send_raw_image / send_raw_img 两个键，必须一起塞；
        //    key_force_show_raw_image_button 保证「原图」按钮本身可见。
        //    相册入口页也要挂：它会把自身 intent 的 extra 转交给预览页，早一步塞上更稳。
        EXTRA_STAGE_CLASSES.forEach { className ->
            runCatching {
                className.toClass().hookBeforeOnCreate {
                    val activity = thisObject as? Activity ?: return@hookBeforeOnCreate
                    val intent = activity.intent ?: return@hookBeforeOnCreate
                    intent.putExtra("key_send_raw_image", true)
                    intent.putExtra("send_raw_img", true)
                    intent.putExtra("key_force_show_raw_image_button", true)
                    WeLogger.i(TAG, "已写入原图 extra：$className")
                }
                WeLogger.i(TAG, "已挂 onCreate：$className")
            }.onFailure { WeLogger.w(TAG, "挂 onCreate 失败（$className）：${it.message}") }
        }

        // 2) 8.0.78+ 半屏相册选择器：初始原图状态由 FeatureArguments 提供，
        //    不再读预览页 Intent extra；hook getter 而非构造器，避免依赖构造签名。
        runCatching {
            LOCAL_PICKER_ARGUMENTS.toClassOrNull()
                ?.reflekt()
                ?.firstMethodOrNull {
                    name = "getInitialSendOriginal"
                    parameters()
                }
                ?.hookBefore { result = true }
                ?: WeLogger.w(TAG, "未找到半屏选择器 getInitialSendOriginal，走 extra/视图树兜底")
        }.onFailure { WeLogger.w(TAG, "挂半屏选择器原图 getter 失败：${it.message}") }

        // MediaTabPickerUI 把 MediaTabAlbumUI 作为内嵌 VAS 页面承载，走不到 Activity.onCreate；
        // 在其 initView 前补 extra，保证状态对象构造时能读到。
        runCatching {
            MEDIA_TAB_ALBUM_UI.toClassOrNull()
                ?.reflekt()
                ?.firstMethodOrNull { name = "initView" }
                ?.hookBefore {
                    val activity = thisObject as? Activity ?: return@hookBefore
                    val intent = activity.intent ?: return@hookBefore
                    intent.putExtra("key_send_raw_image", true)
                    intent.putExtra("send_raw_img", true)
                    intent.putExtra("key_force_show_raw_image_button", true)
                }
                ?: WeLogger.w(TAG, "未找到 MediaTabAlbumUI.initView，走 extra/视图树兜底")
        }.onFailure { WeLogger.w(TAG, "挂 MediaTabAlbumUI.initView 失败：${it.message}") }

        // 3) 新路：页面出来后按资源名把「原图」勾上
        if (callbacks != null) return
        val created = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                val name = activity.javaClass.name
                if (PREVIEW_CLASSES.none { it == name }) return
                val decor = activity.window?.decorView ?: return
                // 页面刚 resume 时勾选框可能还没布局完，分三轮扫描（300ms / 1s / 2.5s）。
                // 命中一次就停，避免非 Checkable 控件被重复点击反而取消勾选。
                val clicked = java.util.concurrent.atomic.AtomicBoolean(false)
                val handler = Handler(Looper.getMainLooper())
                for ((index, delay) in longArrayOf(300L, 1000L, 2500L).withIndex()) {
                    handler.postDelayed({
                        if (clicked.get()) return@postDelayed
                        runCatching {
                            if (checkOriginal(decor)) clicked.set(true)
                        }.onFailure { WeLogger.w(TAG, "勾选原图失败（第${index + 1}轮）", it) }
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
     * 扫视图树，按资源名找「原图」勾选项并点它。
     *
     * 用资源名（origin / raw）而不是控件文本：文本会随语言变，类型也不固定
     * （有时是 CheckBox，有时是自绘的 MMSwitchBtn）。
     */
    private fun checkOriginal(root: View): Boolean {
        var clicked = false
        fun walk(view: View, depth: Int) {
            if (clicked || depth > 20) return
            if (view.id != View.NO_ID) {
                val entry = runCatching { view.resources.getResourceEntryName(view.id) }
                    .getOrNull().orEmpty()
                // 命中「original / original_label / xxx_raw」这类控件，排除视频号
                // （finder_original）、图标资源（icons_outlined_origin）等无关项。
                val looksOriginal = (entry.contains("origin", ignoreCase = true) ||
                    entry.contains("raw", ignoreCase = true)) &&
                    !entry.contains("finder", ignoreCase = true) &&
                    !entry.contains("icons", ignoreCase = true) &&
                    !entry.contains("creative", ignoreCase = true)
                if (looksOriginal && view.isShown) {
                    val checked = runCatching {
                        (view as? android.widget.Checkable)?.isChecked
                    }.getOrNull()
                    if (checked != true) {
                        view.performClick()
                        clicked = true
                        WeLogger.i(TAG, "已勾选原图：$entry")
                        return
                    }
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index), depth + 1)
            }
        }
        walk(root, 0)
        if (!clicked) WeLogger.d(TAG, "没找到原图勾选项（当前页面可能不是预览页）")
        return clicked
    }
}
