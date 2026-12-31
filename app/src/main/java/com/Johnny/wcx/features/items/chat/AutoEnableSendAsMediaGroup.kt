package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.widget.CheckBox
import android.widget.CompoundButton
import dev.ujhhgtg.reflekt.utils.toClass
import com.Johnny.wcx.dexkit.abc.IResolveDex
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
     * 8.0.81 离线 DEX 交叉引用：
     * AlbumPreviewUI.initView() 含 initSendAsMediaGroupingViews；
     * AlbumPreviewUI.w9(I) 与 ImagePreviewUI.U8() 含 updateSendAsMediaGroupViews。
     * 字段全混淆（AlbumPreviewUI: CheckBox=n2 / boolean=l2；ImagePreviewUI: X1 / V1），
     * 改用运行时按类型与声明顺序反射定位，避免 DexKit 字段 matcher 随小版本漂移失效。
     */
    private val methodInitSendAsMediaGroupingViews by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = ALBUM_PREVIEW_UI
            usingEqStrings("initSendAsMediaGroupingViews")
        }
    }

    private val methodUpdateAlbumSendAsMediaGroupViews by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = ALBUM_PREVIEW_UI
            usingEqStrings("updateSendAsMediaGroupViews")
        }
    }

    private val methodUpdateImageSendAsMediaGroupViews by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = IMAGE_PREVIEW_UI
            usingEqStrings("updateSendAsMediaGroupViews")
        }
    }

    override fun onEnable() {
        if (methodInitSendAsMediaGroupingViews.isPlaceholder ||
            methodUpdateAlbumSendAsMediaGroupViews.isPlaceholder
        ) {
            WeLogger.w(TAG, "锚点在当前微信版本已失效（相册合并发送埋点已改版），跳过")
            return
        }

        methodInitSendAsMediaGroupingViews.hookAfter { applyMergeOption(thisObject) }
        methodUpdateAlbumSendAsMediaGroupViews.hookAfter { applyMergeOption(thisObject) }
        if (!methodUpdateImageSendAsMediaGroupViews.isPlaceholder) {
            methodUpdateImageSendAsMediaGroupViews.hookAfter { applyMergeOption(thisObject) }
        }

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
