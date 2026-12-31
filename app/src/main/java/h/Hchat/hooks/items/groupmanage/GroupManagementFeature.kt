package h.Hchat.hooks.items.groupmanage

import android.content.Context
import h.Hchat.event.Events
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider

internal class GroupManagementFeature : BaseFeature() {
    override fun featureId() = "group_management"

    override fun name() = "群聊管理"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(DeleteInvalidGroupsProvider)
        registerSettingsProvider(SaveGroupsProvider)
        registerSettingsProvider(AutoJoinGroupProvider)
    }

    override fun onFeatureInstall(context: FeatureContext) {
        SaveGroups.init(context)
        subscribe(Events.DexReady::class.java) { AutoJoinRuntime.install(context) }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        AutoJoinRuntime.destroy()
        GroupBatch.cancel()
        SaveGroups.destroy()
    }
}

internal object DeleteInvalidGroupsProvider : SimpleFeatureSettingsProvider(
    "delete_invalid_groups", "批量删除无效群", "清理已解散或自己已不在群里的会话和通讯录条目",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)

internal object SaveGroupsProvider : SimpleFeatureSettingsProvider(
    "save_groups", "批量保存到通讯录", "选择尚未保存到通讯录的群聊",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)

internal object AutoJoinGroupProvider : SimpleFeatureSettingsProvider(
    "auto_join_group", "自动同意入群", "开启后，在后台自动接受私聊发来的微信群邀请",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)

internal enum class AutoJoinMode { ALL, WHITELIST, BLACKLIST }

internal object GroupManagementSettings {
    const val PREFS_NAME = "Hchat_group_management"
    const val KEY_DELETE_CHAT_RECORDS = "delete_chat_records"
    const val KEY_AUTO_JOIN_SINCE = "auto_join_since"
    const val KEY_AUTO_JOIN_MODE = "auto_join_mode"
    const val KEY_AUTO_JOIN_WHITELIST = "auto_join_whitelist"
    const val KEY_AUTO_JOIN_BLACKLIST = "auto_join_blacklist"

    private fun prefs(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    fun enabledSince(context: Context): Long =
        prefs(context).getLong(KEY_AUTO_JOIN_SINCE, 0L)

    fun setAutoJoinEnabled(context: Context, enabled: Boolean) {
        val since = if (enabled) System.currentTimeMillis() else 0L
        prefs(context).edit().putLong(KEY_AUTO_JOIN_SINCE, since).apply()
        AutoJoinRuntime.onSettingChanged()
    }

    fun autoJoinMode(context: Context): AutoJoinMode =
        modeFrom(prefs(context).getString(KEY_AUTO_JOIN_MODE, null))

    fun setAutoJoinMode(context: Context, mode: AutoJoinMode) {
        prefs(context).edit().putString(KEY_AUTO_JOIN_MODE, mode.name).apply()
    }

    fun autoJoinInviters(context: Context, mode: AutoJoinMode): Set<String> {
        val key = inviterListKey(mode) ?: return emptySet()
        return prefs(context).getStringSet(key, emptySet()).orEmpty().toSet()
    }

    fun setAutoJoinInviters(context: Context, mode: AutoJoinMode, ids: Set<String>) {
        val key = inviterListKey(mode) ?: return
        prefs(context).edit().putStringSet(key, ids.filter { it.isNotBlank() }.toSet()).apply()
    }

    fun canAutoJoin(context: Context, since: Long, inviter: String): Boolean {
        // 一次读取开关、模式和名单，避免拿到不同配置版本的值。
        val config = prefs(context).all
        if (inviter.isBlank() || config[KEY_AUTO_JOIN_SINCE] != since) return false
        val mode = modeFrom(config[KEY_AUTO_JOIN_MODE] as? String)
        return when (mode) {
            AutoJoinMode.ALL -> true
            AutoJoinMode.WHITELIST -> (config[KEY_AUTO_JOIN_WHITELIST] as? Set<*>)?.contains(inviter) == true
            AutoJoinMode.BLACKLIST -> (config[KEY_AUTO_JOIN_BLACKLIST] as? Set<*>)?.contains(inviter) != true
        }
    }

    private fun modeFrom(value: String?): AutoJoinMode =
        AutoJoinMode.entries.firstOrNull { it.name == value } ?: AutoJoinMode.ALL

    private fun inviterListKey(mode: AutoJoinMode): String? = when (mode) {
        AutoJoinMode.ALL -> null
        AutoJoinMode.WHITELIST -> KEY_AUTO_JOIN_WHITELIST
        AutoJoinMode.BLACKLIST -> KEY_AUTO_JOIN_BLACKLIST
    }
}

internal fun currentGroupAccount(): String =
    WeChatApis.account()?.currentWxId().orEmpty()

internal class GroupAccountUnavailableException : IllegalStateException("微信账号尚未就绪，请登录微信后重试")

internal class GroupAccountChangedException : IllegalStateException("微信账号已切换，请重新扫描")
