package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.os.Bundle
import android.widget.CheckBox
import android.widget.CompoundButton
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.loader.compat.XC_MethodHook
import com.Johnny.wcx.loader.compat.XposedBridge
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.reflection.ClassLoaders

/**
 * 自动勾选「发送后合并展示」。
 *
 * 不实现 IResolveDex：8.0.80/8.0.81 中该选项的埋点字符串与字段全部混淆，
 * 用 DexKit 委托会让功能受编译期 methodHash 缓存约束，源码一改就触发
 * 「incomplete cache, awaiting re-resolution」被 FeaturesLoader 整段跳过；
 * 改为按类名直接反射定位，hook 只挂在相册/预览页的生命周期与数量更新方法上。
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
    private const val KEY_SEND_AS_MEDIA_GROUP = "key_send_as_media_group"

    override fun onEnable() {
        val album = runCatching { Class.forName(ALBUM_PREVIEW_UI, false, ClassLoaders.HOST) }.getOrNull()
        val image = runCatching { Class.forName(IMAGE_PREVIEW_UI, false, ClassLoaders.HOST) }.getOrNull()
        if (album == null && image == null) {
            WeLogger.w(TAG, "未找到相册/图片预览页，自动勾选合并发送不可用")
            return
        }

        // 8.0.81: initView() 初始化勾选框，w9(I)/u9(I) 随选择数量变化重建或重置勾选状态
        album?.let { clazz ->
            hookAfter(clazz, "initView") { applyMergeOption(it) }
            hookAfter(clazz, "w9", Int::class.javaPrimitiveType) { applyMergeOption(it) }
            hookAfter(clazz, "u9", Int::class.javaPrimitiveType) { applyMergeOption(it) }
            hookAfterCreate(clazz, injectExtra = false)
        }
        // 8.0.81: U8()/S8(I) 为图片预览页的合并展示状态更新方法
        image?.let { clazz ->
            hookAfter(clazz, "initView") { applyMergeOption(it) }
            hookAfter(clazz, "U8") { applyMergeOption(it) }
            hookAfter(clazz, "S8", Int::class.javaPrimitiveType) { applyMergeOption(it) }
            hookAfterCreate(clazz, injectExtra = true)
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
                    activity.window?.decorView?.post { applyMergeOption(activity) }
                }
            })
        }.onFailure { WeLogger.w(TAG, "hook ${clazz.simpleName}#onCreate 失败: ${it.message}") }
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
        if (checkBoxField == null) {
            WeLogger.w(TAG, "未找到合并发送勾选框字段[${activity.javaClass.name}]")
            return
        }
        val booleanField = fields.indexOf(checkBoxField)
            .let { idx -> (idx - 1 downTo 0).map { fields[it] }.firstOrNull { it.type == Boolean::class.javaPrimitiveType } }
        runCatching {
            (checkBoxField.get(activity) as? CompoundButton)?.isChecked = true
            if (booleanField != null) booleanField.setBoolean(activity, true)
            WeLogger.i(TAG, "已自动勾选合并发送[${activity.javaClass.name}] checkbox=${checkBoxField.name} flag=${booleanField?.name}")
        }.onFailure { WeLogger.w(TAG, "自动勾选合并发送失败: ${it.message}") }
    }
}
