package h.Hchat.hooks.items.voicepanel

import android.content.Context
import h.Hchat.preferences.HchatStorage

internal object VoicePanelSettings {
    const val PREFS_NAME = "Hchat_voice_panel_config"
    const val ENABLE = "enable"
    const val HOLD = "hold_ms"
    const val HAPTIC = "haptic"
    const val DIRECT = "direct_send"
    const val CLOSE = "close_after_send"
    const val REMEMBER = "remember_tab"
    const val TAB = "last_tab"
    const val HEIGHT = "height"
    const val GLASS = "glass"
    const val DURATION = "duration"
    const val WAVEFORM = "waveform"
    const val TOOLS = "tools"
    const val HIDDEN = "hidden_tools"
    const val LAYOUT = "layout"
    const val COLUMNS = "columns"
    const val ICON_ONLY = "icon_only"
    const val FOLLOW_GLASS = "follow_glass"
    const val RECENT_ENABLED = "recent_enabled"
    const val RECENT_DAYS = "recent_days"
    const val RECORD_TEMP = "record_temp"
    const val CLEAR_DRAFT = "clear_draft"
    const val EXPANDED = "expanded"

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)
    fun enabled(context: Context) = preferences(context).getBoolean(ENABLE, false)
    fun holdMs(context: Context) = preferences(context).getInt(HOLD, 400).coerceIn(300, 1000)
    fun haptic(context: Context) = preferences(context).getBoolean(HAPTIC, true)
}
