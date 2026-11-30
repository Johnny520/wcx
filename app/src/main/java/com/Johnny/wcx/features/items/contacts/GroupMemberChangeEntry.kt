package com.Johnny.wcx.features.items.contacts

import androidx.activity.ComponentActivity
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast

/**
 * 群成员变动提醒（入口）。
 *
 * 实现直接用 Hchat 的「进退群监控」（groupleave 包），不再自己维护一套：
 * - 退群 / 进群检测、被踢识别
 * - 可用「我自己的账号」在群里发文本、卡片，支持延迟、@群成员、监听群名单
 * - 也可以只插一条可点的系统提示
 *
 * 本类只负责把设置页打开（真实配置在 h.Hchat 的 FeatureSettingsProvider 里）。
 * 对应 Feature 由 HchatBootstrap 安装，默认开关是关闭的。
 */
@Feature(
    name = "群成员变动提醒",
    categories = ["联系人与群组"],
    description = "有人进群 / 退群 / 被踢时，用我的账号在群里发一条提醒（进退群监控）"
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
            showToast("进退群监控还没就绪：请先把「脚本」页初始化一次，再点这里")
        }
    }
}
