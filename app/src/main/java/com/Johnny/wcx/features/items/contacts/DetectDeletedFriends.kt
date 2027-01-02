package com.Johnny.wcx.features.items.contacts

import androidx.activity.ComponentActivity
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.utils.android.showToast

/**
 * 单向好友 / 僵尸粉检测的唯一功能入口。
 *
 * 原先的 DetectDeletedFriends 走 /cgi-bin/mmpay-bin/beforetransfer，以
 * maskedRealName == null 判定单向删除；微信服务端改动后该判据已无法区分
 * 正常好友与异常好友（会把正常好友误报为异常），故整体替换为 Hchat 的
 * 僵尸粉检测：按转账下单回调的明确错误文案判定，并支持 4 Tab 设置页、
 * 自动打标签、断点续跑与请求参数调整。
 */
@Feature(
    name = "僵尸粉检测",
    categories = ["联系人与群组"],
    description = "使用微信转账下单接口核验好友关系，支持自动打标签、批量清理与请求参数调整"
)
object DetectDeletedFriends : ClickableFeature() {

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
