package h.Hchat.hooks.items.floatingchattopbar

import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider

class FloatingChatTopBarSettingsProvider : SimpleFeatureSettingsProvider(
    FloatingChatTopBarSettings.FEATURE_ID,
    "悬浮聊天顶栏",
    "将聊天顶栏显示为悬浮样式",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
