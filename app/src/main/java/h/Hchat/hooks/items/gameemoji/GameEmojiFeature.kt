package h.Hchat.hooks.items.gameemoji

import android.app.Activity
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import h.Hchat.event.Events
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.miuix.VoiceForwardMiuixDialog
import h.Hchat.utils.KavaReflector
import com.Johnny.wcx.loader.compat.XC_MethodHook
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

class GameEmojiFeature : BaseFeature() {
    private var runtime: GameEmojiRuntime? = null
    private val modeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == GameEmojiSettings.KEY_MODE) scheduleInstall()
    }

    override fun featureId(): String = ID

    override fun name(): String = "指定骰子猜拳"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(GameEmojiSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        runtime = GameEmojiRuntime(context, ::logRuntimeError)
        HchatStorage.preferences(context.hostContext(), GameEmojiSettings.PREFS_NAME)
            .registerOnSharedPreferenceChangeListener(modeListener)
        scheduleInstall()
        subscribe(Events.DexReady::class.java) { scheduleInstall() }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        HchatStorage.preferences(context.hostContext(), GameEmojiSettings.PREFS_NAME)
            .unregisterOnSharedPreferenceChangeListener(modeListener)
        runtime?.destroy()
        runtime = null
    }

    private fun scheduleInstall() {
        val current = runtime ?: return
        DexInstallScheduler.schedule(ID, name(), stage = DexInstallScheduler.Stage.WARMUP) {
            current.install()
        }
        if (GameEmojiSettings.longPressEnabled(context()?.hostContext() ?: return)) {
            DexInstallScheduler.schedule(PANEL_ID, name(), stage = DexInstallScheduler.Stage.WARMUP) {
                current.install() && current.installLongPress()
            }
        }
    }

    private fun logRuntimeError(message: String, throwable: Throwable?) {
        logError(message, throwable)
    }

    companion object {
        const val ID = "game_emoji_result"
        private const val PANEL_ID = "game_emoji_result.panel"
    }
}

private class GameEmojiRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sendingEmoji = ThreadLocal<Any>()
    private val panelChoice = ThreadLocal<PanelChoice>()
    private val dialogShowing = AtomicBoolean(false)
    @Volatile private var destroyed = false
    @Volatile private var dialog: VoiceForwardMiuixDialog.DialogHandle? = null
    private var dialogActivity: Activity? = null
    private val installed = mutableSetOf<Method>()
    private var emojiFields: Map<String, Field> = emptyMap()
    private var resultSizes: Map<String, Int> = emptyMap()

    @Synchronized
    fun install(): Boolean {
        if (destroyed) return false
        val finder = context.dexFinder()
        val legacy = finder.emojiSendMethod?.takeIf(::isEmojiSendMethod) ?: return false
        if (emojiFields.isEmpty()) {
            emojiFields = resolveEmojiFields(legacy.parameterTypes[1]) ?: return false
            resultSizes = (DICE_RESULTS + RPS_RESULTS).associate { it.md5 to resourceSize(it) }
        }
        val upload = findChatUpload(finder.emojiManagerSendMethod, legacy)
        val targets = listOfNotNull(upload, legacy)
        for (method in targets) {
            if (method in installed) continue
            try {
                HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        interceptSend(method, param)
                    }
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val sentinel = param.getObjectExtra("sending_emoji") ?: return
                        if (sendingEmoji.get() === sentinel) sendingEmoji.remove()
                    }
                })
                installed.add(method)
            } catch (error: Throwable) {
                logger("游戏表情 Hook 安装失败，微信=${WeChatApis.config()?.wechatVersionName()}，目标=$method", error)
            }
        }
        return installed.containsAll(targets)
    }

    fun destroy() {
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        dialog?.close()
        dialog = null
        dialogActivity = null
    }

    fun closeDialogFor(activity: Activity) {
        if (dialogActivity === activity) dialog?.close()
    }

    @Synchronized
    fun installLongPress(): Boolean {
        if (destroyed) return false
        val panel = GameEmojiPanelLocator.locate(context)
        if (panel == null) {
            logger("定位游戏表情长按入口失败，微信=${WeChatApis.config()?.wechatVersionName()}", null)
            return false
        }
        try {
            if (panel.longClick !in installed) {
                HookRegistry.get().hook(panel.longClick, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val args = param.args
                        val view = args.getOrNull(0) as? View ?: return
                        val game = panelGame(view, args.getOrNull(3)) ?: return
                        val talker = WeChatApis.chatPage()?.currentTalker()
                        if (talker.isNullOrBlank() || (args.getOrNull(2) as? Int ?: -1) < 0) return
                        val receiver = param.thisObject
                        val snapshot = args.copyOf()
                        showChoice(game) { result ->
                            if (panelGame(view, snapshot.getOrNull(3)) == game &&
                                WeChatApis.chatPage()?.currentTalker() == talker
                            ) {
                                sendPanelChoice(panel.click, receiver, snapshot, PanelChoice(talker, game, result.value))
                            }
                        }
                        param.result = null
                    }
                })
                installed.add(panel.longClick)
            }
            if (panel.preview !in installed) {
                // 微信预览返回 true 时会给子项发 CANCEL，必须让游戏格子收到自己的长按。
                HookRegistry.get().hook(panel.preview, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val args = param.args
                        val view = args.getOrNull(0) as? View ?: return
                        if (panelGame(view, args.getOrNull(1)) != null &&
                            !WeChatApis.chatPage()?.currentTalker().isNullOrBlank()
                        ) {
                            param.result = false
                        }
                    }
                })
                installed.add(panel.preview)
            }
        } catch (error: Throwable) {
            logger("游戏表情长按安装失败，微信=${WeChatApis.config()?.wechatVersionName()}，目标=$panel", error)
            return false
        }
        return true
    }

    private fun panelGame(view: View, item: Any?): GameType? {
        if (destroyed || item == null || !GameEmojiSettings.longPressEnabled(context.hostContext())) return null
        if (!view.isEnabled || !view.isLongClickable || !view.isAttachedToWindow ||
            view.parent?.javaClass?.name != "com.tencent.mm.emoji.panel.EmojiPanelRecyclerView"
        ) return null
        val field = KavaReflector.declaredFields(item.javaClass).singleOrNull {
            it.type.name == "com.tencent.mm.api.IEmojiInfo" && !KavaReflector.isStatic(it)
        } ?: return null
        val emoji = KavaReflector.readField(field, item) ?: return null
        return panelGameType(emoji)
    }

    private fun panelGameType(emoji: Any): GameType? {
        return when (readString(emoji, FIELD_MD5)) {
            "08f223fa83f1ca34e143d1e580252c7c" -> GameType.DICE
            "9bd1281af3a31710a45b84d736363691" -> GameType.RPS
            else -> null
        }
    }

    // 保留原面板的会话、引用及发送流程，选中的结果只作用于本次同步点击。
    private fun sendPanelChoice(click: Method, receiver: Any?, args: Array<Any?>, choice: PanelChoice) {
        panelChoice.set(choice)
        try {
            KavaReflector.invokeOrThrow(click, receiver, *args)
        } catch (error: Throwable) {
            logger("游戏表情点击失败，微信=${WeChatApis.config()?.wechatVersionName()}，目标=$click", error)
        } finally {
            panelChoice.remove()
        }
    }

    private fun findChatUpload(managerSend: Method?, legacy: Method): Method? {
        val owner = managerSend?.declaringClass ?: return null
        val types = legacy.parameterTypes
        if (types.size != 6 || types[3] != managerSend.parameterTypes.getOrNull(3)) return null
        val methods = KavaReflector.declaredMethods(owner).filterNot {
            KavaReflector.isStatic(it) || KavaReflector.isAbstract(it)
        }
        // 8.0.80/81 的 trySendEmojiTask 与旧发送器同参，聊天分流入口省略 MsgIdTalker。
        val hasTask = methods.any {
            it.returnType == Boolean::class.javaPrimitiveType && it.parameterTypes.contentEquals(types)
        }
        if (!hasTask) return null
        val uploadTypes = arrayOf(types[0], types[1], types[2], types[4], types[5])
        return methods.singleOrNull {
            it.returnType == Void.TYPE && it.parameterTypes.contentEquals(uploadTypes)
        }
    }

    private fun interceptSend(method: Method, param: XC_MethodHook.MethodHookParam) {
        val emojiInfo = param.args.getOrNull(1) ?: return
        if (destroyed || sendingEmoji.get() === emojiInfo) return
        val choice = panelChoice.get()
        val mode = GameEmojiSettings.mode(context.hostContext())
        if (choice == null && (mode == GameEmojiSettings.MODE_OFF || mode == GameEmojiSettings.MODE_LONG_PRESS)) {
            return
        }
        // 微信未取到随机结果时会返回面板原件，不能将它改写成某个固定点数。
        if (choice != null && panelGameType(emojiInfo) != null) {
            logger("游戏表情未生成独立结果，已取消本次发送", null)
            param.result = null
            return
        }
        val gameType = detectGameType(emojiInfo) ?: return
        if (choice != null) {
            if (mode != GameEmojiSettings.MODE_LONG_PRESS || choice.game != gameType ||
                choice.talker != param.args.getOrNull(0)
            ) {
                param.result = null
                return
            }
            if (!applyResult(emojiInfo, gameType, choice.value)) {
                logger("应用长按选择的游戏表情结果失败", null)
                param.result = null
                return
            }
        } else if (mode == GameEmojiSettings.MODE_TAP) {
            val pending = PendingSend(method, param.thisObject, param.args.copyOf(), gameType)
            if (showChoice(gameType, { replay(pending, null) }) { replay(pending, it) }) {
                param.result = null
                return
            }
        } else if (mode == GameEmojiSettings.MODE_FIXED) {
            if (!applyResult(emojiInfo, gameType, configuredResult(gameType))) {
                logger("改写游戏表情结果失败", null)
            }
        }
        sendingEmoji.set(emojiInfo)
        param.setObjectExtra("sending_emoji", emojiInfo)
    }

    private fun showChoice(
        gameType: GameType,
        onUnavailable: () -> Unit = {},
        onChoice: (GameResult) -> Unit
    ): Boolean {
        val activity = WeChatApis.currentActivity()?.currentActivity()
            ?.takeUnless { it.isFinishing || it.isDestroyed }
            ?: return false
        if (!dialogShowing.compareAndSet(false, true)) return true
        val posted = mainHandler.post {
            if (destroyed) return@post
            if (activity.isFinishing || activity.isDestroyed || WeChatApis.currentActivity()?.currentActivity() !== activity) {
                dialogShowing.set(false)
                onUnavailable()
                return@post
            }
            val choices = resultsFor(gameType)
            val chosen = AtomicBoolean(false)
            val handle = runCatching {
                VoiceForwardMiuixDialog.showChoices(
                    activity = activity,
                    title = if (gameType == GameType.DICE) "选择骰子点数" else "选择猜拳结果",
                    summary = "",
                    choices = choices.map { it.label to "" },
                    onSelected = { index ->
                        val result = choices.getOrNull(index)
                        if (!destroyed && result != null && !activity.isFinishing && !activity.isDestroyed &&
                            WeChatApis.currentActivity()?.currentActivity() === activity &&
                            chosen.compareAndSet(false, true)
                        ) onChoice(result)
                    },
                    onDismiss = {
                        dialog = null
                        dialogActivity = null
                        dialogShowing.set(false)
                    }
                )
            }.onFailure { logger("显示游戏表情选择框失败", it) }.getOrNull()
            if (handle == null || !handle.isShowing()) {
                dialogShowing.set(false)
                if (!destroyed && chosen.compareAndSet(false, true)) onUnavailable()
            } else {
                dialogActivity = activity
                dialog = handle
                if (destroyed) handle.close()
            }
        }
        if (!posted) dialogShowing.set(false)
        return posted
    }

    // 分流回退与弹窗重放都可能再次进入发送 Hook，只跳过同一次发送的对象。
    private inline fun <T> withSendingEmoji(emojiInfo: Any, send: () -> T): T {
        val previous = sendingEmoji.get()
        sendingEmoji.set(emojiInfo)
        return try {
            send()
        } finally {
            if (previous == null) sendingEmoji.remove() else sendingEmoji.set(previous)
        }
    }

    private fun replay(pending: PendingSend, selected: GameResult?) {
        val emojiInfo = pending.args.getOrNull(1) ?: return
        if (selected != null && !applyResult(emojiInfo, pending.gameType, selected.value)) {
            logger("应用所选游戏表情结果失败", null)
            return
        }
        try {
            withSendingEmoji(emojiInfo) {
                KavaReflector.invokeOrThrow(pending.method, pending.receiver, *pending.args)
            }
        } catch (e: Throwable) {
            logger("重新发送游戏表情失败", e)
        }
    }

    private fun configuredResult(gameType: GameType): Int {
        return if (gameType == GameType.DICE) {
            GameEmojiSettings.diceResult(context.hostContext())
        } else {
            GameEmojiSettings.rpsResult(context.hostContext())
        }
    }

    private fun detectGameType(emojiInfo: Any): GameType? {
        val name = readString(emojiInfo, FIELD_NAME).lowercase()
        val content = readString(emojiInfo, FIELD_CONTENT).trimStart()
        val md5 = readString(emojiInfo, FIELD_MD5)
        return when {
            md5 in DICE_MD5 || name in DICE_NAMES -> GameType.DICE
            md5 in RPS_MD5 || name in RPS_NAMES -> GameType.RPS
            !content.startsWith("<gameext ") -> null
            content.contains("type=\"2\"") -> GameType.DICE
            content.contains("type=\"1\"") -> GameType.RPS
            else -> null
        }
    }

    private fun applyResult(emojiInfo: Any, gameType: GameType, value: Int): Boolean {
        val result = resultsFor(gameType).firstOrNull { it.value == value } ?: return false
        val contentValue = if (gameType == GameType.DICE) value + 3 else value
        val values = mapOf<String, Any?>(
            FIELD_MD5 to result.md5,
            FIELD_SIZE to resultSizes.getValue(result.md5),
            FIELD_CONTENT to "<gameext type=\"${gameType.protocolType}\" content=\"$contentValue\" ></gameext>",
            FIELD_NAME to result.fileName,
            FIELD_SVR_ID to "",
            FIELD_CATALOG to gameType.catalog,
            FIELD_RESERVED_3 to 0,
            FIELD_RESERVED_4 to 0,
            FIELD_GROUP_ID to gameType.catalog.toString(),
            FIELD_SOURCE to 0,
            FIELD_DESIGNER_ID to null,
            FIELD_THUMB_URL to null
        )
        var success = true
        values.forEach { (name, fieldValue) ->
            success = KavaReflector.writeField(emojiFields[name], emojiInfo, fieldValue) && success
        }
        return success
    }

    private fun readString(emojiInfo: Any, name: String): String {
        return KavaReflector.readField(emojiFields[name], emojiInfo) as? String ?: ""
    }

    private fun resourceSize(result: GameResult): Int {
        val host = context.hostContext()
        return runCatching {
            val resources = host.resources
            val id = resources.getIdentifier(result.fileName.substringBefore('.'), "drawable", host.packageName)
            if (id == 0) return result.size
            resources.openRawResource(id).use { it.available() }
        }.getOrNull()?.takeIf { it > 0 } ?: result.size
    }

    private fun resolveEmojiFields(emojiClass: Class<*>): Map<String, Field>? {
        val fields = LinkedHashMap<String, Field>()
        REQUIRED_FIELDS.forEach { name ->
            val field = KavaReflector.findFieldRecursive(emojiClass, name) ?: run {
                logger("EmojiInfo 缺少字段: $name", null)
                return null
            }
            fields[name] = field
        }
        return fields
    }

    private fun isEmojiSendMethod(method: Method): Boolean {
        val types = method.parameterTypes
        return method.returnType == java.lang.Void.TYPE &&
            types.size >= 4 &&
            types[0] == String::class.java &&
            types[1].name == "com.tencent.mm.storage.emotion.EmojiInfo"
    }

    private fun resultsFor(gameType: GameType): List<GameResult> {
        return if (gameType == GameType.DICE) DICE_RESULTS else RPS_RESULTS
    }

    private data class PanelChoice(val talker: String, val game: GameType, val value: Int)

    private data class PendingSend(
        val method: Method,
        val receiver: Any?,
        val args: Array<Any?>,
        val gameType: GameType
    )

    private enum class GameType(val protocolType: Int, val catalog: Int) {
        RPS(1, 49),
        DICE(2, 50)
    }

    private data class GameResult(
        val value: Int,
        val label: String,
        val md5: String,
        val size: Int,
        val fileName: String
    )

    companion object {
        private const val FIELD_MD5 = "field_md5"
        private const val FIELD_SVR_ID = "field_svrid"
        private const val FIELD_CATALOG = "field_catalog"
        private const val FIELD_SIZE = "field_size"
        private const val FIELD_NAME = "field_name"
        private const val FIELD_CONTENT = "field_content"
        private const val FIELD_RESERVED_3 = "field_reserved3"
        private const val FIELD_RESERVED_4 = "field_reserved4"
        private const val FIELD_GROUP_ID = "field_groupId"
        private const val FIELD_SOURCE = "field_source"
        private const val FIELD_DESIGNER_ID = "field_designerID"
        private const val FIELD_THUMB_URL = "field_thumbUrl"

        private val REQUIRED_FIELDS = listOf(
            FIELD_MD5,
            FIELD_SVR_ID,
            FIELD_CATALOG,
            FIELD_SIZE,
            FIELD_NAME,
            FIELD_CONTENT,
            FIELD_RESERVED_3,
            FIELD_RESERVED_4,
            FIELD_GROUP_ID,
            FIELD_SOURCE,
            FIELD_DESIGNER_ID,
            FIELD_THUMB_URL
        )

        private val RPS_RESULTS = listOf(
            GameResult(1, "剪刀", "514914788fc461e7205bf0b6ba496c49", 2782, "jsb_j.png"),
            GameResult(2, "石头", "f790e342a02e0f99d34b316547f9aeab", 2278, "jsb_s.png"),
            GameResult(3, "布", "091577322c40c05aa3dd701da29d6423", 3612, "jsb_b.png")
        )
        private val DICE_RESULTS = listOf(
            GameResult(1, "1 点", "da1c289d4e363f3ce1ff36538903b92f", 2342, "dice_1.png"),
            GameResult(2, "2 点", "9e3f303561566dc9342a3ea41e6552a6", 2278, "dice_2.png"),
            GameResult(3, "3 点", "dbcc51db2765c1d0106290bae6326fc4", 2404, "dice_3.png"),
            GameResult(4, "4 点", "9a21c57defc4974ab5b7c842e3232671", 2422, "dice_4.png"),
            GameResult(5, "5 点", "3a8e16d650f7e66ba5516b2780512830", 2538, "dice_5.png"),
            GameResult(6, "6 点", "5ba8e9694b853df10b9f2a77b312cc09", 2536, "dice_6.png")
        )
        private val RPS_MD5 = RPS_RESULTS.mapTo(HashSet()) { it.md5 }
        private val DICE_MD5 = DICE_RESULTS.mapTo(HashSet()) { it.md5 }
        private val RPS_NAMES = RPS_RESULTS.mapTo(hashSetOf("jsb", "jsb.png")) { it.fileName }
        private val DICE_NAMES = DICE_RESULTS.mapTo(hashSetOf("dice", "dice.png")) { it.fileName }
    }
}
