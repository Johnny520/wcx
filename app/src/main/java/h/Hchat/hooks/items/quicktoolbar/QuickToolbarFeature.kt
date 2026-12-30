package h.Hchat.hooks.items.quicktoolbar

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
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

/**
 * Adds a persistent Liquid Glass quick toolbar above WeChat's chat input box (`ChatFooter`),
 * dynamically mirroring the native "+" panel actions of the current conversation.
 */
class QuickToolbarFeature : BaseFeature() {
    private var runtime: QuickToolbarRuntime? = null

    override fun featureId(): String = ID

    override fun name(): String = "快捷工具栏"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(QuickToolbarSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val currentRuntime = QuickToolbarRuntime(context, ::logError)
        runtime = currentRuntime
        scheduleInstall(currentRuntime)
        subscribe(Events.DexReady::class.java) {
            scheduleInstall(currentRuntime)
        }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        runtime?.destroy()
        runtime = null
    }

    private fun scheduleInstall(target: QuickToolbarRuntime) {
        DexInstallScheduler.schedule(
            key = ID,
            label = name(),
            stage = DexInstallScheduler.Stage.BRIDGE
        ) {
            val ok = target.install()
            if (ok) target.scanLiveFooters()
            ok
        }
    }

    companion object {
        const val ID = QuickToolbarSettings.FEATURE_ID
    }
}

private class QuickToolbarRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private val appContext = context.hostContext().applicationContext ?: context.hostContext()
    private val application = appContext as? Application
    private val prefs = QuickToolbarSettings.preferences(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val attachedFooters = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val overlays = Collections.synchronizedMap(WeakHashMap<View, QuickToolbarOverlay>())
    private val appPanelToFooter = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<View>>())
    private val pendingRefreshes = Collections.synchronizedMap(WeakHashMap<View, MutableList<Runnable>>())
    private val iconRetryCount = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val hooks = ArrayList<XC_MethodHook.Unhook>()

    @Volatile
    private var active = true

    @Volatile
    private var installed = false

    @Volatile
    private var targets: QuickToolbarTargets? = null

    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (!active || !installed) return
            mainHandler.post {
                if (!active || activity.isFinishing || activity.isDestroyed) return@post
                val config = QuickToolbarSettings.read(prefs)
                if (!config.enabled) return@post
                if (synchronized(attachedFooters) { attachedFooters.isEmpty() }) {
                    discoverLiveFootersOnMain()
                }
                val resolved = targets ?: return@post
                val liveFooters = synchronized(attachedFooters) {
                    attachedFooters.keys.filter {
                        resolved.chatFooterClass.isInstance(it) &&
                            it.isAttachedToWindow &&
                            it.windowVisibility == View.VISIBLE
                    }
                }
                liveFooters.forEach { footer ->
                    val existing = synchronized(overlays) { overlays[footer] }
                    if (existing != null) {
                        existing.notifyWindowResumed()
                    } else {
                        refreshFooter(footer, retryIfMissingIcons = true)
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
        if (!QuickToolbarSettings.isLayoutPreferenceKey(key)) return@OnSharedPreferenceChangeListener
        val isEnableToggle = key == QuickToolbarSettings.KEY_ENABLE
        mainHandler.post {
            if (!active) return@post
            val config = QuickToolbarSettings.read(prefs)
            if (!config.enabled) {
                val snapshot = synchronized(overlays) {
                    overlays.values.toList().also { overlays.clear() }
                }
                snapshot.forEach(QuickToolbarOverlay::destroy)
                return@post
            }
            if (!isEnableToggle) {
                // Style/layout slider or toggle change: update mounted overlays in-place without
                // re-extracting WeChat's AppPanel icons on the main thread.
                val liveOverlays = synchronized(overlays) { overlays.values.toList() }
                liveOverlays.forEach { it.updateConfig(config) }
                return@post
            }
            // Newly enabled: only refresh a ChatFooter that is currently visible on screen
            // (after a brief delay so the Switch animation completes smoothly). Backgrounded
            // ChatFooters (e.g. LauncherUI behind Settings) will mount lazily in onActivityResumed.
            mainHandler.postDelayed({
                if (!active) return@postDelayed
                val latest = QuickToolbarSettings.read(prefs)
                if (!latest.enabled) return@postDelayed
                discoverLiveFootersOnMain()
                val resolved = targets ?: return@postDelayed
                val visibleFooters = synchronized(attachedFooters) {
                    attachedFooters.keys.filter {
                        resolved.chatFooterClass.isInstance(it) &&
                            it.isAttachedToWindow &&
                            it.windowVisibility == View.VISIBLE &&
                            it.isShown
                    }
                }
                visibleFooters.forEach { footer ->
                    val existing = synchronized(overlays) { overlays[footer] }
                    existing?.updateConfig(latest)
                    refreshFooter(footer, retryIfMissingIcons = true)
                }
            }, ENABLE_REFRESH_DELAY_MS)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        application?.registerActivityLifecycleCallbacks(activityCallbacks)
    }

    @Synchronized
    fun install(): Boolean {
        if (!active) return false
        if (installed) return true

        val resolved = QuickToolbarDexFinder(context, logger).resolve() ?: return false
        targets = resolved

        val installedHooks = ArrayList<XC_MethodHook.Unhook>()
        fun addHook(member: Member?, callback: XC_MethodHook) {
            if (member == null) return
            if (member is Method && member.declaringClass.name.startsWith("android.")) return
            installedHooks.add(HookRegistry.get().hook(member, callback))
        }

        try {
            addHook(resolved.chatFooterAttachMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val footer = param.thisObject as? View ?: return
                    if (!resolved.chatFooterClass.isInstance(footer)) return
                    recordAppPanelMapping(footer, resolved)
                    onFooterAttached(footer)
                }
            })

            addHook(resolved.chatFooterDetachMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val footer = param.thisObject as? View ?: return
                    if (!resolved.chatFooterClass.isInstance(footer)) return
                    onFooterDetached(footer)
                }
            })

            addHook(resolved.chatFooterSetUserNameMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val footer = param.thisObject as? View ?: return
                    if (!resolved.chatFooterClass.isInstance(footer)) return
                    synchronized(attachedFooters) { attachedFooters[footer] = true }
                    recordAppPanelMapping(footer, resolved)
                    mainHandler.post {
                        if (!active || !footer.isAttachedToWindow) return@post
                        synchronized(overlays) { overlays[footer] }?.notifyConversationChanged()
                    }
                    scheduleFooterRefresh(footer, listOf(0L, 250L, 1200L))
                }
            })

            addHook(resolved.appPanelInitMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val panel = param.thisObject ?: return
                    refreshForAppPanel(panel, listOf(0L, 350L, 1300L))
                }
            })

            addHook(resolved.appPanelLoadConfigMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val panel = param.thisObject ?: return
                    refreshForAppPanel(panel, listOf(0L, 200L))
                }
            })

            addHook(resolved.appPanelRefreshMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val panel = param.thisObject ?: return
                    refreshForAppPanel(panel, listOf(0L, 300L, 1200L))
                }
            })

            addHook(resolved.appPanelInitAppGridMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (QuickToolbarNativeBridge.isSelfInitializingGrid()) return
                    val panel = param.args?.firstOrNull() ?: return
                    refreshForAppPanel(panel, listOf(0L, 250L))
                }
            })

            hooks.addAll(installedHooks)
            installed = true
            return true
        } catch (error: Throwable) {
            installedHooks.forEach { HookRegistry.get().unhook(it) }
            logger("快捷工具栏 Hook 安装失败", error)
            return false
        }
    }

    fun scanLiveFooters() {
        if (!active) return
        mainHandler.post {
            if (!active) return@post
            discoverLiveFootersOnMain()
            val config = QuickToolbarSettings.read(prefs)
            if (!config.enabled) return@post
            val resolved = targets ?: return@post
            val liveFooters = synchronized(attachedFooters) {
                attachedFooters.keys.filter {
                    resolved.chatFooterClass.isInstance(it) && it.isAttachedToWindow
                }
            }
            liveFooters.forEach { footer ->
                recordAppPanelMapping(footer, resolved)
                refreshFooter(footer, retryIfMissingIcons = true)
            }
        }
    }

    fun destroy() {
        active = false
        application?.unregisterActivityLifecycleCallbacks(activityCallbacks)
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        synchronized(pendingRefreshes) {
            pendingRefreshes.values.forEach { list -> list.forEach(mainHandler::removeCallbacks) }
            pendingRefreshes.clear()
        }
        synchronized(this) {
            hooks.forEach { HookRegistry.get().unhook(it) }
            hooks.clear()
            installed = false
            targets = null
        }
        synchronized(attachedFooters) { attachedFooters.clear() }
        mainHandler.post {
            val snapshot = synchronized(overlays) {
                overlays.values.toList().also { overlays.clear() }
            }
            snapshot.forEach(QuickToolbarOverlay::destroy)
        }
        appPanelToFooter.clear()
        iconRetryCount.clear()
    }

    private fun discoverLiveFootersOnMain() {
        val cls = targets?.chatFooterClass ?: return
        val activity = WeChatApis.currentActivity()?.currentActivity() ?: return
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

    private fun recordAppPanelMapping(footer: View, resolved: QuickToolbarTargets) {
        val panel = KavaReflector.readField(resolved.chatFooterAppPanelField, footer) ?: return
        appPanelToFooter[panel] = WeakReference(footer)
    }

    private fun onFooterAttached(footer: View) {
        if (!active) return
        synchronized(attachedFooters) { attachedFooters[footer] = true }
        val config = QuickToolbarSettings.read(prefs)
        if (!config.enabled) return
        val overlay = synchronized(overlays) {
            overlays.getOrPut(footer) { QuickToolbarOverlay(footer, config) }
        }
        overlay.updateConfig(config)
        scheduleFooterRefresh(footer, listOf(0L, 250L, 1200L))
    }

    private fun onFooterDetached(footer: View) {
        synchronized(attachedFooters) { attachedFooters.remove(footer) }
        cancelFooterRefreshes(footer)
        iconRetryCount.remove(footer)
        val overlay = synchronized(overlays) { overlays.remove(footer) }
        overlay?.destroy()
    }

    private fun refreshForAppPanel(panel: Any, delaysMs: List<Long>) {
        if (!active) return
        val footer = appPanelToFooter[panel]?.get() ?: return
        scheduleFooterRefresh(footer, delaysMs)
    }

    private fun scheduleFooterRefresh(footer: View, delaysMs: List<Long>) {
        if (!active) return
        cancelFooterRefreshes(footer)
        val tasks = ArrayList<Runnable>(delaysMs.size)
        for (delay in delaysMs) {
            val task = Runnable {
                if (!active || !footer.isAttachedToWindow) return@Runnable
                refreshFooter(footer, retryIfMissingIcons = delay >= 250L)
            }
            tasks.add(task)
            if (delay <= 0L) {
                mainHandler.post(task)
            } else {
                mainHandler.postDelayed(task, delay)
            }
        }
        pendingRefreshes[footer] = tasks
    }

    private fun cancelFooterRefreshes(footer: View) {
        val old = synchronized(pendingRefreshes) { pendingRefreshes.remove(footer) } ?: return
        old.forEach(mainHandler::removeCallbacks)
    }

    private fun refreshFooter(footer: View, retryIfMissingIcons: Boolean) {
        if (!active || !footer.isAttachedToWindow) return
        val resolved = targets ?: return
        val config = QuickToolbarSettings.read(prefs)
        if (!config.enabled) {
            synchronized(overlays) { overlays.remove(footer) }?.destroy()
            return
        }
        recordAppPanelMapping(footer, resolved)
        val extracted = QuickToolbarNativeBridge.extractItems(footer, resolved, logger)
        if (extracted.items.isNotEmpty()) {
            QuickToolbarSettings.recordKnownItems(
                prefs,
                extracted.items.map { QuickToolbarKnownItem(key = it.key, label = it.label) }
            )
        }
        val overlay = synchronized(overlays) {
            overlays.getOrPut(footer) { QuickToolbarOverlay(footer, config) }
        }
        overlay.updateConfig(config)
        overlay.updateItems(extracted.items)

        if (retryIfMissingIcons && extracted.hasPendingIcons) {
            val retries = iconRetryCount[footer] ?: 0
            if (retries < MAX_ICON_RETRIES) {
                iconRetryCount[footer] = retries + 1
                val retryTask = Runnable {
                    if (active && footer.isAttachedToWindow) {
                        refreshFooter(footer, retryIfMissingIcons = true)
                    }
                }
                mainHandler.postDelayed(retryTask, ICON_RETRY_DELAY_MS)
            }
        } else if (!extracted.hasPendingIcons) {
            iconRetryCount.remove(footer)
        }
    }

    private companion object {
        const val MAX_ICON_RETRIES = 2
        const val ICON_RETRY_DELAY_MS = 500L
        const val ENABLE_REFRESH_DELAY_MS = 120L
    }
}
