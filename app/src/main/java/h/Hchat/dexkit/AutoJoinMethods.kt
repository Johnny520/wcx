package h.Hchat.dexkit

import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.utils.KavaReflector
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/** 私聊邀请链接的微信解析请求和队列监听。只在收到有效邀请时定位。 */
internal class AutoJoinMethods private constructor(
    val constructor: Constructor<*>,
    val fullUrl: Method,
    val register: Method,
    val unregister: Method
) {
    companion object {
        const val SCENE_TYPE = 233
        private const val CACHE = "invite_url.v1"

        fun resolve(context: FeatureContext): AutoJoinMethods {
            val host = context.hostContext()
            val loader = context.hostClassLoader()
            val key = DexMethodCache.runtimeKey(host, loader)
            val prefs = DexMethodCache.prefs(host, "Hchat_group_invite_cache")
            from(DexMethodCache.loadList(prefs, key, loader, CACHE))?.let { return it }
            DexMethodCache.clear(prefs, key, CACHE)
            var found: AutoJoinMethods? = null
            DexInstallScheduler.runDexKitTask { found = discover(context) }
            val methods = checkNotNull(found) { "微信邀请链接解析入口未就绪" }
            DexMethodCache.saveList(prefs, key, CACHE, listOf(methods.fullUrl, methods.register, methods.unregister))
            return methods
        }

        private fun discover(context: FeatureContext): AutoJoinMethods? {
            val bridge = context.dexKitBridge()
            val end = bridge.findMethod(FindMethod().apply {
                searchPackages("com.tencent.mm.modelsimple")
                matcher(MethodMatcher().apply {
                    name("onGYNetEnd")
                    usingEqStrings("CgiSpeedOutSideStructCgiNo", "CgiSpeedOutSideStructRet")
                    usingNumbers(SCENE_TYPE)
                })
            }).singleOrNull { it.paramCount == 6 } ?: return null
            val calls = end.invokes
            val fullUrl = calls.singleOrNull {
                it.declaredClassName == end.declaredClassName && it.paramCount == 0 &&
                    it.returnTypeName == "java.lang.String"
            } ?: return null
            val listener = calls.singleOrNull { it.methodName == "onSceneEnd" && it.paramCount == 4 }
                ?.declaredClassName ?: return null

            // WebViewStubService 同时读取请求、结果地址，并注销同一队列的监听。
            val result = bridge.findMethod(FindMethod().apply {
                matcher(MethodMatcher().apply {
                    declaredClass("com.tencent.mm.plugin.webview.stub.WebViewStubService")
                    name("onSceneEnd")
                    usingEqStrings("geta8key_result_full_url", "geta8key_result_req_url")
                })
            }).singleOrNull() ?: return null
            val resultCalls = result.invokes
            if (resultCalls.none { it.descriptor == fullUrl.descriptor }) return null
            val listenerParams = listOf("int", listener)
            val remove = resultCalls.singleOrNull { it.paramTypeNames == listenerParams } ?: return null
            val candidates = remove.declaredClass?.methods.orEmpty().filter {
                it.paramTypeNames == listenerParams && it.returnTypeName == "void"
            }
            // 同签名还存在生命周期观察者入口，按实际的监听集合操作区分。
            val add = candidates.singleOrNull { method ->
                method.invokes.any { it.descriptor == "Ljava/util/Set;->add(Ljava/lang/Object;)Z" }
            } ?: return null
            if (remove.invokes.none { it.descriptor == "Ljava/util/Set;->remove(Ljava/lang/Object;)Z" }) return null
            return from(listOf(fullUrl, add, remove).map { it.getMethodInstance(context.hostClassLoader()) })
        }

        private fun from(methods: List<Method>): AutoJoinMethods? {
            if (methods.size != 3 || methods.any { KavaReflector.isStatic(it) || KavaReflector.isAbstract(it) }) return null
            val (url, add, remove) = methods
            val params = add.parameterTypes
            if (url.parameterCount != 0 || url.returnType != String::class.java ||
                add == remove || add.declaringClass != remove.declaringClass ||
                add.returnType != Void.TYPE || remove.returnType != Void.TYPE ||
                params.size != 2 || params[0] != Integer.TYPE || !params[1].isInterface ||
                !params.contentEquals(remove.parameterTypes)
            ) return null
            val base = url.declaringClass.superclass ?: return null
            val callback = KavaReflector.findMethod(params[1], "onSceneEnd",
                Integer.TYPE, Integer.TYPE, String::class.java, base) ?: return null
            if (callback.returnType != Void.TYPE) return null
            val constructor = KavaReflector.findConstructor(url.declaringClass, String::class.java,
                String::class.java, Integer.TYPE, Integer.TYPE, Integer.TYPE, ByteArray::class.java) ?: return null
            return AutoJoinMethods(constructor, url, add, remove)
        }
    }
}
