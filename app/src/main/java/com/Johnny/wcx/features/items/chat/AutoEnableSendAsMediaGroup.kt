package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.TextView
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.loader.compat.XC_MethodHook
import com.Johnny.wcx.loader.compat.XposedBridge
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.reflection.ClassLoaders

/**
 * 自动勾选「发送后合并展示」。
 *
 * 不实现 IResolveDex，避免编译期 methodHash 变化导致 FeaturesLoader 跳过本功能。
 * 微信 8.0.81 选图页已改为 LocalMediaPickerUI，且该选项不一定是 Activity 的直接字段，
 * 因此除老 AlbumPreviewUI/ImagePreviewUI 的反射字段勾选外，增加按文案扫描 View 树的通用兜底。
 */
@Feature(
    name = "自动启用合并发送媒体",
    categories = ["聊天"],
    description = "发送媒体时自动勾选「发送后合并展示」选项"
)
object AutoEnableSendAsMediaGroup : SwitchFeature() {

    private const val TAG = "AutoEnableSendAsMediaGroup"

    private const val ALBUM_PREVIEW_UI = "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI"
    private const val IMAGE_PREVIEW_UI = "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI"
    private const val LOCAL_MEDIA_PICKER = "com.tencent.mm.plugin.picker.LocalMediaPickerUI"
    private const val KEY_SEND_AS_MEDIA_GROUP = "key_send_as_media_group"
    private const val MERGE_LABEL = "合并展示"

    override fun onEnable() {
        val album = runCatching { Class.forName(ALBUM_PREVIEW_UI, false, ClassLoaders.HOST) }.getOrNull()
        val image = runCatching { Class.forName(IMAGE_PREVIEW_UI, false, ClassLoaders.HOST) }.getOrNull()
        val picker = runCatching { Class.forName(LOCAL_MEDIA_PICKER, false, ClassLoaders.HOST) }.getOrNull()
        if (album == null && image == null && picker == null) {
            WeLogger.w(TAG, "未找到相册/图片预览/选图页，自动勾选合并发送不可用")
            return
        }

        album?.let { clazz ->
            hookAfter(clazz, "initView") { applyMergeOption(it) }
            hookAfter(clazz, "w9", java.lang.Integer.TYPE) { applyMergeOption(it) }
            hookAfter(clazz, "u9", java.lang.Integer.TYPE) { applyMergeOption(it) }
            hookAfterCreate(clazz, injectExtra = false)
        }
        image?.let { clazz ->
            hookAfter(clazz, "initView") { applyMergeOption(it) }
            hookAfter(clazz, "U8") { applyMergeOption(it) }
            hookAfter(clazz, "S8", java.lang.Integer.TYPE) { applyMergeOption(it) }
            hookAfterCreate(clazz, injectExtra = true)
        }
        picker?.let { clazz ->
            hookAfterCreate(clazz, injectExtra = false)
            hookAfter(clazz, "onResume") { (it as? Activity)?.let(::scheduleViewScan) }
        }
        WeLogger.i(TAG, "已安装合并发送自动勾选 hook")
    }

    private fun hookAfter(
        clazz: Class<*>,
        name: String,
        vararg params: Class<*>,
        action: (Any) -> Unit
    ) {
        val method = runCatching { clazz.getDeclaredMethod(name, *params) }.getOrNull() ?: return
        runCatching {
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching { action(param.thisObject) }
                        .onFailure { WeLogger.w(TAG, "自动勾选合并发送异常: ${it.message}") }
                }
            })
        }.onFailure { WeLogger.w(TAG, "hook ${clazz.simpleName}#$name 失败: ${it.message}") }
    }

    private fun hookAfterCreate(clazz: Class<*>, injectExtra: Boolean) {
        val method = runCatching { clazz.getDeclaredMethod("onCreate", Bundle::class.java) }.getOrNull() ?: return
        runCatching {
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!injectExtra) return
                    (param.thisObject as? Activity)?.intent?.putExtra(KEY_SEND_AS_MEDIA_GROUP, true)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    activity.window?.decorView?.post {
                        applyMergeOption(activity)
                        scheduleViewScan(activity)
                    }
                }
            })
        }.onFailure { WeLogger.w(TAG, "hook ${clazz.simpleName}#onCreate 失败: ${it.message}") }
    }

    /** 控件可能异步 inflate，前 120 帧内持续检查，仅针对已找到的按钮做轻量复核。 */
    private fun scheduleViewScan(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        var frames = 0
        var cached: CompoundButton? = null
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                frames++
                val button = cached?.takeIf { it.isAttachedToWindow }
                    ?: runCatching { findMergeButton(decor) }.getOrNull().also { cached = it }
                if (button != null && !button.isChecked) {
                    runCatching {
                        button.isChecked = true
                        WeLogger.i(TAG, "已按文案勾选合并发送: ${button.javaClass.name}")
                    }
                }
                if (frames >= 120) {
                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                }
                return true
            }
        }
        runCatching { decor.viewTreeObserver.addOnPreDrawListener(listener) }
            .onFailure { WeLogger.w(TAG, "注册合并发送扫描失败: ${it.message}") }
    }

    /** 按「合并展示」文案定位其所在行的 CompoundButton。 */
    private fun findMergeButton(root: View): CompoundButton? {
        val label = findMergeLabel(root) ?: return null
        var parent: View? = label.parent as? View
        var level = 0
        while (parent != null && level < 4) {
            findCompoundButton(parent)?.let { return it }
            parent = parent.parent as? View
            level++
        }
        return null
    }

    private fun findMergeLabel(view: View): TextView? {
        if (view is TextView && view.text?.toString()?.contains(MERGE_LABEL) == true) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findMergeLabel(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun findCompoundButton(view: View): CompoundButton? {
        if (view is CompoundButton) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findCompoundButton(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /** 找到页面唯一的「发送后合并展示」勾选框及与其联动的 boolean 字段并同时置为选中。 */
    private fun applyMergeOption(target: Any?) {
        val activity = target as? Activity ?: return
        val fields = generateSequence<Class<*>>(activity.javaClass) { it.superclass }
            .takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .onEach { runCatching { it.isAccessible = true } }
            .toList()
        val checkBoxField = fields.firstOrNull { it.type == CheckBox::class.java }
            ?: fields.firstOrNull { CompoundButton::class.java.isAssignableFrom(it.type) }
        if (checkBoxField == null) return
        val booleanField = fields.indexOf(checkBoxField)
            .let { idx -> (idx - 1 downTo 0).map { fields[it] }.firstOrNull { it.type == Boolean::class.javaPrimitiveType } }
        runCatching {
            val box = checkBoxField.get(activity) as? CompoundButton
            if (box?.isChecked == false) {
                box.isChecked = true
                WeLogger.i(TAG, "已自动勾选合并发送[${activity.javaClass.name}] checkbox=${checkBoxField.name} flag=${booleanField?.name}")
            }
            if (booleanField != null) booleanField.setBoolean(activity, true)
        }.onFailure { WeLogger.w(TAG, "自动勾选合并发送失败: ${it.message}") }
    }
}
