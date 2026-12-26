package h.Hchat.hooks.items.floatingchatfooter

import android.content.Context
import android.content.SharedPreferences
import h.Hchat.preferences.HchatStorage

data class FloatingChatFooterConfig(
    val enabled: Boolean,
    val unifiedBar: Boolean,
    val plusPanelGlass: Boolean,
    val emojiPanelGlass: Boolean,
    val glassEnabled: Boolean,
    val blurRadius: Int,
    val glassAlpha: Int,
    val refraction: Int,
    val dispersion: Boolean,
    val cornerRadius: Int,
    val bottomMargin: Int,
    val sideMargin: Int
)

object FloatingChatFooterSettings {
    const val FEATURE_ID = "floating_chat_footer"
    const val PREFS_NAME = "Hchat_floating_chat_footer_config"

    const val KEY_ENABLE = "enable"
    const val KEY_UNIFIED_BAR = "unified_bar"
    const val KEY_PLUS_PANEL_GLASS = "plus_panel_glass"
    const val KEY_EMOJI_PANEL_GLASS = "emoji_panel_glass"
    const val KEY_GLASS = "glass_enabled"
    const val KEY_BLUR_RADIUS = "blur_radius"
    const val KEY_GLASS_ALPHA = "glass_alpha"
    const val KEY_REFRACTION = "refraction"
    const val KEY_DISPERSION = "dispersion"
    const val KEY_CORNER_RADIUS = "corner_radius"
    const val KEY_BOTTOM_MARGIN = "bottom_margin"
    const val KEY_SIDE_MARGIN = "side_margin"
    const val KEY_STYLE_VERSION = "style_version"

    const val CURRENT_STYLE_VERSION = 2

    const val DEFAULT_ENABLE = false
    const val DEFAULT_UNIFIED_BAR = true
    const val DEFAULT_PLUS_PANEL_GLASS = true
    const val DEFAULT_EMOJI_PANEL_GLASS = true
    const val DEFAULT_GLASS = true
    const val DEFAULT_BLUR_RADIUS = 6
    const val DEFAULT_GLASS_ALPHA = 24
    const val DEFAULT_REFRACTION = 14
    const val DEFAULT_DISPERSION = false
    const val DEFAULT_CORNER_RADIUS = 24
    const val DEFAULT_BOTTOM_MARGIN = 8
    const val DEFAULT_SIDE_MARGIN = 8

    const val MIN_BLUR_RADIUS = 0
    const val MAX_BLUR_RADIUS = 40
    const val MIN_GLASS_ALPHA = 0
    const val MAX_GLASS_ALPHA = 100
    const val MIN_REFRACTION = 0
    const val MAX_REFRACTION = 36
    const val MIN_CORNER_RADIUS = 8
    const val MAX_CORNER_RADIUS = 28
    const val MIN_BOTTOM_MARGIN = 0
    const val MAX_BOTTOM_MARGIN = 24
    const val MIN_SIDE_MARGIN = 0
    const val MAX_SIDE_MARGIN = 18

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)

    fun read(prefs: SharedPreferences): FloatingChatFooterConfig {
        if (prefs.getInt(KEY_STYLE_VERSION, 0) < CURRENT_STYLE_VERSION) {
            resetVisualStyle(prefs)
        }
        return FloatingChatFooterConfig(
            enabled = prefs.getBoolean(KEY_ENABLE, DEFAULT_ENABLE),
            unifiedBar = prefs.getBoolean(KEY_UNIFIED_BAR, DEFAULT_UNIFIED_BAR),
            plusPanelGlass = prefs.getBoolean(KEY_PLUS_PANEL_GLASS, DEFAULT_PLUS_PANEL_GLASS),
            emojiPanelGlass = prefs.getBoolean(KEY_EMOJI_PANEL_GLASS, DEFAULT_EMOJI_PANEL_GLASS),
            glassEnabled = prefs.getBoolean(KEY_GLASS, DEFAULT_GLASS),
            blurRadius = normalizeBlurRadius(prefs.getInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)),
            glassAlpha = normalizeGlassAlpha(prefs.getInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)),
            refraction = normalizeRefraction(prefs.getInt(KEY_REFRACTION, DEFAULT_REFRACTION)),
            dispersion = prefs.getBoolean(KEY_DISPERSION, DEFAULT_DISPERSION),
            cornerRadius = normalizeCornerRadius(prefs.getInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)),
            bottomMargin = normalizeBottomMargin(prefs.getInt(KEY_BOTTOM_MARGIN, DEFAULT_BOTTOM_MARGIN)),
            sideMargin = normalizeSideMargin(prefs.getInt(KEY_SIDE_MARGIN, DEFAULT_SIDE_MARGIN))
        )
    }

    fun resetVisualStyle(prefs: SharedPreferences) {
        prefs.edit()
            .putInt(KEY_STYLE_VERSION, CURRENT_STYLE_VERSION)
            .putBoolean(KEY_UNIFIED_BAR, DEFAULT_UNIFIED_BAR)
            .putBoolean(KEY_PLUS_PANEL_GLASS, DEFAULT_PLUS_PANEL_GLASS)
            .putBoolean(KEY_EMOJI_PANEL_GLASS, DEFAULT_EMOJI_PANEL_GLASS)
            .putBoolean(KEY_GLASS, DEFAULT_GLASS)
            .putInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)
            .putInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)
            .putInt(KEY_REFRACTION, DEFAULT_REFRACTION)
            .putBoolean(KEY_DISPERSION, DEFAULT_DISPERSION)
            .putInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)
            .putInt(KEY_BOTTOM_MARGIN, DEFAULT_BOTTOM_MARGIN)
            .putInt(KEY_SIDE_MARGIN, DEFAULT_SIDE_MARGIN)
            .apply()
    }

    fun isLayoutPreferenceKey(key: String?): Boolean {
        return key == KEY_ENABLE ||
            key == KEY_UNIFIED_BAR ||
            key == KEY_PLUS_PANEL_GLASS ||
            key == KEY_EMOJI_PANEL_GLASS ||
            key == KEY_GLASS ||
            key == KEY_BLUR_RADIUS ||
            key == KEY_GLASS_ALPHA ||
            key == KEY_REFRACTION ||
            key == KEY_DISPERSION ||
            key == KEY_CORNER_RADIUS ||
            key == KEY_BOTTOM_MARGIN ||
            key == KEY_SIDE_MARGIN
    }

    fun normalizeBlurRadius(value: Int): Int = value.coerceIn(MIN_BLUR_RADIUS, MAX_BLUR_RADIUS)
    fun normalizeGlassAlpha(value: Int): Int = value.coerceIn(MIN_GLASS_ALPHA, MAX_GLASS_ALPHA)
    fun normalizeRefraction(value: Int): Int = value.coerceIn(MIN_REFRACTION, MAX_REFRACTION)
    fun normalizeCornerRadius(value: Int): Int = value.coerceIn(MIN_CORNER_RADIUS, MAX_CORNER_RADIUS)
    fun normalizeBottomMargin(value: Int): Int = value.coerceIn(MIN_BOTTOM_MARGIN, MAX_BOTTOM_MARGIN)
    fun normalizeSideMargin(value: Int): Int = value.coerceIn(MIN_SIDE_MARGIN, MAX_SIDE_MARGIN)
}
