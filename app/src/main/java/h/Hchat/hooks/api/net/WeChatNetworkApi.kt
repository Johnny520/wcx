package h.Hchat.hooks.api.net

import h.Hchat.dexkit.DexFinder
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.reflect.Method

/**
 * 微信网络请求 API。
 *
 * 只负责对外暴露网络队列状态和请求发送能力，具体 hook 逻辑在
 * [WeChatNetworkDispatcher] 中维护。
 */
class WeChatNetworkApi(
    private val dispatcher: WeChatNetworkDispatcher?,
    private val logger: Logger?
) {
    fun interface Logger {
        fun log(message: String)
    }

    val isAvailable: Boolean
        get() = dispatcher != null

    fun installNetworkHook(dexFinder: DexFinder?): Boolean {
        if (dispatcher == null || dexFinder == null) return false
        val hasTarget = dexFinder.netQueueClass != null || dexFinder.netQueueCandidateClasses.isNotEmpty()
        if (!hasTarget) return false
        dispatcher.hookNetworkQueue(
            dexFinder.netQueueClass,
            dexFinder.netQueueCandidateClasses,
            dexFinder.mmKernelClass
        )
        return true
    }

    fun releaseHooks() {
        dispatcher?.releaseHooks()
    }

    fun sendRequest(request: Any?): Boolean {
        if (dispatcher == null) {
            log("发送请求失败: dispatcher为空")
            return false
        }
        return dispatcher.send(request)
    }

    // 同一类型的请求可并发。只接受本次实例的回调，超时或取消时从原队列注销。
    internal suspend fun sendAndAwait(
        request: Any, type: Int, register: Method, unregister: Method, timeoutMillis: Long
    ): Boolean {
        val queue = dispatcher?.currentQueue() ?: return false
        if (!register.declaringClass.isInstance(queue)) return false
        val result = CompletableDeferred<Boolean>()
        val listener = KavaReflector.newProxy(register.parameterTypes[1]) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "HchatSceneListener($type)"
                "onSceneEnd" -> {
                    if (args != null && args.size == 4 && args[3] === request) {
                        result.complete(args[0] == 0 && args[1] == 0)
                    }
                    null
                }
                else -> null
            }
        }
        try {
            KavaReflector.invokeOrThrow(register, queue, type, listener)
            currentCoroutineContext().ensureActive()
            if (!dispatcher.send(request, queue)) return false
            return withTimeoutOrNull(timeoutMillis) { result.await() } == true &&
                dispatcher.currentQueue() === queue
        } finally {
            result.cancel()
            try {
                KavaReflector.invokeOrThrow(unregister, queue, type, listener)
            } catch (error: Throwable) {
                HLog.e("[Hchat:Network] 注销请求监听失败 type=$type target=$unregister", error)
            }
        }
    }

    fun isReady(): Boolean = dispatcher != null && dispatcher.isReady

    fun hasDispatcherInstance(): Boolean = dispatcher != null && dispatcher.hasDispatcherInstance()

    fun hasDispatcherMethod(): Boolean = dispatcher != null && dispatcher.hasDispatcherMethod()

    private fun log(message: String) {
        logger?.log("[WeChatNetworkApi] $message")
    }
}
