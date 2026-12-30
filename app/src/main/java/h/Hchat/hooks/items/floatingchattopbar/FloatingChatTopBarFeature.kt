package h.Hchat.hooks.items.floatingchattopbar

import android.app.Activity
import android.app.Application
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.Johnny.wcx.loader.compat.XC_MethodHook
import h.Hchat.event.Events
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.utils.KavaReflector
import java.util.Collections
import java.util.WeakHashMap

/**
 * Standalone beautification feature that converts WeChat's chat top bar
 * (`ActionBarContainer` + `Toolbar`) into Telegram-style rounded translucent Liquid Glass
 * floating capsules over the extended `ChattingContent`.
 *
 * Scoped to real chat screens via `ChatFooter` lifecycle + conversation hooks (`onAttachedToWindow`,
 * `setUserName`), lightweight `ActivityLifecycleCallbacks`, and live DecorView scanning without
 * ever hooking `android.view.View`.
 */
class FloatingChatTopBarFeature : BaseFeature() {
    private var runtime: FloatingChatTopBarRuntime? = null

    override fun featureId(): String = ID

    override fun name(): String = "悬浮聊天顶栏"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(FloatingChatTopBarSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val currentRuntime = FloatingChatTopBarRuntime(context, ::logError)
        runtime = currentRuntime
        currentRuntime.install()
        subscribe(Events.DexReady::class.java) {
            currentRuntime.install()
            currentRuntime.scanLiveFooters()
        }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        runtime?.destroy()
        runtime = null
    }

    companion object {
        const val ID = FloatingChatTopBarSettings.FEATURE_ID
    }
}

private class FloatingChatTopBarRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private val appContext = context.hostContext().applicationContext ?: context.hostContext()
    private val application = appContext as? Application
    private val prefs = FloatingChatTopBarSettings.preferences(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val attachedFooters = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val controllers = Collections.synchronizedMap(WeakHashMap<View, FloatingChatTopBarController>())
    private val hooks = ArrayList<XC_MethodHook.Unhook>()

    @Volatile
    private var active = true

    @Volatile
    private var installed = false

    @Volatile
    private var chatFooterClassRef: Class<*>? = null

    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (!active || !installed) return
            mainHandler.post {
                if (!active || activity.isFinishing || activity.isDestroyed) return@post
                val config = FloatingChatTopBarSettings.read(prefs)
                if (!config.enabled) return@post
                val cls = chatFooterClassRef ?: return@post
                val decor = activity.window?.decorView
                val hasTrackedInWindow = decor != null && synchronized(attachedFooters) {
                    attachedFooters.keys.any {
                        cls.isInstance(it) && it.isAttachedToWindow && it.rootView === decor
                    }
                }
                if (!hasTrackedInWindow) {
                    discoverLiveFootersInActivity(activity, cls)
                }
                val liveFooters = synchronized(attachedFooters) {
                    attachedFooters.keys.filter {
                        cls.isInstance(it) && it.isAttachedToWindow && it.windowVisibility == View.VISIBLE
                    }
                }
                liveFooters.forEach { footer ->
                    val existing = synchronized(controllers) { controllers[footer] }
                    if (existing != null) {
                        existing.notifyWindowResumed()
                    } else {
                        ensureControllerAndApply(footer, config)
                    }
                }
            }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!active) return@OnSharedPreferenceChangeListener
        if (!FloatingChatTopBarSettings.isLayoutPreferenceKey(key)) return@OnSharedPreferenceChangeListener
        mainHandler.post {
            if (!active) return@post
            val config = FloatingChatTopBarSettings.read(prefs)
            if (!config.enabled) {
                val snapshot = synchronized(controllers) {
                    controllers.values.toList().also { controllers.clear() }
                }
                snapshot.forEach(FloatingChatTopBarController::destroy)
                return@post
            }
            discoverLiveFootersOnMain()
            val cls = chatFooterClassRef
            val liveFooters = synchronized(attachedFooters) {
                attachedFooters.keys.filter {
                    (cls == null || cls.isInstance(it)) && it.isAttachedToWindow
                }
            }
            liveFooters.forEach { footer ->
                ensureControllerAndApply(footer, config)
            }
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        application?.registerActivityLifecycleCallbacks(activityCallbacks)
    }

    @Synchronized
    fun install(): Boolean {
        if (!active) return false
        if (installed) {
            scanLiveFooters()
            return true
        }

        val chatFooterClass = KavaReflector.loadClass(CHAT_FOOTER_CLASS, context.hostClassLoader())
            ?: return false
        chatFooterClassRef = chatFooterClass

        val attachMethod = KavaReflector.findMethodRecursive(chatFooterClass, "onAttachedToWindow")
            ?.takeIf {
                !it.declaringClass.name.startsWith("android.") &&
                    it.returnType == Void.TYPE &&
                    it.parameterTypes.isEmpty()
            }
        val detachMethod = KavaReflector.findMethodRecursive(chatFooterClass, "onDetachedFromWindow")
            ?.takeIf {
                !it.declaringClass.name.startsWith("android.") &&
                    it.returnType == Void.TYPE &&
                    it.parameterTypes.isEmpty()
            }
        val setUserNameMethod = KavaReflector.findMethodRecursive(
            chatFooterClass,
            "setUserName",
            String::class.java
        )?.takeIf { !it.declaringClass.name.startsWith("android.") }
        if (attachMethod == null) {
            logger("悬浮聊天顶栏未找到 ChatFooter.onAttachedToWindow", null)
            return false
        }

        val installedHooks = ArrayList<XC_MethodHook.Unhook>(3)
        try {
            installedHooks.add(
                HookRegistry.get().hook(attachMethod, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val footer = param.thisObject as? View ?: return
                        if (!chatFooterClass.isInstance(footer)) return
                        onFooterObserved(footer, conversationChanged = false)
                    }
                })
            )
            if (detachMethod != null) {
                installedHooks.add(
                    HookRegistry.get().hook(detachMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val footer = param.thisObject as? View ?: return
                            if (!chatFooterClass.isInstance(footer)) return
                            onFooterDetached(footer)
                        }
                    })
                )
            }
            if (setUserNameMethod != null) {
                installedHooks.add(
                    HookRegistry.get().hook(setUserNameMethod, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val footer = param.thisObject as? View ?: return
                            if (!chatFooterClass.isInstance(footer)) return
                            onFooterObserved(footer, conversationChanged = true)
                        }
                    })
                )
            }
            hooks.addAll(installedHooks)
            installed = true
            scanLiveFooters()
            return true
        } catch (error: Throwable) {
            installedHooks.forEach { HookRegistry.get().unhook(it) }
            logger("悬浮聊天顶栏 Hook 安装失败", error)
            return false
        }
    }

    fun scanLiveFooters() {
        if (!active) return
        mainHandler.post {
            if (!active) return@post
            discoverLiveFootersOnMain()
            val config = FloatingChatTopBarSettings.read(prefs)
            if (!config.enabled) return@post
            val cls = chatFooterClassRef
            val liveFooters = synchronized(attachedFooters) {
                attachedFooters.keys.filter {
                    (cls == null || cls.isInstance(it)) && it.isAttachedToWindow
                }
            }
            liveFooters.forEach { footer ->
                ensureControllerAndApply(footer, config)
            }
        }
    }

    fun destroy() {
        active = false
        application?.unregisterActivityLifecycleCallbacks(activityCallbacks)
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        synchronized(this) {
            hooks.forEach { HookRegistry.get().unhook(it) }
            hooks.clear()
            installed = false
        }
        synchronized(attachedFooters) { attachedFooters.clear() }
        mainHandler.post {
            val snapshot = synchronized(controllers) {
                controllers.values.toList().also { controllers.clear() }
            }
            snapshot.forEach(FloatingChatTopBarController::destroy)
        }
    }

    private fun discoverLiveFootersOnMain() {
        val cls = chatFooterClassRef
            ?: KavaReflector.loadClass(CHAT_FOOTER_CLASS, context.hostClassLoader())
                ?.also { chatFooterClassRef = it }
            ?: return
        val activity = WeChatApis.currentActivity()?.currentActivity() ?: return
        discoverLiveFootersInActivity(activity, cls)
    }

    private fun discoverLiveFootersInActivity(activity: Activity, cls: Class<*>) {
        if (activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window?.decorView ?: return
        fun walk(view: View) {
            if (cls.isInstance(view) && view.isAttachedToWindow) {
                synchronized(attachedFooters) { attachedFooters[view] = true }
                return
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))
                }
            }
        }
        walk(decor)
    }

    private fun onFooterObserved(footer: View, conversationChanged: Boolean) {
        if (!active) return
        synchronized(attachedFooters) { attachedFooters[footer] = true }
        val runOnMain = {
            if (active && footer.isAttachedToWindow) {
                val config = FloatingChatTopBarSettings.read(prefs)
                if (config.enabled) {
                    val controller = ensureControllerAndApply(footer, config)
                    if (conversationChanged) {
                        controller.notifyConversationChanged()
                    }
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runOnMain()
        } else {
            mainHandler.post(runOnMain)
        }
    }

    private fun ensureControllerAndApply(
        footer: View,
        config: FloatingChatTopBarConfig
    ): FloatingChatTopBarController {
        val controller = synchronized(controllers) {
            controllers.getOrPut(footer) { FloatingChatTopBarController(footer, config) }
        }
        controller.updateConfig(config)
        return controller
    }

    private fun onFooterDetached(footer: View) {
        synchronized(attachedFooters) { attachedFooters.remove(footer) }
        val controller = synchronized(controllers) { controllers.remove(footer) }
        controller?.destroy()
    }

    companion object {
        private const val CHAT_FOOTER_CLASS = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
    }
}
