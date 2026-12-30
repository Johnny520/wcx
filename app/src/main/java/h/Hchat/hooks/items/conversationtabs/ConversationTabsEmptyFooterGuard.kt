package h.Hchat.hooks.items.conversationtabs

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import com.Johnny.wcx.loader.compat.XC_MethodHook
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

internal object ConversationTabsEmptyFooterGuard {
    private const val TAG = "[Hchat:ConversationTabs]"
    private const val LIST_VIEW_CLASS = "com.tencent.mm.ui.conversation.ConversationListView"
    private const val RECYCLER_VIEW_CLASS = "com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView"
    private const val TAB_SWITCH_WINDOW_MS = 1500L

    private data class ClassMethods(
        val getRealCount: Method?,
        val getEmptyFooterHeight: Method?,
        val getBannerHeaderHeight: Method?,
        val getHeaderViewsCount: Method?,
        val getFooterViewsCount: Method?,
        val getFirstVisiblePosition: Method?,
        val getScrollOffset: Method?,
        val setSelection: Method?,
        val setSelectionWithOffset: Method?,
        val viewFields: List<Field>
    )

    private class GuardState {
        var lastRealCount: Int = -1
        var pendingTabSwitchUntilMs: Long = 0L
        var wasHeaderOpenBeforeLayout: Boolean = false
        var expectedMinFooterHeight: Int = 0
        var shouldReanchorAfterLayout: Boolean = false
        var nativeMinFooterHeight: Int = 0
        var cachedSpacerRef: WeakReference<View>? = null
    }

    private val hookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val methodCache = ConcurrentHashMap<Class<*>, ClassMethods>()
    private val states = WeakHashMap<View, GuardState>()
    private val footerInfosField: Field? by lazy {
        KavaReflector.findFieldRecursive(ListView::class.java, "mFooterViewInfos")
    }

    @Volatile private var enabledProvider: () -> Boolean = { false }
    @Volatile private var actionBarProvider: (View) -> View? = { null }

    fun install(
        classLoader: ClassLoader,
        isEnabled: () -> Boolean,
        findActionBar: (View) -> View?
    ) {
        enabledProvider = isEnabled
        actionBarProvider = findActionBar
        hookListClass(classLoader, LIST_VIEW_CLASS)
        hookListClass(classLoader, RECYCLER_VIEW_CLASS)
    }

    fun markTabSwitching(list: View?) {
        val target = list ?: return
        synchronized(states) {
            stateLocked(target).pendingTabSwitchUntilMs = SystemClock.uptimeMillis() + TAB_SWITCH_WINDOW_MS
        }
    }

    private fun hookListClass(classLoader: ClassLoader, className: String) {
        val clazz = KavaReflector.loadClass(className, classLoader) ?: return
        if (!hookedClasses.add(clazz)) return
        val onLayout = KavaReflector.findMethodRecursive(
            clazz,
            "onLayout",
            Boolean::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!
        ) ?: return
        runCatching {
            HookRegistry.get().hook(onLayout, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val list = param.thisObject as? ViewGroup ?: return
                    if (!enabledProvider()) return
                    runCatching { onBeforeLayout(list, param.args) }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val list = param.thisObject as? ViewGroup ?: return
                    if (!enabledProvider()) return
                    runCatching { onAfterLayout(list) }
                }
            })
        }.onFailure {
            hookedClasses.remove(clazz)
            HLog.e("$TAG 安装空列表防下拉保护失败: $className", it)
        }
    }

    // WeChat's onLayout skips synchronous emptyFooter resizing when prevCount >= 16,
    // letting short/empty tabs drag Header 0 (TaskBarContainer) into view.
    private fun onBeforeLayout(list: ViewGroup, args: Array<Any?>) {
        val methods = methodsFor(list.javaClass)
        val headerCount = readInt(methods.getHeaderViewsCount, list)
        val footerCount = readInt(methods.getFooterViewsCount, list)
        if (headerCount <= 0 || footerCount <= 0) return

        val top = (args.getOrNull(2) as? Int) ?: 0
        val bottom = (args.getOrNull(4) as? Int) ?: 0
        val listHeight = (bottom - top).takeIf { it > 0 } ?: list.measuredHeight
        if (listHeight <= 0) return

        val state = synchronized(states) { stateLocked(list) }
        val actionBar = actionBarProvider(list)
        val scrollOffset = resolveScrollOffset(list, methods, actionBar)
        val wasOpen = isTaskBarPulledDown(list, methods, scrollOffset, listHeight)
        state.wasHeaderOpenBeforeLayout = wasOpen
        state.expectedMinFooterHeight = 0
        state.shouldReanchorAfterLayout = false

        val realCount = readInt(methods.getRealCount, list).coerceAtLeast(0)
        if (wasOpen) {
            state.lastRealCount = realCount
            return
        }

        val density = list.resources.displayMetrics.density
        val defaultMinFooter = (56f * density + 0.5f).toInt()
        val tolerancePx = (36f * density + 0.5f).toInt()
        val currentFooterHeight = readInt(methods.getEmptyFooterHeight, list)
        if (realCount >= 16 && currentFooterHeight in (32f * density).toInt()..(160f * density).toInt()) {
            state.nativeMinFooterHeight = currentFooterHeight
        }
        val minFooterHeight = state.nativeMinFooterHeight.takeIf { it > 0 } ?: defaultMinFooter
        val viewportBelowHeader = (listHeight - scrollOffset).coerceAtLeast(minFooterHeight)
        val bannerHeight = readInt(methods.getBannerHeaderHeight, list).coerceAtLeast(0)
        val rowHeight = estimateRowHeight(list, density)
        val estimatedContentHeight = bannerHeight + realCount * rowHeight
        val needsShortFooter = estimatedContentHeight < viewportBelowHeader

        val now = SystemClock.uptimeMillis()
        val tabSwitching = now <= state.pendingTabSwitchUntilMs
        val prevCount = state.lastRealCount
        val countChanged = prevCount >= 0 && realCount != prevCount
        val countShrank = prevCount >= 0 && realCount < prevCount
        val firstSeenShort = prevCount < 0 && needsShortFooter
        val requiredShortFooter = if (needsShortFooter) {
            maxOf(minFooterHeight, viewportBelowHeader - estimatedContentHeight)
        } else {
            minFooterHeight
        }
        val footerTooShort = needsShortFooter && currentFooterHeight < (requiredShortFooter - tolerancePx)

        if (!tabSwitching && !countChanged && !firstSeenShort && !footerTooShort) return

        val spacer = findEmptyFooterSpacer(list, methods, state, currentFooterHeight)
        if (spacer != null) {
            val lp = spacer.layoutParams
            if (lp != null) {
                val shouldUpdate = if (needsShortFooter) {
                    lp.height < requiredShortFooter - tolerancePx ||
                        ((tabSwitching || countChanged || firstSeenShort) && lp.height < requiredShortFooter)
                } else {
                    (tabSwitching || countChanged) && lp.height > minFooterHeight + tolerancePx
                }
                if (shouldUpdate) {
                    lp.height = requiredShortFooter
                    spacer.layoutParams = lp
                    (spacer.parent as? View)?.forceLayout()
                    spacer.forceLayout()
                }
            }
            if (needsShortFooter) {
                state.expectedMinFooterHeight = (requiredShortFooter - tolerancePx).coerceAtLeast(minFooterHeight)
            }
        }

        val shouldAnchor = (tabSwitching && (countChanged || needsShortFooter)) ||
            (countShrank && needsShortFooter) ||
            firstSeenShort ||
            footerTooShort
        if (shouldAnchor && headerCount + realCount + footerCount > 1) {
            anchorAtTop(list, methods)
            state.shouldReanchorAfterLayout = true
        }
    }

    private fun onAfterLayout(list: ViewGroup) {
        val methods = methodsFor(list.javaClass)
        val state = synchronized(states) { states[list] } ?: return
        val realCount = readInt(methods.getRealCount, list).coerceAtLeast(0)
        val countChanged = state.lastRealCount >= 0 && realCount != state.lastRealCount
        state.lastRealCount = realCount
        if (state.wasHeaderOpenBeforeLayout) return

        val expectedMin = state.expectedMinFooterHeight
        if (expectedMin > 0) {
            val spacer = state.cachedSpacerRef?.get()
            val lp = spacer?.layoutParams
            if (lp != null && lp.height < expectedMin) {
                lp.height = expectedMin
                spacer.layoutParams = lp
                (spacer.parent as? View)?.requestLayout()
            }
        }

        if (state.shouldReanchorAfterLayout) {
            val actionBar = actionBarProvider(list)
            val scrollOffset = resolveScrollOffset(list, methods, actionBar)
            val listHeight = list.height.takeIf { it > 0 } ?: list.measuredHeight
            if (isTaskBarPulledDown(list, methods, scrollOffset, listHeight)) {
                anchorAtTop(list, methods)
                resetActionBarChrome(actionBar)
                list.post {
                    if (!enabledProvider() || !list.isAttachedToWindow) return@post
                    val bar = actionBarProvider(list)
                    val offset = resolveScrollOffset(list, methods, bar)
                    if (isTaskBarPulledDown(list, methods, offset, list.height)) {
                        anchorAtTop(list, methods)
                        resetActionBarChrome(bar)
                    }
                }
            } else if (countChanged) {
                state.pendingTabSwitchUntilMs = 0L
            }
        }
    }

    private fun anchorAtTop(list: ViewGroup, methods: ClassMethods) {
        if (methods.setSelectionWithOffset != null) {
            KavaReflector.invoke(methods.setSelectionWithOffset, list, 1)
        } else if (methods.setSelection != null) {
            KavaReflector.invoke(methods.setSelection, list, 1)
        }
    }

    private fun resetActionBarChrome(actionBar: View?) {
        val bar = actionBar ?: return
        if (bar.translationY != 0f) bar.translationY = 0f
        if (bar.alpha < 1f) bar.alpha = 1f
        if (bar.visibility != View.VISIBLE) bar.visibility = View.VISIBLE
    }

    private fun isTaskBarPulledDown(
        list: ViewGroup,
        methods: ClassMethods,
        scrollOffset: Int,
        listHeight: Int
    ): Boolean {
        if (list.childCount == 0) return false
        val firstPos = readInt(methods.getFirstVisiblePosition, list)
        if (firstPos != 0) return false
        val header0 = list.getChildAt(0) ?: return false
        val slop = (24f * list.resources.displayMetrics.density + 0.5f).toInt()
        return if (scrollOffset > 0) {
            header0.bottom > scrollOffset + slop
        } else {
            header0.bottom > (listHeight / 3).coerceAtLeast(slop)
        }
    }

    private fun resolveScrollOffset(list: ViewGroup, methods: ClassMethods, actionBar: View?): Int {
        val nativeOffset = readInt(methods.getScrollOffset, list)
        if (nativeOffset > 0) return nativeOffset
        val statusBarHeight = runCatching {
            val res = list.resources
            val id = res.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) res.getDimensionPixelSize(id) else 0
        }.getOrDefault(0)
        val actionBarHeight = actionBar?.height?.takeIf { it > 0 }
            ?: (48f * list.resources.displayMetrics.density + 0.5f).toInt()
        return statusBarHeight + actionBarHeight
    }

    private fun estimateRowHeight(list: ViewGroup, density: Float): Int {
        val fallback = (72f * density + 0.5f).toInt()
        val minRow = (56f * density + 0.5f).toInt()
        val maxRow = (88f * density + 0.5f).toInt()
        val count = list.childCount
        for (i in 1 until count) {
            val child = list.getChildAt(i) ?: continue
            val h = child.height
            if (h in minRow..maxRow) return h
        }
        return fallback
    }

    private fun findEmptyFooterSpacer(
        list: ViewGroup,
        methods: ClassMethods,
        state: GuardState,
        currentFooterHeight: Int
    ): View? {
        state.cachedSpacerRef?.get()?.let { cached ->
            if (cached.layoutParams != null) return cached
        }
        if (list is ListView) {
            val infos = footerInfosField?.let { KavaReflector.readField(it, list) as? List<*> }
            if (!infos.isNullOrEmpty()) {
                for (i in infos.lastIndex downTo 0) {
                    val info = infos[i] as? ListView.FixedViewInfo ?: continue
                    val wrapper = info.view as? ViewGroup ?: continue
                    if (wrapper.childCount == 1) {
                        val candidate = wrapper.getChildAt(0)
                        if (candidate.javaClass == View::class.java && candidate.layoutParams != null) {
                            state.cachedSpacerRef = WeakReference(candidate)
                            return candidate
                        }
                    }
                }
            }
        }
        var fallback: View? = null
        for (field in methods.viewFields) {
            val candidate = KavaReflector.readField(field, list) as? View ?: continue
            if (candidate.javaClass != View::class.java) continue
            val lp = candidate.layoutParams ?: continue
            val parent = candidate.parent as? ViewGroup ?: continue
            if (parent.childCount != 1) continue
            if (currentFooterHeight > 0 && lp.height == currentFooterHeight) {
                state.cachedSpacerRef = WeakReference(candidate)
                return candidate
            }
            if (fallback == null) fallback = candidate
        }
        if (fallback != null) state.cachedSpacerRef = WeakReference(fallback)
        return fallback
    }

    private fun methodsFor(clazz: Class<*>): ClassMethods = methodCache.getOrPut(clazz) {
        ClassMethods(
            getRealCount = KavaReflector.findMethodRecursive(clazz, "getRealCount"),
            getEmptyFooterHeight = KavaReflector.findMethodRecursive(clazz, "getEmptyFooterHeight"),
            getBannerHeaderHeight = KavaReflector.findMethodRecursive(clazz, "getBannerHeaderHeight"),
            getHeaderViewsCount = KavaReflector.findMethodRecursive(clazz, "getHeaderViewsCount"),
            getFooterViewsCount = KavaReflector.findMethodRecursive(clazz, "getFooterViewsCount"),
            getFirstVisiblePosition = KavaReflector.findMethodRecursive(clazz, "getFirstVisiblePosition"),
            getScrollOffset = KavaReflector.findMethodRecursive(clazz, "getScrollOffset"),
            setSelection = KavaReflector.findMethodRecursive(clazz, "setSelection", Int::class.javaPrimitiveType!!),
            setSelectionWithOffset = KavaReflector.findMethodRecursive(
                clazz,
                "setSelectionWithOffset",
                Int::class.javaPrimitiveType!!
            ),
            viewFields = KavaReflector.declaredFields(clazz).filter {
                !KavaReflector.isStatic(it) && it.type == View::class.java
            }
        )
    }

    private fun readInt(method: Method?, target: Any): Int =
        if (method == null) 0 else (KavaReflector.invoke(method, target) as? Int) ?: 0

    private fun stateLocked(list: View): GuardState = states.getOrPut(list) { GuardState() }
}
