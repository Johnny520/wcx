package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

@Feature(name = "禁用「AI处理」提示", categories = ["系统与隐私"], description = "没有人比我更懂AI？")
object DisableAiProcessToast : SwitchFeature(), IResolveDex {

    private const val TAG = "DisableAiProcessToast"

    // 8.0.81(3240) 实测：截图后「AI 处理（问小微）」动作由
    // com.tencent.mm.ui.feature.api.screenshot.askxiaowei.f.c(List) 生成（方法内引用 "ask_xiaowei"，
    // 单参、返回 java.util.List），与「转发截图」动作提供器同构。
    // 返回空列表即可从源头去掉该项，不影响编辑 / 收藏等其它截图动作。
    private val methodAiActionProvider by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.ui.feature.api.screenshot")
        matcher {
            usingEqStrings("ask_xiaowei")
            paramCount = 1
            returnType("java.util.List")
        }
    }

    override fun onEnable() {
        if (!methodAiActionProvider.isPlaceholder) {
            methodAiActionProvider.hookBefore { result = emptyList<Any>() }
            WeLogger.i(TAG, "已拦截截图 AI 处理动作 provider")
        } else {
            WeLogger.w(TAG, "未定位到截图 AI 处理动作 provider")
        }
    }
}
