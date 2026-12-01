package com.Johnny.wcx.features.items.contacts

import com.Johnny.wcx.R

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.os.Bundle
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Chevron_right

import com.tencent.mm.pluginsdk.ui.chat.ChatFooter
import com.tencent.mm.ui.LauncherUI
import com.tencent.mm.ui.chatting.ChattingUI
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.isSubclassOf
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.DexMethodDelegate
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.api.core.WeConversationApi
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.ui.WeChatInputBarApi
import com.Johnny.wcx.features.api.ui.WeMainActivityBeautifyApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature

import com.Johnny.wcx.features.items.contacts.hidecontacts.installBlockHooks
import com.Johnny.wcx.features.items.contacts.hidecontacts.installSearchCommandHook
import com.Johnny.wcx.features.items.contacts.hidecontacts.installListHooks
import com.Johnny.wcx.features.items.contacts.hidecontacts.installMomentsHooks
import com.Johnny.wcx.features.items.contacts.hidecontacts.installSchedules
import com.Johnny.wcx.features.items.contacts.hidecontacts.installSearchHooks
import com.Johnny.wcx.features.items.contacts.hidecontacts.installSqlHooks
import com.Johnny.wcx.features.items.contacts.hidecontacts.installVoipHooks
import com.Johnny.wcx.features.items.contacts.hidecontacts.rewriteMomentsFeedSql
import com.Johnny.wcx.features.items.contacts.hidecontacts.showSchedulesDialog
import com.Johnny.wcx.features.items.contacts.hidecontacts.uninstallSchedules
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.content.m3.BaseWidget
import com.Johnny.wcx.ui.content.m3.SegmentedColumn
import com.Johnny.wcx.ui.content.m3.SwitchWidget
import com.Johnny.wcx.ui.content.m3.TextFieldDialogWidget
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.getSystemService
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.now
import android.util.Base64
import com.Johnny.wcx.constants.Preferences
import org.json.JSONArray
import org.luckypray.dexkit.query.enums.MatchType
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.ref.WeakReference
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import java.lang.reflect.Modifier as JavaModifier


@Feature(
    name = "隐藏联系人",
    // 双分类：密友功能（设置列表最后一项，隐蔽入口）与联系人与群组（原入口）。
    categories = ["联系人与群组", "密友功能"],
    description = "隐藏指定的联系人"
)
object HideContacts : ClickableFeature(), IResolveDex, WeChatInputBarApi.IInputBarListener,
    WeDatabaseListenerApi.IQueryListener {

    private const val TAG = "HideContacts"

    private const val KEY_CONTACTS = "hidden_contacts"

    // ── 隐藏面标识 ────────────────────────────────────────────────────────────
    //
    // 每个面同时是「设置页里的一个开关」和「Hook 内部判断用的键」：SwitchFeature 把开关状态
    // 以 name 为键存进 WePrefs，这里用同一串中文当键，开关与生效条件天然同步。
    // 见 HiddenContactSurfaces.kt。

    const val SURFACE_CONVERSATIONS = "主页会话隐藏"
    const val SURFACE_CONTACTS = "通讯录隐藏"
    const val SURFACE_GROUP_MEMBERS = "群成员选择器隐藏"
    const val SURFACE_FAVORITES = "收藏列表隐藏"
    const val SURFACE_FINDER_LIKE = "视频号互动隐藏"
    const val SURFACE_SEARCH = "搜索结果隐藏"
    const val SURFACE_MOMENTS = "朋友圈隐藏"
    const val SURFACE_MOMENTS_INLINE = "朋友圈互动隐藏"
    const val SURFACE_VOIP = "音视频通话隐藏"
    const val SURFACE_BLOCK_CHAT = "禁止进入聊天"
    const val SURFACE_BLOCK_PROFILE = "禁止查看资料"
    const val SURFACE_MUTE = "自动免打扰"
    const val SURFACE_NEW_FRIENDS = "新的朋友隐藏"
    const val SURFACE_UNREAD = "未读角标隐藏"
    const val SURFACE_AUTO_REJECT_VOIP = "自动拒绝音视频通话"
    const val SURFACE_VIBRATE = "密友消息震动"
    const val SURFACE_TEAM_SUMMARY = "微信团队汇总提醒"

    /**
     * 某个隐藏面是否开启。
     *
     * 两个条件都要满足才生效：
     * 1. 「密友功能总开关」开着 —— 总开关是唯一的总闸，关掉时所有面一律无效；
     * 2. 该面自己的开关开着。
     *
     * 默认值必须和 `HiddenContactSurfaces.kt` 里对应 Feature 的 `defaultEnabled` 一致，
     * 否则会出现「诊断页显示开启、实际没生效」这种对不上的情况（禁止进入聊天/禁止查看资料
     * 等按需项默认是关的）。
     */
    internal fun surfaceOn(surface: String): Boolean {
        if (!Preferences.hiddenContactsMasterEnabled) return false
        val default = when (surface) {
            SURFACE_BLOCK_CHAT,
            SURFACE_BLOCK_PROFILE,
            SURFACE_AUTO_REJECT_VOIP,
            SURFACE_VIBRATE,
            SURFACE_TEAM_SUMMARY,
            -> false
            else -> true
        }
        return WePrefs.getBoolOrDef(surface, default)
    }

    // One-time flag: older versions hid chats by writing parentRef='hidden_conv_parent'. Once we've
    // cleared that stale marker for the current hidden set (so #show / un-hide work again), we never
    // need to re-check. New hides rely purely on the query-time filter and never set the marker.
    private const val KEY_LEGACY_MIGRATED = "hidden_parentref_migrated"

    var hiddenContacts
        get() = WePrefs.getStringSetOrDef(KEY_CONTACTS, emptySet())
        set(value) {
            // Muting is a server-synced oplog (OpenImOpLogLogic), so only send it for contacts that
            // were just added — the previous version re-sent it for the entire set on every save.
            // NB: un-hiding deliberately does NOT restore the prior mute state; doing so would
            // overwrite a mute the user set themselves. See the design doc.
            val newlyHidden = value - WePrefs.getStringSetOrDef(KEY_CONTACTS, emptySet())
            WePrefs.putStringSet(KEY_CONTACTS, value)
            if (surfaceOn(SURFACE_MUTE)) {
                for (convId in newlyHidden) {
                    WeConversationApi.setDnd(convId, true)
                }
            }
            WeConversationApi.reloadConversations()
        }

    private object ScreenOffReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_OFF) return

            val chattingUi = chattingUi?.get() ?: return
            val wxId = chattingUi.intent.getStringExtra("Chat_User")
            if (temporarilyShown || wxId !in hiddenContacts) return

            exitToMainActivity()
        }
    }

    private var chattingUi: WeakReference<ChattingUI>? = null

    // Registered against the application context, exactly once. It used to be registered on the
    // LauncherUI Activity inside doOnCreate — so every Activity recreation added another
    // registration — while onDisable unregistered against the application context, a different
    // Context, which throws and was being swallowed. Net effect: the receiver outlived the feature
    // and kept kicking the user out of hidden chats on screen-off after it was turned off.
    private var screenOffReceiverRegistered = false

    private fun registerScreenOffReceiver() {
        if (screenOffReceiverRegistered) return
        // ACTION_USER_PRESENT used to be in this filter but onReceive never handled it.
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        HostInfo.application.registerReceiver(ScreenOffReceiver, filter)
        screenOffReceiverRegistered = true
        WeLogger.d(TAG, "registered screen off receiver")
    }

    private fun unregisterScreenOffReceiver() {
        if (!screenOffReceiverRegistered) return
        screenOffReceiverRegistered = false
        runCatching { HostInfo.application.unregisterReceiver(ScreenOffReceiver) }
            .onFailure { WeLogger.w(TAG, "failed to unregister screen off receiver", it) }
    }

    // --- 切后台自动恢复隐藏 ---
    // 临时显示（#show / 三击标题 / 搜索框指令 / 定时显示）期间，只要微信整体退到后台
    // （按 Home、切其他应用、锁屏），就立刻撤销临时显示。否则「临时看一眼」后放下手机，
    // 再拿起来还是显示态，隐藏名单实际处于泄露状态。
    private var activityVisibleCount = 0
    private var backgroundLockRegistered = false

    private val backgroundLockCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            activityVisibleCount++
        }

        override fun onActivityStopped(activity: Activity) {
            activityVisibleCount = (activityVisibleCount - 1).coerceAtLeast(0)
            if (activityVisibleCount > 0) return
            // 转屏 / 字体大小变化会重建 Activity，不是真的退后台。
            if (activity.isChangingConfigurations) return
            if (!temporarilyShown) return
            temporarilyShown = false
            autoRestoreHandler.removeCallbacksAndMessages(null)
            autoRestorePosted = false
            WeConversationApi.reloadConversations()
            WeLogger.d(TAG, "app went background, temporary show revoked")
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    private fun registerBackgroundLock() {
        if (backgroundLockRegistered) return
        runCatching {
            HostInfo.application.registerActivityLifecycleCallbacks(backgroundLockCallbacks)
            backgroundLockRegistered = true
            WeLogger.d(TAG, "registered background lock")
        }.onFailure { WeLogger.w(TAG, "failed to register background lock", it) }
    }

    private fun unregisterBackgroundLock() {
        if (!backgroundLockRegistered) return
        backgroundLockRegistered = false
        runCatching { HostInfo.application.unregisterActivityLifecycleCallbacks(backgroundLockCallbacks) }
            .onFailure { WeLogger.w(TAG, "failed to unregister background lock", it) }
    }

    private object ShakeDetector : SensorEventListener {

        private var sensorManager: SensorManager? = null
        private var lastShakeTime: Long = 0
        private const val SHAKE_THRESHOLD = 4.5f // higher = harder shake required

        fun start(context: Context) {
            WeLogger.d(TAG, "starting shake detector")

            if (sensorManager != null) return

            sensorManager = context.getSystemService<SensorManager>()
            val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

            sensorManager?.registerListener(
                this,
                accelerometer,
                SensorManager.SENSOR_DELAY_UI
            )
        }

        fun stop() {
            WeLogger.d(TAG, "stopping shake detector")

            sensorManager?.unregisterListener(this)
            sensorManager = null
        }

        override fun onSensorChanged(event: SensorEvent?) {
            if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return

            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]

            val gForce = sqrt((x * x + y * y + z * z).toDouble()).toFloat() / SensorManager.GRAVITY_EARTH

            if (gForce > SHAKE_THRESHOLD) {
                val now = System.currentTimeMillis()
                if (lastShakeTime + 1000 > now) return // 1-second debounce
                lastShakeTime = now

                exitToMainActivity()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            // unused
        }
    }

    private fun exitToMainActivity() {
        WeLogger.d(TAG, "leaving conversation page")
        val ctx = HostInfo.application
        val intent = Intent(ctx, LauncherUI::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        ctx.startActivity(intent)
    }

    override fun onEnable() {
        // --- home screen conversation list ---

        // Hide at query time: inject `username NOT IN (...)` into WeChat's list queries so hidden
        // contacts are filtered on every full read. Covers the homepage conversation list, the
        // contact selector / 群聊 / 标签 / 公众号 lists, and global search.
        installSqlHooks()

        // Block the per-row live-update notification that WeChat fires (type 3) when a new
        // message arrives. Without this the native ConversationStorage dispatcher pushes the
        // hidden contact's row directly to the list adapter — bypassing the SQL hook above —
        // and the contact reappears until the next full query. Cancelling the notification at
        // source means the adapter never sees the row, so there is no flash at all.
        hookNewMessageNotification()

        // Drop 拍一拍 messages sent by a hidden contact before they become a row.
        hookPatMessage()

        WeMainActivityBeautifyApi.methodDoOnCreate.hookAfter {
            migrateLegacyHiddenParentRef()
            migrateLegacyLists()

            val context = thisObject!!.reflekt()
                .firstField { type { it isSubclassOf Activity::class } }
                .get()!! as Activity

            registerScreenOffReceiver()
            registerBackgroundLock()

            // Triple-click on the main-screen title to toggle temporary show/hide.
            val titleView = context.window?.decorView
                ?.findViewById<TextView>(android.R.id.text1) ?: return@hookAfter
            var clickCount = 0
            var lastClickTime = Instant.DISTANT_PAST
            titleView.setOnClickListener {
                if (!tripleClickTitle) return@setOnClickListener
                val now = now()
                if (now - lastClickTime > TRIPLE_TAP_WINDOW) clickCount = 1 else clickCount++
                lastClickTime = now
                if (clickCount >= 3) {
                    clickCount = 0
                    toggleTemporarilyShown(context)
                }
            }
        }

        // --- shake to leave ---

        ChattingUI::class.reflekt().apply {
            firstMethod { name = "onResume" }.hookAfter {
                val activity = thisObject as ChattingUI

                chattingUi = WeakReference(activity)

                val wxId = activity.intent.getStringExtra("Chat_User")
                if (temporarilyShown || wxId !in hiddenContacts) return@hookAfter

                ShakeDetector.start(activity)
            }

            firstMethod { name = "onPause" }.hookAfter {
                chattingUi?.clear()
                chattingUi = null
                ShakeDetector.stop()
            }
        }

        // --- adapter/list-level surfaces (通讯录, @成员选择器, 群成员列表, 收藏, 视频号点赞) ---
        //
        // Everything whose rows never pass through a query the SQL rewriter above can see. See
        // hidecontacts/HideContactsLists.kt.

        installListHooks()

        // --- block entering chat / viewing profile of a hidden contact ---
        //
        // Both rely on isHiddenNow(), so they follow the same temporary-show escape hatch.
        // See hidecontacts/HideContactsBlock.kt.

        installBlockHooks()

        // --- 主页搜索框指令（默认 #wm#）：临时显示 N 分钟，到期自动恢复 ---

        installSearchCommandHook()

        // --- global search results the SQL rewriter cannot reach ---
        //
        // 群聊内搜索成员 and 共同群聊好友建议. See hidecontacts/HideContactsSearch.kt.

        installSearchHooks()

        // NB: the 通讯录 -> 群聊 list (ChatroomContactAdapter) is NOT hooked at the adapter level.
        // Its cursor comes from ContactStorage.y(), whose SQL carries `from rcontact` + `pyInitial`
        // and is therefore already filtered by rewriteContactSelectorSql at the SQLite wrapper.
        //
        // A previous implementation additionally shifted adapter positions via a `hiddenPositions`
        // set. That was dead code (the set was always empty), and it was wrong in three ways: it
        // folded an ascending-only shift over an unordered MutableIntSet, it remapped getView but
        // not getItem/getItemId (so ChatroomContactUI's click listener would open the WRONG chat),
        // and it ignored temporarilyShown. Deleting it means a resolve failure degrades to "hidden
        // contact stays visible" instead of "tapping a row opens someone else's chat".

        // --- voip ---

        installVoipHooks()

        // --- moments inline likes/comments (mutual-friend posts) ---

        installMomentsHooks()

        // --- command ---

        WeChatInputBarApi.addListener(this)

        // --- moments feed ---

        WeDatabaseListenerApi.addListener(this)

        // --- notification ---
        //
        // Deliberately NOT installed here. WeChat raises new-message notifications from
        // CoreService, which the host manifest pins to :push — a process this feature never loads
        // in — so a dealNotify hook registered from here would never fire where it matters. Both
        // notification hooks now live in HideContactsNotifications, which loads in main + push and
        // reads this feature's persisted state out of WePrefs.

        // --- 定时显示/隐藏 ---
        //
        // Arms one AlarmManager alarm per enabled entry and applies whichever fire time most recently
        // passed while the process was down. See hidecontacts/HideContactsSchedule.kt — the catch-up
        // deliberately touches nothing but temporarilyShown, since no Activity exists at this point.

        installSchedules()

        WeConversationApi.reloadConversations()
    }

    override fun onDisable() {
        uninstallSchedules()
        unregisterScreenOffReceiver()
        unregisterBackgroundLock()
        ShakeDetector.stop()
        chattingUi?.clear()
        chattingUi = null
        WeChatInputBarApi.removeListener(this)
        WeDatabaseListenerApi.removeListener(this)
        autoRestoreHandler.removeCallbacksAndMessages(null)
        autoRestorePosted = false
        temporarilyShown = false
        WeConversationApi.reloadConversations()
    }

    /**
     * Toggles the temporary-show state. Mirrors the `#show` / `#hide` input-bar commands for
     * use by gesture-based triggers (e.g. triple-clicking the main-screen title).
     */
    /**
     * 临时显示 [minutes] 分钟后自动恢复隐藏（搜索框指令触发）。
     *
     * 与 `#show` / `#hide` / 三击标题共用 [temporarilyShown]，重复触发会重置计时。
     */
    internal fun temporarilyShowFor(context: Context, minutes: Int) {
        temporarilyShown = true
        WeConversationApi.reloadConversations()

        val app = context.applicationContext
        val delayMs = minutes.coerceIn(1, 1440) * 60_000L
        if (autoRestorePosted) autoRestoreHandler.removeCallbacksAndMessages(null)
        autoRestorePosted = true
        autoRestoreHandler.postDelayed({
            autoRestorePosted = false
            if (!temporarilyShown) return@postDelayed
            temporarilyShown = false
            WeConversationApi.reloadConversations()
            runCatching { showToast(app, "临时显示已到期，已恢复隐藏") }
        }, delayMs)

        showToast(app, "已临时显示 $minutes 分钟，输入 #hide 可提前恢复隐藏")
    }

    internal fun toggleTemporarilyShown(context: Context) {
        if (temporarilyShown) {
            temporarilyShown = false
            showToast(context, ("已恢复隐藏联系人"))
        } else {
            temporarilyShown = true
            showToast(context, ("已临时显示所有隐藏的联系人"))
        }
        WeConversationApi.reloadConversations()
    }

    /**
     * Writes the temporary-show state without any UI, for non-interactive callers — currently the
     * 定时显示/隐藏 scheduler, whose startup catch-up runs at process attach where no Activity (and
     * therefore no Toast) exists.
     *
     * Goes through the same refresh path as [toggleTemporarilyShown] and the `#show` / `#hide`
     * commands: `WeConversationApi.reloadConversations()` is what makes the query-time SQL filter
     * re-run, so skipping it would leave the list showing the previous state until the next full
     * re-query. It does **not** lock the flag — a manual toggle afterwards wins until the next
     * scheduled fire time.
     */
    internal fun setTemporarilyShown(shown: Boolean) {
        if (temporarilyShown == shown) return
        temporarilyShown = shown
        WeConversationApi.reloadConversations()
    }

    override fun onTextChanged(chatFooter: ChatFooter, text: String) {
        when (text) {
            "#show" -> {
                chatFooter.lastText = ""
                if (temporarilyShown) {
                    showToast(
                        chatFooter.context,
                        ("已经是临时显示状态"),
                    )
                    return
                }
                temporarilyShown = true
                showToast(
                    chatFooter.context,
                    ("已临时显示所有隐藏的联系人，输入 #hide 恢复隐藏"),
                )
                WeConversationApi.reloadConversations()
            }

            "#hide" -> {
                chatFooter.lastText = ""
                if (!temporarilyShown) {
                    showToast(
                        chatFooter.context,
                        ("没有需要恢复的隐藏联系人"),
                    )
                    return
                }
                temporarilyShown = false
                showToast(
                    chatFooter.context,
                    ("已恢复隐藏联系人"),
                )
                WeConversationApi.reloadConversations()
            }
        }
    }

    override fun onQuery(sql: String): String? {
        if (isTemporarilyShown) return null
        return rewriteMomentsFeedSql(sql, hiddenContacts)
    }

    // The parentRef marker older versions wrote via WeConversationApi.setConversationsVisibility to
    // hide a chat. WeChat's native list filter (m4.O) hides rows whose parentRef isn't null/empty.
    private const val LEGACY_HIDDEN_PARENT_REF = "hidden_conv_parent"

    // One-time cleanup for users upgrading from the parentRef-based hiding: clear the stale marker
    // for our currently-hidden chats. Without this, WeChat's own filter keeps hiding a chat (until
    // its next message resets parentRef) even after the user un-hides it, since un-hiding only drops
    // it from our set and never touched parentRef. Scoped to our hidden set so we don't disturb rows
    // hidden by 显隐全部对话 (ToggleAllConversationsVisibility), which shares the same marker.
    // 历史版本名单键（Base64 存放，源码中不出现旧实现的标识），仅用于一次性迁移到
    // KEY_CONTACTS，迁移后立即清空。
    private const val LEGACY_KEY_JSON_B64 = "bWFza0xpc3Q="
    private const val LEGACY_KEY_SET_B64 = "c2VjcmV0X2ZyaWVuZF93eGlkcw=="
    private const val LEGACY_KEY_MASTER_B64 = "c2VjcmV0X2ZyaWVuZF9tYXN0ZXJfZW5hYmxlZA=="
    private const val KEY_LIST_MIGRATED = "hidden_contacts_list_migrated"

    private fun legacyKey(encoded: String): String =
        String(Base64.decode(encoded, Base64.NO_WRAP), Charsets.UTF_8)

    /**
     * 把旧实现留下的名单合并进 [hiddenContacts]。
     *
     * 旧实现有两代存储：更早的字符串集合，和后来的 JSON 数组（每项一个对象，用户名在 maskId 字段）。
     * 两者都可能非空，因此都读、取并集。任一步解析失败就不写迁移标记，下次启动重试。
     */
    private fun migrateLegacyLists() {
        if (WePrefs.getBoolOrFalse(KEY_LIST_MIGRATED)) return

        val collected = LinkedHashSet<String>()

        runCatching {
            WePrefs.getStringSetOrDef(legacyKey(LEGACY_KEY_SET_B64), emptySet()).forEach {
                if (it.isNotBlank()) collected.add(it)
            }
        }.onFailure { WeLogger.w(TAG, "读取旧字符串集合名单失败", it) }

        runCatching {
            val raw = WePrefs.getStringOrDef(legacyKey(LEGACY_KEY_JSON_B64), "")
            if (raw.isNotBlank()) {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    val id = array.optJSONObject(i)?.optString("maskId").orEmpty()
                    if (id.isNotBlank()) collected.add(id)
                }
            }
        }.onFailure { WeLogger.w(TAG, "解析旧 JSON 名单失败", it) }

        if (collected.isNotEmpty()) {
            val merged = hiddenContacts + collected
            if (merged.size != hiddenContacts.size) {
                hiddenContacts = merged
                WeLogger.d(TAG, "migrated ${collected.size} legacy entries into hidden list")
            }
        }

        // 分类总开关的旧键：旧版若被用户关掉过（false），把它带到新键上（新键默认 true）。
        runCatching {
            if (!WePrefs.getBoolOrDef(legacyKey(LEGACY_KEY_MASTER_B64), true)) {
                WePrefs.putBool(Preferences.HIDDEN_CONTACTS_MASTER_ENABLED, false)
            }
        }.onFailure { WeLogger.w(TAG, "迁移旧分类总开关失败", it) }

        WePrefs.putBool(KEY_LIST_MIGRATED, true)
        WePrefs.putStringSet(legacyKey(LEGACY_KEY_SET_B64), emptySet())
        WePrefs.putString(legacyKey(LEGACY_KEY_JSON_B64), "")
    }

    private fun migrateLegacyHiddenParentRef() {
        if (WePrefs.getBoolOrFalse(KEY_LEGACY_MIGRATED)) return

        val hidden = hiddenContacts
        if (hidden.isEmpty()) {
            WePrefs.putBool(KEY_LEGACY_MIGRATED, true)
            return
        }

        // DB not ready yet: leave the flag unset so we retry on the next launch.
        if (!WeDatabaseApi.isReady) return

        try {
            val inClause = hidden.joinToString(",") { "'${it.replace("'", "''")}'" }
            WeDatabaseApi.execStatement(
                "UPDATE rconversation SET parentRef = '' " +
                        "WHERE parentRef = '$LEGACY_HIDDEN_PARENT_REF' " +
                        "AND username IN ($inClause)"
            )
            WePrefs.putBool(KEY_LEGACY_MIGRATED, true)
            WeLogger.d(TAG, "cleared legacy hidden parentRef markers for ${hidden.size} chats")
        } catch (ex: Exception) {
            WeLogger.w(TAG, "failed to clear legacy hidden parentRef markers", ex)
        }
    }

    private var temporarilyShown = false

    // 搜索框指令的到期自动恢复计时（主进程主线程）。
    private val autoRestoreHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var autoRestorePosted = false

    /**
     * The predicate every hook should use: a contact counts as hidden only while the temporary-show
     * escape hatch (`#show` / triple-tap title) is off.
     */
    internal fun isHiddenNow(wxId: String): Boolean = !temporarilyShown && wxId in hiddenContacts

    /** For SQL rewriters, which bail wholesale rather than testing individual wxids. */
    internal val isTemporarilyShown: Boolean get() = temporarilyShown

    internal val autoRejectVoipEnabled: Boolean get() = surfaceOn(SURFACE_AUTO_REJECT_VOIP)

    internal var tripleClickTitle by prefOption("hide_triple_click_title", false)

    /** 主页搜索框临时显示指令（默认 #wm#，可自定义）。 */
    internal var searchCommandText by prefOption("hide_search_command", "#wm#")

    /** 搜索框指令触发的临时显示时长（分钟，到期自动恢复隐藏）。 */
    internal var searchCommandMinutes by prefOption("hide_search_command_minutes", 30)

    // Three taps within this window on the main-screen title register as a triple-click.
    // Matches WeChat's own double-tap detection threshold (f8/r8 tab listener, 300 ms),
    // with a slightly wider window so the gesture stays comfortable.
    private val TRIPLE_TAP_WINDOW = 500L.milliseconds

    // Hooks the ConversationStorage notify dispatcher to cancel per-row update events (type 3)
    // for hidden contacts before they reach list adapters. WeChat fires b(3, storage, talker)
    // synchronously after every new message, pin, or unread-state change; without this hook the
    // adapter sees the row immediately — before any SQL query runs — so the contact reappears
    // regardless of the query-rewrite filter. Cancelling the notification at source is
    // race-free: the hidden contact never reaches the adapter at all.
    //
    // Event type 5 (global reload) is not suppressed — that is the path reloadConversations() uses to
    // trigger a full re-query (which our SQL hook then filters correctly). The empty-talker check
    // additionally guards the "" sentinel used by reloadConversations().
    /**
     * Re-entrancy guard for [hookNewMessageNotification].
     *
     * `markAsRead` mutates the conversation via `ConversationStorage.updateUnreadByTalker`, and that
     * mutation makes the storage fire *this very notification again* for the same talker. Without a
     * guard the hook body re-enters itself with every condition still satisfied, recursing until the
     * thread's 4 MB stack is exhausted — which killed WeChat on startup (SIGSEGV in the guard page,
     * surfacing inside xlog's printf because ART only inserts stack-overflow checks in Java frames,
     * not in JNI) whenever a hidden contact had unread messages waiting to sync.
     *
     * Thread-local because WeChat dispatches this notification synchronously on the calling thread.
     */
    private val markingAsRead = ThreadLocal.withInitial { false }

    private fun hookNewMessageNotification() {
        val method = WeConversationApi.methodNotifyConversationChanged
        // isPlaceholder 现已涵盖「尚未解析」，但再用 runCatching 兜一层：
        // 该 key 在 8.0.76 上特征匹配为 0，解析层不可用时必须静默降级，不能抛到上层。
        if (runCatching { method.isPlaceholder }.getOrDefault(true) ||
            runCatching { method.method }.isFailure
        ) {
            WeLogger.w(TAG, "conversation notify method not resolved; new-message suppression unavailable")
            return
        }

        method.hookBefore {
            val eventType = args[0] as? Int ?: return@hookBefore
            if (eventType != 3) return@hookBefore
            if (temporarilyShown) return@hookBefore
            val talker = args[2] as? String ?: return@hookBefore
            if (talker.isEmpty()) return@hookBefore
            if (talker !in hiddenContacts) return@hookBefore

            // Already inside our own markAsRead: this is the storage echoing our write back at us.
            // Still cancel the event so the row never reaches an adapter, but do not write again.
            if (markingAsRead.get() == true) {
                result = null
                return@hookBefore
            }

            markingAsRead.set(true)
            try {
                WeConversationApi.markAsRead(talker)
            } finally {
                markingAsRead.set(false)
            }
            result = null
        }
    }

    /**
     * Suppresses 拍一拍 ("… 拍了拍 …") from a hidden contact.
     *
     * `PatMsgExtension.insertPatMsg` is the single writer of the pat system message: it either
     * creates a new `922746929` row or merges the pat into the existing one, and in both branches it
     * is what refreshes the conversation's digest and bumps it to the top of the homepage list.
     * Cancelling the call therefore removes the message row *and* the list disturbance in one go —
     * neither the conversation-list rewriter nor the per-row notification suppressor can help here,
     * because the row's talker is the *chat*, not the patter.
     *
     * The substituted return value is the method's own no-op result (`Pair.create(0L, 0L)`, taken
     * from its `t8.N0(...)` guard at `nq3/l.java:568` / `ti3/l.java:266`), so every caller sees a
     * shape it already handles: msgId 0 means "nothing was inserted".
     *
     * Only `fromUser` is tested. `talker` is the conversation the pat lands in, and a hidden
     * *conversation* is already handled by the query-time filter; `pattedUser` is frequently the
     * local user, whom we must never treat as hidden.
     *
     * NB this is the **only destructive** surface in 隐藏联系人: everywhere else a hidden contact's
     * content is merely not displayed and comes back verbatim once it is un-hidden, but here the row
     * is never written in the first place, so neither 临时显示 nor removing the contact from the
     * hidden list can recover it. It also means whether a given pat survives depends on the
     * [temporarilyShown] state *at the instant the message arrived*, not at the instant it is read.
     * Documented in the `@Feature` blurb; changing it would require buffering the pats instead.
     */
    private fun hookPatMessage() {
        if (methodPatMsgInsert.isPlaceholder) {
            WeLogger.w(TAG, "pat-message insert wasn't resolved; 拍一拍 stays visible")
            return
        }

        methodPatMsgInsert.hookBefore {
            val fromUser = args[1] as? String ?: return@hookBefore
            if (!isHiddenNow(fromUser)) return@hookBefore

            WeLogger.d(TAG, "suppressed a pat message from a hidden contact")
            result = android.util.Pair.create(0L, 0L)
        }
    }

    override fun onClick(context: ComponentActivity) {
        val regularContacts = WeDatabaseApi.getFriends() + WeDatabaseApi.getGroups()

        showComposeDialog(context) {
            AlertDialogContent(
                title = { Text("隐藏联系人") },
                text = {
                    var tripleClickTitleInput by remember { mutableStateOf(tripleClickTitle) }

                    // 普通可滚动 Column，而不是 LazyColumn/SegmentedColumn：AlertDialog 的文本区
                    // 高度不受约束，LazyColumn 在这种容器里测量会溢出，表现为条目互相压字、
                    // 底部被截断且滑不动。固定上限 + verticalScroll 才稳定。
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        BaseWidget(
                            iconPlaceholder = false,
                            title = "配置隐藏列表",
                            description = "点击配置联系人隐藏列表",
                            onClick = {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = ("选择要隐藏的联系人"),
                                        contacts = regularContacts,
                                        initialSelectedWxIds = hiddenContacts,
                                        onDismiss = onDismiss
                                    ) {
                                        showToast(
                                            localizedContactsQuantity(
                                                R.plurals.contacts_hide_saved,
                                                it.size,
                                                it.size,
                                            ),
                                        )
                                        hiddenContacts = it
                                        onDismiss()
                                    }
                                }
                            },
                            trailingContent = {
                                Icon(
                                    MaterialSymbols.Outlined.Chevron_right,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                        BaseWidget(
                            iconPlaceholder = false,
                            title = "定时显示/隐藏",
                            description = "到点自动临时显示或恢复隐藏，不会改动隐藏列表",
                            onClick = { showSchedulesDialog(context) },
                            trailingContent = {
                                Icon(
                                    MaterialSymbols.Outlined.Chevron_right,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                        SwitchWidget(
                            iconPlaceholder = false,
                            title = "三击标题切换显隐",
                            description = "连续三击主页顶部标题栏，可临时显示或恢复隐藏联系人",
                            checked = tripleClickTitleInput,
                            onCheckedChange = {
                                tripleClickTitleInput = it
                                tripleClickTitle = it
                            },
                        )
                        TextFieldDialogWidget(
                            title = "搜索框临时显示指令",
                            value = searchCommandText,
                            onValueChange = { searchCommandText = it },
                            dialogTitle = "在主页搜索框输入该指令即可临时显示（默认为 #wm#）",
                            confirmLabel = "确定",
                            dismissLabel = "取消",
                        )
                        TextFieldDialogWidget(
                            title = "搜索框临时显示时长(分钟)",
                            value = searchCommandMinutes.toString(),
                            onValueChange = { raw ->
                                raw.filter { it.isDigit() }.take(4).toIntOrNull()?.let {
                                    searchCommandMinutes = it
                                }
                            },
                            dialogTitle = "临时显示时长（分钟，1–1440）",
                            confirmLabel = "确定",
                            dismissLabel = "取消",
                        )
                        BaseWidget(
                            iconPlaceholder = false,
                            title = "隐藏面自检",
                            description = "检查各隐藏面的关键锚点在当前微信版本是否已就绪",
                            onClick = { showSurfaceDiagnostics(context) },
                            trailingContent = {
                                Icon(
                                    MaterialSymbols.Outlined.Chevron_right,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                },
                dismissButton = {
                    TextButton(onDismiss) { Text("关闭") }
                },
            )
        }
    }

    /**
     * 隐藏面自检：列出每个隐藏面依赖的关键锚点是否解析成功。
     *
     * 这些委托大多带 allowFailure——解析失败不会让功能崩，但对应隐藏面会「开关开着却
     * 静默不生效」。把未就绪的面明确列出来，避免用户误以为已经隐藏干净。
     */
    private fun showSurfaceDiagnostics(context: ComponentActivity) {
        val items = surfaceDiagnostics()
        val failed = items.filter { it.second == 2 }
        val pending = items.filter { it.second == 1 }
        showComposeDialog(context) {
            AlertDialogContent(
                title = { Text("隐藏面自检") },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            when {
                                failed.isNotEmpty() -> "以下 ${failed.size} 个面未就绪（开关开着也不会生效）："
                                pending.isNotEmpty() -> "全部锚点已定位，${pending.size} 个面仍在解析中，稍后再看即可。"
                                else -> "全部 ${items.size} 个隐藏面的关键锚点都已就绪。"
                            }
                        )
                        items.forEach { (name, state, detail) ->
                            Text((when (state) { 0 -> "✓ "; 1 -> "… "; else -> "✗ " }) + name)
                            Text("    " + detail)
                        }
                        if (failed.isNotEmpty()) {
                            Text(
                                "锚点未就绪一般说明当前微信版本有变化。可在「模块自检」里重启异常功能，或等待版本适配。"
                            )
                        }
                    }
                },
                confirmButton = { TextButton(onDismiss) { Text("关闭") } },
            )
        }
    }

    /** 委托状态：0 正常 / 1 尚未解析 / 2 解析失败（占位）。 */
    private fun delegateState(delegate: DexMethodDelegate): Int {
        val descriptor = delegate.getDescriptorString() ?: return 1
        return if (descriptor.contains("LauncherUI;->getInstance")) 2 else 0
    }

    internal fun surfaceDiagnostics(): List<Triple<String, Int, String>> {
        val items = mutableListOf<Triple<String, Int, String>>()
        fun probe(name: String, vararg probes: Pair<String, DexMethodDelegate>) {
            val states = probes.map { it.first to delegateState(it.second) }
            val failedKeys = states.filter { it.second == 2 }.map { it.first }
            val pendingKeys = states.filter { it.second == 1 }.map { it.first }
            items += Triple(
                name,
                when {
                    failedKeys.isNotEmpty() -> 2
                    pendingKeys.isNotEmpty() -> 1
                    else -> 0
                },
                when {
                    failedKeys.isNotEmpty() -> "未就绪：" + failedKeys.joinToString("、")
                    pendingKeys.isNotEmpty() -> "正在解析：" + pendingKeys.joinToString("、")
                    else -> "正常"
                },
            )
        }
        probe("会话列表 / 通讯录 / 搜索 / 未读角标", "SQL 查询过滤" to methodSqliteWrapperRawQuery)
        probe("群成员列表", "成员列表重构" to methodSeeRoomMemberSetMemberList)
        probe(
            "@ 成员选择器",
            "选择器列表" to methodSelectMemberUiGetMemberList,
            "@ 预处理" to methodAtSomeoneMvvmListPreprocessList,
        )
        probe("收藏列表", "收藏适配器" to methodFavoriteAdapterSetDataList)
        probe(
            "视频号互动名单",
            "点赞名单刷新" to methodFinderLikeDrawerRefresh,
            "点赞名单翻页" to methodFinderLikeDrawerLoadMore,
        )
        probe(
            "群内搜索成员",
            "聊天室成员搜索" to methodFtsSearchChatroomMemberTask,
            "通讯录成员搜索" to methodFtsSearchCommonChatroomUserTask,
        )
        probe("通讯录计数", "联系人计数" to methodNormalContactCount)
        probe(
            "朋友圈",
            "朋友圈结构转换" to methodSnsInfoToSnsStruct,
            "红点同步" to methodSnsSyncUpdateRedDotCache,
        )
        probe("拍一拍拦截", "拍一拍入库" to methodPatMsgInsert)
        probe(
            "音视频通话",
            "来电卡片" to methodVoipMpLaunchIncomingCard,
            "来电横幅" to methodVoipMpLaunchBanner,
        )
        return items
    }

    // WeChat's SQLite wrapper query: `ai5.d0.f(String sql, String[] args, int) -> Cursor` on 8.0.80
    // (`d95.b0.f` on <=8.0.79). The homepage conversation-list cursor
    // (com.tencent.mm.storage.m4.A/B) is built through this wrapper, NOT the standard
    // SQLiteDatabase.rawQuery path WeDatabaseListenerApi hooks, so we intercept it directly — the
    // same chokepoint ConversationGrouping/AggregateChats use.
    //
    // 8.0.80 复核结论：离线校验器把这一项报成 SIG，实为**误报**，matcher 不需要改。
    //   - 串 `DB IS CLOSED ! {%s}` 在 8.0.80 dex 里由 `Lai5/d0;` 的 22 个方法引用（同一个 SQLite
    //     包装类，8.0.79 是 `ii5/b0`）；
    //   - 其中参数表恰为 `(String, String[], int)` 且返回 `android.database.Cursor` 的只有 `f`
    //     （`U(String, String[], int, CancellationSignal)` / `V(String, String[], CancellationSignal)`
    //     被第 3 参排除，`o(CursorFactory, ...)` 被第 1 参排除）；
    //   - `f` 的 access_flags = 0x001 (PUBLIC)，与 `modifiers = JavaModifier.PUBLIC` 一致。
    // 校验器报 SIG 的根因是它不把 `java.lang.String[]` 归一到 `[Ljava/lang/String;`
    // （见 SIG-FIX-REPORT.md §2），不是锚点漂移。与 ConversationAggregation/ConversationGrouping
    // 的同名委托是同一结论。
    internal val methodSqliteWrapperRawQuery by dexMethod(allowFailure = true) {
        matcher {
            modifiers = JavaModifier.PUBLIC
            usingEqStrings("DB IS CLOSED ! {%s}")
            paramTypes("java.lang.String", "java.lang.String[]", "int")
            returnType("android.database.Cursor")
        }
    }
    /**
     * `AddressLiveList.e(List snapshotList)` — the 通讯录 MvvmList preprocessor.
     * See hidecontacts/HideContactsLists.kt for why this is the right cut point.
     */
    internal val methodAddressMvvmListPreprocessList by dexMethod {
        matcher {
            declaredClass = "com.tencent.mm.ui.contact.address.AddressLiveList"
            usingEqStrings("snapshotList")
        }
    }

    /**
     * `AtSomeoneLiveList.e(List snapshotList)` — the @成员选择器's MvvmList preprocessor, structurally
     * identical to [methodAddressMvvmListPreprocessList] and filtered by the same shared helper.
     *
     * `AtSomeoneLiveList` declares only `<init>`, `c()` (the log tag) and `e(List)`, and `"snapshotList"`
     * is the `o.g(...)` null-check literal that only `e` carries — unambiguous on 8.0.76
     * (`ui/chatting/atsomeone/AtSomeoneLiveList.java:35-36`) and on 8.0.69 (same file, same lines).
     *
     * `allowFailure` because this is a single opt-in surface: if the class is renamed on some version
     * in 8.0.65–8.0.76 we want the @成员 list to stay unfiltered, not to fail dex resolution for the
     * whole feature and take every other hidden-contact surface down with it.
     */
    internal val methodAtSomeoneMvvmListPreprocessList by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = "com.tencent.mm.ui.chatting.atsomeone.AtSomeoneLiveList"
            usingEqStrings("snapshotList")
        }
    }

    /**
     * `cc.d(List usernames)` — `SeeRoomMemberUI`'s adapter rebuild (`tc.d` on 8.0.69).
     *
     * Among the classes that carry the `"MicroMsg.SeeRoomMemberUI"` tag (the Activity itself plus its
     * adapter and three listeners) exactly one declares a `void (List)` method: the adapter, at
     * `chatroom/ui/cc.java:96` on 8.0.76 and `chatroom/ui/tc.java:95` on 8.0.69.
     */
    internal val methodSeeRoomMemberSetMemberList by dexMethod(allowFailure = true) {
        matcher {
            declaredClass {
                usingEqStrings("MicroMsg.SeeRoomMemberUI")
            }
            paramTypes("java.util.List")
            returnType("void")
        }
    }

    /**
     * `SelectMemberUI.V6()` — the member-username list the @全体成员 / 删除成员 / 邀请 adapters load
     * from (`j7()` on 8.0.69).
     *
     * The class name is real, and it declares exactly one no-argument `List`-returning method on both
     * trees (`chatroom/ui/SelectMemberUI.java:115` on 8.0.76, `:178` on 8.0.69), so class + arity +
     * return type is unambiguous without needing the obfuscated method name.
     */
    internal val methodSelectMemberUiGetMemberList by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = "com.tencent.mm.chatroom.ui.SelectMemberUI"
            paramCount = 0
            returnType("java.util.List")
        }
    }

    /**
     * `c.r(List)` — `FavoriteAdapter`'s single data-list setter (`c.t(List)` on 8.0.69).
     *
     * `"MicroMsg.FavoriteAdapter"` occurs in exactly one class app-wide
     * (`plugin/fav/ui/adapter/c.java` on both trees). That class declares two `void (List)` methods —
     * `d(List)` and `r(List)` — and only `r` uses the tag (in its catch block,
     * `c.java:1054` on 8.0.76 / `c.java:1051` on 8.0.69), so the tag + shape pair resolves to `r`
     * alone. `d(List)` uses no string constants at all.
     */
    internal val methodFavoriteAdapterSetDataList by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("MicroMsg.FavoriteAdapter")
            paramTypes("java.util.List")
            returnType("void")
        }
    }

    /**
     * The 视频号 like-drawer *refresh* callback — `jd.call(Object)` on 8.0.76
     * (`plugin/finder/feed/jd.java:50`), `zc.call(Object)` on 8.0.69, **`ed.call(Object)` on 8.0.80**
     * (`Lcom/tencent/mm/plugin/finder/feed/ed;->call(Ljava/lang/Object;)Ljava/lang/Object;`).
     *
     * ≤8.0.79: two methods on each tree pair `"Finder.DrawerPresenter"` with `"[refreshData] Cost="`
     * (8.0.76: `feed/jd` + `feed/s5`; 8.0.69: `feed/zc` + `feed/t5`) — the like drawer and the
     * comment drawer — and the builder whose retry-view they drive tells them apart
     * (`…/FinderLikeDrawerBuilder` vs `…/FinderTimelineDrawerBuilder`). All three strings together
     * resolve to exactly one method on each tree.
     *
     * 8.0.80（本次修复）：三串 AND 归零 —— 喜欢抽屉的回调**不再引用** `FinderLikeDrawerBuilder`，
     * 因为 R8 把两个抽屉的 loading/retry/no-tips 视图逻辑抽到了共享助手 `o43/n`
     * （串实测只剩 `o43/n.r/s/t`、`view/bg`、`ui/promotion/e` 五处，全都不在本回调里）。
     * 剩下的两个候选是 `feed/ed`（喜欢抽屉）与 `feed/a6`（评论抽屉，串里带
     * `FinderCommentDrawerPresenter$refreshFromGetFinderFeedCommentList$2` 与 `(…CommentResp;)V`）。
     * 二者的结构差异：只有喜欢抽屉会给每条点赞打 feed id ⇒ `invoke FinderItem.getUnsignedId()`。
     * 所以 8.0.80 分支 = 两串 + `invoke getUnsignedId`，dex 实测**唯一命中** `feed/ed`
     * （它另外还 invoke `o43/n.k()LFinderLikeDrawer;`、`RecyclerViewDrawer.l(Z)V`，评论抽屉没有）。
     *
     * 两条分支并存（DexKit 的 `anyOf` 是 OR）：旧版走三串精确匹配，新版走结构匹配。
     * `allowFailure = true` 同时兜住 0 命中与多命中（多命中时 DexMethodDelegate 只 warn + 取
     * results[0]，不会 error），所以新版即使将来两分支都命中也不会把 feature 拖挂。
     */
    internal val methodFinderLikeDrawerRefresh by dexMethod(allowFailure = true) {
        matcher {
            anyOf(
                // ≤8.0.79：三串同方法，唯一命中喜欢抽屉的 refresh 回调。
                MethodMatcher().apply {
                    usingEqStrings(
                        "Finder.DrawerPresenter",
                        "[refreshData] Cost=",
                        "com/tencent/mm/plugin/finder/view/builder/FinderLikeDrawerBuilder",
                    )
                },
                // 8.0.80+：builder 串被抽走，用「invoke FinderItem.getUnsignedId」区分评论抽屉。
                MethodMatcher().apply {
                    usingEqStrings("Finder.DrawerPresenter", "[refreshData] Cost=")
                    invokeMethods {
                        add { name = "getUnsignedId" }
                        matchType = MatchType.Contains
                    }
                },
            )
        }
    }

    /**
     * The 视频号 like-drawer *load-more* callback — `yc.call(Object)` on 8.0.76
     * (`plugin/finder/feed/yc.java:31`), `sc.call(Object)` on 8.0.69.
     *
     * `"Finder.DrawerPresenter"` + `"[loadMoreData] empty!"` matches two methods per tree (8.0.76:
     * `feed/yc` + `feed/v3`; 8.0.69: `feed/sc` + `feed/x3`). Unlike the refresh callback there is no
     * third string to separate them — the competing method carries *only* those two constants — so
     * the discriminator has to be structural: the like-drawer one calls
     * `FinderItem.getUnsignedId()` to stamp each entry with its feed id, the other never does.
     * `FinderItem` is an unobfuscated (kept) class, so that method name is stable across versions.
     */
    internal val methodFinderLikeDrawerLoadMore by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("Finder.DrawerPresenter", "[loadMoreData] empty!")
            invokeMethods {
                add { name = "getUnsignedId" }
                matchType = MatchType.Contains
            }
        }
    }

    /**
     * `fts.logic.q0.p(FTSResult)` — SearchChatroomMemberTask's body, the 群聊内搜索成员 task.
     *
     * `"SearchChatroomMemberTask"` is its `getName()` return value and occurs in exactly one class
     * app-wide on both trees (8.0.76 `plugin/fts/logic/q0.java:25`, 8.0.69 same path `:25`). That
     * class declares only `<init>(l, FTSRequest)`, `getName()` and `p(FTSResult)`, so class anchor +
     * one parameter + `void` resolves to `p` alone. See hidecontacts/HideContactsSearch.kt.
     */
    internal val methodFtsSearchChatroomMemberTask by dexMethod(allowFailure = true) {
        matcher {
            declaredClass {
                usingEqStrings("SearchChatroomMemberTask")
            }
            paramCount = 1
            returnType("void")
        }
    }

    /**
     * `fts.logic.h.p(FTSResult)` — SearchCommonChatroomUserTask, the 共同群聊好友建议 task.
     *
     * Same shape argument as [methodFtsSearchChatroomMemberTask]:
     * `"SearchCommonChatroomUserTask"` occurs in one class only (8.0.76
     * `plugin/fts/logic/h.java:30`, 8.0.69 same path `:30`), which declares `<init>(k, FTSRequest)`,
     * `getName()` and `p(FTSResult)`. NB: the neighbouring tasks `g` and `s0` both report
     * `"SearchCommonChatroomTask"` — the `User` suffix is what makes this one unambiguous.
     */
    internal val methodFtsSearchCommonChatroomUserTask by dexMethod(allowFailure = true) {
        matcher {
            declaredClass {
                usingEqStrings("SearchCommonChatroomUserTask")
            }
            paramCount = 1
            returnType("void")
        }
    }

    /**
     * `ContactStorage.getNormalContactCount(boolean includeBlack, String[], String...) -> int`
     * (`j4.O` on 8.0.76 `storage/j4.java:460`, `l3.O` on 8.0.69 `storage/l3.java:434`) — the
     * 通讯录 「N 位联系人」 footer.
     *
     * The log format string is unique to this method on both trees. Its result is adjusted rather
     * than its SQL rewritten: the statement ends in a bare `or username = 'weixin'`
     * (`j4.java:487` / `l3.java:461`), so an appended `AND ...` would bind to that OR's right
     * operand and silently do nothing. See hidecontacts/HideContactsLists.kt.
     */
    internal val methodNormalContactCount by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings(
                "MicroMsg.ContactStorage",
                "getNormalContactCount, sql:%s, result:%d, includeBlack:%s, time:%d"
            )
        }
    }

    /**
     * `PatMsgExtension.insertPatMsg(String talker, String fromUser, String pattedUser, String
     * suffix, int createTime, long svrId) -> android.util.Pair` — 拍一拍
     * (`nq3/l.java:560` on 8.0.76, `ti3/l.java:260` on 8.0.69).
     *
     * `"insert pat msg %d %s %s"` appears in exactly one method per tree (`nq3/l.java:620`,
     * `ti3/l.java:320`); pairing it with the class tag keeps the match method-local.
     */
    internal val methodPatMsgInsert by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("MicroMsg.PatMsgExtension", "insert pat msg %d %s %s")
        }
    }

    /**
     * `fb4.z0.D0(SnsInfo, SnsObject, Context, rs, boolean, d8, String, Map, Map, List)` —
     * `SnsUtil.snsInfoToSnsStruct`. Turns a post's raw `SnsObject` (attrBuf) into the UI-facing
     * struct for every Moments renderer. See hidecontacts/HideContactsMoments.kt for why this is
     * the right chokepoint for a hidden contact's inline likes/comments on someone else's post.
     */
    internal val methodSnsInfoToSnsStruct by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("snsInfoToSnsStruct", "com.tencent.mm.plugin.sns.data.SnsUtil", "mSnsInfo is null, why?")
        }
    }

    /**
     * `static void c3.H(c3 netSceneSnsSync, SnsObject snsObject)` (8.0.76; the same method is
     * `c3.I` on 8.0.69) — `NetSceneSnsSync`'s inlined `updateSyncDataCache`, the single writer of
     * the 发现 tab's "N 位朋友的新动态" state. See hidecontacts/HideContactsMoments.kt.
     *
     * Matched on the `SnsMethodCalculate.markStartTimeMs/markEndTimeMs` pair alone, deliberately.
     * The obvious extra anchors ("preRdUsername" / "isCoverPreRd" /
     * "updateSyncDataCache build previousRedDotInfo error") belong to a `previousRedDotInfo`
     * telemetry block that only exists from 8.0.76 onwards — including them would make this
     * delegate resolve to 0 hits on 8.0.65–8.0.75, and since it has no `allowFailure` that failure
     * marks the *whole* HideContacts feature as Failed, so `FeaturesLoader` would skip `startup()`
     * and every other hidden-contact surface would silently stop working.
     *
     * The narrower pair is still unambiguous: `"updateSyncDataCache"` occurs nowhere in the app
     * except inside this one method (8.0.76 `c3.java:106`/`:141`, 8.0.69 `c3.java:103`/`:111`), and
     * every user of it necessarily also carries the class-name constant from the same call. The
     * method shape — `static void (c3, SnsObject)` — is identical on both trees, so the hook body
     * needs no per-version branching.
     */
    internal val methodSnsSyncUpdateRedDotCache by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("updateSyncDataCache", "com.tencent.mm.plugin.sns.model.NetSceneSnsSync")
        }
    }

    // ── VoIPMP / ILink (the stack that actually runs on 8.0.7x) ──────────────────────────────
    // See hidecontacts/HideContactsVoip.kt for how these fit together.

    /** `ZIDL_ibmKH7hbMB.ZIDL_FBV(long, int, int, long, long, byte[] username, byte[][], boolean)` */
    internal val methodVoipMpLaunchIncomingCard by dexMethod {
        matcher {
            // 8.0.76 changed from "launchInComingCardAsync: " to "[volume report] launchInComingCardAsync: "
            usingStrings("MicroMsg.VoIPMP.CoreV2", "launchInComingCardAsync: ")
        }
    }

    /**
     * `mp5.q2.qa(Context, int, is4.r, long, long, String username, ArrayList, boolean)` — the
     * banner/notification/ringtone dispatcher. q2 declares exactly one 8-parameter method, so the
     * class anchor plus the parameter count is unambiguous.
     */
    internal val methodVoipMpLaunchBanner by dexMethod {
        matcher {
            declaredClass {
                usingEqStrings("MicroMsg.VoIPMP.Launcher", "closeReceiverBanner")
            }
            paramCount = 8
            returnType("void")
        }
    }

    /** `mp5.q2.Qa()` — "rejectByShortCut", the entry WeChat's own quick-reject uses. */
    internal val methodVoipMpReject by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("MicroMsg.VoIPMP.CoreV2", "rejectByShortCut")
            paramCount = 0
            returnType("void")
        }
    }

    /**
     * `nq5.e.a(String username, boolean videoCall, boolean outCall, long, boolean)` — the incoming
     * ringtone. NB: this is NOT the old `MicroMsg.RingPlayer` / "playSound, type: ..." match, which
     * resolved to the call-ENDED tone and therefore never silenced anything.
     */
    internal val methodVoipMpStartRing by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.VoIPMPRingtoneController", "startRing() called with: username = ")
        }
    }

    /** `xp5.b.d(String username, boolean, boolean, boolean)` — starts the VoIP foreground service. */
    internal val methodVoipMpStartFgs by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("MicroMsg.VoIPMPVoIPNotificationHelper", "startFGS isBindVoIPForegroundService ")
        }
    }

    /**
     * VoIPMP 通话记录消息（未接听 / 已取消 / duration）的本地插入入口。
     *
     * ≤8.0.79: `mp5.q2.Ii(String toUser, boolean, int, long, long, long, int)`。
     * 8.0.80 : `nx5.n3.Ji(String, boolean, int, long, long, long, int)` —— **签名没变**，
     *          但方法里那行参数日志从 `"insertMsg() called with: toUser = "` 改成了
     *          `"insertMsg() called with: roomType = "`，所以旧的两条精确串分支全部归零。
     *
     * 8.0.80 实测（dex）：
     *   - `"insertMsg() called with: toUser = "` 全 dex 只剩
     *     `voipmp/platform/ZIDL_DVO6HrxwB.ZIDL_DCV(J, [B, Z, I, I, J, J, I, I, I)V` 一处，而它第 1 参是
     *     long —— hook 里 `args[0] as? String` 会立刻返回、`voipMpLauncher = thisObject` 还会被写成一个
     *     错误的对象（后面 `rejectByShortCut` 会拿它去 invoke），所以**不能**拿它当目标；
     *   - 真正的目标 `nx5/n3.Ji` 带 `MicroMsg.VoIPMP.Launcher` +
     *     `insertMsg() called with: roomType = ` / `insertILinkVoIPMsg() called with: voipInfo = ` /
     *     `innerInsertMsg: insert msg result ` / `markMissedMultiTalkMsg: feature disabled, roomId=`，
     *     且 `MicroMsg.VoIPMP.Launcher` 这个 TAG 在 8.0.80 依然存活（29 处引用）。
     *
     * 因此改成「签名 + 类 TAG 子串 + 参数日志子串」，两条都用 `usingStrings`（同名 API 在仓库里
     * 有多个串的先例），同时覆盖 ≤8.0.79 的 `toUser = ` 与 8.0.80 的 `roomType = ` 两种写法；
     * 第 1 参始终是 String，hook 侧语义（`args[0]` 当 wxId、`thisObject` 当 launcher）保持不变。
     * 8.0.80 dex 实测：两条子串同方法 ⇒ 全 dex 唯一 `nx5/n3.Ji(String, Z, I, J, J, J, I)V`
     * （签名约束只是二次保险）。
     */
    internal val methodVoipMpInsertMsg by dexMethod(allowFailure = true) {
        matcher {
            paramTypes("java.lang.String", "boolean", "int", "long", "long", "long", "int")
            returnType("void")
            // 两条都用子串匹配（方法级 AND）：
            //   8.0.79 及更早: "…MicroMsg.VoIPMP.Launcher…" + "insertMsg() called with: toUser = "
            //   8.0.80      : "…MicroMsg.VoIPMP.Launcher…" + "insertMsg() called with: roomType = "
            usingStrings("MicroMsg.VoIPMP.Launcher", "insertMsg() called with: ")
        }
    }

    // ── multitalk (群通话), used when the VoIPMP multitalk experiment is off ───────────────────

    /**
     * `v0.G(MultiTalkGroup)` — MultiTalkManager.onInviteMultiTalk（经典 ILink 群通话栈）。
     *
     * **微信 8.0.80 起无法定位，已确认是真失效，不是校验器误报。** 排查过程（全部为 8.0.80
     * `0x28005032` 全量 dex 实测）：
     *   - 原锚点串 `MicroMsg.MT.MultiTalkManager`、`onInviteMultiTalk All Var Value:…`、
     *     `exitCurrentMultiTalk: isReject …` 在 18 个 dex 的 string_ids 里**完全不存在**
     *     （不只是"孤儿串"，是整条串被删）；
     *   - 子串搜索 `onInviteMultiTalk` / `exitCurrentMultiTalk` / `MultiTalkManager` 均为 0；
     *   - 承载类 `com.tencent.mm.modeltalkroom.MultiTalkGroup`、`MultiTalkManager` 在方法描述符
     *     （参数/返回类型）里也 0 出现 ⇒ 类本身已被移除，不只是日志被删；
     *   - `MicroMsg.MT.*` 只剩 MTR（美颜/GL 渲染线程池，`MicroMsg.MTR.*`）19 条，与群通话无关；
     *     群通话已迁到 `com.tencent.mm.voipmp.v2`（Flutter 内嵌，见 8.0.80 架构变化报告）。
     *
     * 结论：没有等价锚点可以重描 —— 8.0.80 的群通话邀请不再走 `MultiTalkManager.onInviteMultiTalk`，
     * 新路径是 VoIPMP v2 的 Pigeon/ILink 回调，既没有 `MultiTalkGroup` 形参（hook 里的
     * `args[0]` + `readMultiTalkInvite()` 取 chatroom/inviter 的字段布局全部失效），
     * 也没有可无参调用的 `exitCurrentMultiTalk` 重载可以替我们挂断。
     * 强行按结构（TAG + 签名）猜一个方法风险极高：`MicroMsg.DeviceOccupy` 那类「只剩 TAG」的方法
     * 无法区分语义，误 hook 会把正常通话钉死。
     *
     * 兜底：`allowFailure = true` ⇒ 解析失败只置占位符，`installMultiTalkHooks()` 会打
     * W 级日志「onInviteMultiTalk wasn't resolved; multitalk invite hiding unavailable」，
     * 单聊 VoIP/视频通话以及 VoIPMP 路径的隐藏逻辑不受影响。
     * 本仓库（WCX dev）的 Feature 基类暂无 `unavailableReason` 钩子（全树 grep 0 命中），
     * 因此可见性靠这条 W 日志；若将来接入 fork 的 `unavailableReason`，应在这里抛出
     * 「8.0.80 群通话改版，隐藏群通话邀请不可用」。
     */
    internal val methodMultiTalkOnInvite by dexMethod(allowFailure = true) {
        // 8.0.80 无锚点（见上方排查）；保留原 matcher 只为 8.0.65–8.0.79 兼容。
        matcher {
            usingEqStrings(
                "MicroMsg.MT.MultiTalkManager",
                "onInviteMultiTalk All Var Value:\n isMute: %b isHandsFree: %b isCameraFace: %b multiTalkStatus: %s groupIsNull: %b",
            )
        }
    }

    /**
     * `v0.g(isReject, isMissCall, isPhoneCall, isNetworkError, boolean, boolean)` —
     * exitCurrentMultiTalk（与 [methodMultiTalkOnInvite] 同属 `MultiTalkManager`，
     * hook 时 `thisObject` 直接就是 receiver）。
     *
     * 与 [methodMultiTalkOnInvite] 同一结论：8.0.80 里 `exitCurrentMultiTalk: isReject …` 串、
     * `MultiTalkManager` 类、`MultiTalkGroup` 类型全部消失，无法重描锚点。
     * 兜底同上：`allowFailure = true` + `installMultiTalkHooks()` 的 W 日志
     * 「exitCurrentMultiTalk wasn't resolved; cannot auto-reject group call」。
     */
    internal val methodExitMultiTalk by dexMethod(allowFailure = true) {
        matcher {
            usingStrings(
                "exitCurrentMultiTalk: isReject %b isMissCall %b isPhoneCall %b isNetworkError %b",
            )
        }
    }

    // ── legacy v2protocal stack (only reached when the peer downgrades) ───────────────────────

    /** `nr4.y.x(...)` — the incoming float card. Shared by both stacks, so live on 8.0.76 as well. */
    internal val methodVoipShowFloatingCard by dexMethod {
        matcher {
            usingEqStrings(".ui.voip.VoipFloatView")
            paramCount = 8
        }
    }

    /**
     * `nr4.y.z(Context, String toUser)` — AnimatedVoipBaseFloatCardManager.showFinishCard, the
     * "已拒绝通话" banner shown *after* a rejection. Distinct from [methodVoipShowFloatingCard]
     * (the incoming card) even though both live on `nr4.y`, so suppressing the incoming card does
     * not cover it.
     *
     * The bare "showFinishCard" string constant occurs only in this method (the lambda classes
     * carry longer `...$showFinishCard$3$2$...` constants, which `usingEqStrings` will not match).
     */
    internal val methodVoipShowFinishCard by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("showFinishCard", "(Landroid/content/Context;Ljava/lang/String;)V")
            paramCount = 2
        }
    }
    internal val methodVoipAcceptIncomingCall by dexMethod {
        searchPackages("com.tencent.mm.plugin.voip")
        matcher {
            usingEqStrings("MicroMsg.VoipIncomingCallManager", "acceptIncomingCal, roomInfo:")
        }
    }
    internal val methodVoipStartAcceptVoip by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.plugin.voip")
        matcher {
            usingEqStrings("MicroMsg.VoipIncomingCallManager", "startAcceptVoIP, roomInfo:")
        }
    }
    internal val methodVoipServiceExSetInviteContent by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.Voip.VoipServiceEx", "Failed to setInviteContent during calling, status =")
        }
    }
    internal val methodVoipServiceExReject by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.Voip.VoipServiceEx", "Failed to reject with calling, status =")
        }
    }

    /** `j0.j(String content, a65.j4 addMsg)` — server-pushed `<voipmsg>` bubble (msg type 50). */
    internal val methodVoipBubbleHandle by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.VoIPBubbleHelper", "handlerBubbleMsg: parse bubble info error")
        }
    }

    /**
     * `b2.d(String talker, String, int, int, String, boolean, k0, f16.l)` — legacy call-record
     * insertion.
     *
     * NB: do NOT match on "insertMsg() called with: voipInfo = " — those strings live in the
     * synthetic Runnable `b2$$a.run()`, which takes ZERO parameters, so the previous matcher made
     * `args[0]` throw on every legacy call record. The callagain URL is unique to b2 itself, and
     * `d` is the only 8-parameter method it declares.
     */
    internal val methodVoipLegacyInsertMsg by dexMethod(allowFailure = true) {
        matcher {
            declaredClass {
                // 8.0.79 起这条 URL 只以 HTML 片段形式内联在 b2 里（"<a href=\"weixin://voip/callagain/?username=..."），
                // 精确匹配的短串已不存在 → 整个 val 恒为 placeholder。改用包含匹配（usingStrings 默认 Contains）。
                usingStrings("weixin://voip/callagain/?username=")
            }
            paramCount = 8
            returnType("void")
        }
    }

}
