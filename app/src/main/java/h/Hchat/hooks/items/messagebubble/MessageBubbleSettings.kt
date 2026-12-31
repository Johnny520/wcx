package h.Hchat.hooks.items.messagebubble

import android.content.SharedPreferences

internal data class MessageBubbleLiquidGlassConfig(
    val enabled: Boolean,
    val glassEnabled: Boolean,
    val blurRadius: Int,
    val glassAlpha: Int,
    val refraction: Int,
    val dispersion: Boolean,
    val cornerRadius: Int,
    val tintOutgoing: Boolean
)

object MessageBubbleSettings {
    const val PREFS_NAME = "Hchat_message_bubble_config"

    const val KEY_ENABLE = "message_bubble_enable"
    const val KEY_SEPARATE_DARK_MODE = "message_bubble_separate_dark_mode"

    const val KEY_LIQUID_GLASS_ENABLE = "message_bubble_liquid_glass_enable"
    const val KEY_LIQUID_GLASS_BLUR_ENABLE = "message_bubble_liquid_glass_blur_enable"
    const val KEY_LIQUID_GLASS_BLUR = "message_bubble_liquid_glass_blur"
    const val KEY_LIQUID_GLASS_ALPHA = "message_bubble_liquid_glass_alpha"
    const val KEY_LIQUID_GLASS_REFRACTION = "message_bubble_liquid_glass_refraction"
    const val KEY_LIQUID_GLASS_DISPERSION = "message_bubble_liquid_glass_dispersion"
    const val KEY_LIQUID_GLASS_CORNER = "message_bubble_liquid_glass_corner"
    const val KEY_LIQUID_GLASS_TINT_OUTGOING = "message_bubble_liquid_glass_tint_outgoing"

    const val DEFAULT_ENABLE = false
    const val DEFAULT_SEPARATE_DARK_MODE = false

    const val DEFAULT_LIQUID_GLASS_ENABLE = false
    const val DEFAULT_LIQUID_GLASS_BLUR_ENABLE = true
    const val DEFAULT_LIQUID_GLASS_BLUR = 6
    const val DEFAULT_LIQUID_GLASS_ALPHA = 28
    const val DEFAULT_LIQUID_GLASS_REFRACTION = 12
    const val DEFAULT_LIQUID_GLASS_DISPERSION = false
    const val DEFAULT_LIQUID_GLASS_CORNER = 22
    const val DEFAULT_LIQUID_GLASS_TINT_OUTGOING = true

    const val MIN_BLUR = 0
    const val MAX_BLUR = 40
    const val MIN_ALPHA = 0
    const val MAX_ALPHA = 100
    const val MIN_REFRACTION = 0
    const val MAX_REFRACTION = 36
    const val MIN_CORNER = 8
    const val MAX_CORNER = 32

    fun normalizeBlur(value: Int): Int = value.coerceIn(MIN_BLUR, MAX_BLUR)
    fun normalizeAlpha(value: Int): Int = value.coerceIn(MIN_ALPHA, MAX_ALPHA)
    fun normalizeRefraction(value: Int): Int = value.coerceIn(MIN_REFRACTION, MAX_REFRACTION)
    fun normalizeCorner(value: Int): Int = value.coerceIn(MIN_CORNER, MAX_CORNER)

    internal fun readLiquidGlass(prefs: SharedPreferences): MessageBubbleLiquidGlassConfig {
        return MessageBubbleLiquidGlassConfig(
            enabled = prefs.getBoolean(KEY_LIQUID_GLASS_ENABLE, DEFAULT_LIQUID_GLASS_ENABLE),
            glassEnabled = prefs.getBoolean(KEY_LIQUID_GLASS_BLUR_ENABLE, DEFAULT_LIQUID_GLASS_BLUR_ENABLE),
            blurRadius = normalizeBlur(prefs.getInt(KEY_LIQUID_GLASS_BLUR, DEFAULT_LIQUID_GLASS_BLUR)),
            glassAlpha = normalizeAlpha(prefs.getInt(KEY_LIQUID_GLASS_ALPHA, DEFAULT_LIQUID_GLASS_ALPHA)),
            refraction = normalizeRefraction(prefs.getInt(KEY_LIQUID_GLASS_REFRACTION, DEFAULT_LIQUID_GLASS_REFRACTION)),
            dispersion = prefs.getBoolean(KEY_LIQUID_GLASS_DISPERSION, DEFAULT_LIQUID_GLASS_DISPERSION),
            cornerRadius = normalizeCorner(prefs.getInt(KEY_LIQUID_GLASS_CORNER, DEFAULT_LIQUID_GLASS_CORNER)),
            tintOutgoing = prefs.getBoolean(KEY_LIQUID_GLASS_TINT_OUTGOING, DEFAULT_LIQUID_GLASS_TINT_OUTGOING)
        )
    }

    fun resetLiquidGlass(prefs: SharedPreferences) {
        prefs.edit()
            .putBoolean(KEY_LIQUID_GLASS_BLUR_ENABLE, DEFAULT_LIQUID_GLASS_BLUR_ENABLE)
            .putInt(KEY_LIQUID_GLASS_BLUR, DEFAULT_LIQUID_GLASS_BLUR)
            .putInt(KEY_LIQUID_GLASS_ALPHA, DEFAULT_LIQUID_GLASS_ALPHA)
            .putInt(KEY_LIQUID_GLASS_REFRACTION, DEFAULT_LIQUID_GLASS_REFRACTION)
            .putBoolean(KEY_LIQUID_GLASS_DISPERSION, DEFAULT_LIQUID_GLASS_DISPERSION)
            .putInt(KEY_LIQUID_GLASS_CORNER, DEFAULT_LIQUID_GLASS_CORNER)
            .putBoolean(KEY_LIQUID_GLASS_TINT_OUTGOING, DEFAULT_LIQUID_GLASS_TINT_OUTGOING)
            .apply()
    }
}

enum class MessageBubbleSlot(
    val fileName: String,
    val displayName: String,
    val kind: MessageBubbleKind,
    val outgoing: Boolean,
    val darkMode: Boolean
) {
    LEFT_LIGHT("left_light.image", "左侧浅色气泡", MessageBubbleKind.GENERAL, false, false),
    RIGHT_LIGHT("right_light.image", "右侧浅色气泡", MessageBubbleKind.GENERAL, true, false),
    LEFT_DARK("left_dark.image", "左侧深色气泡", MessageBubbleKind.GENERAL, false, true),
    RIGHT_DARK("right_dark.image", "右侧深色气泡", MessageBubbleKind.GENERAL, true, true),
    RED_PACKET_LEFT_LIGHT("red_packet_left_light.image", "红包左侧浅色气泡", MessageBubbleKind.RED_PACKET, false, false),
    RED_PACKET_RIGHT_LIGHT("red_packet_right_light.image", "红包右侧浅色气泡", MessageBubbleKind.RED_PACKET, true, false),
    RED_PACKET_LEFT_DARK("red_packet_left_dark.image", "红包左侧深色气泡", MessageBubbleKind.RED_PACKET, false, true),
    RED_PACKET_RIGHT_DARK("red_packet_right_dark.image", "红包右侧深色气泡", MessageBubbleKind.RED_PACKET, true, true),
    TRANSFER_LEFT_LIGHT("transfer_left_light.image", "转账左侧浅色气泡", MessageBubbleKind.TRANSFER, false, false),
    TRANSFER_RIGHT_LIGHT("transfer_right_light.image", "转账右侧浅色气泡", MessageBubbleKind.TRANSFER, true, false),
    TRANSFER_LEFT_DARK("transfer_left_dark.image", "转账左侧深色气泡", MessageBubbleKind.TRANSFER, false, true),
    TRANSFER_RIGHT_DARK("transfer_right_dark.image", "转账右侧深色气泡", MessageBubbleKind.TRANSFER, true, true),
    SYSTEM_LIGHT("system_light.image", "系统消息浅色气泡", MessageBubbleKind.SYSTEM, false, false),
    SYSTEM_DARK("system_dark.image", "系统消息深色气泡", MessageBubbleKind.SYSTEM, false, true);

    companion object {
        fun resolve(kind: MessageBubbleKind, outgoing: Boolean, darkMode: Boolean): MessageBubbleSlot {
            return values().first {
                it.kind == kind && it.darkMode == darkMode &&
                    (kind == MessageBubbleKind.SYSTEM || it.outgoing == outgoing)
            }
        }

        fun resolve(outgoing: Boolean, darkMode: Boolean): MessageBubbleSlot {
            return resolve(MessageBubbleKind.GENERAL, outgoing, darkMode)
        }
    }
}

enum class MessageBubbleKind(val displayName: String) {
    GENERAL("普通消息"),
    RED_PACKET("红包消息"),
    TRANSFER("转账消息"),
    SYSTEM("系统消息")
}
