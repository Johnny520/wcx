package h.Hchat.hooks.items.liquidglassmenu

import android.content.Context
import android.content.SharedPreferences
import h.Hchat.preferences.HchatStorage

internal data class LiquidGlassMenuConfig(
    val enabled: Boolean,
    val glassEnabled: Boolean,
    val blurRadius: Int,
    val glassAlpha: Int,
    val refraction: Int,
    val dispersion: Boolean,
    val cornerRadius: Int,
    val adaptiveLightMode: Boolean
)

object LiquidGlassMenuSettings {
    const val FEATURE_ID = "liquid_glass_menu"
    const val PREFS_NAME = "Hchat_liquid_glass_menu_config"

    const val KEY_ENABLE = "liquid_glass_menu_enable"
    const val KEY_GLASS = "liquid_glass_menu_glass"
    const val KEY_BLUR_RADIUS = "liquid_glass_menu_blur_radius"
    const val KEY_GLASS_ALPHA = "liquid_glass_menu_glass_alpha"
    const val KEY_REFRACTION = "liquid_glass_menu_refraction"
    const val KEY_DISPERSION = "liquid_glass_menu_dispersion"
    const val KEY_CORNER_RADIUS = "liquid_glass_menu_corner_radius"
    const val KEY_ADAPTIVE_LIGHT_MODE = "liquid_glass_menu_adaptive_light_mode"

    const val DEFAULT_ENABLE = false
    const val DEFAULT_GLASS = true
    const val DEFAULT_BLUR_RADIUS = 10
    const val DEFAULT_GLASS_ALPHA = 28
    const val DEFAULT_REFRACTION = 14
    const val DEFAULT_DISPERSION = false
    const val DEFAULT_CORNER_RADIUS = 18
    const val DEFAULT_ADAPTIVE_LIGHT_MODE = true

    const val MIN_BLUR_RADIUS = 0
    const val MAX_BLUR_RADIUS = 40
    const val MIN_GLASS_ALPHA = 0
    const val MAX_GLASS_ALPHA = 100
    const val MIN_REFRACTION = 0
    const val MAX_REFRACTION = 36
    const val MIN_CORNER_RADIUS = 8
    const val MAX_CORNER_RADIUS = 28

    fun preferences(context: Context): SharedPreferences {
        return HchatStorage.preferences(context, PREFS_NAME)
    }

    fun normalizeBlurRadius(value: Int): Int = value.coerceIn(MIN_BLUR_RADIUS, MAX_BLUR_RADIUS)
    fun normalizeGlassAlpha(value: Int): Int = value.coerceIn(MIN_GLASS_ALPHA, MAX_GLASS_ALPHA)
    fun normalizeRefraction(value: Int): Int = value.coerceIn(MIN_REFRACTION, MAX_REFRACTION)
    fun normalizeCornerRadius(value: Int): Int = value.coerceIn(MIN_CORNER_RADIUS, MAX_CORNER_RADIUS)

    internal fun read(prefs: SharedPreferences): LiquidGlassMenuConfig {
        return LiquidGlassMenuConfig(
            enabled = prefs.getBoolean(KEY_ENABLE, DEFAULT_ENABLE),
            glassEnabled = prefs.getBoolean(KEY_GLASS, DEFAULT_GLASS),
            blurRadius = normalizeBlurRadius(prefs.getInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)),
            glassAlpha = normalizeGlassAlpha(prefs.getInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)),
            refraction = normalizeRefraction(prefs.getInt(KEY_REFRACTION, DEFAULT_REFRACTION)),
            dispersion = prefs.getBoolean(KEY_DISPERSION, DEFAULT_DISPERSION),
            cornerRadius = normalizeCornerRadius(prefs.getInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)),
            adaptiveLightMode = prefs.getBoolean(KEY_ADAPTIVE_LIGHT_MODE, DEFAULT_ADAPTIVE_LIGHT_MODE)
        )
    }

    fun resetVisualStyle(prefs: SharedPreferences) {
        prefs.edit()
            .putBoolean(KEY_GLASS, DEFAULT_GLASS)
            .putInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)
            .putInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)
            .putInt(KEY_REFRACTION, DEFAULT_REFRACTION)
            .putBoolean(KEY_DISPERSION, DEFAULT_DISPERSION)
            .putInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)
            .putBoolean(KEY_ADAPTIVE_LIGHT_MODE, DEFAULT_ADAPTIVE_LIGHT_MODE)
            .apply()
    }
}
