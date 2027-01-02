package com.Johnny.wcx.features.items.contacts

import androidx.activity.ComponentActivity
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.utils.android.showToast

@Feature(
    name = "僵尸粉检测",
    categories = ["联系人与群组"],
    description = "使用微信转账下单接口核验好友关系，支持自动打标签、批量清理与请求参数调整"
)
object ZombieCheck : ClickableFeature() {

    override val noSwitchWidget = true

    override fun onClick(context: ComponentActivity) {
        val opened = runCatching {
            h.Hchat.ui.SettingsUI.showFeature(
                context,
                h.Hchat.hooks.items.zombiecheck.ZombieCheckFeature.ID
            )
        }.getOrDefault(false)
        if (!opened) {
            showToast("僵尸粉检测页面尚未就绪，请重启微信后重试")
        }
    }
}
