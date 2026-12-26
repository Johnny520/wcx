package h.Hchat.hooks.items.floatingchattopbar

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import h.Hchat.hooks.items.custombottombar.CustomBottomBarFeature
import h.Hchat.ui.miuix.liquid.ChatBackdropBand
import h.Hchat.ui.miuix.liquid.ChatEmbeddedComposeOwner
import h.Hchat.ui.miuix.liquid.ChatFooterChromeCoordinator
import h.Hchat.ui.miuix.liquid.ChatLiquidGlassParams
import h.Hchat.ui.miuix.liquid.chatLiquidGlassBackground
import h.Hchat.ui.miuix.liquid.chatLiquidGlassDropShadow
import h.Hchat.ui.miuix.liquid.rememberChatFallbackSurfaceBrush
import h.Hchat.ui.miuix.liquid.rememberChatLiquidGlassHighlight
import h.Hchat.ui.miuix.liquid.rememberChatLiquidGlassRimBrush
import h.Hchat.ui.miuix.liquid.rememberChatLiquidGlassSurfaceBrush
import h.Hchat.ui.miuix.liquid.rememberOpaqueViewBackdrop
import h.Hchat.ui.miuix.liquid.resolveOpaqueChatBackgroundColor
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

@Immutable
private data class TopBarGlassCapsule(
    val slot: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val cornerRadiusPx: Float
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

private data class ChatTopBarViewRefs(
    val chatFooter: ViewGroup,
    val chattingContent: ViewGroup?,
    val scrollList: View?,
    val contentHost: ViewGroup?,
    val chattingUILayout: ViewGroup?,
    val actionBarContainer: ViewGroup?,
    val actionBarOverlayLayout: ViewGroup?,
    val overlayContentFrame: ViewGroup?,
    val overlayBodyAncestors: List<ViewGroup>,
    val toolbar: ViewGroup?,
    val customRoot: ViewGroup?,
    val actionMenuView: ViewGroup?,
    val statusBarLayout: ViewGroup?,
    val actionBarInChattingLayout: Boolean
)

/**
 * Turns WeChat's chat top bar (`ActionBarContainer` + `Toolbar`) into Telegram-style
 * floating rounded translucent Liquid Glass capsules (back+unread pill, centered title pill,
 * right action pill — or one unified floating bar) over the extended `ChattingContent`.
 *
 * Structural view resolution only — verified on WeChat 8.0.49 and 8.0.81 layout trees,
 * supporting both embedded `LauncherUI` chats and standalone `ChattingUI` activities.
 */
internal class FloatingChatTopBarController(
    private val chatFooter: View,
    initialConfig: FloatingChatTopBarConfig
) {
    private val context: Context = chatFooter.context
    private val activity: Activity? = findActivity(context)
    private val owner = ChatEmbeddedComposeOwner()
    private val bannerOwner = ChatEmbeddedComposeOwner()

    private var configState by mutableStateOf(initialConfig)
    private var capsulesState by mutableStateOf<List<TopBarGlassCapsule>>(emptyList())
    private var bannerCapsulesState by mutableStateOf<List<TopBarGlassCapsule>>(emptyList())
    private var isDarkState by mutableStateOf(false)
    private var sourceViewState by mutableStateOf<View?>(null)
    private var scrollTrackState by mutableStateOf<View?>(null)
    private var backdropRefreshToken by mutableIntStateOf(0)
    private var refsCache: ChatTopBarViewRefs? = null
    private var refsChildSnapshot = -1

    private var attached = false
    private var active = false
    private var destroyed = false
    private var contentBound = false
    private var bannerContentBound = false
    private var windowBackgrounded = false
    private var layoutSyncScheduled = false
    private var titleLayoutMutatedThisPass = false
    private var toolbarPaddingMutatedThisPass = false
    private var skippedPreDrawForTitleAlignCount = 0

    private var fastPathValid = false
    private var lastAppliedConfig: FloatingChatTopBarConfig? = null
    private var lastBarW = -1
    private var lastBarH = -1
    private var lastBarLeft = Int.MIN_VALUE
    private var lastBarTop = Int.MIN_VALUE
    private var lastBarTransY = Float.NaN
    private var lastToolbarW = -1
    private var lastToolbarH = -1
    private var lastFooterW = -1
    private var lastFooterLeft = Int.MIN_VALUE
    private var lastFooterTransX = Float.NaN
    private var lastFooterTransY = Float.NaN
    private var lastCustomChildCount = -1
    private var lastMenuChildCount = -1
    private var lastTitleSignature = 0
    private var lastContentTopSignature = 0
    private var lastContentSigCheckMs = 0L
    private var observedActionBarRef: WeakReference<View>? = null
    private var observedToolbarRef: WeakReference<View>? = null
    private var observedContentHostRef: WeakReference<View>? = null
    private var observedContentRef: WeakReference<View>? = null
    private var observedTopBannerRef: WeakReference<View>? = null

    private val savedBackgrounds = WeakHashMap<View, SavedBackground>()
    private val savedPaddings = WeakHashMap<View, SavedPadding>()
    private val savedStatusBarTopPaddings = WeakHashMap<ViewGroup, Int>()
    private val savedBodyTopPaddings = WeakHashMap<ViewGroup, Int>()
    private val forcedOverlayLayouts = WeakHashMap<ViewGroup, Boolean>()
    private val savedWillNotDraw = WeakHashMap<View, Boolean>()
    private val savedMargins = WeakHashMap<View, SavedMargin>()
    private val savedWidths = WeakHashMap<View, Int>()
    private val savedLinearGravities = WeakHashMap<LinearLayout, Int>()
    private val savedRelativeGravities = WeakHashMap<RelativeLayout, Int>()
    private val savedTextGravities = WeakHashMap<TextView, Int>()
    private val savedContentTopMargins = WeakHashMap<View, Int>()
    private val savedClipChildren = WeakHashMap<ViewGroup, Boolean>()
    private val savedClipToPadding = WeakHashMap<ViewGroup, Boolean>()
    private val savedElevation = WeakHashMap<View, Float>()
    private val savedTranslationY = WeakHashMap<View, Float>()
    private val savedTranslationZ = WeakHashMap<View, Float>()
    private val savedOutlineProviders = WeakHashMap<View, ViewOutlineProvider?>()
    private val savedStatusBarLayouts = WeakHashMap<ViewGroup, Int>()
    private var hiddenDividerRef: WeakReference<View>? = null
    private var originalDividerVisibility: Int? = null

    private val tmpBarLoc = IntArray(2)
    private val tmpLoc = IntArray(2)

    private val layoutSyncRunnable = Runnable {
        layoutSyncScheduled = false
        if (!destroyed && attached) {
            val cached = refsCache
            val pendingLayout = chatFooter.isLayoutRequested ||
                cached?.actionBarContainer?.isLayoutRequested == true ||
                cached?.toolbar?.isLayoutRequested == true ||
                cached?.customRoot?.isLayoutRequested == true
            if (pendingLayout) {
                fastPathValid = false
                return@Runnable
            }
            applyCurrentState()
        }
    }

    private val resumeRefreshRunnable = Runnable {
        if (!destroyed && attached &&
            chatFooter.isAttachedToWindow &&
            chatFooter.windowVisibility == View.VISIBLE &&
            active
        ) {
            fastPathValid = false
            applyCurrentState()
            backdropRefreshToken++
        }
    }

    private val composeView = ComposeView(context).apply {
        owner.install(this)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    }

    private val host = object : FrameLayout(context) {
        init {
            tag = TOPBAR_GLASS_HOST_TAG
            owner.install(this)
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(
                composeView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.FILL)
            )
        }

        override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false
        override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false
        override fun onTouchEvent(event: MotionEvent?): Boolean = false

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Never inflate wrap_content ActionBarContainer height during FrameLayout pass 1.
            if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
                setMeasuredDimension(0, 0)
                return
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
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
        }
    }

    private val bannerComposeView = ComposeView(context).apply {
        bannerOwner.install(this)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    }

    private val bannerHost = object : FrameLayout(context) {
        init {
            tag = TOP_BANNER_GLASS_HOST_TAG
            bannerOwner.install(this)
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(
                bannerComposeView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.FILL)
            )
        }

        override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false
        override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false
        override fun onTouchEvent(event: MotionEvent?): Boolean = false

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            bannerOwner.install(this)
            bannerOwner.install(bannerComposeView)
            bannerOwner.installComposition(bannerComposeView)
        }
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (!destroyed && attached) {
            observedTopBannerRef?.get()?.let(::suppressBannerDropInAnimation)
            if (!canSkipPreDraw()) {
                applyCurrentState()
                if (titleLayoutMutatedThisPass && skippedPreDrawForTitleAlignCount < MAX_PRE_DRAW_SKIPS) {
                    skippedPreDrawForTitleAlignCount++
                    return@OnPreDrawListener false
                }
            }
        }
        skippedPreDrawForTitleAlignCount = 0
        true
    }

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        fastPathValid = false
        if (!destroyed && attached) {
            scheduleLayoutSync()
        }
    }

    fun updateConfig(config: FloatingChatTopBarConfig) {
        checkMainThread()
        if (destroyed) return
        configState = config
        fastPathValid = false
        if (!config.enabled) {
            detachListeners()
            attached = false
            restore()
            return
        }
        if (!attached && chatFooter.isAttachedToWindow) {
            attached = true
            attachListeners()
        }
        applyCurrentState()
    }

    fun notifyConversationChanged() {
        checkMainThread()
        if (destroyed || !configState.enabled) return
        refsCache = null
        fastPathValid = false
        skippedPreDrawForTitleAlignCount = 0
        backdropRefreshToken++
        if (!attached && chatFooter.isAttachedToWindow) {
            attached = true
            attachListeners()
        }
        scheduleLayoutSync()
    }

    fun notifyWindowResumed() {
        checkMainThread()
        if (destroyed || !attached || !configState.enabled) return
        if (chatFooter.windowVisibility != View.VISIBLE) return
        fastPathValid = false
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
        host.removeCallbacks(resumeRefreshRunnable)
        chatFooter.removeCallbacks(layoutSyncRunnable)
        detachListeners()
        attached = false
        restore()
        (host.parent as? ViewGroup)?.removeView(host)
        (bannerHost.parent as? ViewGroup)?.removeView(bannerHost)
        refsCache = null
        sourceViewState = null
        scrollTrackState = null
        bannerContentBound = false
        owner.clear(composeView)
        owner.clear(host)
        owner.destroy()
        bannerOwner.clear(bannerComposeView)
        bannerOwner.clear(bannerHost)
        bannerOwner.destroy()
    }

    private fun scheduleLayoutSync() {
        if (destroyed || !attached || layoutSyncScheduled) return
        layoutSyncScheduled = true
        chatFooter.post(layoutSyncRunnable)
    }

    private fun attachListeners() {
        val vto = chatFooter.viewTreeObserver
        if (vto.isAlive) {
            vto.addOnPreDrawListener(preDrawListener)
        }
        chatFooter.addOnLayoutChangeListener(layoutListener)
    }

    private fun detachListeners() {
        val vto = chatFooter.viewTreeObserver
        if (vto.isAlive) {
            vto.removeOnPreDrawListener(preDrawListener)
        }
        chatFooter.removeOnLayoutChangeListener(layoutListener)
        detachObservedBarListeners()
    }

    private fun observeBarLayout(refs: ChatTopBarViewRefs, actionBar: ViewGroup, toolbar: ViewGroup) {
        if (observedActionBarRef?.get() !== actionBar) {
            observedActionBarRef?.get()?.removeOnLayoutChangeListener(layoutListener)
            actionBar.addOnLayoutChangeListener(layoutListener)
            observedActionBarRef = WeakReference(actionBar)
        }
        if (observedToolbarRef?.get() !== toolbar) {
            observedToolbarRef?.get()?.removeOnLayoutChangeListener(layoutListener)
            toolbar.addOnLayoutChangeListener(layoutListener)
            observedToolbarRef = WeakReference(toolbar)
        }
        val contentHost = refs.contentHost
        if (observedContentHostRef?.get() !== contentHost) {
            observedContentHostRef?.get()?.removeOnLayoutChangeListener(layoutListener)
            contentHost?.addOnLayoutChangeListener(layoutListener)
            observedContentHostRef = contentHost?.let(::WeakReference)
        }
        val content = refs.chattingContent
        if (observedContentRef?.get() !== content) {
            observedContentRef?.get()?.removeOnLayoutChangeListener(layoutListener)
            content?.addOnLayoutChangeListener(layoutListener)
            observedContentRef = content?.let(::WeakReference)
        }
    }

    private fun observeTopBanner(banner: View?) {
        if (observedTopBannerRef?.get() === banner) return
        observedTopBannerRef?.get()?.removeOnLayoutChangeListener(layoutListener)
        banner?.addOnLayoutChangeListener(layoutListener)
        observedTopBannerRef = banner?.let(::WeakReference)
    }

    private fun detachObservedBarListeners() {
        observedActionBarRef?.get()?.removeOnLayoutChangeListener(layoutListener)
        observedActionBarRef = null
        observedToolbarRef?.get()?.removeOnLayoutChangeListener(layoutListener)
        observedToolbarRef = null
        observedContentHostRef?.get()?.removeOnLayoutChangeListener(layoutListener)
        observedContentHostRef = null
        observedContentRef?.get()?.removeOnLayoutChangeListener(layoutListener)
        observedContentRef = null
        observedTopBannerRef?.get()?.removeOnLayoutChangeListener(layoutListener)
        observedTopBannerRef = null
    }

    private fun canSkipPreDraw(): Boolean {
        if (!fastPathValid || !active) return false
        val config = configState
        if (!config.enabled || config != lastAppliedConfig) return false
        if (!chatFooter.isAttachedToWindow ||
            chatFooter.windowVisibility != View.VISIBLE ||
            !chatFooter.isShown ||
            chatFooter.visibility != View.VISIBLE ||
            chatFooter.alpha <= 0.01f
        ) {
            return false
        }
        val refs = refsCache ?: return false
        val actionBar = refs.actionBarContainer ?: return false
        val toolbar = refs.toolbar ?: return false
        if (!actionBar.isAttachedToWindow || !actionBar.isShown || actionBar.visibility != View.VISIBLE) {
            return false
        }
        if (!toolbar.isAttachedToWindow || refsChildSnapshot != toolbar.childCount) return false
        if (host.parent !== actionBar || host.visibility != View.VISIBLE) return false
        val content = refs.chattingContent ?: return false
        if (!content.isAttachedToWindow || refs.scrollList?.isAttachedToWindow != true) {
            return false
        }
        if (!refs.actionBarInChattingLayout) {
            val overlay = refs.actionBarOverlayLayout ?: return false
            if (!overlay.isAttachedToWindow) return false
            if (refs.overlayBodyAncestors.any { it.paddingTop != 0 }) return false
            val contentFrameTop =
                (refs.overlayContentFrame?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
            if (actionBar.height > 0 && contentFrameTop >= (actionBar.height * 0.7f).roundToInt()) {
                return false
            }
        }
        val statusBarLayout = refs.statusBarLayout
        if (config.extendStatusBar &&
            statusBarLayout != null &&
            savedStatusBarLayouts.containsKey(statusBarLayout) &&
            statusBarLayout.paddingTop != 0
        ) {
            return false
        }
        if (isNightMode(activity ?: context) != isDarkState) return false
        if (chatFooter.width != lastFooterW ||
            chatFooter.left != lastFooterLeft ||
            chatFooter.translationX != lastFooterTransX ||
            chatFooter.translationY != lastFooterTransY ||
            actionBar.width != lastBarW ||
            actionBar.height != lastBarH ||
            actionBar.left != lastBarLeft ||
            actionBar.top != lastBarTop ||
            actionBar.translationY != lastBarTransY ||
            toolbar.width != lastToolbarW ||
            toolbar.height != lastToolbarH ||
            (refs.customRoot?.childCount ?: -1) != lastCustomChildCount ||
            (refs.actionMenuView?.childCount ?: -1) != lastMenuChildCount ||
            computeTitleSignature(refs.customRoot) != lastTitleSignature
        ) {
            return false
        }
        val now = SystemClock.uptimeMillis()
        if ((now - lastContentSigCheckMs) >= CONTENT_SIG_CHECK_INTERVAL_MS) {
            lastContentSigCheckMs = now
            if (computeContentTopSignature(refs.contentHost, content, refs.scrollList) != lastContentTopSignature) {
                return false
            }
        }
        return true
    }

    private fun recordFastPathSnapshot(
        refs: ChatTopBarViewRefs,
        actionBar: ViewGroup,
        toolbar: ViewGroup,
        config: FloatingChatTopBarConfig
    ) {
        lastAppliedConfig = config
        lastFooterW = chatFooter.width
        lastFooterLeft = chatFooter.left
        lastFooterTransX = chatFooter.translationX
        lastFooterTransY = chatFooter.translationY
        lastBarW = actionBar.width
        lastBarH = actionBar.height
        lastBarLeft = actionBar.left
        lastBarTop = actionBar.top
        lastBarTransY = actionBar.translationY
        lastToolbarW = toolbar.width
        lastToolbarH = toolbar.height
        lastCustomChildCount = refs.customRoot?.childCount ?: -1
        lastMenuChildCount = refs.actionMenuView?.childCount ?: -1
        lastTitleSignature = computeTitleSignature(refs.customRoot)
        lastContentTopSignature = computeContentTopSignature(
            refs.contentHost,
            refs.chattingContent,
            refs.scrollList
        )
        lastContentSigCheckMs = SystemClock.uptimeMillis()
        fastPathValid = true
    }

    private fun computeTitleSignature(customRoot: ViewGroup?): Int {
        if (customRoot == null) return 0
        var sig = 17
        fun walk(v: View, depth: Int) {
            if (depth > 4 || v.visibility != View.VISIBLE) return
            if (v is TextView) {
                sig = sig * 31 + (v.text?.hashCode() ?: 0)
                sig = sig * 31 + v.width
                sig = sig * 31 + v.left
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i), depth + 1)
                }
            }
        }
        walk(customRoot, 0)
        return sig
    }

    private fun isChatOnScreen(): Boolean {
        if (!chatFooter.isAttachedToWindow ||
            chatFooter.windowVisibility != View.VISIBLE ||
            !chatFooter.isShown
        ) {
            return false
        }
        if (chatFooter.visibility != View.VISIBLE || chatFooter.alpha <= 0.01f) return false
        if (chatFooter.width <= 0 || chatFooter.height <= 0) return false
        val screenWidth = context.resources.displayMetrics.widthPixels
        chatFooter.getLocationInWindow(tmpLoc)
        val left = tmpLoc[0]
        val right = left + chatFooter.width
        return right > 0 && left < screenWidth
    }

    private fun applyCurrentState() {
        titleLayoutMutatedThisPass = false
        toolbarPaddingMutatedThisPass = false
        val config = configState
        val footerGroup = chatFooter as? ViewGroup ?: run {
            restore()
            return
        }
        if (!config.enabled || !footerGroup.isAttachedToWindow) {
            restore()
            return
        }
        // Preserve floating top bar layout while WeChat is backgrounded (onStop) so
        // foreground return never tears down ActionBar/statusBar/list padding.
        if (footerGroup.windowVisibility != View.VISIBLE) {
            windowBackgrounded = true
            fastPathValid = false
            return
        }
        val refs = getOrResolveRefs(footerGroup)
        val actionBar = refs.actionBarContainer
        val toolbar = refs.toolbar
        val shouldEnable = isChatOnScreen() &&
            actionBar != null &&
            actionBar.isShown &&
            actionBar.visibility == View.VISIBLE &&
            toolbar != null &&
            refs.chattingContent != null
        if (!shouldEnable) {
            restore()
            return
        }

        val resumedFromBackground = windowBackgrounded
        if (resumedFromBackground) {
            windowBackgrounded = false
        }

        val wasActive = active
        isDarkState = isNightMode(activity ?: context)
        observeBarLayout(refs, actionBar, toolbar)
        ensureHostMounted(actionBar)
        if (!wasActive) {
            backdropRefreshToken++
        } else if (resumedFromBackground) {
            host.removeCallbacks(resumeRefreshRunnable)
            host.postOnAnimation(resumeRefreshRunnable)
        }
        applyVisualMutations(refs, config)
        hideTopBarBottomDividerIfPresent(actionBar)
        bindComposeContentIfNeeded(refs)
        val capsuleBottomLocal = updateCapsules(refs, config)
        val topCoverPx = applyTopOverlap(refs, config, capsuleBottomLocal)
        ChatFooterChromeCoordinator.updateTopBar(
            chatFooter = footerGroup,
            active = true,
            topCoverPx = topCoverPx,
            scrollList = refs.scrollList
        )
        active = true
        if (titleLayoutMutatedThisPass) {
            fastPathValid = false
        } else {
            recordFastPathSnapshot(refs, actionBar, toolbar, config)
        }
    }

    private fun restore() {
        fastPathValid = false
        host.removeCallbacks(resumeRefreshRunnable)
        detachObservedBarListeners()
        val hadMutations = active || host.parent != null || bannerHost.parent != null ||
            savedBackgrounds.isNotEmpty() ||
            savedMargins.isNotEmpty() || savedContentTopMargins.isNotEmpty() ||
            savedPaddings.isNotEmpty() || savedStatusBarTopPaddings.isNotEmpty() ||
            savedBodyTopPaddings.isNotEmpty() || forcedOverlayLayouts.isNotEmpty() ||
            savedWillNotDraw.isNotEmpty() || savedWidths.isNotEmpty() ||
            savedLinearGravities.isNotEmpty() || savedRelativeGravities.isNotEmpty() ||
            savedTextGravities.isNotEmpty() || savedClipChildren.isNotEmpty() ||
            savedClipToPadding.isNotEmpty() || savedElevation.isNotEmpty() ||
            savedTranslationY.isNotEmpty() || savedTranslationZ.isNotEmpty() ||
            savedOutlineProviders.isNotEmpty() || savedStatusBarLayouts.isNotEmpty() ||
            hiddenDividerRef != null
        ChatFooterChromeCoordinator.clearTopBar(chatFooter)
        if (!hadMutations) return

        active = false
        capsulesState = emptyList()
        bannerCapsulesState = emptyList()
        if (host.visibility != View.GONE) {
            host.visibility = View.GONE
        }
        if (bannerHost.visibility != View.GONE) {
            bannerHost.visibility = View.GONE
        }
        restoreDivider()

        savedStatusBarLayouts.forEach { (layout, color) ->
            invokeSetStatusBarColor(layout, color)
        }
        savedStatusBarLayouts.clear()

        savedStatusBarTopPaddings.forEach { (layout, savedTop) ->
            if (layout.paddingTop != savedTop) {
                layout.setPadding(
                    layout.paddingLeft,
                    savedTop,
                    layout.paddingRight,
                    layout.paddingBottom
                )
            }
        }
        savedStatusBarTopPaddings.clear()

        savedBodyTopPaddings.forEach { (view, savedTop) ->
            if (view.paddingTop != savedTop) {
                view.setPadding(
                    view.paddingLeft,
                    savedTop,
                    view.paddingRight,
                    view.paddingBottom
                )
            }
        }
        savedBodyTopPaddings.clear()

        forcedOverlayLayouts.forEach { (overlay, _) ->
            invokeSetOverlayMode(overlay, false)
            overlay.requestLayout()
        }
        forcedOverlayLayouts.clear()

        savedWillNotDraw.forEach { (view, prev) ->
            view.setWillNotDraw(prev)
        }
        savedWillNotDraw.clear()

        savedBackgrounds.forEach { (view, saved) ->
            view.background = saved.drawable
            if (!savedPaddings.containsKey(view)) {
                view.setPadding(saved.left, saved.top, saved.right, saved.bottom)
            }
        }
        savedBackgrounds.clear()

        savedPaddings.forEach { (view, pad) ->
            view.setPadding(pad.left, pad.top, pad.right, pad.bottom)
        }
        savedPaddings.clear()

        savedWidths.forEach { (view, width) ->
            val lp = view.layoutParams ?: return@forEach
            if (lp.width != width) {
                lp.width = width
                view.layoutParams = lp
            }
        }
        savedWidths.clear()

        savedLinearGravities.forEach { (layout, gravity) -> layout.gravity = gravity }
        savedLinearGravities.clear()

        savedRelativeGravities.forEach { (layout, gravity) -> layout.gravity = gravity }
        savedRelativeGravities.clear()

        savedTextGravities.forEach { (tv, gravity) -> tv.gravity = gravity }
        savedTextGravities.clear()

        savedContentTopMargins.forEach { (view, savedTop) ->
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
            if (lp.topMargin != savedTop) {
                lp.topMargin = savedTop
                view.layoutParams = lp
            }
        }
        savedContentTopMargins.clear()

        savedMargins.forEach { (view, margin) ->
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
            if (lp.topMargin != margin.top || lp.bottomMargin != margin.bottom) {
                lp.topMargin = margin.top
                lp.bottomMargin = margin.bottom
                view.layoutParams = lp
            }
        }
        savedMargins.clear()

        savedElevation.forEach { (view, elev) -> view.elevation = elev }
        savedElevation.clear()

        savedTranslationY.forEach { (view, ty) -> view.translationY = ty }
        savedTranslationY.clear()

        savedTranslationZ.forEach { (view, tz) -> view.translationZ = tz }
        savedTranslationZ.clear()

        savedOutlineProviders.forEach { (view, provider) -> view.outlineProvider = provider }
        savedOutlineProviders.clear()

        savedClipChildren.forEach { (group, clip) -> group.clipChildren = clip }
        savedClipChildren.clear()

        savedClipToPadding.forEach { (group, clip) -> group.clipToPadding = clip }
        savedClipToPadding.clear()
    }

    private fun ensureHostMounted(actionBar: ViewGroup) {
        if (host.parent !== actionBar) {
            (host.parent as? ViewGroup)?.removeView(host)
            actionBar.addView(
                host,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            contentBound = false
            titleLayoutMutatedThisPass = true
        }
        if (host.visibility != View.VISIBLE) {
            host.visibility = View.VISIBLE
            backdropRefreshToken++
            titleLayoutMutatedThisPass = true
        }
    }

    private fun bindComposeContentIfNeeded(refs: ChatTopBarViewRefs) {
        val sourceView = refs.chattingContent ?: return
        val scrollTrack = refs.scrollList
        if (sourceViewState !== sourceView) {
            sourceViewState = sourceView
        }
        if (scrollTrackState !== scrollTrack) {
            scrollTrackState = scrollTrack
        }
        if (contentBound) return
        contentBound = true
        owner.attach()
        composeView.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                val cfg = configState
                val capsules = capsulesState
                val isDark = isDarkState
                val currentSource = sourceViewState ?: return@CompositionLocalProvider
                val currentScroll = scrollTrackState
                val refreshToken = backdropRefreshToken
                val fallbackBg = remember(isDark, currentSource) {
                    resolveOpaqueChatBackgroundColor(
                        currentSource,
                        isDark = isDark,
                        defaultColor = if (isDark) Color(0xFF111111) else Color(0xFFEDEDED)
                    )
                }
                MiuixTheme(
                    colors = if (isDark) darkColorScheme() else lightColorScheme()
                ) {
                    FloatingChatTopBarGlassContent(
                        sourceView = currentSource,
                        scrollTrackView = currentScroll,
                        opaqueBackgroundColor = fallbackBg,
                        refreshToken = refreshToken,
                        capsules = capsules,
                        config = cfg,
                        isDark = isDark
                    )
                }
            }
        }
    }

    private fun applyVisualMutations(refs: ChatTopBarViewRefs, config: FloatingChatTopBarConfig) {
        val actionBar = refs.actionBarContainer ?: return
        val density = context.resources.displayMetrics.density

        refs.actionBarOverlayLayout?.let { overlay ->
            setClipDisabled(overlay)
            if (!overlay.willNotDraw()) {
                if (!savedWillNotDraw.containsKey(overlay)) {
                    savedWillNotDraw[overlay] = false
                }
                overlay.setWillNotDraw(true)
            }
        }
        refs.chattingUILayout?.let(::setClipDisabled)
        setClipDisabled(actionBar)
        refs.toolbar?.let(::setClipDisabled)
        refs.customRoot?.let(::setClipDisabled)
        refs.actionMenuView?.let(::setClipDisabled)
        refs.contentHost?.let(::setClipDisabled)
        refs.chattingContent?.let(::setClipDisabled)
        if (refs.scrollList is ViewGroup) {
            saveAndSetClipToPadding(refs.scrollList, false)
            (refs.scrollList.parent as? ViewGroup)?.let { saveAndSetClipToPadding(it, false) }
        }

        makeBackgroundTransparent(actionBar)
        refs.toolbar?.let(::makeBackgroundTransparent)
        refs.customRoot?.let(::makeBackgroundTransparent)
        refs.actionMenuView?.let(::makeBackgroundTransparent)

        // Remove rectangular system ActionBar shadow so only our glass pills cast soft shadows.
        if (!savedOutlineProviders.containsKey(actionBar)) {
            savedOutlineProviders[actionBar] = actionBar.outlineProvider
        }
        if (actionBar.outlineProvider != null) {
            actionBar.outlineProvider = null
        }

        // Lift ActionBarContainer above ChattingContent in z-order for both drawing and touch dispatch.
        val targetElevation = maxOf(
            (refs.contentHost?.elevation ?: 0f) + 8f * density,
            (refs.overlayContentFrame?.elevation ?: 0f) + 8f * density,
            8f * density
        )
        if (!savedElevation.containsKey(actionBar)) {
            savedElevation[actionBar] = actionBar.elevation
        }
        if (actionBar.elevation < targetElevation) {
            actionBar.elevation = targetElevation
        }
        if (!savedTranslationZ.containsKey(actionBar)) {
            savedTranslationZ[actionBar] = actionBar.translationZ
        }
        if (actionBar.translationZ < 2f * density) {
            actionBar.translationZ = 2f * density
        }

        // Subtle horizontal breathing inset inside Toolbar so back & menu icons sit cleanly inside pills.
        refs.toolbar?.let { tb ->
            val saved = savePaddingIfNeeded(tb)
            val extraSidePx = (maxOf(2, config.sideMargin - 4) * density).roundToInt()
            val desiredLeft = saved.left + extraSidePx
            val desiredRight = saved.right + extraSidePx
            if (tb.paddingLeft != desiredLeft || tb.paddingRight != desiredRight ||
                tb.paddingTop != saved.top || tb.paddingBottom != saved.bottom
            ) {
                tb.setPadding(desiredLeft, saved.top, desiredRight, saved.bottom)
                toolbarPaddingMutatedThisPass = true
                titleLayoutMutatedThisPass = true
            }
        }
    }

    private fun applyTopOverlap(
        refs: ChatTopBarViewRefs,
        config: FloatingChatTopBarConfig,
        capsuleBottomLocal: Int
    ): Int {
        val actionBar = refs.actionBarContainer ?: return 0
        val density = context.resources.displayMetrics.density
        val barHeight = actionBar.height
        if (barHeight <= 0) return 0

        val statusBarLayout = refs.statusBarLayout
        var clearedStatusBarHeight = 0
        val supportsStatusBarExtend = refs.actionBarInChattingLayout || refs.actionBarOverlayLayout != null
        if (config.extendStatusBar && statusBarLayout != null && supportsStatusBarExtend) {
            statusBarLayout.getLocationInWindow(tmpLoc)
            val statusBarAtWindowTop = tmpLoc[1] <= 2
            val currentPadTop = statusBarLayout.paddingTop
            val prevSavedTop = savedStatusBarTopPaddings[statusBarLayout]
            val savedTop = when {
                prevSavedTop == null -> currentPadTop.also {
                    savedStatusBarTopPaddings[statusBarLayout] = it
                }
                prevSavedTop == 0 && currentPadTop > 0 -> currentPadTop.also {
                    savedStatusBarTopPaddings[statusBarLayout] = it
                }
                else -> prevSavedTop
            }
            val drawnH = invokeGetDrawnStatusBarHeight(statusBarLayout)
            val effectiveStatusH = when {
                !statusBarAtWindowTop -> 0
                drawnH > 0 -> drawnH
                savedTop > 0 -> savedTop
                refs.actionBarInChattingLayout -> readSystemStatusBarHeight()
                else -> 0
            }
            if (effectiveStatusH > 0) {
                if (!savedStatusBarLayouts.containsKey(statusBarLayout)) {
                    val restoreColor = resolveRestoreStatusBarColor(refs)
                    savedStatusBarLayouts[statusBarLayout] = restoreColor
                }
                invokeSetStatusBarColor(statusBarLayout, AndroidColor.TRANSPARENT)
                if (statusBarLayout.paddingTop != 0) {
                    statusBarLayout.setPadding(
                        statusBarLayout.paddingLeft,
                        0,
                        statusBarLayout.paddingRight,
                        statusBarLayout.paddingBottom
                    )
                    titleLayoutMutatedThisPass = true
                }
                clearedStatusBarHeight = effectiveStatusH
            }
        } else if (statusBarLayout != null && (
                savedStatusBarLayouts.containsKey(statusBarLayout) ||
                    savedStatusBarTopPaddings.containsKey(statusBarLayout)
                )
        ) {
            savedStatusBarLayouts.remove(statusBarLayout)?.let { restoreColor ->
                invokeSetStatusBarColor(statusBarLayout, restoreColor)
            }
            savedStatusBarTopPaddings.remove(statusBarLayout)?.let { savedTop ->
                if (statusBarLayout.paddingTop != savedTop) {
                    statusBarLayout.setPadding(
                        statusBarLayout.paddingLeft,
                        savedTop,
                        statusBarLayout.paddingRight,
                        statusBarLayout.paddingBottom
                    )
                    titleLayoutMutatedThisPass = true
                }
            }
        }

        val topGapPx = (config.topMargin * density).roundToInt()
        val effectiveBarBottom = capsuleBottomLocal.coerceIn(0, barHeight)

        if (refs.actionBarInChattingLayout && refs.chattingUILayout != null) {
            val lp = actionBar.layoutParams as? ViewGroup.MarginLayoutParams ?: return 0
            saveMarginIfNeeded(actionBar, lp)
            val desiredTopMargin = clearedStatusBarHeight + topGapPx
            val maxAllowedOverlap = (240f * density).roundToInt()
            val overlapPx = (barHeight + desiredTopMargin).coerceIn(0, maxAllowedOverlap)
            val desiredBottomMargin = -overlapPx
            if (lp.topMargin != desiredTopMargin || lp.bottomMargin != desiredBottomMargin) {
                lp.topMargin = desiredTopMargin
                lp.bottomMargin = desiredBottomMargin
                actionBar.layoutParams = lp
                titleLayoutMutatedThisPass = true
            }

            // If WeChat displays a transient banner/tips bar between ActionBar and contentHost,
            // offset it below the floating top bar so it does not collide with the pills.
            val uiLayout = refs.chattingUILayout
            val contentHost = refs.contentHost
            val barIdx = uiLayout.indexOfChild(actionBar)
            val hostIdx = if (contentHost != null) uiLayout.indexOfChild(contentHost) else -1
            if (barIdx >= 0 && hostIdx > barIdx + 1) {
                var pushedFirstBanner = false
                for (i in (barIdx + 1) until hostIdx) {
                    val sibling = uiLayout.getChildAt(i)
                    val sLp = sibling.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                    if (sibling.visibility == View.VISIBLE && sibling.height > 0 && !pushedFirstBanner) {
                        val saved = saveMarginIfNeeded(sibling, sLp)
                        val desiredBannerTop = saved.top + overlapPx
                        if (sLp.topMargin != desiredBannerTop) {
                            sLp.topMargin = desiredBannerTop
                            sibling.layoutParams = sLp
                        }
                        pushedFirstBanner = true
                    } else if (savedMargins.containsKey(sibling)) {
                        val saved = savedMargins.remove(sibling)
                        if (saved != null && sLp.topMargin != saved.top) {
                            sLp.topMargin = saved.top
                            sibling.layoutParams = sLp
                        }
                    }
                }
                if (pushedFirstBanner) {
                    restoreContentTopOverlays()
                    // Content sits below the visible banner, so list does not need extra top padding.
                    return 0
                }
            }
            val floatingBarBottomPx = (desiredTopMargin + effectiveBarBottom).coerceAtLeast(0)
            val extraPinnedHeight = offsetChattingContentTopOverlays(
                refs = refs,
                config = config,
                barBottomPx = floatingBarBottomPx,
                density = density
            )
            return floatingBarBottomPx + extraPinnedHeight
        }

        // Standalone ChattingUI (and variants entered from search/profile/avatar):
        // ActionBarContainer is a sibling of ContentFrameLayout inside ActionBarOverlayLayout,
        // and WeChat's FullScreenHelper pads the fragment bodyView by actionBarHeight.
        val overlayLayout = refs.actionBarOverlayLayout
        val contentFrame = refs.overlayContentFrame
        val contentFrameTopMargin =
            (contentFrame?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        if (overlayLayout != null &&
            !forcedOverlayLayouts.containsKey(overlayLayout) &&
            contentFrameTopMargin >= (barHeight * 0.7f).roundToInt()
        ) {
            if (invokeSetOverlayMode(overlayLayout, true)) {
                forcedOverlayLayouts[overlayLayout] = true
                overlayLayout.requestLayout()
                titleLayoutMutatedThisPass = true
            }
        }

        for (ancestor in refs.overlayBodyAncestors) {
            val currentTop = ancestor.paddingTop
            if (currentTop > 0) {
                val prevSaved = savedBodyTopPaddings[ancestor]
                if (prevSaved == null || prevSaved == 0) {
                    savedBodyTopPaddings[ancestor] = currentTop
                }
                ancestor.setPadding(
                    ancestor.paddingLeft,
                    0,
                    ancestor.paddingRight,
                    ancestor.paddingBottom
                )
                titleLayoutMutatedThisPass = true
            }
        }

        // Use translationY rather than topMargin inside ActionBarOverlayLayout so
        // ActionBarOverlayLayout.fitSystemWindows() can freely manage system insets without
        // fighting our floating top gap or triggering extra relayout passes on IME toggle.
        val nativeBarTop =
            (actionBar.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        val baseTransY = savedTranslationY.getOrPut(actionBar) { actionBar.translationY }
        val desiredTransY = baseTransY + clearedStatusBarHeight + topGapPx
        if (actionBar.translationY != desiredTransY) {
            actionBar.translationY = desiredTransY
        }
        val visualBarTop = nativeBarTop + desiredTransY.roundToInt()

        val effectiveContentTop =
            if (overlayLayout != null && forcedOverlayLayouts.containsKey(overlayLayout)) {
                0
            } else {
                contentFrameTopMargin
            }
        val maxAllowedOverlap = (240f * density).roundToInt()
        val overlayOffsetPx = (visualBarTop - effectiveContentTop + barHeight)
            .coerceIn(0, maxAllowedOverlap)
        val uiLayout = refs.chattingUILayout
        val contentHost = refs.contentHost
        if (uiLayout != null && contentHost != null) {
            val hostIdx = uiLayout.indexOfChild(contentHost)
            if (hostIdx > 0) {
                var pushedFirstBanner = false
                for (i in 0 until hostIdx) {
                    val sibling = uiLayout.getChildAt(i)
                    val sLp = sibling.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                    if (sibling.visibility == View.VISIBLE && sibling.height > 0 && !pushedFirstBanner) {
                        val saved = saveMarginIfNeeded(sibling, sLp)
                        val desiredBannerTop = saved.top + overlayOffsetPx
                        if (sLp.topMargin != desiredBannerTop) {
                            sLp.topMargin = desiredBannerTop
                            sibling.layoutParams = sLp
                        }
                        pushedFirstBanner = true
                    } else if (savedMargins.containsKey(sibling)) {
                        val saved = savedMargins.remove(sibling)
                        if (saved != null && sLp.topMargin != saved.top) {
                            sLp.topMargin = saved.top
                            sibling.layoutParams = sLp
                        }
                    }
                }
                if (pushedFirstBanner) {
                    restoreContentTopOverlays()
                    return 0
                }
            }
        }

        val floatingBarBottomPx = (visualBarTop - effectiveContentTop + effectiveBarBottom)
            .coerceAtLeast(0)
        val extraPinnedHeight = offsetChattingContentTopOverlays(
            refs = refs,
            config = config,
            barBottomPx = floatingBarBottomPx,
            density = density
        )
        return floatingBarBottomPx + extraPinnedHeight
    }

    /**
     * In WeChat 8.0.49 & 8.0.81, group pinned message / tips bars (`ChatTipsBarGroup`,
     * `LiveTalkRoomTipsBar`, `TalkRoomPopupNav`) live directly inside `contentHost` (`FrameLayout`)
     * while top banners (`LinearLayout` at top=0) and top-right unread-jump pills live directly
     * inside `ChattingContent` (`FrameLayout`). Shift those top-anchored overlays below the
     * floating top bar capsules and render matching Liquid Glass behind visible pinned banners.
     */
    private fun offsetChattingContentTopOverlays(
        refs: ChatTopBarViewRefs,
        config: FloatingChatTopBarConfig,
        barBottomPx: Int,
        density: Float
    ): Int {
        val contentHost = refs.contentHost
        val content = refs.chattingContent
        val scrollList = refs.scrollList
        if ((contentHost == null && content == null) || barBottomPx <= 0) {
            restoreContentTopOverlays()
            return 0
        }
        val gapPx = (6f * density).roundToInt()
        val maxBannerHeightPx = (240f * density).roundToInt()
        val maxListCoverExtraPx = (140f * density).roundToInt()
        val maxNaturalTopPx = (160f * density).roundToInt()
        val matched = HashSet<View>()
        val wideBanners = ArrayList<Pair<ViewGroup, Int>>(2)
        var bannerHostContainer: ViewGroup? = null

        val containers = ArrayList<ViewGroup>(2)
        if (contentHost != null && contentHost !== content) {
            containers.add(contentHost)
        }
        if (content != null) {
            containers.add(content)
        }

        val wideTargets = ArrayList<Pair<ViewGroup, View>>(2)
        val narrowTargets = ArrayList<Pair<ViewGroup, View>>(2)
        for (container in containers) {
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (!isTopAnchoredContentOverlay(
                        container = container,
                        child = child,
                        scrollList = scrollList,
                        maxBannerHeightPx = maxBannerHeightPx,
                        maxNaturalTopPx = maxNaturalTopPx
                    )
                ) {
                    continue
                }
                if (child.layoutParams !is ViewGroup.MarginLayoutParams) continue
                matched.add(child)
                val isWide = container.width > 0 && child.width >= (container.width * 0.55f).roundToInt()
                if (isWide) {
                    wideTargets.add(container to child)
                } else {
                    narrowTargets.add(container to child)
                }
            }
        }

        // Pass 1: shift wide pinned banners first and accumulate their vertical height.
        var accumulatedWidePx = 0
        for ((container, child) in wideTargets) {
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            val savedTop = savedContentTopMargins.getOrPut(child) { lp.topMargin }
            val oldTopMargin = lp.topMargin
            val desiredTop = savedTop + barBottomPx + accumulatedWidePx + gapPx
            val marginDelta = desiredTop - oldTopMargin
            if (marginDelta != 0) {
                lp.topMargin = desiredTop
                child.layoutParams = lp
                titleLayoutMutatedThisPass = true
            }
            val effectiveBannerH = if (child is ViewGroup) {
                val rv = findDescendantRecyclerView(child)
                val card = if (rv != null) findDirectWideChildContaining(child, rv) else null
                (card?.height?.takeIf { it > 0 } ?: child.height)
            } else {
                child.height
            }
            val coverAddition = (effectiveBannerH + gapPx).coerceAtMost(maxListCoverExtraPx)
            accumulatedWidePx += coverAddition
            if (child is ViewGroup && (bannerHostContainer == null || bannerHostContainer === container)) {
                bannerHostContainer = container
                wideBanners.add(child to marginDelta)
            }
        }

        // Pass 2: shift narrow overlays (e.g. unread-jump pills like "^ 26条新消息", "@提醒")
        // strictly below all visible wide pinned banners without double-counting WeChat's own
        // topMargin bump when a pinned message is present.
        val minBelowBannersPx = barBottomPx + accumulatedWidePx + (12f * density).roundToInt()
        for ((_, child) in narrowTargets) {
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            val savedTop = savedContentTopMargins.getOrPut(child) { lp.topMargin }
            val desiredTop = maxOf(savedTop + barBottomPx + gapPx, minBelowBannersPx)
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                child.layoutParams = lp
            }
        }

        val iterator = savedContentTopMargins.entries.iterator()
        while (iterator.hasNext()) {
            val (view, savedTop) = iterator.next()
            if (view !in matched) {
                val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null && lp.topMargin != savedTop) {
                    lp.topMargin = savedTop
                    view.layoutParams = lp
                }
                iterator.remove()
            }
        }

        syncTopBannerGlass(
            refs = refs,
            config = config,
            container = bannerHostContainer,
            banners = wideBanners,
            density = density
        )
        return accumulatedWidePx
    }

    private fun suppressBannerDropInAnimation(banner: View) {
        if (banner.visibility != View.VISIBLE) return
        if (banner.translationY < -0.5f) {
            banner.animate().cancel()
            banner.translationY = 0f
            if (banner.alpha < 1f) {
                banner.alpha = 1f
            }
        } else if (banner.alpha < 0.05f) {
            banner.alpha = 1f
            banner.post {
                if (!destroyed && attached) {
                    suppressBannerDropInAnimation(banner)
                }
            }
        }
        if (banner is ViewGroup && banner.width > 0) {
            val minWide = (banner.width * 0.55f).roundToInt()
            for (i in 0 until banner.childCount) {
                val child = banner.getChildAt(i)
                if (child is ViewGroup &&
                    child.visibility == View.VISIBLE &&
                    child.width >= minWide &&
                    child.translationY < -0.5f
                ) {
                    child.animate().cancel()
                    child.translationY = 0f
                    if (child.alpha < 1f) {
                        child.alpha = 1f
                    }
                }
            }
        }
    }

    private fun syncTopBannerGlass(
        refs: ChatTopBarViewRefs,
        config: FloatingChatTopBarConfig,
        container: ViewGroup?,
        banners: List<Pair<ViewGroup, Int>>,
        density: Float
    ) {
        if (container == null || banners.isEmpty()) {
            observeTopBanner(null)
            hideBannerGlassHost()
            return
        }
        observeTopBanner(banners.first().first)

        val firstBannerIdx = banners.minOfOrNull { (banner, _) ->
            val idx = container.indexOfChild(banner)
            if (idx >= 0) idx else Int.MAX_VALUE
        } ?: Int.MAX_VALUE
        if (firstBannerIdx == Int.MAX_VALUE) {
            hideBannerGlassHost()
            return
        }

        ensureBannerHostMounted(container, firstBannerIdx)
        bindBannerComposeContentIfNeeded(refs)

        val containerLoc = IntArray(2)
        container.getLocationInWindow(containerLoc)
        val originLeft = containerLoc[0]
        val originTop = containerLoc[1]
        val containerW = container.width
        val edgeInsetPx = (config.sideMargin * density).roundToInt().coerceAtLeast((8f * density).roundToInt())
        val configuredCornerPx = config.cornerRadius * density

        val nextCapsules = ArrayList<TopBarGlassCapsule>(banners.size)
        for ((index, pair) in banners.withIndex()) {
            val (banner, marginDelta) = pair
            suppressBannerDropInAnimation(banner)
            applyBannerGlassMutations(banner, density)
            val capsule = computeBannerGlassCapsule(
                slot = SLOT_BANNER_BASE + index,
                banner = banner,
                marginDelta = marginDelta,
                originLeft = originLeft,
                originTop = originTop,
                containerW = containerW,
                edgeInsetPx = edgeInsetPx,
                configuredCornerPx = configuredCornerPx,
                density = density
            )
            if (capsule != null && capsule.width > 0 && capsule.height > 0) {
                nextCapsules.add(capsule)
            }
        }

        if (nextCapsules.isEmpty()) {
            hideBannerGlassHost()
            return
        }
        if (bannerHost.visibility != View.VISIBLE) {
            bannerHost.visibility = View.VISIBLE
            backdropRefreshToken++
            titleLayoutMutatedThisPass = true
        }
        if (bannerCapsulesState != nextCapsules) {
            val wasEmpty = bannerCapsulesState.isEmpty()
            bannerCapsulesState = nextCapsules
            if (wasEmpty && nextCapsules.isNotEmpty()) {
                titleLayoutMutatedThisPass = true
            }
        }
    }

    private fun ensureBannerHostMounted(container: ViewGroup, insertBeforeIndex: Int) {
        val currentParent = bannerHost.parent as? ViewGroup
        val currentIdx = if (currentParent === container) container.indexOfChild(bannerHost) else -1
        if (currentParent !== container || currentIdx < 0 || currentIdx > insertBeforeIndex) {
            currentParent?.removeView(bannerHost)
            val safeIdx = insertBeforeIndex.coerceIn(0, container.childCount)
            container.addView(
                bannerHost,
                safeIdx,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            bannerContentBound = false
            titleLayoutMutatedThisPass = true
        }
        setClipDisabled(container)
    }

    private fun bindBannerComposeContentIfNeeded(refs: ChatTopBarViewRefs) {
        val sourceView = refs.chattingContent ?: return
        val scrollTrack = refs.scrollList
        if (sourceViewState !== sourceView) {
            sourceViewState = sourceView
        }
        if (scrollTrackState !== scrollTrack) {
            scrollTrackState = scrollTrack
        }
        if (bannerContentBound) return
        bannerContentBound = true
        bannerOwner.attach()
        bannerComposeView.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides bannerOwner) {
                val cfg = configState
                val capsules = bannerCapsulesState
                val isDark = isDarkState
                val currentSource = sourceViewState ?: return@CompositionLocalProvider
                val currentScroll = scrollTrackState
                val refreshToken = backdropRefreshToken
                val fallbackBg = remember(isDark, currentSource) {
                    resolveOpaqueChatBackgroundColor(
                        currentSource,
                        isDark = isDark,
                        defaultColor = if (isDark) Color(0xFF111111) else Color(0xFFEDEDED)
                    )
                }
                MiuixTheme(
                    colors = if (isDark) darkColorScheme() else lightColorScheme()
                ) {
                    FloatingChatTopBarGlassContent(
                        sourceView = currentSource,
                        scrollTrackView = currentScroll,
                        opaqueBackgroundColor = fallbackBg,
                        refreshToken = refreshToken,
                        capsules = capsules,
                        config = cfg,
                        isDark = isDark
                    )
                }
            }
        }
    }

    private fun hideBannerGlassHost() {
        if (bannerCapsulesState.isNotEmpty()) {
            bannerCapsulesState = emptyList()
        }
        if (bannerHost.visibility != View.GONE) {
            bannerHost.visibility = View.GONE
        }
    }

    private fun applyBannerGlassMutations(banner: ViewGroup, density: Float) {
        setClipDisabled(banner)
        makeBackgroundTransparent(banner)

        val maxStripHeightPx = (96f * density).roundToInt()

        fun cleanTree(group: ViewGroup, depth: Int) {
            if (depth > 5) return
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                if (child is TextView || child is ImageView || child is Button) continue
                if (isRecyclerView(child)) {
                    val rv = child as? ViewGroup ?: continue
                    setClipDisabled(rv)
                    makeBackgroundTransparent(rv)
                    for (j in 0 until rv.childCount) {
                        val item = rv.getChildAt(j)
                        if (item.visibility != View.VISIBLE) continue
                        makeBackgroundTransparent(item)
                        if (item is ViewGroup) {
                            setClipDisabled(item)
                            for (k in 0 until item.childCount) {
                                val sub = item.getChildAt(k)
                                if (sub is ViewGroup && sub !is Button) {
                                    makeBackgroundTransparent(sub)
                                }
                            }
                        }
                    }
                    continue
                }
                if (child is ViewGroup) {
                    // Keep compact pill/button containers (e.g. expanded collapse chevron) intact;
                    // clear wide card/row wrappers so the Liquid Glass capsule shows cleanly.
                    val isWideContainer = banner.width > 0 && child.width >= (banner.width * 0.55f).roundToInt()
                    if (isWideContainer) {
                        setClipDisabled(child)
                        makeBackgroundTransparent(child)
                        cleanTree(child, depth + 1)
                    }
                } else {
                    // Non-ViewGroup decorative strip or 1px full-width bottom hairline
                    // (e.g. ChatTipsBarGroup top strip, stacked-card shadow peek, or bottom divider)
                    // — clear it while leaving tall full-screen dim scrims intact.
                    val isWide = banner.width > 0 && child.width >= (banner.width * 0.55f).roundToInt()
                    if (isWide && child.height in 0..maxStripHeightPx && child.background != null) {
                        makeBackgroundTransparent(child)
                    }
                }
            }
        }

        cleanTree(banner, 0)
    }

    private fun computeBannerGlassCapsule(
        slot: Int,
        banner: ViewGroup,
        marginDelta: Int,
        originLeft: Int,
        originTop: Int,
        containerW: Int,
        edgeInsetPx: Int,
        configuredCornerPx: Float,
        density: Float
    ): TopBarGlassCapsule? {
        val transY = banner.translationY.roundToInt()
        val rv = findDescendantRecyclerView(banner)
        if (rv != null && isVisibleOnScreen(rv) && rv.childCount > 0) {
            val cardContainer = findDirectWideChildContaining(banner, rv)
            val firstVisibleItem = (0 until rv.childCount)
                .map { rv.getChildAt(it) }
                .firstOrNull { isVisibleOnScreen(it) }
            val isSingleCollapsed = rv.childCount == 1 &&
                firstVisibleItem != null &&
                (cardContainer == null || cardContainer.height <= rv.height + (20f * density).roundToInt())

            if (isSingleCollapsed && firstVisibleItem != null) {
                val rect = localBoundsIn(firstVisibleItem, originLeft, originTop)
                val minEdge = (4f * density).roundToInt()
                val left = if (rect.left >= minEdge) rect.left else edgeInsetPx
                val right = if (containerW > 0 && (containerW - rect.right) >= minEdge) {
                    rect.right
                } else {
                    (containerW - edgeInsetPx).coerceAtLeast(left + 1)
                }
                val top = rect.top - transY + marginDelta
                val bottom = rect.bottom - transY + marginDelta
                val h = (bottom - top).coerceAtLeast(1)
                return TopBarGlassCapsule(
                    slot = slot,
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    cornerRadiusPx = (h / 2f).coerceAtMost(configuredCornerPx)
                )
            }

            // Expanded multi-item pinned messages panel: wrap cardContainer cleanly with rv horizontal inset.
            val target = cardContainer ?: rv
            val targetRect = localBoundsIn(target, originLeft, originTop)
            val rvRect = localBoundsIn(rv, originLeft, originTop)
            val minEdge = (4f * density).roundToInt()
            val left = if (rvRect.left >= minEdge) rvRect.left else edgeInsetPx
            val right = if (containerW > 0 && (containerW - rvRect.right) >= minEdge) {
                rvRect.right
            } else {
                (containerW - edgeInsetPx).coerceAtLeast(left + 1)
            }
            val top = targetRect.top - transY + marginDelta
            val bottom = targetRect.bottom - transY + marginDelta
            val h = (bottom - top).coerceAtLeast(1)
            val expandedCorner = minOf(configuredCornerPx, 20f * density, h / 2f)
            return TopBarGlassCapsule(
                slot = slot,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                cornerRadiusPx = expandedCorner
            )
        }

        val rect = localBoundsIn(banner, originLeft, originTop)
        val minEdge = (4f * density).roundToInt()
        val left = if (rect.left >= minEdge) rect.left else edgeInsetPx
        val right = if (containerW > 0 && (containerW - rect.right) >= minEdge) {
            rect.right
        } else {
            (containerW - edgeInsetPx).coerceAtLeast(left + 1)
        }
        val top = rect.top - transY + marginDelta
        val bottom = rect.bottom - transY + marginDelta
        val h = (bottom - top).coerceAtLeast(1)
        return TopBarGlassCapsule(
            slot = slot,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            cornerRadiusPx = (h / 2f).coerceAtMost(configuredCornerPx)
        )
    }

    private fun findDescendantRecyclerView(root: ViewGroup, depth: Int = 0): ViewGroup? {
        if (depth > 4) return null
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            if (isRecyclerView(child)) return child as? ViewGroup
            if (child is ViewGroup) {
                findDescendantRecyclerView(child, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun findDirectWideChildContaining(parent: ViewGroup, descendant: View): ViewGroup? {
        var cur: View? = descendant
        while (cur != null && cur !== parent) {
            val p = cur.parent as? ViewGroup ?: return null
            if (p === parent) return cur as? ViewGroup
            cur = p
        }
        return null
    }

    private fun restoreContentTopOverlays() {
        observeTopBanner(null)
        hideBannerGlassHost()
        if (savedContentTopMargins.isEmpty()) return
        savedContentTopMargins.forEach { (view, savedTop) ->
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
            if (lp.topMargin != savedTop) {
                lp.topMargin = savedTop
                view.layoutParams = lp
            }
        }
        savedContentTopMargins.clear()
    }

    private fun isTopAnchoredContentOverlay(
        container: ViewGroup,
        child: View,
        scrollList: View?,
        maxBannerHeightPx: Int,
        maxNaturalTopPx: Int
    ): Boolean {
        if (child !is ViewGroup) return false
        if ((child.tag as? String)?.startsWith("Hchat_") == true) return false
        if (child.visibility != View.VISIBLE || child.height <= 0) return false
        val alreadyShifted = savedContentTopMargins.containsKey(child)
        val effectiveMaxHeight = if (alreadyShifted && container.height > 0) {
            (container.height * 0.85f).roundToInt()
        } else {
            maxBannerHeightPx
        }
        if (child.height > effectiveMaxHeight) return false
        if (child === chatFooter || isDescendant(child, chatFooter)) return false
        if (child === scrollList || (scrollList != null && isDescendant(child, scrollList))) return false
        val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        if (lp.height == ViewGroup.LayoutParams.MATCH_PARENT) return false
        val flp = lp as? FrameLayout.LayoutParams
        val vGravity = (flp?.gravity ?: Gravity.NO_GRAVITY) and Gravity.VERTICAL_GRAVITY_MASK
        if (vGravity == Gravity.BOTTOM || vGravity == Gravity.CENTER_VERTICAL) return false
        if (child.childCount == 0 && child.background == null) return false
        val savedTop = savedContentTopMargins[child] ?: lp.topMargin
        val currentShift = lp.topMargin - savedTop
        val visualNaturalTop = (child.top - currentShift) + child.translationY.roundToInt()
        return visualNaturalTop <= maxNaturalTopPx
    }

    private fun computeContentTopSignature(
        contentHost: ViewGroup?,
        content: ViewGroup?,
        scrollList: View?
    ): Int {
        val density = context.resources.displayMetrics.density
        val maxBannerHeightPx = (240f * density).roundToInt()
        val maxNaturalTopPx = (160f * density).roundToInt()
        var sig = 17
        fun hasOpaqueBackground(view: View): Int {
            val bg = view.background ?: return 0
            return if (bg is ColorDrawable && bg.color == AndroidColor.TRANSPARENT) 0 else 1
        }
        fun foldContainer(container: ViewGroup?) {
            if (container == null) return
            sig = sig * 31 + container.childCount
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (isTopAnchoredContentOverlay(
                        container = container,
                        child = child,
                        scrollList = scrollList,
                        maxBannerHeightPx = maxBannerHeightPx,
                        maxNaturalTopPx = maxNaturalTopPx
                    )
                ) {
                    sig = sig * 31 + System.identityHashCode(child)
                    sig = sig * 31 + child.top
                    sig = sig * 31 + child.height
                    sig = sig * 31 + child.width
                    sig = sig * 31 + hasOpaqueBackground(child)
                    if (child is ViewGroup) {
                        val rv = findDescendantRecyclerView(child)
                        if (rv != null) {
                            sig = sig * 31 + rv.childCount
                            sig = sig * 31 + rv.height
                            val card = findDirectWideChildContaining(child, rv)
                            if (card != null) {
                                sig = sig * 31 + card.height
                                sig = sig * 31 + hasOpaqueBackground(card)
                            }
                            for (j in 0 until minOf(rv.childCount, 4)) {
                                val item = rv.getChildAt(j)
                                sig = sig * 31 + item.top
                                sig = sig * 31 + item.height
                                sig = sig * 31 + hasOpaqueBackground(item)
                            }
                        }
                    }
                }
            }
        }
        if (contentHost != null && contentHost !== content) {
            foldContainer(contentHost)
        }
        foldContainer(content)
        return sig
    }

    private fun isDescendant(ancestor: View, target: View): Boolean {
        var current: Any? = target
        while (current is View) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
    }

    private fun updateCapsules(refs: ChatTopBarViewRefs, config: FloatingChatTopBarConfig): Int {
        val actionBar = refs.actionBarContainer
        val toolbar = refs.toolbar
        if (actionBar == null || toolbar == null || actionBar.width <= 0 || actionBar.height <= 0) {
            capsulesState = emptyList()
            return 0
        }

        actionBar.getLocationInWindow(tmpBarLoc)
        val barLeft = tmpBarLoc[0]
        val barTop = tmpBarLoc[1]
        val barWidth = actionBar.width
        val toolbarRect = localBoundsIn(toolbar, barLeft, barTop)
        if (toolbarRect.height <= 0 || toolbarRect.width <= 0) {
            capsulesState = emptyList()
            return 0
        }

        val density = context.resources.displayMetrics.density
        val edgeInsetPx = (config.sideMargin * density).roundToInt().coerceAtLeast((2f * density).roundToInt())
        val gapPx = (8f * density).roundToInt()
        val configuredCornerPx = config.cornerRadius * density
        val maxPillH = (toolbarRect.height - (6f * density).roundToInt()).coerceAtLeast((32f * density).roundToInt())
        val pillHeight = (40f * density).roundToInt().coerceIn((34f * density).roundToInt(), maxPillH)
        val pillTop = (toolbarRect.top + (toolbarRect.height - pillHeight) / 2f).roundToInt()
            .coerceAtLeast((2f * density).roundToInt())
        val pillBottom = pillTop + pillHeight
        val pillCorner = (pillHeight / 2f).coerceAtMost(configuredCornerPx)

        val nextCapsules = ArrayList<TopBarGlassCapsule>(3)
        val customRoot = refs.customRoot
        val menuView = refs.actionMenuView
        val leftGroup = findLeftGroup(customRoot, toolbar, barLeft, barTop, barWidth)
        val leftContent = leftGroup?.second
        val leftGroupView = leftGroup?.first
        val rightContent = findRightGroupBounds(menuView, customRoot, barLeft, barTop, barWidth)

        val parentLayoutPending = actionBar.isLayoutRequested || toolbar.isLayoutRequested

        if (!config.separatedPills) {
            val left = edgeInsetPx
            val right = (barWidth - edgeInsetPx).coerceAtLeast(left + pillHeight)
            nextCapsules.add(
                TopBarGlassCapsule(
                    slot = SLOT_UNIFIED,
                    left = left,
                    top = pillTop,
                    right = right,
                    bottom = pillBottom,
                    cornerRadiusPx = pillCorner
                )
            )
            val centerContainer = findCenterGroupContainer(
                customRoot,
                barLeft,
                barTop,
                leftGroupView,
                leftContent,
                rightContent
            )
            if (customRoot != null && centerContainer != null) {
                val unifiedSlotLeft = (leftContent?.right ?: (edgeInsetPx + (12f * density).roundToInt())) + gapPx
                val unifiedSlotRight = (rightContent?.left ?: (barWidth - edgeInsetPx - pillHeight - gapPx)) - gapPx
                alignCenterTitleContainer(
                    customRoot = customRoot,
                    centerContainer = centerContainer,
                    parentLayoutPending = parentLayoutPending,
                    barLeft = barLeft,
                    barTop = barTop,
                    barWidth = barWidth,
                    availLeft = unifiedSlotLeft,
                    availRight = unifiedSlotRight,
                    density = density
                )
            }
        } else {
            // 1) Left group: back button + optional unread badge pill.
            var leftCapsule: TopBarGlassCapsule? = null
            if (leftContent != null) {
                val hPad = (9f * density).roundToInt()
                val rawWidth = leftContent.width + hPad * 2
                val width = maxOf(pillHeight, rawWidth)
                val cx = (leftContent.left + leftContent.right) / 2f
                var left = (cx - width / 2f).roundToInt()
                if (left < edgeInsetPx) left = edgeInsetPx
                val right = (left + width).coerceAtMost(barWidth - edgeInsetPx)
                leftCapsule = TopBarGlassCapsule(
                    slot = SLOT_LEFT,
                    left = left,
                    top = pillTop,
                    right = right,
                    bottom = pillBottom,
                    cornerRadiusPx = pillCorner
                )
                nextCapsules.add(leftCapsule)
            }

            // 2) Right group: ActionMenuView icons (`...`, extra icons) + right custom area.
            var rightCapsule: TopBarGlassCapsule? = null
            if (rightContent != null) {
                val hPad = (7f * density).roundToInt()
                val rawWidth = rightContent.width + hPad * 2
                val width = maxOf(pillHeight, rawWidth)
                val cx = (rightContent.left + rightContent.right) / 2f
                var right = (cx + width / 2f).roundToInt()
                if (right > barWidth - edgeInsetPx) right = barWidth - edgeInsetPx
                val left = (right - width).coerceAtLeast(
                    if (leftCapsule != null) leftCapsule.right + gapPx else edgeInsetPx
                )
                if (right > left + (24f * density).roundToInt()) {
                    rightCapsule = TopBarGlassCapsule(
                        slot = SLOT_RIGHT,
                        left = left,
                        top = pillTop,
                        right = right,
                        bottom = pillBottom,
                        cornerRadiusPx = pillCorner
                    )
                    nextCapsules.add(rightCapsule)
                }
            }

            // 3) Center group: align native title container cleanly inside the middle corridor so
            // both short and long/ellipsized conversation names are horizontally centered.
            val hPad = (12f * density).roundToInt()
            val minLeft = if (leftCapsule != null) leftCapsule.right + gapPx else edgeInsetPx
            val maxRight = if (rightCapsule != null) {
                rightCapsule.left - gapPx
            } else {
                (barWidth - edgeInsetPx - pillHeight - gapPx).coerceAtLeast(minLeft)
            }
            val centerContainer = findCenterGroupContainer(
                customRoot,
                barLeft,
                barTop,
                leftGroupView,
                leftContent,
                rightContent
            )
            val alignedBounds = if (customRoot != null && centerContainer != null) {
                alignCenterTitleContainer(
                    customRoot = customRoot,
                    centerContainer = centerContainer,
                    parentLayoutPending = parentLayoutPending,
                    barLeft = barLeft,
                    barTop = barTop,
                    barWidth = barWidth,
                    availLeft = minLeft + hPad,
                    availRight = maxRight - hPad,
                    density = density
                )
            } else {
                null
            }
            val centerContent = alignedBounds
                ?: centerContainer?.let { measureVisibleLeavesBounds(it, barLeft, barTop) }
            if (centerContent != null) {
                val desiredLeft = (centerContent.left - hPad).coerceAtLeast(minLeft)
                val desiredRight = (centerContent.right + hPad).coerceAtMost(maxRight)
                val minTitleWidth = (48f * density).roundToInt()
                if (desiredRight - desiredLeft >= minTitleWidth) {
                    nextCapsules.add(
                        TopBarGlassCapsule(
                            slot = SLOT_CENTER,
                            left = desiredLeft,
                            top = pillTop,
                            right = desiredRight,
                            bottom = pillBottom,
                            cornerRadiusPx = pillCorner
                        )
                    )
                }
            }

            // Safety fallback if custom layout structure differed from expected groups.
            if (nextCapsules.isEmpty()) {
                val left = edgeInsetPx
                val right = (barWidth - edgeInsetPx).coerceAtLeast(left + pillHeight)
                nextCapsules.add(
                    TopBarGlassCapsule(
                        slot = SLOT_UNIFIED,
                        left = left,
                        top = pillTop,
                        right = right,
                        bottom = pillBottom,
                        cornerRadiusPx = pillCorner
                    )
                )
            }
        }

        val canCommitCapsules = !toolbarPaddingMutatedThisPass ||
            skippedPreDrawForTitleAlignCount >= MAX_PRE_DRAW_SKIPS
        if (canCommitCapsules && nextCapsules != capsulesState) {
            val wasEmpty = capsulesState.isEmpty()
            capsulesState = nextCapsules
            if (wasEmpty && nextCapsules.isNotEmpty()) {
                titleLayoutMutatedThisPass = true
            }
        }
        return pillBottom
    }

    /**
     * Constrains and centers WeChat's title container (`0x7f090123` in 8.0.49 / `0x7f0a013b` in
     * 8.0.81) inside `[availLeft .. availRight]` in `ActionBarContainer` coordinates.
     *
     * Short titles stay optically centered on the screen centerline (`barWidth / 2`), while long
     * titles expand symmetrically across the full corridor between the left and right pills with
     * `Gravity.CENTER` on both the container and title `TextView` so truncated names never hug
     * the left edge or drift off-center due to `ActionMenuView` width asymmetry.
     */
    private fun alignCenterTitleContainer(
        customRoot: ViewGroup,
        centerContainer: View,
        parentLayoutPending: Boolean,
        barLeft: Int,
        barTop: Int,
        barWidth: Int,
        availLeft: Int,
        availRight: Int,
        density: Float
    ): SimpleRect? {
        if (customRoot !is RelativeLayout && customRoot !is FrameLayout) return null
        val customRect = localBoundsIn(customRoot, barLeft, barTop)
        val clampedLeft = availLeft.coerceAtLeast(customRect.left)
        val clampedRight = availRight.coerceAtMost(customRect.right)
        val corridorWidth = clampedRight - clampedLeft
        if (corridorWidth < (36f * density).roundToInt()) return null

        val estimatedWidth = estimateNaturalTitleWidth(centerContainer)
        val barCenter = barWidth / 2f
        val maxSymHalf = minOf(barCenter - clampedLeft, clampedRight - barCenter).toInt()
        val symMarginSlop = (4f * density).roundToInt()

        val targetLeft: Int
        val targetRight: Int
        if (estimatedWidth in 1..(maxSymHalf * 2 - symMarginSlop) &&
            maxSymHalf >= (32f * density).roundToInt()
        ) {
            targetLeft = (barCenter - maxSymHalf).roundToInt().coerceAtLeast(clampedLeft)
            targetRight = (barCenter + maxSymHalf).roundToInt().coerceAtMost(clampedRight)
        } else {
            targetLeft = clampedLeft
            targetRight = clampedRight
        }

        val desiredPadLeft = (targetLeft - customRect.left).coerceAtLeast(0)
        val desiredPadRight = (customRect.right - targetRight).coerceAtLeast(0)
        var layoutMutated = false

        val lp = centerContainer.layoutParams
        if (lp != null) {
            if (!savedWidths.containsKey(centerContainer)) {
                savedWidths[centerContainer] = lp.width
            }
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                centerContainer.layoutParams = lp
                layoutMutated = true
            }
        }

        val savedPad = savePaddingIfNeeded(centerContainer)
        if (centerContainer.paddingLeft != desiredPadLeft ||
            centerContainer.paddingRight != desiredPadRight ||
            centerContainer.paddingTop != savedPad.top ||
            centerContainer.paddingBottom != savedPad.bottom
        ) {
            centerContainer.setPadding(desiredPadLeft, savedPad.top, desiredPadRight, savedPad.bottom)
            layoutMutated = true
        }

        if (centerTitleHierarchy(centerContainer)) {
            layoutMutated = true
        }

        val layoutPending = layoutMutated ||
            parentLayoutPending ||
            customRoot.isLayoutRequested ||
            centerContainer.isLayoutRequested
        if (layoutPending) {
            titleLayoutMutatedThisPass = true
            scheduleLayoutSync()
            val targetWidth = (targetRight - targetLeft).coerceAtLeast(1)
            val predictedW = measureNaturalTitleSpan(centerContainer, estimatedWidth, targetWidth)
            val cx = (targetLeft + targetRight) / 2f
            val left = (cx - predictedW / 2f).roundToInt().coerceAtLeast(targetLeft)
            val right = (left + predictedW).coerceAtMost(targetRight)
            return SimpleRect(left, customRect.top, right, customRect.bottom)
        }

        val measured = measureVisibleLeavesBounds(centerContainer, barLeft, barTop) ?: return null
        val clampedMeasuredLeft = measured.left.coerceAtLeast(targetLeft)
        val clampedMeasuredRight = measured.right.coerceAtMost(targetRight)
        return if (clampedMeasuredRight > clampedMeasuredLeft) {
            SimpleRect(clampedMeasuredLeft, measured.top, clampedMeasuredRight, measured.bottom)
        } else {
            measured
        }
    }

    private fun centerTitleHierarchy(root: View): Boolean {
        var changed = false
        when (root) {
            is LinearLayout -> {
                if (!savedLinearGravities.containsKey(root)) {
                    savedLinearGravities[root] = root.gravity
                }
                if (root.gravity != Gravity.CENTER) {
                    root.gravity = Gravity.CENTER
                    changed = true
                }
            }
            is RelativeLayout -> {
                if (!savedRelativeGravities.containsKey(root)) {
                    savedRelativeGravities[root] = root.gravity
                }
                if (root.gravity != Gravity.CENTER) {
                    root.gravity = Gravity.CENTER
                    changed = true
                }
            }
            is TextView -> {
                if (!savedTextGravities.containsKey(root)) {
                    savedTextGravities[root] = root.gravity
                }
                if (root.gravity != Gravity.CENTER) {
                    root.gravity = Gravity.CENTER
                    changed = true
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (centerTitleHierarchy(root.getChildAt(i))) {
                    changed = true
                }
            }
        }
        return changed
    }

    private fun measureNaturalTitleSpan(
        centerContainer: View,
        estimatedWidth: Int,
        targetWidth: Int
    ): Int {
        if (estimatedWidth <= 0) return targetWidth
        if (estimatedWidth <= targetWidth && !hasEllipsizedTextView(centerContainer)) {
            val liveSpan = measureVisibleLeavesBounds(centerContainer, 0, 0)?.width ?: 0
            if (liveSpan in 1..targetWidth) {
                return liveSpan
            }
        }
        return minOf(estimatedWidth, targetWidth)
    }

    private fun hasEllipsizedTextView(root: View): Boolean {
        if (!isVisibleOnScreen(root)) return false
        if (root is TextView) {
            val layout = root.layout ?: return false
            return layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (hasEllipsizedTextView(root.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun estimateNaturalTitleWidth(centerContainer: View): Int {
        var maxRowWidth = 0
        fun walkRows(v: View) {
            if (!isVisibleOnScreen(v)) return
            if (v is LinearLayout && v.orientation == LinearLayout.HORIZONTAL) {
                var sum = 0
                var firstMargin = 0
                var lastMargin = 0
                var visibleCount = 0
                for (i in 0 until v.childCount) {
                    val child = v.getChildAt(i)
                    val childW = measureNaturalHorizontalChild(child)
                    if (childW <= 0) continue
                    val mlp = child.layoutParams as? ViewGroup.MarginLayoutParams
                    val lMargin = mlp?.leftMargin ?: 0
                    val rMargin = mlp?.rightMargin ?: 0
                    if (visibleCount == 0) {
                        firstMargin = lMargin
                    }
                    lastMargin = rMargin
                    sum += childW
                    visibleCount++
                }
                val trimmed = (sum - firstMargin - lastMargin).coerceAtLeast(0)
                if (trimmed > maxRowWidth) maxRowWidth = trimmed
                return
            }
            if (v is TextView && !v.text.isNullOrBlank()) {
                val w = measureNaturalTextWidth(v)
                if (w > maxRowWidth) maxRowWidth = w
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walkRows(v.getChildAt(i))
            }
        }
        walkRows(centerContainer)
        return maxRowWidth
    }

    private fun measureNaturalTextWidth(v: TextView): Int {
        val text = v.text ?: return 0
        if (text.isBlank()) return 0
        val desired = ceil(Layout.getDesiredWidth(text, v.paint).toDouble()).toInt()
        val extraCompound = (v.compoundPaddingLeft - v.paddingLeft) + (v.compoundPaddingRight - v.paddingRight)
        val base = desired + extraCompound
        return if (v.background != null) base + v.paddingLeft + v.paddingRight else base
    }

    private fun measureNaturalHorizontalChild(v: View): Int {
        if (v.visibility != View.VISIBLE) return 0
        val mlp = v.layoutParams as? ViewGroup.MarginLayoutParams
        val margins = (mlp?.leftMargin ?: 0) + (mlp?.rightMargin ?: 0)
        return when (v) {
            is TextView -> {
                val w = measureNaturalTextWidth(v)
                if (w > 0) w + margins else 0
            }
            is ImageView -> {
                if (v.drawable != null) {
                    val rawW = v.width.coerceAtLeast(v.measuredWidth)
                    val contentW = (rawW - v.paddingLeft - v.paddingRight).coerceAtLeast(0)
                    val innerW = if (contentW > 0) contentW else rawW
                    if (innerW > 0) innerW + margins else 0
                } else {
                    0
                }
            }
            is ViewGroup -> {
                var inner = 0
                for (i in 0 until v.childCount) {
                    inner += measureNaturalHorizontalChild(v.getChildAt(i))
                }
                if (inner > 0) inner + margins else 0
            }
            else -> v.width + margins
        }
    }

    private fun findLeftGroup(
        customRoot: ViewGroup?,
        toolbar: ViewGroup,
        barLeft: Int,
        barTop: Int,
        barWidth: Int
    ): Pair<View, SimpleRect>? {
        if (customRoot != null) {
            // In ba.xml / bk.xml, child 0 of customRoot (RelativeLayout) is the left back+unread LinearLayout.
            for (i in 0 until customRoot.childCount) {
                val child = customRoot.getChildAt(i)
                if (!isVisibleOnScreen(child)) continue
                val childRect = localBoundsIn(child, barLeft, barTop)
                if (childRect.left <= barWidth * 0.25f && childRect.right <= barWidth * 0.65f) {
                    val lp = child.layoutParams as? RelativeLayout.LayoutParams
                    val isCentered = lp != null && (
                        lp.getRule(RelativeLayout.CENTER_IN_PARENT) != 0 ||
                            lp.getRule(RelativeLayout.CENTER_HORIZONTAL) != 0
                        )
                    val isRightAligned = lp != null && (
                        lp.getRule(RelativeLayout.ALIGN_PARENT_RIGHT) != 0 ||
                            lp.getRule(RelativeLayout.ALIGN_PARENT_END) != 0
                        )
                    if (!isCentered && !isRightAligned) {
                        val tight = measureVisibleLeavesBounds(child, barLeft, barTop)
                        if (tight != null) return child to tight
                    }
                }
            }
        }
        // Fallback: native Toolbar navigation ImageButton if customRoot wasn't present.
        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            if (child is ImageButton && isVisibleOnScreen(child)) {
                return child to measureLeafContentBounds(child, barLeft, barTop)
            }
        }
        return null
    }

    private fun findRightGroupBounds(
        menuView: ViewGroup?,
        customRoot: ViewGroup?,
        barLeft: Int,
        barTop: Int,
        barWidth: Int
    ): SimpleRect? {
        var union: SimpleRect? = null
        if (menuView != null && isVisibleOnScreen(menuView)) {
            union = unionRects(union, measureVisibleLeavesBounds(menuView, barLeft, barTop))
        }
        if (customRoot != null) {
            for (i in 0 until customRoot.childCount) {
                val child = customRoot.getChildAt(i)
                if (!isVisibleOnScreen(child)) continue
                val lp = child.layoutParams as? RelativeLayout.LayoutParams
                val isRightAligned = lp != null && (
                    lp.getRule(RelativeLayout.ALIGN_PARENT_RIGHT) != 0 ||
                        lp.getRule(RelativeLayout.ALIGN_PARENT_END) != 0
                    )
                val childRect = localBoundsIn(child, barLeft, barTop)
                if (isRightAligned || childRect.left >= barWidth * 0.70f) {
                    union = unionRects(union, measureVisibleLeavesBounds(child, barLeft, barTop))
                }
            }
        }
        return union
    }

    private fun findCenterGroupContainer(
        customRoot: ViewGroup?,
        barLeft: Int,
        barTop: Int,
        leftGroupView: View?,
        leftBounds: SimpleRect?,
        rightBounds: SimpleRect?
    ): View? {
        if (customRoot == null) return null
        fun isExcludedEdgeGroup(child: View): Boolean {
            if (child === leftGroupView) return true
            val lp = child.layoutParams as? RelativeLayout.LayoutParams
            if (lp != null && (
                    lp.getRule(RelativeLayout.ALIGN_PARENT_RIGHT) != 0 ||
                        lp.getRule(RelativeLayout.ALIGN_PARENT_END) != 0
                    )
            ) {
                return true
            }
            return false
        }
        // 1) Explicitly centered child (e.g. title LinearLayout in 8.0.49 ba.xml).
        for (i in 0 until customRoot.childCount) {
            val child = customRoot.getChildAt(i)
            if (isExcludedEdgeGroup(child) || !isVisibleOnScreen(child)) continue
            val lp = child.layoutParams as? RelativeLayout.LayoutParams
            val isCentered = lp != null && (
                lp.getRule(RelativeLayout.CENTER_IN_PARENT) != 0 ||
                    lp.getRule(RelativeLayout.CENTER_HORIZONTAL) != 0
                )
            if (isCentered && findWidestVisibleTextView(child) != null) {
                return child
            }
        }
        // 2) Full-width centered title container (e.g. RelativeLayout in 8.0.81 bk.xml).
        for (i in 0 until customRoot.childCount) {
            val child = customRoot.getChildAt(i)
            if (isExcludedEdgeGroup(child)) continue
            if (child is ViewGroup && isVisibleOnScreen(child) &&
                child.layoutParams?.width == ViewGroup.LayoutParams.MATCH_PARENT &&
                findWidestVisibleTextView(child) != null
            ) {
                return child
            }
        }
        // 3) Fallback: child containing the widest visible TextView outside left/right groups.
        var bestContainer: View? = null
        var bestTextWidth = 0
        for (i in 0 until customRoot.childCount) {
            val child = customRoot.getChildAt(i)
            if (isExcludedEdgeGroup(child) || !isVisibleOnScreen(child)) continue
            val rect = localBoundsIn(child, barLeft, barTop)
            if (leftBounds != null && rect.right <= leftBounds.right + 4) continue
            if (rightBounds != null && rect.left >= rightBounds.left - 4) continue
            val tv = findWidestVisibleTextView(child)
            if (tv != null && tv.width > bestTextWidth) {
                bestTextWidth = tv.width
                bestContainer = child
            }
        }
        return bestContainer
    }

    private fun findWidestVisibleTextView(root: View): TextView? {
        var best: TextView? = null
        fun walk(v: View) {
            if (!isVisibleOnScreen(v)) return
            if (v is TextView && !v.text.isNullOrBlank()) {
                if (best == null || v.width > (best?.width ?: 0)) best = v
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return best
    }

    private fun measureVisibleLeavesBounds(root: View, barLeft: Int, barTop: Int): SimpleRect? {
        var union: SimpleRect? = null
        fun walk(v: View) {
            if (v === host || !isVisibleOnScreen(v)) return
            when {
                v is ImageView -> {
                    if (v.drawable != null) {
                        union = unionRects(union, measureLeafContentBounds(v, barLeft, barTop))
                    }
                }
                v is Button -> {
                    if (!v.text.isNullOrBlank() || v.background != null) {
                        union = unionRects(union, localBoundsIn(v, barLeft, barTop))
                    }
                }
                v is TextView -> {
                    if (!v.text.isNullOrBlank()) {
                        val rect = if (v.background != null) {
                            localBoundsIn(v, barLeft, barTop)
                        } else {
                            measureLeafContentBounds(v, barLeft, barTop)
                        }
                        union = unionRects(union, rect)
                    }
                }
                v is ViewGroup -> {
                    for (i in 0 until v.childCount) walk(v.getChildAt(i))
                }
            }
        }
        walk(root)
        return union
    }

    private fun measureLeafContentBounds(view: View, barLeft: Int, barTop: Int): SimpleRect {
        val full = localBoundsIn(view, barLeft, barTop)
        val innerLeft = full.left + view.paddingLeft
        val innerRight = full.right - view.paddingRight
        val innerTop = full.top + view.paddingTop
        val innerBottom = full.bottom - view.paddingBottom
        return if (innerRight > innerLeft && innerBottom > innerTop) {
            SimpleRect(innerLeft, innerTop, innerRight, innerBottom)
        } else {
            full
        }
    }

    private fun unionRects(a: SimpleRect?, b: SimpleRect?): SimpleRect? {
        if (a == null) return b
        if (b == null) return a
        return SimpleRect(
            left = minOf(a.left, b.left),
            top = minOf(a.top, b.top),
            right = maxOf(a.right, b.right),
            bottom = maxOf(a.bottom, b.bottom)
        )
    }

    private fun hideTopBarBottomDividerIfPresent(actionBar: ViewGroup) {
        val existing = hiddenDividerRef?.get()
        if (existing != null && existing.isAttachedToWindow) {
            if (existing.visibility != View.INVISIBLE) existing.visibility = View.INVISIBLE
            return
        }
        val divider = findBottomDivider(actionBar) ?: return
        hiddenDividerRef = WeakReference(divider)
        originalDividerVisibility = divider.visibility
        divider.visibility = View.INVISIBLE
    }

    private fun restoreDivider() {
        val divider = hiddenDividerRef?.get()
        val vis = originalDividerVisibility
        if (divider != null && vis != null) {
            divider.visibility = vis
        }
        hiddenDividerRef = null
        originalDividerVisibility = null
    }

    private fun findBottomDivider(root: ViewGroup): View? {
        if (root.width <= 0 || root.height <= 0) return null
        val minWidth = (root.width * 0.85f).toInt()
        fun walk(group: ViewGroup, depth: Int): View? {
            if (depth > 3) return null
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child === host || child.visibility != View.VISIBLE) continue
                val distFromBottom = group.height - child.bottom
                if (child !is ViewGroup && child.height in 1..4 && child.width >= minWidth && distFromBottom in 0..4) {
                    return child
                }
                if (child is ViewGroup) {
                    walk(child, depth + 1)?.let { return it }
                }
            }
            return null
        }
        return walk(root, 0)
    }

    private fun getOrResolveRefs(footerGroup: ViewGroup): ChatTopBarViewRefs {
        val cached = refsCache
        if (cached != null &&
            cached.actionBarContainer?.isAttachedToWindow == true &&
            cached.toolbar?.isAttachedToWindow == true &&
            cached.chattingContent?.isAttachedToWindow == true &&
            cached.scrollList?.isAttachedToWindow == true &&
            (cached.actionBarInChattingLayout || cached.actionBarOverlayLayout?.isAttachedToWindow == true) &&
            refsChildSnapshot == cached.toolbar.childCount
        ) {
            return cached
        }
        val resolved = resolveRefs(footerGroup)
        refsCache = resolved
        refsChildSnapshot = resolved.toolbar?.childCount ?: -1
        return resolved
    }

    private fun resolveRefs(footerGroup: ViewGroup): ChatTopBarViewRefs {
        val scrollLayout = (footerGroup.parent as? ViewGroup)?.takeIf {
            it.javaClass.name.endsWith("ChattingScrollLayout")
        }
        val chattingContent = scrollLayout?.let { parent ->
            (0 until parent.childCount)
                .map(parent::getChildAt)
                .filterIsInstance<ViewGroup>()
                .firstOrNull { child ->
                    child !== footerGroup && child.javaClass.name.endsWith("ChattingContent")
                }
        }
        val scrollList = chattingContent?.let(::findLargestScrollableList)
        val contentHost = scrollLayout?.parent as? ViewGroup
        val chattingUILayout = (contentHost?.parent as? ViewGroup)?.takeIf {
            it.javaClass.name.endsWith("ChattingUILayout") || it is LinearLayout
        }

        val isLauncherHost = isLauncherHostActivity(activity)
        var actionBarContainer: ViewGroup? = null
        var actionBarOverlayLayout: ViewGroup? = null
        var overlayContentFrame: ViewGroup? = null
        val overlayBodyAncestors = ArrayList<ViewGroup>(4)
        var actionBarInChattingLayout = false
        if (chattingUILayout != null) {
            actionBarContainer = (0 until chattingUILayout.childCount)
                .map(chattingUILayout::getChildAt)
                .filterIsInstance<ViewGroup>()
                .firstOrNull { it.javaClass.name.endsWith("ActionBarContainer") }
            if (actionBarContainer != null) {
                actionBarInChattingLayout = true
            }
        }
        if (actionBarContainer == null && !isLauncherHost) {
            // Standalone ChattingUI (entered from search, group/private avatar profile, etc.):
            // ActionBarOverlayLayout is the parent of android.R.id.content (ContentFrameLayout),
            // so we must walk past android.R.id.content while still stopping before any LauncherUI chrome.
            val collectedAncestors = ArrayList<ViewGroup>(6)
            var current: View? = chattingUILayout?.parent as? View ?: contentHost?.parent as? View
            var depth = 0
            while (current is ViewGroup && depth < 12) {
                if (containsLauncherHomeChrome(current)) break
                if (current.javaClass.name.endsWith("ActionBarOverlayLayout")) {
                    actionBarOverlayLayout = current
                    actionBarContainer = (0 until current.childCount)
                        .map(current::getChildAt)
                        .filterIsInstance<ViewGroup>()
                        .firstOrNull { it.javaClass.name.endsWith("ActionBarContainer") }
                    if (overlayContentFrame == null) {
                        overlayContentFrame = (0 until current.childCount)
                            .map(current::getChildAt)
                            .filterIsInstance<ViewGroup>()
                            .firstOrNull {
                                it.id == android.R.id.content ||
                                    it.javaClass.simpleName.endsWith("ContentFrameLayout")
                            }
                    }
                    break
                }
                if (current.id == android.R.id.content ||
                    current.javaClass.simpleName.endsWith("ContentFrameLayout")
                ) {
                    if (overlayContentFrame == null) {
                        overlayContentFrame = current
                    }
                } else if (overlayContentFrame == null) {
                    collectedAncestors.add(current)
                }
                current = current.parent as? View
                depth++
            }
            if (actionBarOverlayLayout != null && actionBarContainer != null) {
                overlayBodyAncestors.addAll(collectedAncestors)
            } else {
                actionBarOverlayLayout = null
                overlayContentFrame = null
            }
        }

        val toolbar = actionBarContainer?.let { bar ->
            (0 until bar.childCount)
                .map(bar::getChildAt)
                .filterIsInstance<ViewGroup>()
                .firstOrNull { it !== host && it.javaClass.name.endsWith("Toolbar") }
        }
        val actionMenuView = toolbar?.let { tb ->
            (0 until tb.childCount)
                .map(tb::getChildAt)
                .filterIsInstance<ViewGroup>()
                .firstOrNull { it.javaClass.simpleName.contains("ActionMenuView") }
        }
        val customRoot = toolbar?.let { tb ->
            (0 until tb.childCount)
                .map(tb::getChildAt)
                .filterIsInstance<ViewGroup>()
                .firstOrNull { it !== actionMenuView && it !== host }
        }

        // Locate WeChat's per-chat DrawStatusBarFrameLayout / EdgeToEdgeWrapperLayout (8.0.81)
        // or zf4.h (8.0.49), strictly below any LauncherUI home chrome container.
        var statusBarLayout: ViewGroup? = null
        var cursor: View? = chattingUILayout?.parent as? View
        var depth = 0
        while (cursor is ViewGroup && depth < 12) {
            if (containsLauncherHomeChrome(cursor)) break
            if (isLauncherHost && cursor.id == android.R.id.content) break
            if (cursor is FrameLayout && hasStatusBarDrawingApi(cursor)) {
                statusBarLayout = cursor
                break
            }
            cursor = cursor.parent as? View
            depth++
        }

        return ChatTopBarViewRefs(
            chatFooter = footerGroup,
            chattingContent = chattingContent,
            scrollList = scrollList,
            contentHost = contentHost,
            chattingUILayout = chattingUILayout,
            actionBarContainer = actionBarContainer,
            actionBarOverlayLayout = actionBarOverlayLayout,
            overlayContentFrame = overlayContentFrame,
            overlayBodyAncestors = overlayBodyAncestors,
            toolbar = toolbar,
            customRoot = customRoot,
            actionMenuView = actionMenuView,
            statusBarLayout = statusBarLayout,
            actionBarInChattingLayout = actionBarInChattingLayout
        )
    }

    private fun isLauncherHostActivity(act: Activity?): Boolean {
        val name = act?.javaClass?.name ?: return false
        return name.endsWith(".LauncherUI") || name == "com.tencent.mm.ui.LauncherUI"
    }

    private fun invokeSetOverlayMode(view: View, enabled: Boolean): Boolean {
        val method = KavaReflector.findMethodRecursive(
            view.javaClass,
            "setOverlayMode",
            Boolean::class.javaPrimitiveType!!
        ) ?: return false
        KavaReflector.invoke(method, view, enabled)
        return true
    }

    private fun hasStatusBarDrawingApi(view: View): Boolean {
        val cls = view.javaClass
        return KavaReflector.findMethodRecursive(cls, "getDrawnStatusBarHeight") != null &&
            KavaReflector.findMethodRecursive(cls, "setStatusBarColor", Int::class.javaPrimitiveType!!) != null
    }

    private fun invokeGetDrawnStatusBarHeight(view: View): Int {
        val method = KavaReflector.findMethodRecursive(view.javaClass, "getDrawnStatusBarHeight") ?: return 0
        return (KavaReflector.invoke(method, view) as? Int) ?: 0
    }

    private fun invokeSetStatusBarColor(view: View, color: Int) {
        val method = KavaReflector.findMethodRecursive(
            view.javaClass,
            "setStatusBarColor",
            Int::class.javaPrimitiveType!!
        ) ?: return
        KavaReflector.invoke(method, view, color)
    }

    private fun resolveRestoreStatusBarColor(refs: ChatTopBarViewRefs): Int {
        val bg = refs.actionBarContainer?.background
        if (bg is ColorDrawable && AndroidColor.alpha(bg.color) > 0) {
            return bg.color
        }
        return if (isDarkState) AndroidColor.rgb(17, 17, 17) else AndroidColor.rgb(237, 237, 237)
    }

    private fun readSystemStatusBarHeight(): Int {
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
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

    private fun findLargestScrollableList(root: ViewGroup): View? {
        var best: View? = null
        var bestArea = 0L
        fun walk(view: View) {
            if (view.visibility != View.VISIBLE) return
            if (view is AbsListView || isRecyclerView(view)) {
                val area = view.width.toLong() * view.height.toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = view
                }
                return
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        walk(root)
        return best
    }

    private fun isRecyclerView(view: View): Boolean {
        var current: Class<*>? = view.javaClass
        while (current != null && current != ViewGroup::class.java && current != Any::class.java) {
            if (current.simpleName.endsWith("RecyclerView")) return true
            current = current.superclass
        }
        return false
    }

    private fun isVisibleOnScreen(view: View): Boolean =
        view.isShown && view.visibility == View.VISIBLE && view.width > 0 && view.height > 0

    private fun localBoundsIn(view: View, originLeft: Int, originTop: Int): SimpleRect {
        view.getLocationInWindow(tmpLoc)
        val left = tmpLoc[0] - originLeft
        val top = tmpLoc[1] - originTop
        return SimpleRect(left, top, left + view.width, top + view.height)
    }

    private fun saveBackgroundIfNeeded(view: View): SavedBackground =
        savedBackgrounds.getOrPut(view) {
            SavedBackground(
                drawable = view.background,
                left = view.paddingLeft,
                top = view.paddingTop,
                right = view.paddingRight,
                bottom = view.paddingBottom
            )
        }

    private fun makeBackgroundTransparent(view: View) {
        val bg = view.background ?: return
        if (bg is ColorDrawable && bg.color == AndroidColor.TRANSPARENT) return
        val saved = saveBackgroundIfNeeded(view)
        view.background = null
        view.setPadding(saved.left, saved.top, saved.right, saved.bottom)
    }

    private fun savePaddingIfNeeded(view: View): SavedPadding =
        savedPaddings.getOrPut(view) {
            SavedPadding(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        }

    private fun saveMarginIfNeeded(view: View, lp: ViewGroup.MarginLayoutParams): SavedMargin =
        savedMargins.getOrPut(view) {
            SavedMargin(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
        }

    private fun setClipDisabled(group: ViewGroup) {
        if (!savedClipChildren.containsKey(group)) savedClipChildren[group] = group.clipChildren
        if (!savedClipToPadding.containsKey(group)) savedClipToPadding[group] = group.clipToPadding
        if (group.clipChildren) group.clipChildren = false
        if (group.clipToPadding) group.clipToPadding = false
    }

    private fun saveAndSetClipToPadding(group: ViewGroup, clip: Boolean) {
        if (!savedClipToPadding.containsKey(group)) savedClipToPadding[group] = group.clipToPadding
        if (group.clipToPadding != clip) group.clipToPadding = clip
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

    private data class SimpleRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
    }

    private data class SavedBackground(
        val drawable: Drawable?,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    private data class SavedPadding(val left: Int, val top: Int, val right: Int, val bottom: Int)
    private data class SavedMargin(val left: Int, val top: Int, val right: Int, val bottom: Int)

    companion object {
        const val TOPBAR_GLASS_HOST_TAG = "Hchat_FloatingChatTopBarGlassHost"
        const val TOP_BANNER_GLASS_HOST_TAG = "Hchat_FloatingChatTopBannerGlassHost"
        private const val CONTENT_SIG_CHECK_INTERVAL_MS = 150L
        private const val MAX_PRE_DRAW_SKIPS = 3
        private const val SLOT_LEFT = 0
        private const val SLOT_CENTER = 1
        private const val SLOT_RIGHT = 2
        private const val SLOT_UNIFIED = 3
        private const val SLOT_BANNER_BASE = 10
    }
}

@Composable
private fun FloatingChatTopBarGlassContent(
    sourceView: View,
    scrollTrackView: View?,
    opaqueBackgroundColor: Color,
    refreshToken: Int,
    capsules: List<TopBarGlassCapsule>,
    config: FloatingChatTopBarConfig,
    isDark: Boolean
) {
    if (capsules.isEmpty()) return
    val density = LocalDensity.current
    val effectiveGlass = config.glassEnabled && Build.VERSION.SDK_INT >= 33
    val tintAlpha = (config.glassAlpha / 100f).coerceIn(0f, 1f)
    val topSurfaceColor = if (isDark) {
        Color(0xFF2C2C2E).copy(alpha = (tintAlpha * 0.92f).coerceIn(0.05f, 0.90f))
    } else {
        Color.White.copy(alpha = (tintAlpha * 0.88f).coerceIn(0.05f, 0.90f))
    }
    val bottomSurfaceColor = if (isDark) {
        Color(0xFF1C1C1E).copy(alpha = (tintAlpha * 0.62f).coerceIn(0.04f, 0.86f))
    } else {
        Color(0xFFF0F2F7).copy(alpha = (tintAlpha * 0.50f).coerceIn(0.04f, 0.86f))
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
    val backdrop = if (effectiveGlass) {
        rememberOpaqueViewBackdrop(
            sourceView = sourceView,
            scrollTrackView = scrollTrackView,
            fillColorArgb = opaqueBackgroundColor.toArgb(),
            blurRadiusDp = config.blurRadius,
            band = ChatBackdropBand.TOP,
            refreshToken = refreshToken
        )
    } else {
        null
    }
    val highlight = if (effectiveGlass) {
        rememberChatLiquidGlassHighlight(alpha = if (isDark) 0.62f else 0.95f)
    } else {
        null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        capsules.forEach { capsule ->
            key(capsule.slot) {
                val cornerDp = with(density) { capsule.cornerRadiusPx.toDp() }
                val widthDp = with(density) { capsule.width.toDp() }
                val heightDp = with(density) { capsule.height.toDp() }
                val shape = remember(cornerDp) { RoundedCornerShape(cornerDp) }
                Box(
                    modifier = Modifier
                        .offset { IntOffset(capsule.left, capsule.top) }
                        .width(widthDp)
                        .height(heightDp)
                        .graphicsLayer()
                        .chatLiquidGlassDropShadow(
                            shape = shape,
                            isDark = isDark,
                            shadowRadius = 8.dp,
                            shadowAlphaLight = 0.09f,
                            shadowAlphaDark = 0.30f
                        )
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .chatLiquidGlassBackground(
                                shape = shape,
                                backdrop = backdrop,
                                highlight = highlight,
                                params = glassParams,
                                surfaceBrush = surfaceBrush,
                                fallbackSurfaceBrush = fallbackSurfaceBrush,
                                rimBrush = rimBrush,
                                borderWidth = 0.7.dp
                            )
                    )
                }
            }
        }
    }
}
