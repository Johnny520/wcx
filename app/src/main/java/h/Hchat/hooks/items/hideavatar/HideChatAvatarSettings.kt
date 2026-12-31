package h.Hchat.hooks.items.hideavatar

object HideChatAvatarSettings {
    const val PREFS_NAME = "Hchat_hide_chat_avatar_config"

    const val KEY_HIDE_SELF = "hide_chat_avatar_self"
    const val KEY_HIDE_OTHER = "hide_chat_avatar_other"
    const val KEY_HIDE_PRIVATE = "hide_chat_avatar_private"
    const val KEY_HIDE_GROUP = "hide_chat_avatar_group"

    const val DEFAULT_HIDE_SELF = false
    const val DEFAULT_HIDE_OTHER = false
    // 默认沿用旧行为：顶部两个“隐藏自己/对方”开关同时作用于群聊和私聊。
    const val DEFAULT_HIDE_PRIVATE = true
    const val DEFAULT_HIDE_GROUP = true
}
