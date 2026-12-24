package h.Hchat.hooks.items.messagebubble

import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider

class MessageBubbleSettingsProvider : SimpleFeatureSettingsProvider(
    MessageBubbleFeature.ID,
    "消息气泡",
    "液态玻璃聊天气泡与自定义图片气泡，自动适配深浅色模式",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
