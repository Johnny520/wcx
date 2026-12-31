package h.Hchat.hooks.items.quicktoolbar

import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider

class QuickToolbarSettingsProvider : SimpleFeatureSettingsProvider(
    QuickToolbarSettings.FEATURE_ID,
    "快捷工具栏",
    "在输入框上方常驻显示聊天常用功能",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
