package h.Hchat.hooks.items.tablet

import h.Hchat.dexkit.DexKitQueryBridge

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import com.Johnny.wcx.loader.compat.XC_MethodHook
import com.Johnny.wcx.loader.compat.XposedBridge
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.hooks.api.runtime.WeChatVersionApi
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.wrap.DexMethod
import java.lang.reflect.Method
import java.util.HashSet

class WeChatTabletFeature : BaseFeature() {
    override fun featureId(): String = ID

    override fun name(): String = "平板模式"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(WeChatTabletSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (!isEnabled(context.hostContext())) return
        install(context.hostContext(), context.hostClassLoader(), DexKitQueryBridge.from(context.dexKitBridge()))
    }

    companion object {
        const val ID = "wechat_tablet"
        private const val TAG = "[Hchat:Tablet]"
        private const val CHAT_VOICE_STACK = "com.tencent.mm.pluginsdk.ui.chat"
        private const val CACHE_PREFS = "Hchat_wechat_tablet_cache"
        private const val CACHE_KEY = "cache_key"
        private const val CACHE_PAD_METHOD = "pad_method"
        private const val CACHE_PAD_ENTRY_METHOD = "pad_entry_method"
        private const val CACHE_LOGIN_BUTTON_METHOD = "login_button_method"
        private const val CACHE_LOGIN_BUTTON_PAD_METHOD = "login_button_method_aspad"
        private const val PAD_MARKER_NEW = "inTabletEnv, no tablet condition matched, return false"
        private const val PAD_MARKER_LEGACY = "Lenovo TB-9707F"
        private const val ID_LOGIN_AS_OTHER_DEVICE = "loginAsOtherDeviceBtn"
        private val padHookedLoaders = HashSet<String>()
        private val loginButtonHookedLoaders = HashSet<String>()

        @JvmStatic
        fun isEnabled(context: Context?): Boolean {
            if (context == null) return false
            val sp = HchatStorage.preferences(context, WeChatTabletSettings.PREFS_NAME)
            return sp.getBoolean(WeChatTabletSettings.KEY_ENABLE, WeChatTabletSettings.DEFAULT_ENABLE)
        }

        @JvmStatic
        fun install(context: Context?, classLoader: ClassLoader?, dexKit: h.Hchat.dexkit.DexKitQueryBridge?) {
            if (context == null || classLoader == null || dexKit == null) return
            if (!isEnabled(context)) return
            val cache = HchatStorage.preferences(context, CACHE_PREFS)
            val runtimeKey = cacheKey(context, classLoader)
            val padAlreadyHooked = isPadHooked(classLoader)
            val padMethods = if (padAlreadyHooked) emptyList() else {
                findPadMethods(context, cache, runtimeKey, dexKit, classLoader)
            }
            if (!padAlreadyHooked && padMethods.isEmpty()) {
                HLog.e("$TAG 安装失败: 未定位平板检测方法")
                return
            }
            padMethods.forEach { hookPadCheck(it, classLoader) }
            if (!isLoginButtonHooked(classLoader)) {
                findLoginButtonMethods(context, cache, runtimeKey, dexKit, classLoader)
                    .forEach { method ->
                        hookLoginButton(method, classLoader)
                        saveCachedDescriptor(cache, runtimeKey, CACHE_LOGIN_BUTTON_METHOD, method)
                    }
            }
        }

        @JvmStatic
        fun installCached(context: Context?, classLoader: ClassLoader?): Boolean {
            if (context == null || classLoader == null) return false
            if (!isEnabled(context)) return false
            val cache = HchatStorage.preferences(context, CACHE_PREFS)
            val runtimeKey = cacheKey(context, classLoader)
            var padReady = isPadHooked(classLoader)
            if (!padReady) {
                val padMethods = loadCachedMethods(cache, runtimeKey, classLoader, CACHE_PAD_METHOD, CACHE_PAD_ENTRY_METHOD)
                if (padMethods.isEmpty()) return false
                padMethods.forEach { method ->
                    hookPadCheck(method, classLoader)
                    val cacheName = if (method.parameterTypes.isEmpty()) CACHE_PAD_ENTRY_METHOD else CACHE_PAD_METHOD
                    saveCachedDescriptor(cache, runtimeKey, cacheName, method)
                }
                padReady = isPadHooked(classLoader)
            }
            if (!isLoginButtonHooked(classLoader)) {
                loadCachedMethods(cache, runtimeKey, classLoader, CACHE_LOGIN_BUTTON_PAD_METHOD, CACHE_LOGIN_BUTTON_METHOD)
                    .forEach { method ->
                        hookLoginButton(method, classLoader)
                        saveCachedDescriptor(cache, runtimeKey, CACHE_LOGIN_BUTTON_METHOD, method)
                    }
            }
            return padReady
        }

        /** 只改返回 boolean 的方法；聊天页语音布局调用栈保持原判断。 */
        private fun hookPadCheck(method: Method, fallbackClassLoader: ClassLoader) {
            val key = hookKey(method, fallbackClassLoader)
            synchronized(WeChatTabletFeature::class.java) {
                if (padHookedLoaders.contains(key)) return
                HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val type = method.returnType
                        if (type != Boolean::class.javaPrimitiveType && type != java.lang.Boolean::class.java) return
                        if (Throwable().stackTrace.any { it.className.startsWith(CHAT_VOICE_STACK) }) return
                        param.result = true
                    }
                })
                padHookedLoaders.add(key)
            }
        }

        /** 8.0.80+ 首参是根 View，不是 Button；按资源名找按钮再显示。 */
        private fun hookLoginButton(method: Method, fallbackClassLoader: ClassLoader) {
            val key = hookKey(method, fallbackClassLoader)
            synchronized(WeChatTabletFeature::class.java) {
                if (loginButtonHookedLoaders.contains(key)) return
                HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val root = param.args?.firstOrNull() as? View ?: return
                        val res = runCatching { root.context.resources }.getOrNull() ?: return
                        val id = runCatching {
                            res.getIdentifier(ID_LOGIN_AS_OTHER_DEVICE, "id", root.context.packageName)
                        }.getOrDefault(0)
                        val target = if (id != 0) runCatching { root.findViewById<View>(id) }.getOrNull() else root
                        if (target != null && target.visibility != View.VISIBLE) target.visibility = View.VISIBLE
                    }
                })
                loginButtonHookedLoaders.add(key)
            }
        }

        private fun findPadMethods(
            context: Context,
            cache: SharedPreferences,
            runtimeKey: String,
            dexKit: h.Hchat.dexkit.DexKitQueryBridge,
            classLoader: ClassLoader
        ): List<Method> {
            val cached = loadCachedMethods(cache, runtimeKey, classLoader, CACHE_PAD_METHOD, CACHE_PAD_ENTRY_METHOD)
            if (cached.isNotEmpty()) return cached
            val result = runCatching {
                val check = listOf(PAD_MARKER_NEW, PAD_MARKER_LEGACY).firstNotNullOfOrNull { marker ->
                    dexKit.findMethod(FindMethod().apply {
                        matcher(MethodMatcher().apply {
                            paramCount(1)
                            returnType(Boolean::class.javaPrimitiveType!!)
                            usingStrings(marker)
                        })
                    }).singleOrNull()
                } ?: return@runCatching emptyList()
                val entry = check.callers.singleOrNull {
                    it.className == check.className && it.paramCount == 0 && it.returnTypeName == "boolean"
                }
                listOfNotNull(
                    check.getMethodInstance(classLoader),
                    entry?.getMethodInstance(classLoader)
                )
            }.getOrElse {
                HLog.e("$TAG 定位平板检测方法失败", it)
                emptyList()
            }
            if (result.isNotEmpty()) {
                result.forEach { method ->
                    val cacheName = if (method.parameterTypes.isEmpty()) CACHE_PAD_ENTRY_METHOD else CACHE_PAD_METHOD
                    saveCachedDescriptor(cache, runtimeKey, cacheName, method)
                }
            } else {
                HLog.e("$TAG 未命中平板检测方法 pkg=${context.packageName}")
            }
            return result
        }

        private fun findLoginButtonMethods(
            context: Context,
            cache: SharedPreferences,
            runtimeKey: String,
            dexKit: h.Hchat.dexkit.DexKitQueryBridge,
            classLoader: ClassLoader
        ): List<Method> {
            val cached = loadCachedMethods(cache, runtimeKey, classLoader, CACHE_LOGIN_BUTTON_PAD_METHOD, CACHE_LOGIN_BUTTON_METHOD)
            if (cached.isNotEmpty()) return cached
            val result = runCatching {
                val candidates = dexKit.findMethod(FindMethod().apply {
                    matcher(MethodMatcher().apply {
                        returnType(Void.TYPE)
                        usingStrings(ID_LOGIN_AS_OTHER_DEVICE)
                    })
                }).filter { it.paramTypeNames.firstOrNull() == View::class.java.name }
                val chosen = if (candidates.size <= 1) candidates
                else candidates.filter { "aspad" in it.usingStrings }
                chosen.mapNotNull { runCatching { it.getMethodInstance(classLoader) }.getOrNull() }
            }.getOrElse {
                HLog.e("$TAG 定位登录按钮方法失败", it)
                emptyList()
            }
            if (result.isEmpty()) HLog.e("$TAG 未命中登录按钮方法 pkg=${context.packageName}")
            return result
        }

        private fun loadCachedMethods(
            cache: SharedPreferences,
            runtimeKey: String,
            classLoader: ClassLoader,
            vararg cacheNames: String
        ): List<Method> = cacheNames.mapNotNull { loadCachedMethod(cache, runtimeKey, classLoader, it) }

        private fun isPadHooked(classLoader: ClassLoader): Boolean {
            return synchronized(WeChatTabletFeature::class.java) {
                padHookedLoaders.contains(loaderKey(classLoader))
            }
        }

        private fun isLoginButtonHooked(classLoader: ClassLoader): Boolean {
            return synchronized(WeChatTabletFeature::class.java) {
                loginButtonHookedLoaders.contains(loaderKey(classLoader))
            }
        }

        private fun hookKey(method: Method, fallbackClassLoader: ClassLoader): String {
            val loader = method.declaringClass.classLoader ?: fallbackClassLoader
            return loaderKey(loader)
        }

        private fun loaderKey(classLoader: ClassLoader): String {
            return "${System.identityHashCode(classLoader)}:${classLoader}"
        }

        private fun cacheKey(context: Context, classLoader: ClassLoader): String {
            val info = WeChatVersionApi.build(context, classLoader)
            return listOf(
                info.packageName,
                info.versionName,
                info.versionCode.toString(),
                info.clientVersion,
                info.tinkerId,
                info.patchId,
                info.sourceLastModified.toString()
            ).joinToString("|")
        }

        private fun loadCachedMethod(
            cache: SharedPreferences,
            runtimeKey: String,
            classLoader: ClassLoader,
            cacheName: String
        ): Method? {
            if (runtimeKey.isEmpty()) return null
            if (cache.getString(CACHE_KEY, "") != runtimeKey) return null
            val descriptor = cache.getString(cacheName, "")?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching { DexMethod(descriptor).getMethodInstance(classLoader) }.getOrNull()
        }

        private fun saveCachedMethod(
            cache: SharedPreferences,
            runtimeKey: String,
            cacheName: String,
            descriptor: String?
        ) {
            if (runtimeKey.isEmpty() || descriptor.isNullOrEmpty()) return
            runCatching {
                val editor = cache.edit()
                if (cache.getString(CACHE_KEY, "") != runtimeKey) {
                    editor.clear()
                }
                editor
                    .putString(CACHE_KEY, runtimeKey)
                    .putString(cacheName, descriptor)
                    .apply()
            }
        }

        private fun saveCachedDescriptor(
            cache: SharedPreferences,
            runtimeKey: String,
            cacheName: String,
            method: Method
        ) {
            val descriptor = method.toDexDescriptor()
            saveCachedMethod(cache, runtimeKey, cacheName, descriptor)
        }

        private fun Method.toDexDescriptor(): String {
            return buildString {
                append('L')
                append(declaringClass.name.replace('.', '/'))
                append(";->")
                append(name)
                append('(')
                parameterTypes.forEach { append(it.toDexType()) }
                append(')')
                append(returnType.toDexType())
            }
        }

        private fun Class<*>.toDexType(): String {
            if (isPrimitive) {
                return when (this) {
                    java.lang.Void.TYPE -> "V"
                    java.lang.Boolean.TYPE -> "Z"
                    java.lang.Byte.TYPE -> "B"
                    java.lang.Character.TYPE -> "C"
                    java.lang.Short.TYPE -> "S"
                    java.lang.Integer.TYPE -> "I"
                    java.lang.Long.TYPE -> "J"
                    java.lang.Float.TYPE -> "F"
                    java.lang.Double.TYPE -> "D"
                    else -> "V"
                }
            }
            if (isArray) return name.replace('.', '/')
            return "L${name.replace('.', '/')};"
        }
    }
}
