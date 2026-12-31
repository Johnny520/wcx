package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.widget.CheckBox
import android.widget.CompoundButton
import dev.ujhhgtg.reflekt.utils.toClass
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexField
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

@Feature(
    name = "自动启用合并发送媒体",
    categories = ["聊天"],
    description = "发送媒体时自动勾选「发送后合并展示」选项"
)
object AutoEnableSendAsMediaGroup : SwitchFeature(), IResolveDex {

    private const val TAG = "AutoEnableSendAsMediaGroup"

    private const val ALBUM_PREVIEW_UI = "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI"
    private const val IMAGE_PREVIEW_UI = "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI"
    private const val KEY_SEND_AS_MEDIA_GROUP = "key_send_as_media_group"

    /**
     * 「发送后合并展示」是 8.0.69+ 才有的选项（AlbumPreviewUI/ImagePreviewUI 中均包含
     * 宿主自身 AOP 埋点字符串 initSendAsMediaGroupingViews），8.0.65/8.0.67 不存在，
     * 因此允许解析失败。
     */
    private val methodInitSendAsMediaGroupingViews by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = ALBUM_PREVIEW_UI
            usingEqStrings("initSendAsMediaGroupingViews")
        }
    }

    /**
     * 选择数量变化回调（包含 updateSendAsMediaGroupViews 埋点字符串的方法）。
     * 微信在数量 < 3 时会把勾选状态重置为 false，因此需要在这里随数量重新勾选。
     */
    private val methodUpdateSendAsMediaGroupViews by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = ALBUM_PREVIEW_UI
            usingEqStrings("updateSendAsMediaGroupViews")
        }
    }

    /**
     * 勾选状态字段：在三个支持版本中，包含 updateSendAsMediaGroupViews 埋点字符串的方法
     * 只写入这一个 boolean 字段（选中状态重置为 false），据此唯一定位。
     */
    private val sendAsMediaGroupField by dexField(allowFailure = true) {
        matcher {
            declaredClass = ALBUM_PREVIEW_UI
            type = "boolean"
            addWriteMethod {
                usingEqStrings("updateSendAsMediaGroupViews")
            }
        }
    }

    /** AlbumPreviewUI 中唯一的 CheckBox 即「发送后合并展示」勾选框 */
    private val sendAsMediaGroupCheckBoxField by dexField(allowFailure = true) {
        matcher {
            declaredClass = ALBUM_PREVIEW_UI
            type(CheckBox::class.java)
        }
    }

    override fun onEnable() {
        if (methodInitSendAsMediaGroupingViews.isPlaceholder ||
            methodUpdateSendAsMediaGroupViews.isPlaceholder
        ) {
            WeLogger.w(TAG, "锚点在当前微信版本已失效（相册合并发送埋点已改版），跳过")
            return
        }

        methodInitSendAsMediaGroupingViews.hookAfter { applyMergeOption(thisObject) }
        methodUpdateSendAsMediaGroupViews.hookAfter { applyMergeOption(thisObject) }

        IMAGE_PREVIEW_UI.toClass().hookBeforeOnCreate {
            (thisObject as? Activity)?.intent?.putExtra(KEY_SEND_AS_MEDIA_GROUP, true)
        }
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
