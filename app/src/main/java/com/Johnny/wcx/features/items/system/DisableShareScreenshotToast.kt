package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

@Feature(name = "禁用「转发截图」提示", categories = ["系统与隐私"], description = "你在教我做事?")
object DisableShareScreenshotToast : SwitchFeature(), IResolveDex {

    private const val TAG = "DisableShareScreenshotToast"

    // 8.0.81(3240) 实测：「转发截图」动作由 com.tencent.mm.ui.feature.api.screenshot.x0.c(List)
    // 生成（方法内引用 "forward"，单参、返回 java.util.List）；与 8.0.80 的 u0.a 同构。
    // 直接返回空列表即可从源头去掉该按钮，等价微信自身的门槛分支，不影响其它截图动作。
    private val methodForwardActionProvider by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.ui.feature.api.screenshot")
        matcher {
            usingEqStrings("forward")
            paramCount = 1
            returnType("java.util.List")
        }
    }

    // 8.0.80/8.0.81 BottomSheet 初始化器：三串 AND 唯一命中 v1.Tj(y0, d0)Z，返回 false 阻断弹层。
    private val methodDisplayToast by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.ui.feature.api.screenshot")
        matcher {
            usingEqStrings(
                "MicroMsg.ScreenShotShareService",
                "initImageBottomSheet, getTopActivity failed",
                "initImageBottomSheet, getOriImgPath not exists",
            )
        }
    }

    // 低版本旧锚点（showShareTongue，void → 置空）
    private val methodDisplayToastLegacy by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.ui.feature.api.screenshot")
        matcher {
            usingEqStrings("MicroMsg.ScreenShotShareService", "showShareTongue, shareTongue already showing, reset onClick & countDown")
        }
    }

    override fun onEnable() {
        if (!methodForwardActionProvider.isPlaceholder) {
            methodForwardActionProvider.hookBefore { result = emptyList<Any>() }
            WeLogger.i(TAG, "已拦截截图转发动作 provider")
        } else {
            WeLogger.w(TAG, "未定位到截图转发动作 provider")
        }
        if (!methodDisplayToast.isPlaceholder) {
            methodDisplayToast.hookBefore {
                try {
                    val m = method
                    if (m is java.lang.reflect.Method) {
                        when (m.returnType) {
                            java.lang.Void.TYPE -> result = null
                            java.lang.Boolean.TYPE -> result = false
                        }
                    }
                } catch (e: Throwable) {
                    WeLogger.w(TAG, "拦截截图 BottomSheet 失败", e)
                }
            }
        }
        if (!methodDisplayToastLegacy.isPlaceholder) {
            methodDisplayToastLegacy.hookBefore {
                try {
                    val m = method
                    if (m is java.lang.reflect.Method && m.returnType == java.lang.Void.TYPE) {
                        result = null
                    }
                } catch (e: Throwable) {
                    WeLogger.w(TAG, "拦截截图 tongue 失败", e)
                }
            }
        }
    }
}
