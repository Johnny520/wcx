package h.Hchat.hooks.items.conversationtabs

import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.Johnny.wcx.loader.compat.XC_MethodHook
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.runtime.WeChatDatabaseListenerApi
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.hooks.items.conversationgroup.ConversationGroupHomeProjection
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.miuix.liquid.ChatEmbeddedComposeOwner
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** A page-local floating Miuix Liquid Glass overlay below the native title. */
internal object ConversationTabsRuntime {
    private const val TAG = "[Hchat:ConversationTabs]"
    private const val ROOT_TAG = "hchat:conversation-tabs-root"
    private const val HOST_TAG_ID = 0x48435401
    private const val SPACER_TAG_ID = 0x48435402
    private const val MAIN_VIEW_CLASS = "com.tencent.mm.ui.conversation.MainUIView"
    private const val CONTENT_ID_NAME = "jlt"
    private const val ACTION_BAR_ID_NAME = "ei"
    private const val UNREAD_REFRESH_DEBOUNCE_MS = 280L
    private const val UNREAD_QUERY_SQL =
        "SELECT c.username, IFNULL(c.unReadCount,0), IFNULL(c.unReadMuteCount,0), IFNULL(ct.verifyFlag,0) " +
            "FROM rconversation AS c " +
            "LEFT JOIN rcontact AS ct ON ct.username=c.username " +
            "WHERE (IFNULL(c.unReadCount,0)>0 OR IFNULL(c.unReadMuteCount,0)>0) " +
            "AND (c.parentRef IS NULL OR c.parentRef='' " +
            "OR c.parentRef IN ('officialaccounts','service_officialaccounts','photoaccounts','message_fold') " +
            "OR c.parentRef GLOB 'wxid_hchat_group_*' " +
            "OR c.parentRef GLOB 'hchat_conv_group:*')"
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(1),
        { task -> Thread(task, "Hchat-ConversationTabs").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val unreadWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(1),
        { task -> Thread(task, "Hchat-ConversationTabs-Unread").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val reloadLock = Any()
    private val revision = AtomicLong()
    private val unreadRevision = AtomicLong()
    private val lifecycle = AtomicLong()
    private var pendingDelivery: Runnable? = null
    private var pendingUnreadDelivery: Runnable? = null
    // Host 由标签栏自身持有；全局索引不能经 View/Activity 反向保活 MainUI。
    private val hosts = WeakHashMap<Any, WeakReference<Host>>()
    private val bitmaps = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    @Volatile private var context: FeatureContext? = null
    private var hookedMainUi: Class<*>? = null
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var dbSubscription: WeChatDatabaseListenerApi.Subscription? = null
    private var account = ""
    private var selectedId = "all"
    private var config = ConversationTabsConfig()
    private var loadedIcons: Map<String, Bitmap> = emptyMap()
    private var compiledFilters: Map<String, ConversationTabFilter> = emptyMap()
    private var unreadCounts: Map<String, Int> = emptyMap()
    @Volatile private var filter: ConversationTabFilter? = null
    @Volatile private var ready = false
    private val refresh = Runnable { ConversationGroupHomeProjection.refresh() }
    private val unreadRefreshTask = Runnable { runUnreadQuery() }

    private data class SpacerHeader(
        val wrapper: LinearLayout,
        val spacer: View
    )

    private data class Host(
        val root: ViewGroup,
        val fixedParent: FrameLayout,
        val strip: FrameLayout,
        val composeView: ComposeView,
        val composeOwner: ChatEmbeddedComposeOwner,
        val barState: MutableState<ConversationTabsBarState>,
        var contentBound: Boolean = false,
        var list: View? = null,
        val actionBarId: Int,
        var actionBar: View? = null,
        val titleLocation: IntArray = IntArray(2),
        val parentLocation: IntArray = IntArray(2),
        var enabled: Boolean = false,
        var dirty: Boolean = true,
        var observer: ViewTreeObserver? = null,
        var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null,
        var drawListener: ViewTreeObserver.OnPreDrawListener? = null,
        var attachListener: View.OnAttachStateChangeListener? = null
    )

    fun initialize(featureContext: FeatureContext) {
        if (context != null) return
        if (!installUiHooks(featureContext.hostClassLoader())) return
        synchronized(reloadLock) {
            lifecycle.incrementAndGet()
            context = featureContext
        }
        ConversationGroupHomeProjection.setTabFilter { filter }
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> reload() }.also {
            HchatStorage.preferences(featureContext.hostContext(), ConversationTabsStore.PREFS_NAME)
                .registerOnSharedPreferenceChangeListener(it)
        }
        // Hosts created before the DexKit-backed feature initialization are rendered here too.
        reload()
    }

    /** Register before LauncherUI is created; this path does not need DexKit or account state. */
    @Synchronized
    fun installUiHooks(classLoader: ClassLoader): Boolean {
        val clazz = KavaReflector.loadClass("com.tencent.mm.ui.conversation.MainUI", classLoader)
            ?: run {
                HLog.e("$TAG 未找到 com.tencent.mm.ui.conversation.MainUI，标签分组未安装")
                return false
            }
        ConversationTabsEmptyFooterGuard.install(
            classLoader = classLoader,
            isEnabled = { config.enabled && account.isNotBlank() && liveHosts().any { it.enabled } },
            findActionBar = { list -> liveHosts().firstOrNull { it.list === list }?.actionBar }
        )
        if (hookedMainUi == clazz) return true
        val layout = KavaReflector.findMethodRecursive(clazz, "getLayoutView") ?: run {
            HLog.e("$TAG 未找到 MainUI.getLayoutView，标签分组未安装")
            return false
        }
        val resume = KavaReflector.findMethodRecursive(clazz, "onResume") ?: return false
        val destroy = KavaReflector.findMethodRecursive(clazz, "onDestroy") ?: return false
        val rootField = KavaReflector.declaredFields(clazz).singleOrNull {
            !KavaReflector.isStatic(it) && it.type.name == MAIN_VIEW_CLASS
        } ?: run {
            HLog.e("$TAG 未找到 MainUI 的唯一 MainUIView 字段，标签分组未安装")
            return false
        }
        val hooks = arrayListOf<XC_MethodHook.Unhook>()
        return runCatching {
            hooks += HookRegistry.get().hook(layout, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || !clazz.isInstance(param.thisObject)) return
                    val original = param.result as? View ?: return
                    clearChangedAccount()
                    ensureHost(param.thisObject, original)
                    reload()
                }
            })
            hooks += HookRegistry.get().hook(resume, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || !clazz.isInstance(param.thisObject)) return
                    clearChangedAccount()
                    // getLayoutView inflates a NEW root. Read the existing native root instead.
                    val root = KavaReflector.readField(rootField, param.thisObject) as? View
                    if (root != null) ensureHost(param.thisObject, root)
                    reload()
                }
            })
            hooks += HookRegistry.get().hook(destroy, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!clazz.isInstance(param.thisObject)) return
                    hosts.remove(param.thisObject)?.get()?.let { removeHost(it) }
                    if (liveHosts().isEmpty()) synchronized(reloadLock) {
                        invalidateLoads()
                        filter = null; loadedIcons = emptyMap(); compiledFilters = emptyMap(); bitmaps.evictAll()
                    }
                }
            })
            hookedMainUi = clazz
            true
        }.getOrElse {
            hooks.forEach { hook -> HookRegistry.get().unhook(hook) }
            HLog.e("$TAG 安装 MainUI 生命周期失败", it)
            false
        }
    }

    private fun ensureHost(owner: Any, root: View) {
        runCatching {
            val previous = hosts[owner]?.get()
            if (previous != null && previous.root === root &&
                previous.strip.parent === previous.fixedParent && findFixedParent(root) === previous.fixedParent) {
                previous.dirty = true
                return
            }
            if (previous != null) {
                hosts.remove(owner)
                removeHost(previous)
            }
            val host = attach(root) ?: return
            hosts[owner] = WeakReference(host)
            render(host)
        }.onFailure { HLog.e("$TAG 挂载顶栏失败", it) }
    }

    private fun attach(original: View): Host? {
        val root = original as? ViewGroup ?: run {
            HLog.e("$TAG MainUI.getLayoutView 返回的不是 ViewGroup: ${original.javaClass.name}")
            return null
        }
        val fixedParent = findFixedParent(root) ?: run {
            // getLayoutView() runs before MMActivityController adds the page to its
            // content layer. Wait for onResume, when the native bounce hierarchy exists.
            return null
        }
        val actionBarId = root.resources.getIdentifier(ACTION_BAR_ID_NAME, "id", "com.tencent.mm")
        if (actionBarId == 0 || fixedParent.findViewWithTag<View>(ROOT_TAG) != null) return null
        val composeOwner = ChatEmbeddedComposeOwner()
        composeOwner.attach()
        val composeView = ComposeView(original.context).apply {
            composeOwner.install(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        }
        val strip = object : FrameLayout(original.context) {
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                composeOwner.attach()
                composeOwner.install(this)
                composeOwner.install(composeView)
                composeOwner.installComposition(composeView)
            }

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                val handled = super.dispatchTouchEvent(ev)
                if (!handled && ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                return handled
            }
        }.apply {
            composeOwner.install(this)
            background = null
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            tag = ROOT_TAG
            id = View.generateViewId()
            addView(
                composeView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        fixedParent.clipChildren = false
        val stripParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        fixedParent.addView(strip, stripParams)
        strip.bringToFront()
        val host = Host(
            root = root,
            fixedParent = fixedParent,
            strip = strip,
            composeView = composeView,
            composeOwner = composeOwner,
            barState = mutableStateOf(ConversationTabsBarState()),
            actionBarId = actionBarId
        )
        strip.setTag(HOST_TAG_ID, host)
        host.attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { observeGeometry(host) }
            override fun onViewDetachedFromWindow(view: View) {
                stopObservingGeometry(host)
                if (host.enabled) host.strip.visibility = View.INVISIBLE
            }
        }.also(root::addOnAttachStateChangeListener)
        return host
    }

    private fun liveHosts(): List<Host> {
        val current = arrayListOf<Host>()
        val entries = hosts.entries.iterator()
        while (entries.hasNext()) {
            val host = entries.next().value.get()
            if (host == null) entries.remove() else current.add(host)
        }
        return current
    }

    private fun removeHost(host: Host) {
        host.strip.setTag(HOST_TAG_ID, null)
        setHostEnabled(host, false)
        host.attachListener?.let(host.root::removeOnAttachStateChangeListener)
        host.composeOwner.clear(host.composeView)
        host.composeOwner.clear(host.strip)
        (host.strip.parent as? ViewGroup)?.removeView(host.strip)
        host.composeOwner.destroy()
    }

    /** The controller's page-local content frame, outside any optional bounce wrapper. */
    private fun findFixedParent(root: View): FrameLayout? {
        val id = root.resources.getIdentifier(CONTENT_ID_NAME, "id", "com.tencent.mm")
        if (id == 0) return null
        var parent = root.parent
        while (parent is ViewGroup) {
            if (parent.id == id) return parent as? FrameLayout
            parent = parent.parent
        }
        return null
    }

    private fun findBackdropSource(host: Host): View {
        var best: View? = null
        var bestArea = -1L
        val parent = host.fixedParent
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            if (child === host.strip || child.visibility == View.GONE) continue
            val area = child.width.coerceAtLeast(child.measuredWidth).coerceAtLeast(1).toLong() *
                child.height.coerceAtLeast(child.measuredHeight).coerceAtLeast(1).toLong()
            if (area > bestArea) {
                bestArea = area
                best = child
            }
        }
        return best ?: host.root
    }

    private fun findConversationList(root: ViewGroup): View? {
        for (index in 0 until root.childCount) {
            val child = root.getChildAt(index)
            val name = child.javaClass.name
            if (name == "com.tencent.mm.ui.conversation.ConversationListView" ||
                name == "com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView") {
                if (child.visibility != View.GONE) return child
            }
        }
        return null
    }

    private fun setHostEnabled(host: Host, enabled: Boolean) {
        host.enabled = enabled
        host.dirty = true
        if (enabled) {
            // INVISIBLE participates in measurement but cannot flash over the status bar.
            host.strip.visibility = View.INVISIBLE
            observeGeometry(host)
        } else {
            stopObservingGeometry(host)
            collapseListSpacer(host.list)
            host.strip.visibility = View.GONE
        }
    }

    private fun observeGeometry(host: Host) {
        if (!host.enabled || !host.root.isAttachedToWindow) return
        val observer = host.root.viewTreeObserver
        if (host.observer === observer) return
        stopObservingGeometry(host)
        host.dirty = true
        host.observer = observer
        host.layoutListener = ViewTreeObserver.OnGlobalLayoutListener { host.dirty = true }
            .also(observer::addOnGlobalLayoutListener)
        host.drawListener = ViewTreeObserver.OnPreDrawListener {
            runCatching { updateGeometry(host) }.getOrElse {
                setHostEnabled(host, false)
                HLog.e("$TAG 更新标签栏坐标失败", it)
                true
            }
        }.also(observer::addOnPreDrawListener)
    }

    private fun stopObservingGeometry(host: Host) {
        host.observer?.takeIf { it.isAlive }?.let { observer ->
            host.layoutListener?.let(observer::removeOnGlobalLayoutListener)
            host.drawListener?.let(observer::removeOnPreDrawListener)
        }
        host.observer = null
        host.layoutListener = null
        host.drawListener = null
    }

    private fun updateGeometry(host: Host): Boolean {
        if (!host.enabled || host.strip.parent !== host.fixedParent) return true
        if (host.dirty) {
            host.dirty = false
            val list = findConversationList(host.root)
            if (host.list !== list) {
                collapseListSpacer(host.list)
                host.list = list
            }
            if (host.actionBar?.isAttachedToWindow != true ||
                host.actionBar?.rootView !== host.root.rootView) {
                host.actionBar = host.root.rootView.findViewById(host.actionBarId)
            }
            val source = findBackdropSource(host)
            val pageBg = resolvePageBackgroundColor(host)
            val current = host.barState.value
            if (current.backdropSource !== source || current.pageBgColor != pageBg) {
                host.barState.value = current.copy(backdropSource = source, pageBgColor = pageBg)
            }
        }
        val actionBar = host.actionBar
        val list = host.list
        val stripHeight = host.strip.measuredHeight
        if (!host.root.isShown || actionBar == null || !actionBar.isShown ||
            actionBar.height <= 0 || host.fixedParent.height <= 0 ||
            list?.parent !== host.root || stripHeight <= 0) {
            host.strip.visibility = View.INVISIBLE
            return true
        }
        val spacerHeightPx = (CONVERSATION_TABS_SPACER_HEIGHT_DP.value *
            host.root.resources.displayMetrics.density + 0.5f).toInt()
        if (ensureListSpacer(list, spacerHeightPx)) {
            host.strip.visibility = View.INVISIBLE
            return false
        }
        actionBar.getLocationInWindow(host.titleLocation)
        host.fixedParent.getLocationInWindow(host.parentLocation)
        val visibleTop = host.titleLocation[1] + actionBar.height - host.parentLocation[1]
        val top = visibleTop + host.fixedParent.scrollY
        // Property translation follows the native pull-down without requesting another layout.
        if (host.strip.y != top.toFloat()) host.strip.y = top.toFloat()
        if (host.strip.alpha != actionBar.alpha) host.strip.alpha = actionBar.alpha
        host.strip.visibility = if (actionBar.alpha > 0.02f &&
            visibleTop >= 0 &&
            visibleTop + stripHeight <= host.fixedParent.height) {
            View.VISIBLE
        } else {
            View.INVISIBLE
        }
        return true
    }

    /** Inserts a transparent HeaderView after TaskBarContainer so scrolled chats glide behind the floating glass bar. */
    private fun ensureListSpacer(list: View, heightPx: Int): Boolean {
        val existing = list.getTag(SPACER_TAG_ID) as? SpacerHeader
        if (existing != null) {
            var changed = false
            val lp = existing.spacer.layoutParams
            if (lp != null && lp.height != heightPx) {
                lp.height = heightPx
                existing.spacer.layoutParams = lp
                changed = true
            }
            if (existing.spacer.visibility != View.VISIBLE) {
                existing.spacer.visibility = View.VISIBLE
                changed = true
            }
            if (existing.wrapper.visibility != View.VISIBLE) {
                existing.wrapper.visibility = View.VISIBLE
                changed = true
            }
            return changed
        }
        val headerCount = readHeaderViewsCount(list)
        if (headerCount < 1) return false
        val ctx = list.context
        val spacer = View(ctx).apply {
            background = null
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx)
        }
        val wrapper = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = null
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            layoutParams = if (list is ListView) {
                AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            } else {
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            addView(spacer)
        }
        val added = runCatching {
            if (list is ListView) {
                list.addHeaderView(wrapper, null, false)
                true
            } else {
                val method = KavaReflector.findMethodRecursive(list.javaClass, "addHeaderView", View::class.java)
                if (method != null) {
                    KavaReflector.invoke(method, list, wrapper)
                    true
                } else {
                    false
                }
            }
        }.getOrElse {
            HLog.e("$TAG 添加顶部透明占位 Header 失败", it)
            false
        }
        if (!added) return false
        list.setTag(SPACER_TAG_ID, SpacerHeader(wrapper, spacer))
        val firstVisible = readFirstVisiblePosition(list)
        if (firstVisible in 1..headerCount + 1) {
            anchorListToFirstHeader(list)
        }
        return true
    }

    private fun collapseListSpacer(list: View?) {
        val header = list?.getTag(SPACER_TAG_ID) as? SpacerHeader ?: return
        val lp = header.spacer.layoutParams
        if (lp != null && lp.height != 0) {
            lp.height = 0
            header.spacer.layoutParams = lp
        }
        header.spacer.visibility = View.GONE
        header.wrapper.visibility = View.GONE
    }

    private fun readHeaderViewsCount(list: View): Int = if (list is ListView) {
        list.headerViewsCount
    } else {
        (KavaReflector.invokeMethod(list, "getHeaderViewsCount") as? Int) ?: 0
    }

    private fun readFirstVisiblePosition(list: View): Int = if (list is ListView) {
        list.firstVisiblePosition
    } else {
        (KavaReflector.invokeMethod(list, "getFirstVisiblePosition") as? Int) ?: -1
    }

    private fun anchorListToFirstHeader(list: View) {
        val rvMethod = KavaReflector.findMethodRecursive(
            list.javaClass,
            "setSelectionWithOffset",
            Int::class.javaPrimitiveType!!
        )
        if (rvMethod != null) {
            KavaReflector.invoke(rvMethod, list, 1)
            return
        }
        val lvMethod = KavaReflector.findMethodRecursive(
            list.javaClass,
            "setSelection",
            Int::class.javaPrimitiveType!!
        )
        if (lvMethod != null) {
            KavaReflector.invoke(lvMethod, list, 1)
        }
    }

    // 调用方持有 reloadLock；后台队列和主线程待交付结果都只保留最新一份。
    private fun invalidateLoads() {
        revision.incrementAndGet()
        worker.queue.clear()
        pendingDelivery?.let(main::removeCallbacks)
        pendingDelivery = null
        invalidateUnreadLoads()
    }

    private fun invalidateUnreadLoads() {
        unreadRevision.incrementAndGet()
        unreadWorker.queue.clear()
        main.removeCallbacks(unreadRefreshTask)
        pendingUnreadDelivery?.let(main::removeCallbacks)
        pendingUnreadDelivery = null
    }

    private fun ensureUnreadObserver() {
        if (dbSubscription?.isActive == true) return
        val api = WeChatApis.databaseChanges() ?: return
        dbSubscription = api.subscribe { change ->
            if (change == null || !"rconversation".equals(change.table, ignoreCase = true)) return@subscribe
            scheduleUnreadRefresh(immediate = false)
        }
    }

    private fun scheduleUnreadRefresh(immediate: Boolean) {
        if (!config.enabled || !config.showUnreadBadges || account.isBlank() || context == null) return
        ensureUnreadObserver()
        main.removeCallbacks(unreadRefreshTask)
        if (immediate) {
            main.post(unreadRefreshTask)
        } else {
            main.postDelayed(unreadRefreshTask, UNREAD_REFRESH_DEBOUNCE_MS)
        }
    }

    private fun runUnreadQuery() {
        val snapshot = synchronized(reloadLock) {
            val owner = context ?: return
            if (!config.enabled || !config.showUnreadBadges || account.isBlank() || compiledFilters.isEmpty()) return
            if (liveHosts().none { it.enabled }) return
            val ticket = unreadRevision.incrementAndGet()
            Triple(owner, ticket, compiledFilters.toMap())
        }
        val (owner, ticket, filters) = snapshot
        unreadWorker.execute {
            if (ticket != unreadRevision.get()) return@execute
            val database = WeChatApis.database() ?: return@execute
            val counts = HashMap<String, Int>(filters.size)
            val ok = runCatching {
                val cursor = database.rawQuery(UNREAD_QUERY_SQL, null) ?: return@runCatching false
                cursor.use {
                    while (it.moveToNext()) {
                        if (ticket != unreadRevision.get()) return@runCatching false
                        val username = it.getString(0).orEmpty()
                        val unread = it.getInt(1).coerceAtLeast(0)
                        val mutedUnread = it.getInt(2).coerceAtLeast(0)
                        val verifyFlag = it.getInt(3)
                        val rowCount = maxOf(unread, mutedUnread)
                        if (rowCount <= 0) continue
                        for ((tabId, tabFilter) in filters) {
                            if (tabFilter.acceptsForUnreadCount(username, unread, mutedUnread, verifyFlag)) {
                                counts[tabId] = (counts[tabId] ?: 0) + rowCount
                            }
                        }
                    }
                }
                true
            }.getOrDefault(false)
            if (!ok || ticket != unreadRevision.get()) return@execute
            synchronized(reloadLock) {
                if (ticket != unreadRevision.get() || context !== owner || !config.showUnreadBadges) return@synchronized
                val delivery = Runnable {
                    synchronized(reloadLock) {
                        if (ticket != unreadRevision.get() || context !== owner || !config.showUnreadBadges) return@synchronized
                        pendingUnreadDelivery = null
                        if (unreadCounts != counts) {
                            unreadCounts = counts
                            liveHosts().forEach { host ->
                                if (host.enabled) {
                                    host.barState.value = host.barState.value.copy(
                                        unreadCounts = counts,
                                        showUnreadBadges = true
                                    )
                                }
                            }
                        }
                    }
                }
                pendingUnreadDelivery?.let(main::removeCallbacks)
                pendingUnreadDelivery = delivery
                main.post(delivery)
            }
        }
    }

    private fun reload() = synchronized(reloadLock) {
        val owner = context ?: return@synchronized
        invalidateLoads()
        val ticket = revision.get()
        val generation = lifecycle.get()
        worker.execute {
            if (ticket != revision.get()) return@execute
            runCatching {
                val nextAccount = ConversationTabsStore.accountKey()
                val next = ConversationTabsStore.load(owner.hostContext())
                if (ticket != revision.get()) return@runCatching
                val filters = if (next.enabled) next.tabs.associate { it.id to ConversationTabFilter(it) } else emptyMap()
                val images = if (!next.enabled) emptyMap() else buildMap {
                    for (tab in next.tabs) {
                        if (ticket != revision.get()) return@runCatching
                        if (tab.display == ConversationTabDisplay.NAME || tab.iconPath.isBlank()) continue
                        val bitmap = bitmaps.get(tab.iconPath) ?: ConversationTabsIconStore.loadBitmap(tab.iconPath)
                        if (bitmap != null) {
                            synchronized(reloadLock) {
                                if (ticket != revision.get()) return@runCatching
                                bitmaps.put(tab.iconPath, bitmap)
                            }
                            put(tab.iconPath, bitmap)
                        }
                    }
                }
                synchronized(reloadLock) {
                    if (ticket != revision.get() || context !== owner) return@synchronized
                    val delivery = Runnable {
                        synchronized(reloadLock) {
                            if (ticket != revision.get() || context !== owner) return@synchronized
                            pendingDelivery = null
                            if (account != nextAccount) {
                                selectedId = "all"
                                account = nextAccount
                                unreadCounts = emptyMap()
                            }
                            val changed = config != next
                            config = next
                            loadedIcons = images
                            compiledFilters = filters
                            if (!config.enabled || !config.showUnreadBadges) {
                                unreadCounts = emptyMap()
                                dbSubscription?.unsubscribe()
                                dbSubscription = null
                            }
                            if (config.tabs.none { it.id == selectedId }) selectedId = config.tabs.first { it.kind == ConversationTabKind.ALL }.id
                            if (config.enabled && !ready) {
                                DexInstallScheduler.schedule(ConversationTabsFeature.ID, "标签分组", DexInstallScheduler.Stage.BRIDGE) {
                                    if (context !== owner || lifecycle.get() != generation) return@schedule false
                                    val success = ConversationGroupHomeProjection.installTabs(owner)
                                    if (success) main.post {
                                        synchronized(reloadLock) {
                                            if (context === owner && lifecycle.get() == generation) {
                                                ready = true
                                                publish()
                                                liveHosts().forEach {
                                                    render(it)
                                                    ConversationTabsEmptyFooterGuard.markTabSwitching(it.list)
                                                }
                                                scheduleUnreadRefresh(immediate = true)
                                                requestRefresh()
                                            }
                                        }
                                    }
                                    success
                                }
                            }
                            publish()
                            liveHosts().forEach(::render)
                            if (config.enabled && config.showUnreadBadges) {
                                scheduleUnreadRefresh(immediate = true)
                            } else if (!config.enabled) {
                                bitmaps.evictAll()
                            }
                            if (changed) {
                                liveHosts().forEach { ConversationTabsEmptyFooterGuard.markTabSwitching(it.list) }
                                requestRefresh()
                            }
                        }
                    }
                    pendingDelivery?.let(main::removeCallbacks)
                    pendingDelivery = delivery
                    main.post(delivery)
                }
            }.onFailure { HLog.e("$TAG 读取标签配置失败", it) }
        }
    }

    private fun publish() {
        filter = if (!ready || !config.enabled || account.isBlank() || liveHosts().isEmpty()) null else
            compiledFilters[selectedId]
    }

    private fun clearChangedAccount() {
        if (account == ConversationTabsStore.accountKey()) return
        filter = null
        selectedId = "all"
        config = ConversationTabsConfig()
        compiledFilters = emptyMap()
        loadedIcons = emptyMap()
        unreadCounts = emptyMap()
        liveHosts().forEach {
            setHostEnabled(it, false)
            it.barState.value = ConversationTabsBarState()
        }
    }

    private fun select(id: String) {
        if (id == selectedId || config.tabs.none { it.id == id }) return
        selectedId = id
        publish()
        liveHosts().forEach { host ->
            ConversationTabsEmptyFooterGuard.markTabSwitching(host.list)
            highlight(host)
        }
        scheduleUnreadRefresh(immediate = false)
        requestRefresh()
    }

    private fun requestRefresh() {
        main.removeCallbacks(refresh)
        main.postDelayed(refresh, 80L)
    }

    private fun isDarkMode(host: Host): Boolean =
        host.root.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun resolvePageBackgroundColor(host: Host): Int {
        val dark = isDarkMode(host)
        var current: View? = host.list ?: host.root
        var depth = 0
        while (current != null && depth < 4) {
            val bg = current.background
            if (bg is ColorDrawable && Color.alpha(bg.color) >= 240) {
                val r = Color.red(bg.color) / 255f
                val g = Color.green(bg.color) / 255f
                val b = Color.blue(bg.color) / 255f
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                if (if (dark) lum <= 0.35f else lum >= 0.65f) {
                    return bg.color
                }
            }
            current = current.parent as? View
            depth++
        }
        return if (dark) Color.rgb(17, 17, 17) else Color.WHITE
    }

    private fun render(host: Host) {
        setHostEnabled(host, config.enabled && account.isNotBlank())
        if (!host.enabled) {
            host.barState.value = ConversationTabsBarState()
            return
        }
        if (!host.contentBound) {
            host.contentBound = true
            host.composeOwner.attach()
            host.composeOwner.install(host.strip)
            host.composeOwner.install(host.composeView)
            host.composeView.setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides host.composeOwner) {
                    ConversationTabsGlassBar(
                        state = host.barState.value,
                        onSelect = ::select
                    )
                }
            }
        }
        host.barState.value = ConversationTabsBarState(
            tabs = config.tabs,
            selectedId = selectedId,
            icons = loadedIcons,
            unreadCounts = if (config.showUnreadBadges) unreadCounts else emptyMap(),
            showUnreadBadges = config.showUnreadBadges,
            isDark = isDarkMode(host),
            backdropSource = findBackdropSource(host),
            pageBgColor = resolvePageBackgroundColor(host)
        )
    }

    private fun highlight(host: Host) {
        if (!host.enabled) return
        val dark = isDarkMode(host)
        host.barState.value = host.barState.value.copy(
            selectedId = selectedId,
            unreadCounts = if (config.showUnreadBadges) unreadCounts else emptyMap(),
            showUnreadBadges = config.showUnreadBadges,
            isDark = dark
        )
    }

    fun destroy(owner: FeatureContext) {
        val generation = synchronized(reloadLock) {
            if (context !== owner) return
            ConversationTabsIconPicker.cancelAll()
            invalidateLoads()
            listener?.let { HchatStorage.preferences(owner.hostContext(), ConversationTabsStore.PREFS_NAME)
                .unregisterOnSharedPreferenceChangeListener(it) }
            dbSubscription?.unsubscribe()
            dbSubscription = null
            listener = null; context = null; filter = null; ready = false; account = ""
            loadedIcons = emptyMap(); compiledFilters = emptyMap(); unreadCounts = emptyMap(); bitmaps.evictAll()
            hookedMainUi = null
            lifecycle.incrementAndGet()
        }
        main.post {
            synchronized(reloadLock) {
                if (lifecycle.get() != generation || context != null) return@synchronized
                main.removeCallbacks(refresh)
                main.removeCallbacks(unreadRefreshTask)
                liveHosts().forEach(::removeHost)
                hosts.clear()
                ConversationGroupHomeProjection.refresh()
            }
        }
    }
}
