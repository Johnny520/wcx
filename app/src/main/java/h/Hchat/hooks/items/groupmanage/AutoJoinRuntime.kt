package h.Hchat.hooks.items.groupmanage

import h.Hchat.dexkit.AutoJoinMethods
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.message.WeChatMessageObserveApi
import h.Hchat.hooks.api.model.WeChatMessage
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okio.ByteString.Companion.encodeUtf8

internal object AutoJoinRuntime {
    private const val TAG = "[Hchat:AutoJoin]"
    private var context: FeatureContext? = null
    private var session: Session? = null

    @Synchronized
    fun install(context: FeatureContext) {
        if (this.context !== context) destroy()
        this.context = context
        onSettingChanged()
    }

    @Synchronized
    fun onSettingChanged() {
        val runtime = context ?: return
        val since = GroupManagementSettings.enabledSince(runtime.hostContext())
        val observe = WeChatApis.message().observe()
        if (session?.since == since && session?.observe === observe) return
        session?.close()
        session = null
        if (since <= 0L) return
        if (observe == null) {
            HLog.e("$TAG 消息观察入口未就绪")
            return
        }
        session = Session(runtime, since, observe)
        com.Johnny.wcx.utils.WeLogger.i(TAG, "已订阅群邀请监听，消息来源就绪=${observe.isAvailable}")
    }

    @Synchronized
    fun destroy() {
        session?.close()
        session = null
        context = null
    }

    private class Session(
        val runtime: FeatureContext,
        val since: Long,
        val observe: WeChatMessageObserveApi
    ) {
        private val scope = CoroutineScope(Dispatchers.IO)
        private data class Candidate(val message: WeChatMessage, val fromLiveAddMsg: Boolean)

        private val inbox = Channel<Candidate>(32)
        private val submitted = LinkedHashMap<String, Long>()
        private val subscription = observe.subscribe { event ->
            val message = event.message ?: return@subscribe
            if (event.outgoing || event.group || !message.isApp() || !message.isPrivateChat()) return@subscribe
            if (event.source != "message_db" && (event.source != "add_msg" || event.sender != message.talker)) {
                return@subscribe
            }
            if (AutoJoinInvitation.mayContainInvite(message.content)) {
                val offered = inbox.trySend(Candidate(message, event.source == "add_msg"))
                if (offered.isFailure && !offered.isClosed) HLog.e("$TAG 待处理邀请已满")
            }
        }

        init {
            scope.launch {
                for (candidate in inbox) {
                    try {
                        accept(candidate)
                    } catch (cancelled: CancellationException) {
                        currentCoroutineContext().ensureActive()
                    } catch (failure: Exception) {
                        // 网络和 XML 异常可能携带完整的邀请地址。
                        HLog.e("$TAG 处理邀请失败 微信=${WeChatApis.version()?.versionName()} " +
                            "异常=${failure.javaClass.simpleName}")
                    }
                }
            }
        }

        fun close() {
            subscription?.unsubscribe()
            scope.cancel()
            inbox.cancel()
        }

        private suspend fun current(message: WeChatMessage): Boolean {
            currentCoroutineContext().ensureActive()
            return message.selfWxId == currentGroupAccount() &&
                GroupManagementSettings.canAutoJoin(runtime.hostContext(), since, message.talker)
        }

        // PB 事件可早于入库。按原会话和服务端 ID 核对，提交前再检查一次撤回或切号。
        private suspend fun matchesStored(message: WeChatMessage, invite: AutoJoinInvitation, wait: Boolean): Boolean {
            val store = WeChatApis.message().store() ?: return false
            for (attempt in 0..(if (wait) 4 else 0)) {
                if (attempt > 0) delay(250L)
                if (!current(message)) return false
                val stored = store.getMessageBySvrId(message.talker, message.msgSvrId) ?: continue
                return stored.selfWxId == message.selfWxId && stored.talker == message.talker &&
                    stored.msgSvrId == message.msgSvrId &&
                    AutoJoinInvitation.parse(stored, since, System.currentTimeMillis())?.ticket == invite.ticket
            }
            return false
        }

        private suspend fun accept(candidate: Candidate) {
            val message = candidate.message
            val now = System.currentTimeMillis()
            val invite = AutoJoinInvitation.parse(message, since, now, candidate.fromLiveAddMsg) ?: return
            if (!GroupManagementSettings.canAutoJoin(runtime.hostContext(), since, message.talker)) return
            val account = message.selfWxId
            if (account != currentGroupAccount()) {
                com.Johnny.wcx.utils.WeLogger.i(TAG, "当前账号与邀请消息不匹配，已跳过邀请")
                return
            }
            val messageKey = "$account:msg:${message.msgSvrId}"
            val ticketKey = "$account:invite:${invite.ticket.encodeUtf8().sha256().hex()}"
            submitted.entries.removeAll { it.value < now }
            if (messageKey in submitted || ticketKey in submitted) return
            com.Johnny.wcx.utils.WeLogger.i(TAG, "收到群邀请，正在核对本地记录")
            if (!matchesStored(message, invite, wait = true)) {
                com.Johnny.wcx.utils.WeLogger.i(TAG, "本地记录未通过核对，已跳过邀请")
                return
            }
            val resolved = resolve(message, invite) ?: return
            val problem = invite.resolvedUrlProblem(resolved)
            if (problem != null) {
                HLog.e("$TAG 微信返回的确认地址校验失败：$problem")
                return
            }
            if (!matchesStored(message, invite, wait = false) || !current(message)) return
            // 串行消费。发出前记录，响应丢失时同一邀请也只提交一次。
            while (submitted.size >= 512) submitted.remove(submitted.keys.first())
            submitted[messageKey] = now + 330_000L
            submitted[ticketKey] = now + 330_000L
            AutoJoinConfirmation.submit(resolved)
        }

        private suspend fun resolve(message: WeChatMessage, invite: AutoJoinInvitation): String? {
            val network = WeChatApis.runtime().network()
            if (network == null) {
                HLog.e("$TAG 微信网络入口未就绪")
                return null
            }
            if (!network.isReady()) network.installNetworkHook(runtime.dexFinder())
            val methods = AutoJoinMethods.resolve(runtime)
            if (!current(message)) return null
            val sessionId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
            val scene = KavaReflector.newInstance(methods.constructor,
                invite.url, message.talker, 1, 0, sessionId, ByteArray(0))
            if (scene == null) {
                HLog.e("$TAG 创建链接解析请求失败 微信=${WeChatApis.version()?.versionName()} " +
                    "目标=${methods.constructor}")
                return null
            }
            if (!network.sendAndAwait(scene, AutoJoinMethods.SCENE_TYPE, methods.register, methods.unregister, 15_000L)) {
                HLog.e("$TAG 微信未确认邀请链接解析 微信=${WeChatApis.version()?.versionName()} " +
                    "目标=${methods.register}")
                return null
            }
            return KavaReflector.invokeOrThrow(methods.fullUrl, scene) as? String
        }
    }
}
