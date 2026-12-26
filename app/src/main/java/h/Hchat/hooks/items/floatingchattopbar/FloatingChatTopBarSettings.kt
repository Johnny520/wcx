package h.Hchat.hooks.items.floatingchattopbar

import android.content.Context
import android.content.SharedPreferences
import h.Hchat.preferences.HchatStorage

data class FloatingChatTopBarConfig(
    val enabled: Boolean,
    val separatedPills: Boolean,
    val extendStatusBar: Boolean,
    val glassEnabled: Boolean,
    val blurRadius: Int,
    val glassAlpha: Int,
    val refraction: Int,
    val dispersion: Boolean,
    val cornerRadius: Int,
    val topMargin: Int,
    val sideMargin: Int
)

object FloatingChatTopBarSettings {
    const val FEATURE_ID = "floating_chat_topbar"
    const val PREFS_NAME = "Hchat_floating_chat_topbar_config"

    const val KEY_ENABLE = "enable"
    const val KEY_SEPARATED_PILLS = "separated_pills"
    const val KEY_EXTEND_STATUS_BAR = "extend_status_bar"
    const val KEY_GLASS = "glass_enabled"
    const val KEY_BLUR_RADIUS = "blur_radius"
    const val KEY_GLASS_ALPHA = "glass_alpha"
    const val KEY_REFRACTION = "refraction"
    const val KEY_DISPERSION = "dispersion"
    const val KEY_CORNER_RADIUS = "corner_radius"
    const val KEY_TOP_MARGIN = "top_margin"
    const val KEY_SIDE_MARGIN = "side_margin"
    const val KEY_STYLE_VERSION = "style_version"

    const val CURRENT_STYLE_VERSION = 1

    const val DEFAULT_ENABLE = false
    const val DEFAULT_SEPARATED_PILLS = true
    const val DEFAULT_EXTEND_STATUS_BAR = true
    const val DEFAULT_GLASS = true
    const val DEFAULT_BLUR_RADIUS = 6
    const val DEFAULT_GLASS_ALPHA = 24
    const val DEFAULT_REFRACTION = 14
    const val DEFAULT_DISPERSION = false
    const val DEFAULT_CORNER_RADIUS = 24
    const val DEFAULT_TOP_MARGIN = 4
    const val DEFAULT_SIDE_MARGIN = 8

    const val MIN_BLUR_RADIUS = 0
    const val MAX_BLUR_RADIUS = 40
    const val MIN_GLASS_ALPHA = 0
    const val MAX_GLASS_ALPHA = 100
    const val MIN_REFRACTION = 0
    const val MAX_REFRACTION = 36
    const val MIN_CORNER_RADIUS = 8
    const val MAX_CORNER_RADIUS = 28
    const val MIN_TOP_MARGIN = 0
    const val MAX_TOP_MARGIN = 20
    const val MIN_SIDE_MARGIN = 0
    const val MAX_SIDE_MARGIN = 18

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)

    fun read(prefs: SharedPreferences): FloatingChatTopBarConfig {
        if (prefs.getInt(KEY_STYLE_VERSION, 0) < CURRENT_STYLE_VERSION) {
            resetVisualStyle(prefs)
        }
        return FloatingChatTopBarConfig(
            enabled = prefs.getBoolean(KEY_ENABLE, DEFAULT_ENABLE),
            separatedPills = prefs.getBoolean(KEY_SEPARATED_PILLS, DEFAULT_SEPARATED_PILLS),
            extendStatusBar = prefs.getBoolean(KEY_EXTEND_STATUS_BAR, DEFAULT_EXTEND_STATUS_BAR),
            glassEnabled = prefs.getBoolean(KEY_GLASS, DEFAULT_GLASS),
            blurRadius = normalizeBlurRadius(prefs.getInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)),
            glassAlpha = normalizeGlassAlpha(prefs.getInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)),
            refraction = normalizeRefraction(prefs.getInt(KEY_REFRACTION, DEFAULT_REFRACTION)),
            dispersion = prefs.getBoolean(KEY_DISPERSION, DEFAULT_DISPERSION),
            cornerRadius = normalizeCornerRadius(prefs.getInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)),
            topMargin = normalizeTopMargin(prefs.getInt(KEY_TOP_MARGIN, DEFAULT_TOP_MARGIN)),
            sideMargin = normalizeSideMargin(prefs.getInt(KEY_SIDE_MARGIN, DEFAULT_SIDE_MARGIN))
        )
    }

    fun resetVisualStyle(prefs: SharedPreferences) {
        prefs.edit()
            .putInt(KEY_STYLE_VERSION, CURRENT_STYLE_VERSION)
            .putBoolean(KEY_SEPARATED_PILLS, DEFAULT_SEPARATED_PILLS)
            .putBoolean(KEY_EXTEND_STATUS_BAR, DEFAULT_EXTEND_STATUS_BAR)
            .putBoolean(KEY_GLASS, DEFAULT_GLASS)
            .putInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)
            .putInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)
            .putInt(KEY_REFRACTION, DEFAULT_REFRACTION)
            .putBoolean(KEY_DISPERSION, DEFAULT_DISPERSION)
            .putInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)
            .putInt(KEY_TOP_MARGIN, DEFAULT_TOP_MARGIN)
            .putInt(KEY_SIDE_MARGIN, DEFAULT_SIDE_MARGIN)
            .apply()
    }

    fun isLayoutPreferenceKey(key: String?): Boolean {
        return key == KEY_ENABLE ||
            key == KEY_SEPARATED_PILLS ||
            key == KEY_EXTEND_STATUS_BAR ||
            key == KEY_GLASS ||
            key == KEY_BLUR_RADIUS ||
            key == KEY_GLASS_ALPHA ||
            key == KEY_REFRACTION ||
            key == KEY_DISPERSION ||
            key == KEY_CORNER_RADIUS ||
            key == KEY_TOP_MARGIN ||
            key == KEY_SIDE_MARGIN
    }

    fun normalizeBlurRadius(value: Int): Int = value.coerceIn(MIN_BLUR_RADIUS, MAX_BLUR_RADIUS)
    fun normalizeGlassAlpha(value: Int): Int = value.coerceIn(MIN_GLASS_ALPHA, MAX_GLASS_ALPHA)
    fun normalizeRefraction(value: Int): Int = value.coerceIn(MIN_REFRACTION, MAX_REFRACTION)
    fun normalizeCornerRadius(value: Int): Int = value.coerceIn(MIN_CORNER_RADIUS, MAX_CORNER_RADIUS)
    fun normalizeTopMargin(value: Int): Int = value.coerceIn(MIN_TOP_MARGIN, MAX_TOP_MARGIN)
    fun normalizeSideMargin(value: Int): Int = value.coerceIn(MIN_SIDE_MARGIN, MAX_SIDE_MARGIN)
}
