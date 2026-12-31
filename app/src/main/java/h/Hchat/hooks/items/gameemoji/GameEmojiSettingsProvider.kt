package h.Hchat.hooks.items.gameemoji

import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider

class GameEmojiSettingsProvider : SimpleFeatureSettingsProvider(
    GameEmojiFeature.ID,
    "指定骰子猜拳",
    "固定结果，或点按、长按选择骰子点数和猜拳结果",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
