package h.Hchat.hooks.items.quicktoolbar

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.RelativeLayout
import android.widget.ScrollView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import h.Hchat.hooks.items.custombottombar.CustomBottomBarFeature
import h.Hchat.ui.miuix.liquid.ChatBackdropBand
import h.Hchat.ui.miuix.liquid.ChatEmbeddedComposeOwner
import h.Hchat.ui.miuix.liquid.ChatFooterChromeCoordinator
import h.Hchat.ui.miuix.liquid.ChatLiquidGlassParams
import h.Hchat.ui.miuix.liquid.chatLiquidGlassBackground
import h.Hchat.ui.miuix.liquid.chatLiquidGlassDropShadow
import h.Hchat.ui.miuix.liquid.OpaqueViewBackdrop
import h.Hchat.ui.miuix.liquid.rememberChatFallbackSurfaceBrush
import h.Hchat.ui.miuix.liquid.rememberChatLiquidGlassHighlight
import h.Hchat.ui.miuix.liquid.rememberChatLiquidGlassRimBrush
import h.Hchat.ui.miuix.liquid.rememberChatLiquidGlassSurfaceBrush
import h.Hchat.ui.miuix.liquid.rememberOpaqueViewBackdrop
import h.Hchat.ui.miuix.liquid.resolveOpaqueChatBackgroundColor
import h.Hchat.utils.HLog
import java.lang.ref.WeakReference
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * Hosts floating miuix Liquid Glass quick-action pills above a [ChatFooter].
 *
 * Cooperates cleanly with the standalone `悬浮聊天底栏` and `悬浮聊天顶栏` features via
 * [ChatFooterChromeCoordinator], while remaining fully standalone.
 */
internal class QuickToolbarOverlay(
    private val chatFooter: View,
    initialConfig: QuickToolbarConfig
) {
    private val context: Context = chatFooter.context
    private val activity: Activity? = findActivity(context)
    private val owner = ChatEmbeddedComposeOwner()

    private var configState by mutableStateOf(initialConfig)
    private var itemsState by mutableStateOf<List<QuickToolbarItem>>(emptyList())
    private var backdropSourceState by mutableStateOf<View?>(null)
    private var scrollTrackState by mutableStateOf<View?>(null)
    private var isDarkState by mutableStateOf(false)
    private var backdropRefreshToken by mutableIntStateOf(0)
    private var cachedVisibleCount = 0
    private var attachedParentRef: WeakReference<ViewGroup>? = null
    private var hiddenFooterDividerRef: WeakReference<View>? = null
    private var originalFooterDividerVisibility: Int? = null
    private var attached = false
    private var contentBound = false
    private var destroyed = false
    private var windowBackgrounded = false
    private var layoutSyncScheduled = false

    private var fastPathValid = false
    private var lastAppliedConfig: QuickToolbarConfig? = null
    private var lastFooterW = -1
    private var lastFooterH = -1
    private var lastFooterLeft = Int.MIN_VALUE
    private var lastFooterTop = Int.MIN_VALUE
    private var lastFooterTransX = Float.NaN
    private var lastFooterTransY = Float.NaN
    private var lastParentTop = Int.MIN_VALUE
    private var lastParentTransY = Float.NaN
    private var lastHostH = -1
    private var lastFloatingActive = false
    private var lastAnchorInWindow: Int? = null

    private val tmpParentLoc = IntArray(2)
    private val tmpFooterLoc = IntArray(2)

    private val layoutSyncRunnable: Runnable = Runnable {
        layoutSyncScheduled = false
        if (!destroyed && attached) {
            updatePositionAndPadding()
        }
    }

    private val resumeRefreshRunnable: Runnable = Runnable {
        if (!destroyed && attached &&
            chatFooter.isAttachedToWindow &&
            chatFooter.windowVisibility == View.VISIBLE &&
            host.visibility == View.VISIBLE
        ) {
            fastPathValid = false
            updatePositionAndPadding()
            backdropRefreshToken++
        }
    }

    private val composeView = ComposeView(context).apply {
        owner.install(this)
        isFocusable = false
        isFocusableInTouchMode = false
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    }

    private val host: FrameLayout = object : FrameLayout(context) {
        init {
            tag = OVERLAY_TAG
            owner.install(this)
            clipChildren = false
            clipToPadding = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(
                composeView,
                LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                )
            )
        }

        private var trackingTouchGesture = false

        override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
            if (ev == null) return false
            val action = ev.actionMasked
            val maxHostHeightPx = (MAX_HOST_HEIGHT_DP * resources.displayMetrics.density).roundToInt()
            val canAcceptNewTouch = visibility == View.VISIBLE &&
                windowVisibility == View.VISIBLE &&
                alpha > 0.01f &&
                cachedVisibleCount > 0 &&
                width > 0 &&
                height > 0 &&
                height <= maxHostHeightPx

            if (action == MotionEvent.ACTION_DOWN) {
                trackingTouchGesture = false
                if (!canAcceptNewTouch) return false
                val x = ev.x
                val y = ev.y
                if (x < 0f || x > width.toFloat() || y < 0f || y > height.toFloat()) {
                    return false
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                val handled = super.dispatchTouchEvent(ev)
                if (handled) {
                    trackingTouchGesture = true
                } else {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                return handled
            }

            if (!trackingTouchGesture) {
                return false
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                trackingTouchGesture = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return super.dispatchTouchEvent(ev)
            }

            if (!canAcceptNewTouch) {
                trackingTouchGesture = false
                parent?.requestDisallowInterceptTouchEvent(false)
                val cancel = MotionEvent.obtain(ev).apply {
                    this.action = MotionEvent.ACTION_CANCEL
                }
                try {
                    super.dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
                return false
            }

            // Keep parent containers (e.g. WeChat SwipeBackLayout) from hijacking an active
            // horizontal toolbar drag, and do NOT drop ACTION_MOVE when the finger drifts
            // vertically outside this thin bar.
            parent?.requestDisallowInterceptTouchEvent(true)
            return super.dispatchTouchEvent(ev)
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (destroyed) return
            if (visibility != View.VISIBLE) {
                windowBackgrounded = true
                fastPathValid = false
                removeCallbacks(resumeRefreshRunnable)
            } else if (windowBackgrounded) {
                windowBackgrounded = false
                fastPathValid = false
                removeCallbacks(resumeRefreshRunnable)
                postOnAnimation(resumeRefreshRunnable)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            owner.install(this)
            owner.install(composeView)
            owner.installComposition(composeView)
            fastPathValid = false
            scheduleLayoutSync()
        }
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (!destroyed && attached && !canSkipPreDraw()) {
            updatePositionAndPadding()
        }
        true
    }

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        fastPathValid = false
        if (!destroyed && attached) {
            scheduleLayoutSync()
        }
    }

    fun updateConfig(config: QuickToolbarConfig) {
        checkMainThread()
        if (destroyed) return
        configState = config
        cachedVisibleCount = QuickToolbarSettings.sortAndFilter(itemsState, config) { it.key }.size
        fastPathValid = false
        if (!config.enabled) {
            hideAndRestore()
            return
        }
        if (chatFooter.windowVisibility != View.VISIBLE) {
            windowBackgrounded = true
            return
        }
        ensureMounted()
        updatePositionAndPadding()
    }

    fun updateItems(rawItems: List<QuickToolbarItem>) {
        checkMainThread()
        if (destroyed) return
        if (itemsState != rawItems) {
            itemsState = rawItems
            backdropRefreshToken++
        }
        cachedVisibleCount = QuickToolbarSettings.sortAndFilter(itemsState, configState) { it.key }.size
        fastPathValid = false
        if (!configState.enabled) {
            hideAndRestore()
            return
        }
        if (chatFooter.windowVisibility != View.VISIBLE) {
            windowBackgrounded = true
            return
        }
        ensureMounted()
        updatePositionAndPadding()
    }

    fun notifyConversationChanged() {
        checkMainThread()
        if (destroyed) return
        backdropRefreshToken++
        fastPathValid = false
        if (!configState.enabled) return
        if (chatFooter.windowVisibility != View.VISIBLE) {
            windowBackgrounded = true
            return
        }
        ensureMounted()
        updatePositionAndPadding()
    }

    fun notifyWindowResumed() {
        checkMainThread()
        if (destroyed || !configState.enabled) return
        if (!chatFooter.isAttachedToWindow || chatFooter.windowVisibility != View.VISIBLE) return
        fastPathValid = false
        if (!attached) {
            ensureMounted()
            updatePositionAndPadding()
            return
        }
        host.removeCallbacks(resumeRefreshRunnable)
        host.postOnAnimation(resumeRefreshRunnable)
    }

    fun destroy() {
        checkMainThread()
        if (destroyed) return
        destroyed = true
        fastPathValid = false
        windowBackgrounded = false
        layoutSyncScheduled = false
        host.removeCallbacks(layoutSyncRunnable)
        host.removeCallbacks(resumeRefreshRunnable)
        chatFooter.removeCallbacks(layoutSyncRunnable)
        detachListeners()
        ChatFooterChromeCoordinator.clearToolbar(chatFooter)
        restoreFooterDivider()
        (host.parent as? ViewGroup)?.removeView(host)
        attachedParentRef = null
        backdropSourceState = null
        scrollTrackState = null
        attached = false
        contentBound = false
        owner.clear(composeView)
        owner.clear(host)
        owner.destroy()
    }

    private fun scheduleLayoutSync() {
        if (destroyed || !attached || layoutSyncScheduled) return
        layoutSyncScheduled = true
        chatFooter.post(layoutSyncRunnable)
    }

    private fun hideAndRestore() {
        fastPathValid = false
        host.removeCallbacks(resumeRefreshRunnable)
        if (host.visibility != View.GONE) {
            host.visibility = View.GONE
        }
        ChatFooterChromeCoordinator.clearToolbar(chatFooter)
        restoreFooterDivider()
    }

    private fun ensureMounted() {
        if (destroyed || !chatFooter.isAttachedToWindow) return
        val overlayParent = findChatOverlayParent(chatFooter) ?: return
        val currentParent = host.parent as? ViewGroup
        if (currentParent !== overlayParent) {
            currentParent?.removeView(host)
            val lp = when (overlayParent) {
                is RelativeLayout -> RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    addRule(RelativeLayout.ALIGN_PARENT_TOP)
                }
                else -> FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                )
            }
            try {
                overlayParent.addView(host, lp)
            } catch (err: IllegalStateException) {
                HLog.e("[QuickToolbar] Skip incompatible overlay parent: ${overlayParent.javaClass.name}", err)
                return
            }
            attachedParentRef = WeakReference(overlayParent)
            contentBound = false
            fastPathValid = false
        }
        if (!attached) {
            attached = true
            attachListeners()
        }
        bindComposeContentIfNeeded(overlayParent)
    }

    private fun bindComposeContentIfNeeded(overlayParent: ViewGroup) {
        val footerMetrics = ChatFooterChromeCoordinator.footerMetrics(chatFooter)
        val contentSource = footerMetrics?.backdropSourceView
            ?: findChatBackdropSource(overlayParent, chatFooter)
        val scrollTrack = footerMetrics?.scrollTrackView
            ?: findScrollableChatList(overlayParent, chatFooter)
        if (backdropSourceState !== contentSource) {
            backdropSourceState = contentSource
        }
        if (scrollTrackState !== scrollTrack) {
            scrollTrackState = scrollTrack
        }
        val dark = isNightMode(activity ?: context)
        if (isDarkState != dark) {
            isDarkState = dark
        }
        if (contentBound) return

        contentBound = true
        owner.attach()
        composeView.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                val cfg = configState
                val visibleItems = remember(itemsState, cfg.itemOrder, cfg.hiddenItems) {
                    QuickToolbarSettings.sortAndFilter(itemsState, cfg) { it.key }
                }
                val sourceView = backdropSourceState
                val scrollView = scrollTrackState
                val isDark = isDarkState
                val refreshToken = backdropRefreshToken
                val fallbackBg = remember(isDark, sourceView) {
                    resolveOpaqueChatBackgroundColor(
                        sourceView ?: chatFooter,
                        isDark = isDark,
                        defaultColor = if (isDark) Color(0xFF111111) else Color(0xFFEDEDED)
                    )
                }
                MiuixTheme(
                    colors = if (isDark) darkColorScheme() else lightColorScheme()
                ) {
                    QuickToolbarBarContent(
                        sourceView = sourceView,
                        scrollTrackView = scrollView,
                        opaqueBackgroundColor = fallbackBg,
                        refreshToken = refreshToken,
                        items = visibleItems,
                        config = cfg,
                        isDark = isDark
                    )
                }
            }
        }
    }

    private fun attachListeners() {
        val vto = chatFooter.viewTreeObserver
        if (vto.isAlive) {
            vto.addOnPreDrawListener(preDrawListener)
        }
        chatFooter.addOnLayoutChangeListener(layoutListener)
        host.addOnLayoutChangeListener(layoutListener)
    }

    private fun detachListeners() {
        val vto = chatFooter.viewTreeObserver
        if (vto.isAlive) {
            vto.removeOnPreDrawListener(preDrawListener)
        }
        chatFooter.removeOnLayoutChangeListener(layoutListener)
        host.removeOnLayoutChangeListener(layoutListener)
    }

    private fun canSkipPreDraw(): Boolean {
        if (!fastPathValid || cachedVisibleCount <= 0) return false
        val parent = attachedParentRef?.get() ?: return false
        if (host.parent !== parent || host.visibility != View.VISIBLE) return false
        val cfg = configState
        if (!cfg.enabled || cfg != lastAppliedConfig) return false
        if (!chatFooter.isAttachedToWindow ||
            chatFooter.windowVisibility != View.VISIBLE ||
            !chatFooter.isShown ||
            chatFooter.visibility != View.VISIBLE ||
            chatFooter.alpha <= 0.01f
        ) {
            return false
        }
        if (backdropSourceState?.isAttachedToWindow != true) return false
        if (isNightMode(activity ?: context) != isDarkState) return false
        val floatingActive = ChatFooterChromeCoordinator.isFloatingFooterActive(chatFooter)
        val anchorInWindow = ChatFooterChromeCoordinator.floatingFooterTopAnchor(chatFooter)
        if (floatingActive != lastFloatingActive || anchorInWindow != lastAnchorInWindow) return false
        return chatFooter.width == lastFooterW &&
            chatFooter.height == lastFooterH &&
            chatFooter.left == lastFooterLeft &&
            chatFooter.top == lastFooterTop &&
            chatFooter.translationX == lastFooterTransX &&
            chatFooter.translationY == lastFooterTransY &&
            parent.top == lastParentTop &&
            parent.translationY == lastParentTransY &&
            host.height > 0 &&
            host.height == lastHostH
    }

    private fun isChatFooterOnScreen(): Boolean {
        if (!chatFooter.isAttachedToWindow ||
            chatFooter.windowVisibility != View.VISIBLE ||
            !chatFooter.isShown
        ) {
            return false
        }
        if (chatFooter.visibility != View.VISIBLE || chatFooter.alpha <= 0.01f) return false
        if (chatFooter.width <= 0 || chatFooter.height <= 0) return false
        val screenWidth = context.resources.displayMetrics.widthPixels
        chatFooter.getLocationInWindow(tmpFooterLoc)
        val left = tmpFooterLoc[0]
        val right = left + chatFooter.width
        return right > 0 && left < screenWidth
    }

    private fun updatePositionAndPadding() {
        val parent = attachedParentRef?.get() ?: return
        if (host.parent !== parent) return
        val cfg = configState
        if (!cfg.enabled || cachedVisibleCount <= 0 || !chatFooter.isAttachedToWindow) {
            hideAndRestore()
            return
        }
        // Preserve mounted overlay and list padding while the app is simply backgrounded (onStop)
        // so returning to foreground never triggers destructive teardown/re-layout/scroll-lock churn.
        if (chatFooter.windowVisibility != View.VISIBLE) {
            windowBackgrounded = true
            fastPathValid = false
            return
        }
        if (!isChatFooterOnScreen()) {
            hideAndRestore()
            return
        }

        val resumedFromBackground = windowBackgrounded
        if (resumedFromBackground) {
            windowBackgrounded = false
        }

        bindComposeContentIfNeeded(parent)
        if (host.visibility != View.VISIBLE) {
            host.visibility = View.VISIBLE
            backdropRefreshToken++
        } else if (resumedFromBackground) {
            host.removeCallbacks(resumeRefreshRunnable)
            host.postOnAnimation(resumeRefreshRunnable)
        }

        val footerMetrics = ChatFooterChromeCoordinator.footerMetrics(chatFooter)
        parent.getLocationInWindow(tmpParentLoc)
        chatFooter.getLocationInWindow(tmpFooterLoc)
        val density = context.resources.displayMetrics.density
        val gapPx = (cfg.bottomGap * density).roundToInt()
        val estimatedHeightPx = ((cfg.barHeight + SHADOW_PAD_TOP_DP + SHADOW_PAD_BOTTOM_DP) * density)
            .roundToInt()
            .coerceAtLeast(1)
        val hostHeight = host.height.takeIf { it > 0 } ?: estimatedHeightPx

        val anchorTopInWindow = footerMetrics?.topAnchorInWindow ?: tmpFooterLoc[1]
        val anchorTopInParent = (anchorTopInWindow - tmpParentLoc[1]).toFloat()
        val shadowBottomPadPx = SHADOW_PAD_BOTTOM_DP * density
        val targetY = (anchorTopInParent - hostHeight + shadowBottomPadPx - gapPx - host.top)
            .coerceAtLeast(-host.top.toFloat())
        if (host.translationY != targetY) {
            host.translationY = targetY
        }
        if (host.z <= chatFooter.z) {
            host.elevation = chatFooter.elevation + 2f * density
        }

        val list = footerMetrics?.scrollTrackView
            ?: scrollTrackState?.takeIf { it.isAttachedToWindow }
            ?: findScrollableChatList(parent, chatFooter)
        if (footerMetrics != null) {
            restoreFooterDivider()
        } else {
            hideFooterTopDividerIfPresent()
        }
        val toolbarStackPx = (hostHeight - shadowBottomPadPx.roundToInt() + gapPx).coerceAtLeast(0)
        ChatFooterChromeCoordinator.updateToolbar(
            chatFooter = chatFooter,
            active = true,
            scrollList = list,
            toolbarStackPx = toolbarStackPx
        )
        if (host.height > 0) {
            lastAppliedConfig = cfg
            lastFooterW = chatFooter.width
            lastFooterH = chatFooter.height
            lastFooterLeft = chatFooter.left
            lastFooterTop = chatFooter.top
            lastFooterTransX = chatFooter.translationX
            lastFooterTransY = chatFooter.translationY
            lastParentTop = parent.top
            lastParentTransY = parent.translationY
            lastHostH = host.height
            lastFloatingActive = footerMetrics?.floatingActive == true
            lastAnchorInWindow = footerMetrics?.topAnchorInWindow
            fastPathValid = true
        }
    }

    private fun hideFooterTopDividerIfPresent() {
        val existing = hiddenFooterDividerRef?.get()
        if (existing != null && existing.isAttachedToWindow) {
            if (existing.visibility != View.INVISIBLE) {
                existing.visibility = View.INVISIBLE
            }
            return
        }
        val divider = findFooterTopDivider(chatFooter) ?: return
        hiddenFooterDividerRef = WeakReference(divider)
        originalFooterDividerVisibility = divider.visibility
        divider.visibility = View.INVISIBLE
    }

    private fun restoreFooterDivider() {
        val divider = hiddenFooterDividerRef?.get()
        val originalVis = originalFooterDividerVisibility
        if (divider != null && originalVis != null) {
            divider.visibility = originalVis
        }
        hiddenFooterDividerRef = null
        originalFooterDividerVisibility = null
    }

    private fun findFooterTopDivider(root: View): View? {
        if (root !is ViewGroup || root.width <= 0) return null
        val minWidth = (root.width * 0.85f).toInt()
        fun walk(group: ViewGroup, depth: Int): View? {
            if (depth > 3) return null
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child.visibility != View.VISIBLE) continue
                if (child.top in 0..4 && child.height in 1..4 && child.width >= minWidth) {
                    return child
                }
                if (child is ViewGroup && child.top <= 4) {
                    walk(child, depth + 1)?.let { return it }
                }
            }
            return null
        }
        return walk(root, 0)
    }

    /**
     * Finds the chatting pane container strictly BELOW LauncherUI's home root.
     * Any ancestor that hosts the home bottom tab bar / floating bottom bar, or any single-child
     * ScrollView / BounceView subclass of FrameLayout, is rejected so we never throw
     * `ScrollView can host only one direct child` or draw over the home screen.
     */
    private fun findChatOverlayParent(footer: View): ViewGroup? {
        var current: View? = footer.parent as? View
        var fallback: ViewGroup? = null
        var depth = 0
        while (current is ViewGroup && depth < 6) {
            if (current.id == android.R.id.content) break
            if (containsLauncherHomeChrome(current)) break
            if (isSuitableOverlayContainer(current)) {
                if (fallback == null) fallback = current
                if (containsChattingContent(current) || findScrollableChatList(current, footer) != null) {
                    return current
                }
            }
            current = current.parent as? View
            depth++
        }
        return fallback
    }

    private fun isSuitableOverlayContainer(view: ViewGroup): Boolean {
        if (view !is FrameLayout && view !is RelativeLayout) return false
        if (view is ScrollView || view is HorizontalScrollView) return false
        var cls: Class<*>? = view.javaClass
        while (cls != null && cls != FrameLayout::class.java &&
            cls != RelativeLayout::class.java && cls != ViewGroup::class.java && cls != Any::class.java
        ) {
            val simple = cls.simpleName
            if (simple.contains("ScrollView", ignoreCase = true) ||
                simple.contains("BounceView", ignoreCase = true) ||
                simple.contains("ViewAnimator", ignoreCase = true) ||
                simple.contains("ViewSwitcher", ignoreCase = true)
            ) {
                return false
            }
            cls = cls.superclass
        }
        return true
    }

    private fun containsChattingContent(root: ViewGroup): Boolean {
        fun walk(group: ViewGroup, depth: Int): Boolean {
            if (depth > 3) return false
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child === host || child === chatFooter) continue
                if (child.javaClass.name.endsWith("ChattingContent")) return true
                if (child is ViewGroup && walk(child, depth + 1)) return true
            }
            return false
        }
        return walk(root, 0)
    }

    private fun containsLauncherHomeChrome(root: ViewGroup): Boolean {
        if (root.findViewWithTag<View>(CustomBottomBarFeature.FLOATING_BOTTOM_BAR_TAG) != null) {
            return true
        }
        fun walk(group: ViewGroup, depth: Int): Boolean {
            if (depth > 3) return false
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                val className = child.javaClass.name
                if (className.contains("LauncherUIBottomTabView") ||
                    className.contains("MainTabUI")
                ) {
                    return true
                }
                if (child is ViewGroup && child !== chatFooter && walk(child, depth + 1)) {
                    return true
                }
            }
            return false
        }
        return walk(root, 0)
    }

    private fun findChatBackdropSource(overlayParent: ViewGroup, footer: View): View? {
        // In WeChat 8.0.49 & 8.0.81, ChattingContent (wallpaper + MMChattingListView) is the
        // direct sibling of ChatFooter inside ChattingScrollLayout.
        val footerParent = footer.parent as? ViewGroup
        if (footerParent != null) {
            for (index in 0 until footerParent.childCount) {
                val sibling = footerParent.getChildAt(index)
                if (sibling === footer || sibling === host || sibling.visibility != View.VISIBLE) continue
                if (sibling.javaClass.name.endsWith("ChattingContent")) return sibling
            }
            for (index in 0 until footerParent.childCount) {
                val sibling = footerParent.getChildAt(index)
                if (sibling === footer || sibling === host || sibling.visibility != View.VISIBLE) continue
                if (containsScrollableList(sibling)) return sibling
            }
        }
        for (index in 0 until overlayParent.childCount) {
            val child = overlayParent.getChildAt(index)
            if (child === host || child === footer || child.visibility != View.VISIBLE) continue
            if (isDescendant(child, host) || isDescendant(child, footer)) continue
            if (containsScrollableList(child)) return child
        }
        return findScrollableChatList(overlayParent, footer)
            ?.takeUnless { isDescendant(it, host) }
    }

    private fun findScrollableChatList(root: ViewGroup, footer: View): View? {
        var best: View? = null
        var bestArea = 0L
        fun walk(view: View) {
            if (view === host || view === footer || isDescendant(footer, view)) return
            if (view.visibility != View.VISIBLE) return
            val isList = view is AbsListView || isRecyclerView(view)
            if (isList) {
                val area = view.width.toLong() * view.height.toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = view
                }
                return
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))
                }
            }
        }
        walk(root)
        return best
    }

    private fun containsScrollableList(view: View): Boolean {
        if (view is AbsListView || isRecyclerView(view)) return true
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                if (containsScrollableList(view.getChildAt(index))) return true
            }
        }
        return false
    }

    private fun isRecyclerView(view: View): Boolean {
        var current: Class<*>? = view.javaClass
        while (current != null && current != ViewGroup::class.java && current != Any::class.java) {
            if (current.simpleName.endsWith("RecyclerView")) return true
            current = current.superclass
        }
        return false
    }

    private fun isDescendant(ancestor: View, target: View): Boolean {
        var current: Any? = target
        while (current is View) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
    }

    private fun findActivity(ctx: Context): Activity? {
        var current: Context? = ctx
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun isNightMode(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper())
    }

    companion object {
        const val OVERLAY_TAG = "Hchat_QuickToolbarOverlay"
    }
}

private const val SHADOW_PAD_TOP_DP = 6f
private const val SHADOW_PAD_BOTTOM_DP = 4f
private const val MAX_HOST_HEIGHT_DP = 120f

@Composable
private fun QuickToolbarBarContent(
    sourceView: View?,
    scrollTrackView: View?,
    opaqueBackgroundColor: Color,
    refreshToken: Int,
    items: List<QuickToolbarItem>,
    config: QuickToolbarConfig,
    isDark: Boolean
) {
    if (items.isEmpty()) return
    val chipShape = remember(config.cornerRadius) { RoundedCornerShape(config.cornerRadius.dp) }
    val effectiveGlass = config.glassEnabled && Build.VERSION.SDK_INT >= 33 && sourceView != null
    val tintAlpha = (config.glassAlpha / 100f).coerceIn(0f, 1f)
    val topSurfaceColor = if (isDark) {
        Color(0xFF2C2C2E).copy(alpha = (tintAlpha * 0.95f).coerceIn(0.06f, 0.92f))
    } else {
        Color.White.copy(alpha = (tintAlpha * 0.90f).coerceIn(0.06f, 0.92f))
    }
    val bottomSurfaceColor = if (isDark) {
        Color(0xFF1C1C1E).copy(alpha = (tintAlpha * 0.68f).coerceIn(0.04f, 0.88f))
    } else {
        Color(0xFFF0F2F7).copy(alpha = (tintAlpha * 0.52f).coerceIn(0.04f, 0.88f))
    }
    val pressedSurfaceColor = if (isDark) {
        Color.White.copy(alpha = 0.22f)
    } else {
        Color.White.copy(alpha = 0.88f)
    }
    val rimBrush = rememberChatLiquidGlassRimBrush(isDark)
    val surfaceBrush = rememberChatLiquidGlassSurfaceBrush(topSurfaceColor, bottomSurfaceColor)
    val fallbackSurfaceBrush = rememberChatFallbackSurfaceBrush(topSurfaceColor, bottomSurfaceColor)
    val glassParams = remember(config.blurRadius, config.refraction, config.dispersion) {
        ChatLiquidGlassParams(
            blurRadiusDp = config.blurRadius,
            refractionDp = config.refraction,
            dispersion = config.dispersion
        )
    }
    val labelColor = if (isDark) Color(0xFFF2F2F7) else Color(0xFF1C1C1E)

    val backdrop = if (effectiveGlass) {
        rememberOpaqueViewBackdrop(
            sourceView = sourceView,
            scrollTrackView = scrollTrackView,
            fillColorArgb = opaqueBackgroundColor.toArgb(),
            blurRadiusDp = config.blurRadius,
            band = ChatBackdropBand.BOTTOM,
            refreshToken = refreshToken
        )
    } else {
        null
    }
    val highlight = if (effectiveGlass) {
        rememberChatLiquidGlassHighlight(alpha = if (isDark) 0.55f else 0.90f)
    } else {
        null
    }

    val horizontalMargin = config.horizontalMargin.dp
    val pillHeightDp = config.barHeight.coerceIn(
        QuickToolbarSettings.MIN_BAR_HEIGHT,
        QuickToolbarSettings.MAX_BAR_HEIGHT
    )
    val clampedIconSizeDp = config.iconSize.coerceAtMost((pillHeightDp - 10).coerceAtLeast(12))

    val scrollState = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalMargin),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(
                    start = 10.dp,
                    end = 10.dp,
                    top = SHADOW_PAD_TOP_DP.dp,
                    bottom = SHADOW_PAD_BOTTOM_DP.dp
                ),
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.Start),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEach { item ->
                key(item.key) {
                    QuickToolbarChip(
                        item = item,
                        chipShape = chipShape,
                        pillHeightDp = pillHeightDp,
                        iconSizeDp = clampedIconSizeDp,
                        showLabel = config.showLabels,
                        backdrop = backdrop,
                        highlight = highlight,
                        glassParams = glassParams,
                        hapticEnabled = config.hapticEnabled,
                        surfaceBrush = surfaceBrush,
                        fallbackSurfaceBrush = fallbackSurfaceBrush,
                        pressedSurfaceColor = pressedSurfaceColor,
                        rimBrush = rimBrush,
                        labelColor = labelColor,
                        isDark = isDark
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickToolbarChip(
    item: QuickToolbarItem,
    chipShape: RoundedCornerShape,
    pillHeightDp: Int,
    iconSizeDp: Int,
    showLabel: Boolean,
    backdrop: OpaqueViewBackdrop?,
    highlight: Highlight?,
    glassParams: ChatLiquidGlassParams,
    hapticEnabled: Boolean,
    surfaceBrush: Brush,
    fallbackSurfaceBrush: Brush,
    pressedSurfaceColor: Color,
    rimBrush: Brush,
    labelColor: Color,
    isDark: Boolean
) {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val sizeModifier = if (showLabel) {
        Modifier
            .height(pillHeightDp.dp)
            .padding(start = 10.dp, end = 11.dp)
    } else {
        Modifier.size(pillHeightDp.dp)
    }

    Box(
        modifier = Modifier
            .graphicsLayer {
                val scale = if (pressed) 0.92f else 1f
                scaleX = scale
                scaleY = scale
            }
            .chatLiquidGlassDropShadow(
                shape = chipShape,
                isDark = isDark,
                shadowRadius = 5.dp,
                shadowAlphaLight = 0.08f,
                shadowAlphaDark = 0.24f
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .chatLiquidGlassBackground(
                    shape = chipShape,
                    backdrop = backdrop,
                    highlight = highlight,
                    params = glassParams,
                    surfaceBrush = surfaceBrush,
                    fallbackSurfaceBrush = fallbackSurfaceBrush,
                    rimBrush = rimBrush,
                    borderWidth = 0.6.dp
                )
        )
        Box(
            modifier = Modifier
                .clip(chipShape)
                .then(
                    if (pressed) Modifier.background(pressedSurfaceColor) else Modifier
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        }
                        item.onClick()
                    }
                )
                .then(sizeModifier),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                val icon = item.icon
                if (icon != null) {
                    Image(
                        bitmap = icon,
                        contentDescription = item.label,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(iconSizeDp.dp)
                    )
                } else {
                    BasicText(
                        text = item.label.take(1),
                        style = TextStyle(
                            color = labelColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                    )
                }
                if (showLabel) {
                    Spacer(modifier = Modifier.width(4.5.dp))
                    BasicText(
                        text = item.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = labelColor.copy(alpha = 0.94f),
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                    )
                }
            }
        }
    }
}
