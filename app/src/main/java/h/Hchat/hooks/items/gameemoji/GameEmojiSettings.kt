package h.Hchat.hooks.items.gameemoji

import android.content.Context
import h.Hchat.preferences.HchatStorage

object GameEmojiSettings {
    const val PREFS_NAME = "Hchat_game_emoji_config"

    const val KEY_MODE = "game_emoji_mode"
    const val KEY_FIXED_RESULT = "game_emoji_fixed_result"
    const val KEY_PICK_BEFORE_SEND = "game_emoji_pick_before_send"
    const val KEY_DICE_RESULT = "game_emoji_dice_result"
    const val KEY_RPS_RESULT = "game_emoji_rps_result"

    const val DEFAULT_FIXED_RESULT = false
    const val DEFAULT_PICK_BEFORE_SEND = false
    const val DEFAULT_DICE_RESULT = 1
    const val DEFAULT_RPS_RESULT = 1

    const val MODE_OFF = 0
    const val MODE_FIXED = 1
    const val MODE_TAP = 2
    const val MODE_LONG_PRESS = 3

    const val RPS_SCISSORS = 1
    const val RPS_ROCK = 2
    const val RPS_PAPER = 3

    fun mode(context: Context): Int {
        val prefs = preferences(context)
        val mode = prefs.getInt(KEY_MODE, -1)
        if (mode in MODE_OFF..MODE_LONG_PRESS) return mode
        if (mode != -1) return MODE_OFF

        // 兼容旧版两个开关同时开启时优先弹出选择框的行为。
        return when {
            prefs.getBoolean(KEY_PICK_BEFORE_SEND, DEFAULT_PICK_BEFORE_SEND) -> MODE_TAP
            prefs.getBoolean(KEY_FIXED_RESULT, DEFAULT_FIXED_RESULT) -> MODE_FIXED
            else -> MODE_OFF
        }
    }

    fun fixedResultEnabled(context: Context): Boolean = mode(context) == MODE_FIXED

    fun pickBeforeSendEnabled(context: Context): Boolean = mode(context) == MODE_TAP

    fun longPressEnabled(context: Context): Boolean = mode(context) == MODE_LONG_PRESS

    fun diceResult(context: Context): Int = preferences(context)
        .getInt(KEY_DICE_RESULT, DEFAULT_DICE_RESULT)
        .coerceIn(1, 6)

    fun rpsResult(context: Context): Int = preferences(context)
        .getInt(KEY_RPS_RESULT, DEFAULT_RPS_RESULT)
        .coerceIn(RPS_SCISSORS, RPS_PAPER)

    fun rpsLabel(result: Int): String = when (result) {
        RPS_ROCK -> "石头"
        RPS_PAPER -> "布"
        else -> "剪刀"
    }

    private fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)
}
