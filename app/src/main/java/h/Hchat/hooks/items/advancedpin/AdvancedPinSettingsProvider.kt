package h.Hchat.hooks.items.advancedpin

import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider

class AdvancedPinSettingsProvider : SimpleFeatureSettingsProvider(
    AdvancedPinFeature.ID,
    "高级置顶",
    "长按任意会话可将其置顶到微信原生置顶会话之上，公众号、文件传输助手、服务号等均支持",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
