package com.Johnny.wcx.features.items.contacts

import androidx.activity.ComponentActivity
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast

/**
 * 群成员变动提醒（入口）。
 *
 * 实现复用 Hchat 的进退群监控（groupleave），本类只负责打开设置页。
 */
@Feature(
    name = "群成员变动提醒",
    categories = ["联系人与群组"],
    description = "进群、退群提醒"
)
object GroupMemberChangeEntry : ClickableFeature() {

    private const val TAG = "GroupMemberChangeEntry"

    /** Hchat 的平台侧 id（GroupLeaveMonitorFeature.ID）。 */
    private const val FEATURE_ID = "group_leave_monitor"

    override fun onClick(context: ComponentActivity) {
        val shown = runCatching {
            h.Hchat.ui.SettingsUI.showFeature(context, FEATURE_ID)
        }.onFailure {
            WeLogger.e(TAG, "打开进退群监控设置页失败", it)
        }.getOrDefault(false)

        if (!shown) {
            WeLogger.w(TAG, "SettingsUI.showFeature 返回 false（provider 未注册或引导未完成）")
            showToast("设置页未就绪，请稍后重试")
        }
    }
}
