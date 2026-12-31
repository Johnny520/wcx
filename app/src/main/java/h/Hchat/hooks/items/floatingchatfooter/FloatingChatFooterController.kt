package h.Hchat.hooks.items.floatingchatfooter

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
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
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

@Immutable
private data class FooterGlassCapsule(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val cornerRadiusPx: Float
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

private data class CapsuleLayoutResult(
    val topAnchorInWindow: Int,
    val coverTopLocal: Int
)

private data class ChatFooterViewRefs(
    val chatFooter: ViewGroup,
    val chattingScrollLayout: ViewGroup?,
    val chattingContent: ViewGroup?,
    val scrollList: View?,
    val rootContainer: ViewGroup?,
    val topAreaView: View?,
    val mainFooterContainer: ViewGroup?,
    val inputRowContainer: ViewGroup?,
    val inputRowBar: LinearLayout?,
    val centerSlot: View?,
    val inputEditPill: ViewGroup?,
    val inputEditText: View?,
    val voiceRecordButton: Button?,
    val voiceButton: View?,
    val emojiContainer: View?,
    val emojiButton: View?,
    val plusContainer: View?,
    val plusButton: View?,
    val sendButton: Button?,
    val bottomSpacer: View?,
    val chatFooterBottom: ViewGroup?
)

/**
 * Turns WeChat's native [ChatFooter] input bar (and optionally its expanded `+` `AppPanel`
 * and emoji `SmileyPanel`) into transparent floating rounded Liquid Glass capsules
 * (unified capsule by default, or separated voice / input / emoji / plus capsules)
 * backed by the real `ChattingContent` wallpaper and scrolling message list.
 *
 * Structural view resolution only — verified on WeChat 8.0.49 and 8.0.81 layout trees.
 */
internal class FloatingChatFooterController(
    private val chatFooter: View,
    initialConfig: FloatingChatFooterConfig
) {
    private val context: Context = chatFooter.context
    private val activity: Activity? = findActivity(context)
    private val owner = ChatEmbeddedComposeOwner()

    private var configState by mutableStateOf(initialConfig)
    private var capsulesState by mutableStateOf<List<FooterGlassCapsule>>(emptyList())
    private var panelGlassActiveState by mutableStateOf(false)
    private var isDarkState by mutableStateOf(false)
    private var sourceViewState by mutableStateOf<View?>(null)
    private var scrollTrackState by mutableStateOf<View?>(null)
    private var backdropRefreshToken by mutableIntStateOf(0)
    private var refsCache: ChatFooterViewRefs? = null
    private var refsChildSnapshot = -1

    private var attached = false
    private var active = false
    private var destroyed = false
    private var contentBound = false
    private var windowBackgrounded = false
    private var layoutSyncScheduled = false

    private var fastPathValid = false
    private var lastAppliedConfig: FloatingChatFooterConfig? = null
    private var lastFooterW = -1
    private var lastFooterH = -1
    private var lastFooterLeft = Int.MIN_VALUE
    private var lastFooterTop = Int.MIN_VALUE
    private var lastFooterTransX = Float.NaN
    private var lastFooterTransY = Float.NaN
    private var lastInputRowH = -1
    private var lastTopAreaVis = -1
    private var lastTopAreaH = -1
    private var lastSpacerH = -1
    private var lastPanelVis = -1
    private var lastPanelH = -1
    private var lastPanelKind = 0
    private var lastScrollLayoutH = -1
    private var lastVoiceBtnVis = -1
    private var lastEmojiBtnVis = -1
    private var lastPlusBtnVis = -1
    private var lastSendBtnVis = -1
    private var lastVoiceRecVis = -1
    private var lastInputPillH = -1

    private val savedBackgrounds = WeakHashMap<View, SavedBackground>()
    private val savedPanelBackgrounds = WeakHashMap<View, SavedBackground>()
    private val hiddenPanelDividers = WeakHashMap<View, Int>()
    private val savedPaddings = WeakHashMap<View, SavedPadding>()
    private val savedMargins = WeakHashMap<View, SavedMargin>()
    private val savedHeights = WeakHashMap<View, Int>()
    private val savedClipChildren = WeakHashMap<ViewGroup, Boolean>()
    private val savedClipToPadding = WeakHashMap<ViewGroup, Boolean>()
    private val appliedPanelFallbackBg = WeakHashMap<View, Boolean>()
    private var hiddenFooterDividerRef: WeakReference<View>? = null
    private var originalFooterDividerVisibility: Int? = null

    private val tmpFooterLoc = IntArray(2)
    private val tmpLoc = IntArray(2)

    private val layoutSyncRunnable = Runnable {
        layoutSyncScheduled = false
        if (!destroyed && attached) {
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
            tag = FOOTER_GLASS_HOST_TAG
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
            // Never inflate ChatFooter's wrap_content height during FrameLayout pass 1.
            // FrameLayout pass 2 re-measures MATCH_PARENT children with EXACTLY(footerHeight).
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

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (!destroyed && attached && !canSkipPreDraw()) {
            applyCurrentState()
        }
        true
    }

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        fastPathValid = false
        if (!destroyed && attached) {
            scheduleLayoutSync()
        }
    }

    fun updateConfig(config: FloatingChatFooterConfig) {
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
        refsCache = null
        sourceViewState = null
        scrollTrackState = null
        owner.clear(composeView)
        owner.clear(host)
        owner.destroy()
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
    }

    private fun canSkipPreDraw(): Boolean {
        if (!fastPathValid || !active) return false
        val config = configState
        if (!config.enabled || config != lastAppliedConfig) return false
        val footerGroup = chatFooter as? ViewGroup ?: return false
        if (!footerGroup.isAttachedToWindow ||
            footerGroup.windowVisibility != View.VISIBLE ||
            !footerGroup.isShown ||
            footerGroup.visibility != View.VISIBLE ||
            footerGroup.alpha <= 0.01f
        ) {
            return false
        }
        if (host.parent !== footerGroup || host.visibility != View.VISIBLE) return false
        val refs = refsCache ?: return false
        if (refsChildSnapshot != footerGroup.childCount ||
            refs.chattingContent?.isAttachedToWindow != true ||
            refs.scrollList?.isAttachedToWindow != true
        ) {
            return false
        }
        if (isNightMode(activity ?: context) != isDarkState) return false
        return footerGroup.width == lastFooterW &&
            footerGroup.height == lastFooterH &&
            footerGroup.left == lastFooterLeft &&
            footerGroup.top == lastFooterTop &&
            footerGroup.translationX == lastFooterTransX &&
            footerGroup.translationY == lastFooterTransY &&
            (refs.inputRowContainer?.height ?: 0) == lastInputRowH &&
            (refs.topAreaView?.visibility ?: -1) == lastTopAreaVis &&
            (refs.topAreaView?.height ?: 0) == lastTopAreaH &&
            (refs.bottomSpacer?.height ?: 0) == lastSpacerH &&
            (refs.chatFooterBottom?.visibility ?: -1) == lastPanelVis &&
            (refs.chatFooterBottom?.height ?: 0) == lastPanelH &&
            detectExpandedPanelKind(refs.chatFooterBottom) == lastPanelKind &&
            (refs.chattingScrollLayout?.height ?: 0) == lastScrollLayoutH &&
            (refs.voiceButton?.visibility ?: -1) == lastVoiceBtnVis &&
            (refs.emojiButton?.visibility ?: -1) == lastEmojiBtnVis &&
            (refs.plusButton?.visibility ?: -1) == lastPlusBtnVis &&
            (refs.sendButton?.visibility ?: -1) == lastSendBtnVis &&
            (refs.voiceRecordButton?.visibility ?: -1) == lastVoiceRecVis &&
            (refs.inputEditPill?.height ?: 0) == lastInputPillH
    }

    private fun recordFastPathSnapshot(
        footerGroup: ViewGroup,
        refs: ChatFooterViewRefs,
        config: FloatingChatFooterConfig,
        panelKind: Int
    ) {
        lastAppliedConfig = config
        lastFooterW = footerGroup.width
        lastFooterH = footerGroup.height
        lastFooterLeft = footerGroup.left
        lastFooterTop = footerGroup.top
        lastFooterTransX = footerGroup.translationX
        lastFooterTransY = footerGroup.translationY
        lastInputRowH = refs.inputRowContainer?.height ?: 0
        lastTopAreaVis = refs.topAreaView?.visibility ?: -1
        lastTopAreaH = refs.topAreaView?.height ?: 0
        lastSpacerH = refs.bottomSpacer?.height ?: 0
        lastPanelVis = refs.chatFooterBottom?.visibility ?: -1
        lastPanelH = refs.chatFooterBottom?.height ?: 0
        lastPanelKind = panelKind
        lastScrollLayoutH = refs.chattingScrollLayout?.height ?: 0
        lastVoiceBtnVis = refs.voiceButton?.visibility ?: -1
        lastEmojiBtnVis = refs.emojiButton?.visibility ?: -1
        lastPlusBtnVis = refs.plusButton?.visibility ?: -1
        lastSendBtnVis = refs.sendButton?.visibility ?: -1
        lastVoiceRecVis = refs.voiceRecordButton?.visibility ?: -1
        lastInputPillH = refs.inputEditPill?.height ?: 0
        fastPathValid = true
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

    private fun applyCurrentState() {
        val config = configState
        val footerGroup = chatFooter as? ViewGroup ?: run {
            restore()
            return
        }
        if (!config.enabled || !footerGroup.isAttachedToWindow) {
            restore()
            return
        }
        // Preserve floating footer state while WeChat is simply backgrounded (onStop) so
        // foreground return never tears down margins/list padding or locks scrolling.
        if (footerGroup.windowVisibility != View.VISIBLE) {
            windowBackgrounded = true
            fastPathValid = false
            return
        }
        val refs = getOrResolveRefs(footerGroup)
        val shouldEnable = isChatFooterOnScreen() &&
            refs.inputRowBar != null &&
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
        ensureHostMounted(footerGroup)
        if (!wasActive) {
            backdropRefreshToken++
        } else if (resumedFromBackground) {
            host.removeCallbacks(resumeRefreshRunnable)
            host.postOnAnimation(resumeRefreshRunnable)
        }
        val panelKind = detectExpandedPanelKind(refs.chatFooterBottom)
        val panelGlassActive = when (panelKind) {
            PANEL_KIND_PLUS -> config.plusPanelGlass
            PANEL_KIND_EMOJI -> config.emojiPanelGlass
            else -> false
        }
        if (panelGlassActiveState != panelGlassActive) {
            panelGlassActiveState = panelGlassActive
            backdropRefreshToken++
        }
        applyVisualMutations(refs, config, panelGlassActive)
        hideFooterTopDividerIfPresent(footerGroup)
        bindComposeContentIfNeeded(refs)
        val capsuleLayout = updateCapsules(refs, config, panelGlassActive)
        val overlapPx = applyScrollOverlap(refs)
        val footerCoverPx = (overlapPx - capsuleLayout.coverTopLocal).coerceAtLeast(0)
        ChatFooterChromeCoordinator.updateFooter(
            chatFooter = footerGroup,
            active = true,
            topAnchorInWindow = capsuleLayout.topAnchorInWindow,
            footerCoverPx = footerCoverPx,
            backdropSourceView = refs.chattingContent,
            scrollList = refs.scrollList
        )
        active = true
        recordFastPathSnapshot(footerGroup, refs, config, panelKind)
    }

    private fun restore() {
        fastPathValid = false
        host.removeCallbacks(resumeRefreshRunnable)
        val hadMutations = active || host.parent != null || savedBackgrounds.isNotEmpty() ||
            savedPanelBackgrounds.isNotEmpty() || hiddenPanelDividers.isNotEmpty() ||
            savedMargins.isNotEmpty() || savedPaddings.isNotEmpty() || savedHeights.isNotEmpty() ||
            savedClipChildren.isNotEmpty() || savedClipToPadding.isNotEmpty() ||
            hiddenFooterDividerRef != null
        ChatFooterChromeCoordinator.clearFooter(chatFooter)
        if (!hadMutations) return

        active = false
        panelGlassActiveState = false
        capsulesState = emptyList()
        if (host.visibility != View.GONE) {
            host.visibility = View.GONE
        }
        restoreFooterDivider()
        restorePanelGlassMutations()

        savedBackgrounds.forEach { (view, saved) ->
            view.background = saved.drawable
            if (!savedPaddings.containsKey(view)) {
                view.setPadding(saved.left, saved.top, saved.right, saved.bottom)
            }
        }
        savedBackgrounds.clear()
        appliedPanelFallbackBg.clear()

        savedPaddings.forEach { (view, pad) ->
            view.setPadding(pad.left, pad.top, pad.right, pad.bottom)
        }
        savedPaddings.clear()

        savedMargins.forEach { (view, margin) ->
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
            val nextLeft = if (margin.restoreLeft) margin.left else lp.leftMargin
            val nextTop = if (margin.restoreTop) margin.top else lp.topMargin
            val nextRight = if (margin.restoreRight) margin.right else lp.rightMargin
            val nextBottom = if (margin.restoreBottom) margin.bottom else lp.bottomMargin
            if (lp.leftMargin != nextLeft || lp.topMargin != nextTop ||
                lp.rightMargin != nextRight || lp.bottomMargin != nextBottom
            ) {
                lp.setMargins(nextLeft, nextTop, nextRight, nextBottom)
                view.layoutParams = lp
            }
        }
        savedMargins.clear()

        savedHeights.forEach { (view, height) ->
            val lp = view.layoutParams ?: return@forEach
            if (lp.height != height) {
                lp.height = height
                view.layoutParams = lp
            }
        }
        savedHeights.clear()

        savedClipChildren.forEach { (group, clip) -> group.clipChildren = clip }
        savedClipChildren.clear()

        savedClipToPadding.forEach { (group, clip) -> group.clipToPadding = clip }
        savedClipToPadding.clear()
    }

    private fun ensureHostMounted(footerGroup: ViewGroup) {
        if (host.parent !== footerGroup) {
            (host.parent as? ViewGroup)?.removeView(host)
            footerGroup.addView(
                host,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            contentBound = false
        }
        if (host.visibility != View.VISIBLE) {
            host.visibility = View.VISIBLE
            backdropRefreshToken++
        }
    }

    private fun bindComposeContentIfNeeded(refs: ChatFooterViewRefs) {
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
                val panelGlassActive = panelGlassActiveState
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
                    FloatingChatFooterGlassContent(
                        sourceView = currentSource,
                        scrollTrackView = currentScroll,
                        opaqueBackgroundColor = fallbackBg,
                        refreshToken = refreshToken,
                        capsules = capsules,
                        panelGlassActive = panelGlassActive,
                        config = cfg,
                        isDark = isDark
                    )
                }
            }
        }
    }

    private fun applyVisualMutations(
        refs: ChatFooterViewRefs,
        config: FloatingChatFooterConfig,
        panelGlassActive: Boolean
    ) {
        val density = context.resources.displayMetrics.density
        setClipDisabled(refs.chatFooter)
        refs.rootContainer?.let(::setClipDisabled)
        refs.mainFooterContainer?.let(::setClipDisabled)
        refs.inputRowContainer?.let(::setClipDisabled)
        refs.inputRowBar?.let(::setClipDisabled)
        if (refs.scrollList is ViewGroup) {
            saveAndSetClipToPadding(refs.scrollList, false)
            (refs.scrollList.parent as? ViewGroup)?.let { saveAndSetClipToPadding(it, false) }
        }

        makeBackgroundTransparent(refs.chatFooter)
        refs.rootContainer?.let(::makeBackgroundTransparent)
        refs.mainFooterContainer?.let(::makeBackgroundTransparent)
        refs.inputRowContainer?.let(::makeBackgroundTransparent)
        refs.inputEditPill?.let(::makeBackgroundTransparent)
        refs.voiceRecordButton?.let(::makeBackgroundTransparent)

        val bottomPanel = refs.chatFooterBottom
        if (bottomPanel != null && isBottomPanelExpanded(bottomPanel)) {
            if (panelGlassActive) {
                if (appliedPanelFallbackBg[bottomPanel] == true) {
                    savedBackgrounds[bottomPanel]?.let { saved ->
                        bottomPanel.background = saved.drawable
                        bottomPanel.setPadding(saved.left, saved.top, saved.right, saved.bottom)
                    }
                    appliedPanelFallbackBg.remove(bottomPanel)
                }
                applyPanelGlassMutations(bottomPanel)
            } else {
                restorePanelGlassMutations()
                val panelHasOwnBg = bottomPanel.background != null ||
                    (0 until bottomPanel.childCount).any { idx ->
                        val child = bottomPanel.getChildAt(idx)
                        child.visibility == View.VISIBLE && child.background != null
                    }
                if (!panelHasOwnBg) {
                    saveBackgroundIfNeeded(bottomPanel)
                    val bgColor = if (isDarkState) {
                        AndroidColor.rgb(30, 30, 30)
                    } else {
                        AndroidColor.rgb(247, 247, 247)
                    }
                    bottomPanel.background = ColorDrawable(bgColor)
                    appliedPanelFallbackBg[bottomPanel] = true
                }
            }
        } else {
            restorePanelGlassMutations()
            if (bottomPanel != null && appliedPanelFallbackBg[bottomPanel] == true) {
                savedBackgrounds[bottomPanel]?.let { saved ->
                    bottomPanel.background = saved.drawable
                    bottomPanel.setPadding(saved.left, saved.top, saved.right, saved.bottom)
                }
                appliedPanelFallbackBg.remove(bottomPanel)
            }
        }

        refs.inputRowBar?.let { row ->
            val saved = savePaddingIfNeeded(row)
            val extraSideDp = if (config.unifiedBar) {
                maxOf(6, config.sideMargin + 2)
            } else {
                maxOf(4, config.sideMargin - 2)
            }
            val minSidePx = (extraSideDp * density).roundToInt()
            val desiredLeft = saved.left + minSidePx
            val desiredRight = saved.right + minSidePx
            if (row.paddingLeft != desiredLeft || row.paddingRight != desiredRight ||
                row.paddingTop != saved.top || row.paddingBottom != saved.bottom
            ) {
                row.setPadding(desiredLeft, saved.top, desiredRight, saved.bottom)
            }
        }
        refs.inputEditPill?.let { pill ->
            val saved = savePaddingIfNeeded(pill)
            val minHorizontalPx = (12f * density).roundToInt()
            val desiredLeft = maxOf(saved.left, minHorizontalPx)
            val desiredRight = maxOf(saved.right, minHorizontalPx)
            if (pill.paddingLeft != desiredLeft || pill.paddingRight != desiredRight ||
                pill.paddingTop != saved.top || pill.paddingBottom != saved.bottom
            ) {
                pill.setPadding(desiredLeft, saved.top, desiredRight, saved.bottom)
            }
        }
        refs.voiceRecordButton?.let { btn ->
            val saved = savePaddingIfNeeded(btn)
            val minHorizontalPx = (12f * density).roundToInt()
            val desiredLeft = maxOf(saved.left, minHorizontalPx)
            val desiredRight = maxOf(saved.right, minHorizontalPx)
            if (btn.paddingLeft != desiredLeft || btn.paddingRight != desiredRight ||
                btn.paddingTop != saved.top || btn.paddingBottom != saved.bottom
            ) {
                btn.setPadding(desiredLeft, saved.top, desiredRight, saved.bottom)
            }
        }
        refs.centerSlot?.let { slot ->
            val lp = slot.layoutParams as? ViewGroup.MarginLayoutParams ?: return@let
            val saved = saveMarginIfNeeded(slot, lp, restoreLeft = true, restoreRight = true)
            val minGapPx = (6f * density).roundToInt()
            val desiredLeft = maxOf(saved.left, minGapPx)
            val desiredRight = maxOf(saved.right, minGapPx)
            if (lp.leftMargin != desiredLeft || lp.rightMargin != desiredRight) {
                lp.leftMargin = desiredLeft
                lp.rightMargin = desiredRight
                slot.layoutParams = lp
            }
        }
        refs.voiceRecordButton?.takeIf { it.parent === refs.inputRowBar }?.let { btn ->
            val lp = btn.layoutParams as? ViewGroup.MarginLayoutParams ?: return@let
            val saved = saveMarginIfNeeded(btn, lp, restoreLeft = true, restoreRight = true)
            val minGapPx = (6f * density).roundToInt()
            val desiredLeft = maxOf(saved.left, minGapPx)
            val desiredRight = maxOf(saved.right, minGapPx)
            if (lp.leftMargin != desiredLeft || lp.rightMargin != desiredRight) {
                lp.leftMargin = desiredLeft
                lp.rightMargin = desiredRight
                btn.layoutParams = lp
            }
        }
        // Give emoji and plus buttons distinct horizontal breathing room when separated into
        // independent capsules so the two circular pills never collide or merge visually.
        refs.emojiContainer?.let { emojiSlot ->
            val lp = emojiSlot.layoutParams as? ViewGroup.MarginLayoutParams ?: return@let
            val saved = saveMarginIfNeeded(emojiSlot, lp, restoreRight = true)
            val desiredRight = if (!config.unifiedBar) {
                maxOf(saved.right, (6f * density).roundToInt())
            } else {
                saved.right
            }
            if (lp.rightMargin != desiredRight) {
                lp.rightMargin = desiredRight
                emojiSlot.layoutParams = lp
            }
        }
        refs.plusContainer?.let { plusSlot ->
            val lp = plusSlot.layoutParams as? ViewGroup.MarginLayoutParams ?: return@let
            val saved = saveMarginIfNeeded(plusSlot, lp, restoreLeft = true)
            val desiredLeft = if (!config.unifiedBar) {
                maxOf(saved.left, (2f * density).roundToInt())
            } else {
                saved.left
            }
            if (lp.leftMargin != desiredLeft) {
                lp.leftMargin = desiredLeft
                plusSlot.layoutParams = lp
            }
        }

        val desiredLiftPx = (config.bottomMargin * density).roundToInt()
        val spacer = refs.bottomSpacer
        if (spacer != null) {
            saveHeightIfNeeded(spacer)
            val lp = spacer.layoutParams ?: return
            if (lp.height != desiredLiftPx) {
                lp.height = desiredLiftPx
                spacer.layoutParams = lp
            }
        } else {
            // WeChat 8.0.49 has no bottom spacer view inside mainFooterContainer.
            refs.inputRowContainer?.let { container ->
                val saved = savePaddingIfNeeded(container)
                val desiredBottom = saved.bottom + desiredLiftPx
                if (container.paddingBottom != desiredBottom ||
                    container.paddingLeft != saved.left ||
                    container.paddingTop != saved.top ||
                    container.paddingRight != saved.right
                ) {
                    container.setPadding(saved.left, saved.top, saved.right, desiredBottom)
                }
            }
        }
    }

    private fun updateCapsules(
        refs: ChatFooterViewRefs,
        config: FloatingChatFooterConfig,
        panelGlassActive: Boolean
    ): CapsuleLayoutResult {
        val footer = refs.chatFooter
        val rowBar = refs.inputRowBar
        footer.getLocationInWindow(tmpFooterLoc)
        val footerLeft = tmpFooterLoc[0]
        val footerTop = tmpFooterLoc[1]
        if (rowBar == null || footer.width <= 0 || footer.height <= 0 || !rowBar.isShown) {
            capsulesState = emptyList()
            return CapsuleLayoutResult(topAnchorInWindow = footerTop, coverTopLocal = 0)
        }

        val density = context.resources.displayMetrics.density
        val footerWidth = footer.width
        val edgeInsetPx = (config.sideMargin * density).roundToInt().coerceAtLeast((2f * density).roundToInt())
        val gapPx = (6f * density).roundToInt()
        val basePillHeightPx = (40f * density).roundToInt()
        val configuredCornerPx = config.cornerRadius * density

        val voiceBtn = refs.voiceButton?.takeIf(::isVisibleOnScreen)
        val emojiBtn = refs.emojiButton?.takeIf(::isVisibleOnScreen)
        val plusBtn = refs.plusButton?.takeIf(::isVisibleOnScreen)
        val sendBtn = refs.sendButton?.takeIf(::isVisibleOnScreen)
        val centerTarget = when {
            refs.voiceRecordButton?.let(::isVisibleOnScreen) == true -> refs.voiceRecordButton
            refs.inputEditPill?.let(::isVisibleOnScreen) == true -> refs.inputEditPill
            else -> null
        }

        val centerRect = centerTarget?.let { localBoundsInFooter(it, footerLeft, footerTop) }
        val centerSlotRect = refs.centerSlot?.takeIf(::isVisibleOnScreen)?.let {
            localBoundsInFooter(it, footerLeft, footerTop)
        }
        val voiceBounds = voiceBtn?.let { localBoundsInFooter(it, footerLeft, footerTop) }
        val emojiBounds = emojiBtn?.let { localBoundsInFooter(it, footerLeft, footerTop) }
        val plusBounds = plusBtn?.let { localBoundsInFooter(it, footerLeft, footerTop) }
        val sendBounds = sendBtn?.let { localBoundsInFooter(it, footerLeft, footerTop) }

        val pillHeight = when {
            centerRect != null && centerRect.height in (32f * density).roundToInt()..(48f * density).roundToInt() ->
                centerRect.height
            else -> basePillHeightPx
        }
        val halfPill = pillHeight / 2f
        val pillCorner = configuredCornerPx.coerceAtMost(halfPill)

        fun circleVerticalBounds(bounds: SimpleRect): Pair<Int, Int> {
            val cy = (bounds.top + bounds.bottom) / 2f
            val top = (cy - halfPill).roundToInt()
            return top to (top + pillHeight)
        }

        val fallbackRowBottom = centerRect?.bottom
            ?: voiceBounds?.let { it.bottom + (4f * density).roundToInt() }
            ?: localBoundsInFooter(rowBar, footerLeft, footerTop).bottom
        val fallbackPillTop = fallbackRowBottom - pillHeight

        val nextCapsules = ArrayList<FooterGlassCapsule>(5)
        var effectiveRowBottom = fallbackRowBottom

        if (config.unifiedBar) {
            val vPad = (4f * density).roundToInt()
            var contentTop = centerRect?.top ?: fallbackPillTop
            var contentBottom = centerRect?.bottom ?: fallbackRowBottom
            centerSlotRect?.let {
                contentTop = minOf(contentTop, it.top)
                contentBottom = maxOf(contentBottom, it.bottom)
            }
            listOfNotNull(voiceBounds, emojiBounds, plusBounds, sendBounds).forEach { b ->
                val (bt, bb) = circleVerticalBounds(b)
                contentTop = minOf(contentTop, bt)
                contentBottom = maxOf(contentBottom, bb)
            }
            val top = contentTop - vPad
            val bottom = contentBottom + vPad
            effectiveRowBottom = maxOf(effectiveRowBottom, bottom)
            val h = (bottom - top).toFloat()
            val left = edgeInsetPx
            val right = (footerWidth - edgeInsetPx).coerceAtLeast(left + (40f * density).roundToInt())
            nextCapsules.add(
                FooterGlassCapsule(
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    cornerRadiusPx = (h / 2f).coerceAtMost(configuredCornerPx)
                )
            )
        } else {
            var voiceCircle: FooterGlassCapsule? = null
            if (voiceBounds != null) {
                val cx = (voiceBounds.left + voiceBounds.right) / 2f
                var left = (cx - halfPill).roundToInt()
                if (left < edgeInsetPx) left = edgeInsetPx
                val (btnTop, btnBottom) = circleVerticalBounds(voiceBounds)
                effectiveRowBottom = maxOf(effectiveRowBottom, btnBottom)
                voiceCircle = FooterGlassCapsule(
                    left = left,
                    top = btnTop,
                    right = left + pillHeight,
                    bottom = btnBottom,
                    cornerRadiusPx = pillCorner
                )
                nextCapsules.add(voiceCircle)
            }

            // Always keep plus button and emoji button in two separate circular capsules.
            var plusCircle: FooterGlassCapsule? = null
            if (plusBounds != null && sendBounds == null) {
                val cx = (plusBounds.left + plusBounds.right) / 2f
                val right = (cx + halfPill).roundToInt().coerceAtMost(footerWidth - edgeInsetPx)
                val left = (right - pillHeight).coerceAtLeast(edgeInsetPx)
                val (btnTop, btnBottom) = circleVerticalBounds(plusBounds)
                effectiveRowBottom = maxOf(effectiveRowBottom, btnBottom)
                plusCircle = FooterGlassCapsule(
                    left = left,
                    top = btnTop,
                    right = left + pillHeight,
                    bottom = btnBottom,
                    cornerRadiusPx = pillCorner
                )
                nextCapsules.add(plusCircle)
            }

            var emojiCircle: FooterGlassCapsule? = null
            if (emojiBounds != null) {
                val cx = (emojiBounds.left + emojiBounds.right) / 2f
                val maxEmojiRight = when {
                    plusCircle != null -> plusCircle.left - gapPx
                    sendBounds != null -> sendBounds.left - gapPx
                    else -> footerWidth - edgeInsetPx
                }
                var right = (cx + halfPill).roundToInt().coerceAtMost(maxEmojiRight)
                var left = right - pillHeight
                if (left < edgeInsetPx) {
                    left = edgeInsetPx
                    right = (left + pillHeight).coerceAtMost(maxEmojiRight)
                }
                if (right > left + (24f * density).roundToInt()) {
                    val (btnTop, btnBottom) = circleVerticalBounds(emojiBounds)
                    effectiveRowBottom = maxOf(effectiveRowBottom, btnBottom)
                    emojiCircle = FooterGlassCapsule(
                        left = left,
                        top = btnTop,
                        right = right,
                        bottom = btnBottom,
                        cornerRadiusPx = pillCorner
                    )
                    nextCapsules.add(emojiCircle)
                }
            }

            val leftmostRightEdge = emojiCircle?.left
                ?: plusCircle?.left
                ?: sendBounds?.left
            if (centerRect != null) {
                val minLeft = if (voiceCircle != null) voiceCircle.right + gapPx else edgeInsetPx
                val maxRight = if (leftmostRightEdge != null) {
                    leftmostRightEdge - gapPx
                } else {
                    footerWidth - edgeInsetPx
                }
                val left = centerRect.left.coerceAtLeast(minLeft)
                val right = centerRect.right.coerceAtMost(maxRight)
                if (right > left + (24f * density).roundToInt()) {
                    val top = centerRect.top
                    val bottom = centerRect.bottom
                    effectiveRowBottom = maxOf(effectiveRowBottom, bottom, centerSlotRect?.bottom ?: bottom)
                    val h = (bottom - top).toFloat()
                    nextCapsules.add(
                        FooterGlassCapsule(
                            left = left,
                            top = top,
                            right = right,
                            bottom = bottom,
                            cornerRadiusPx = (h / 2f).coerceAtMost(configuredCornerPx)
                        )
                    )
                }
            }
        }

        // Expanded plus (`AppPanel`) or emoji (`SmileyPanel`) liquid glass sheet.
        val bottomPanel = refs.chatFooterBottom
        if (panelGlassActive && bottomPanel != null && isBottomPanelExpanded(bottomPanel)) {
            val panelRect = localBoundsInFooter(bottomPanel, footerLeft, footerTop)
            val panelTopInset = (4f * density).roundToInt()
            val panelBottomInset = (config.bottomMargin.coerceAtMost(10) * density).roundToInt()
                .coerceAtLeast((4f * density).roundToInt())
            val pLeft = edgeInsetPx
            val pRight = (footerWidth - edgeInsetPx).coerceAtLeast(pLeft + (64f * density).roundToInt())
            val pTop = (panelRect.top + panelTopInset).coerceAtLeast(effectiveRowBottom + (2f * density).roundToInt())
            val pBottom = (panelRect.bottom - panelBottomInset).coerceAtLeast(pTop + (48f * density).roundToInt())
            val panelCorner = configuredCornerPx.coerceIn(14f * density, 24f * density)
            nextCapsules.add(
                FooterGlassCapsule(
                    left = pLeft,
                    top = pTop,
                    right = pRight,
                    bottom = pBottom,
                    cornerRadiusPx = panelCorner
                )
            )
        }

        if (nextCapsules != capsulesState) {
            capsulesState = nextCapsules
        }

        var coverTopLocal = nextCapsules.minOfOrNull { it.top } ?: 0
        val maxTopAreaPx = (200f * density).roundToInt()
        refs.topAreaView?.takeIf { isVisibleOnScreen(it) && it.height <= maxTopAreaPx }?.let { topArea ->
            val topAreaLocal = localBoundsInFooter(topArea, footerLeft, footerTop).top
            coverTopLocal = minOf(coverTopLocal, topAreaLocal)
        }
        return CapsuleLayoutResult(
            topAnchorInWindow = footerTop + coverTopLocal,
            coverTopLocal = coverTopLocal
        )
    }

    private fun applyScrollOverlap(refs: ChatFooterViewRefs): Int {
        val footer = refs.chatFooter
        val scrollLayout = refs.chattingScrollLayout ?: return 0
        if (footer.parent !== scrollLayout || scrollLayout.height <= 0 || footer.height <= 0) return 0

        val density = context.resources.displayMetrics.density
        val panel = refs.chatFooterBottom
        val mainContainer = refs.mainFooterContainer
        val mainChromeHeight = if (mainContainer != null) {
            var sum = mainContainer.paddingTop + mainContainer.paddingBottom
            for (i in 0 until mainContainer.childCount) {
                val child = mainContainer.getChildAt(i)
                if (child === panel || child === host) continue
                if (child.visibility != View.GONE && child.height > 0) {
                    val mlp = child.layoutParams as? ViewGroup.MarginLayoutParams
                    sum += child.height + (mlp?.topMargin ?: 0) + (mlp?.bottomMargin ?: 0)
                }
            }
            sum
        } else {
            (refs.inputRowContainer?.takeIf { it.visibility != View.GONE && it.height > 0 }?.height ?: 0) +
                (refs.bottomSpacer?.takeIf { it.visibility != View.GONE && it.height > 0 }?.height ?: 0)
        }
        val topAreaHeight = refs.topAreaView?.takeIf { it.visibility == View.VISIBLE && it.height > 0 }?.height ?: 0
        val measuredChromeHeight = topAreaHeight + mainChromeHeight
        val maxChromeOverlap = minOf(
            (220f * density).roundToInt(),
            (scrollLayout.height * 0.35f).roundToInt()
        )
        // WeChat's ChattingScrollLayout already slides ChatFooter upward via translationY (-f)
        // over full-height ChattingContent when ChatFooterBottom expands. Never include panel.height
        // in topMargin here, otherwise ChatFooter is shifted up twice and leaves a giant bottom gap.
        val floatingHeight = if (measuredChromeHeight > 0) {
            measuredChromeHeight.coerceIn(0, maxChromeOverlap)
        } else {
            val panelOccupiedHeight = if (panel != null && panel.visibility != View.GONE && panel.height > 0) {
                panel.height
            } else {
                0
            }
            val nativeFooterHeight = refs.rootContainer?.height?.takeIf { it > 0 } ?: footer.height
            (nativeFooterHeight - panelOccupiedHeight).coerceIn(0, maxChromeOverlap)
        }
        val lp = footer.layoutParams as? ViewGroup.MarginLayoutParams ?: return 0
        saveMarginIfNeeded(footer, lp, restoreTop = true)
        val desiredTopMargin = -floatingHeight
        if (lp.topMargin != desiredTopMargin) {
            lp.topMargin = desiredTopMargin
            footer.layoutParams = lp
        }
        refs.chattingContent?.let(::setClipDisabled)
        return floatingHeight
    }

    private fun hideFooterTopDividerIfPresent(root: ViewGroup) {
        val existing = hiddenFooterDividerRef?.get()
        if (existing != null && existing.isAttachedToWindow) {
            if (existing.visibility != View.INVISIBLE) existing.visibility = View.INVISIBLE
            return
        }
        val divider = findFooterTopDivider(root) ?: return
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

    private fun findFooterTopDivider(root: ViewGroup): View? {
        if (root.width <= 0) return null
        val minWidth = (root.width * 0.85f).toInt()
        fun walk(group: ViewGroup, depth: Int): View? {
            if (depth > 3) return null
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child === host) continue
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

    private fun isBottomPanelExpanded(panel: View): Boolean =
        panel.visibility == View.VISIBLE && panel.height > 0

    private fun detectExpandedPanelKind(bottomPanel: ViewGroup?): Int {
        if (bottomPanel == null || !isBottomPanelExpanded(bottomPanel)) return PANEL_KIND_NONE
        var kind = PANEL_KIND_NONE
        fun walk(group: ViewGroup, depth: Int) {
            if (depth > 3 || kind != PANEL_KIND_NONE) return
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child.visibility != View.VISIBLE || child.height <= 0) continue
                val name = child.javaClass.name
                when {
                    name.endsWith(".AppPanel") -> {
                        kind = PANEL_KIND_PLUS
                        return
                    }
                    name.endsWith(".SmileyPanelImpl") ||
                        name.endsWith(".SmileyPanel") ||
                        name.endsWith(".SmileyPanelView") ||
                        name.endsWith(".ChatFooterPanel") -> {
                        kind = PANEL_KIND_EMOJI
                        return
                    }
                    child is ViewGroup -> walk(child, depth + 1)
                }
            }
        }
        walk(bottomPanel, 0)
        return kind
    }

    private fun applyPanelGlassMutations(bottomPanel: ViewGroup) {
        val density = context.resources.displayMetrics.density
        val panelWidth = bottomPanel.width
        setClipDisabled(bottomPanel)
        makePanelBackgroundTransparent(bottomPanel)
        val minWideWidth = if (panelWidth > 0) (panelWidth * 0.68f).roundToInt() else 0
        val minDividerWidth = if (panelWidth > 0) (panelWidth * 0.78f).roundToInt() else 0
        val minBgStripHeight = (18f * density).roundToInt()

        fun walk(group: ViewGroup, depth: Int) {
            if (depth > 12) return
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child === host || child.visibility != View.VISIBLE) continue
                if (child !is ViewGroup) {
                    // Hide thin horizontal separator lines inside plus/emoji panels.
                    if (minDividerWidth > 0 && child.height in 1..4 && child.width >= minDividerWidth) {
                        if (!hiddenPanelDividers.containsKey(child)) {
                            hiddenPanelDividers[child] = child.visibility
                        }
                        child.visibility = View.INVISIBLE
                    } else if (child !is ImageView &&
                        child !is Button &&
                        child !is EditText &&
                        child !is android.widget.TextView &&
                        minWideWidth > 0 &&
                        child.width >= minWideWidth &&
                        child.height >= minBgStripHeight
                    ) {
                        // Clear wide opaque background filler views (e.g. SmileyPanel tab bar backdrop).
                        makePanelBackgroundTransparent(child)
                    }
                    continue
                }
                val isWideContainer = minWideWidth <= 0 || child.width >= minWideWidth
                val clsName = child.javaClass.name
                val isKnownPanelContainer = clsName.endsWith(".AppPanel") ||
                    clsName.endsWith(".SmileyPanelImpl") ||
                    clsName.endsWith(".SmileyPanel") ||
                    clsName.endsWith(".SmileyPanelView") ||
                    clsName.endsWith(".ChatFooterPanel") ||
                    clsName.endsWith("NestedBounceView") ||
                    clsName.endsWith("WeUIBounceViewV2")
                if (isWideContainer || isKnownPanelContainer) {
                    makePanelBackgroundTransparent(child)
                }
                walk(child, depth + 1)
            }
        }
        walk(bottomPanel, 0)
    }

    private fun makePanelBackgroundTransparent(view: View) {
        val bg = view.background ?: return
        if (bg is ColorDrawable && bg.color == AndroidColor.TRANSPARENT) return
        val saved = savedPanelBackgrounds.getOrPut(view) {
            SavedBackground(
                drawable = bg,
                left = view.paddingLeft,
                top = view.paddingTop,
                right = view.paddingRight,
                bottom = view.paddingBottom
            )
        }
        view.background = null
        view.setPadding(saved.left, saved.top, saved.right, saved.bottom)
    }

    private fun restorePanelGlassMutations() {
        if (savedPanelBackgrounds.isNotEmpty()) {
            savedPanelBackgrounds.forEach { (view, saved) ->
                view.background = saved.drawable
                if (!savedPaddings.containsKey(view)) {
                    view.setPadding(saved.left, saved.top, saved.right, saved.bottom)
                }
            }
            savedPanelBackgrounds.clear()
        }
        if (hiddenPanelDividers.isNotEmpty()) {
            hiddenPanelDividers.forEach { (view, vis) ->
                view.visibility = vis
            }
            hiddenPanelDividers.clear()
        }
    }

    private fun isVisibleOnScreen(view: View): Boolean =
        view.isShown && view.visibility == View.VISIBLE && view.width > 0 && view.height > 0

    private fun localBoundsInFooter(view: View, footerLeft: Int, footerTop: Int): SimpleRect {
        view.getLocationInWindow(tmpLoc)
        val left = tmpLoc[0] - footerLeft
        val top = tmpLoc[1] - footerTop
        return SimpleRect(left, top, left + view.width, top + view.height)
    }

    private fun getOrResolveRefs(footerGroup: ViewGroup): ChatFooterViewRefs {
        val cached = refsCache
        if (cached != null && refsChildSnapshot == footerGroup.childCount &&
            cached.inputRowBar?.isAttachedToWindow == true &&
            cached.chattingContent?.isAttachedToWindow == true &&
            cached.scrollList?.isAttachedToWindow == true
        ) {
            return cached
        }
        val resolved = resolveRefs(footerGroup)
        refsCache = resolved
        refsChildSnapshot = footerGroup.childCount
        return resolved
    }

    private fun resolveRefs(footerGroup: ViewGroup): ChatFooterViewRefs {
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
        val chatFooterBottom = findDescendantByClassSuffix(footerGroup, "ChatFooterBottom") as? ViewGroup
        val mainFooterContainer = chatFooterBottom?.parent as? ViewGroup
        val rootContainer = (0 until footerGroup.childCount)
            .map(footerGroup::getChildAt)
            .filterIsInstance<ViewGroup>()
            .firstOrNull { child ->
                child !== host && (chatFooterBottom == null || isDescendant(child, chatFooterBottom))
            }
        val topAreaView = if (rootContainer != null && mainFooterContainer != null) {
            (0 until rootContainer.childCount)
                .map(rootContainer::getChildAt)
                .firstOrNull { it !== mainFooterContainer && it.top <= mainFooterContainer.top }
        } else {
            null
        }

        val maxHeightScroll = findDescendantByClassSuffix(footerGroup, "MaxHeightScrollView") as? ViewGroup
        val inputEditText = maxHeightScroll?.let { scroll ->
            findDescendantByClassSuffix(scroll, "MMFlexEditText")
                ?: findFirstDescendant(scroll) { it is EditText }
        }
        val inputEditPill = inputEditText?.parent as? ViewGroup
        val inputRowBar = maxHeightScroll?.let(::findInputRowBar)
        val inputRowContainer = inputRowBar?.parent as? ViewGroup

        var centerSlot: View? = null
        var voiceRecordButton: Button? = null
        var voiceButton: View? = null
        var emojiContainer: View? = null
        var emojiButton: View? = null
        var plusContainer: View? = null
        var plusButton: View? = null
        var sendButton: Button? = null

        if (inputRowBar != null && inputRowBar.childCount >= 3) {
            val childCount = inputRowBar.childCount
            val lastChild = inputRowBar.getChildAt(childCount - 1)
            val emojiChild = inputRowBar.getChildAt(childCount - 2)
            val leftChild = inputRowBar.getChildAt(0)

            emojiContainer = emojiChild
            plusContainer = lastChild
            voiceButton = findFirstDescendant(leftChild) { it is ImageButton && it.isShown }
                ?: findFirstDescendant(leftChild) { it is ImageButton }
            emojiButton = findFirstDescendant(emojiChild) { it is ImageButton && it.isShown }
                ?: findFirstDescendant(emojiChild) { it is ImageButton }
            plusButton = findFirstDescendant(lastChild) { it is ImageButton && it.isShown }
                ?: findFirstDescendant(lastChild) { it is ImageButton }
            sendButton = findFirstDescendant(lastChild) { it is Button } as? Button

            centerSlot = (0 until childCount)
                .map(inputRowBar::getChildAt)
                .firstOrNull { isDescendant(it, maxHeightScroll) }

            voiceRecordButton = (0 until childCount - 1)
                .map(inputRowBar::getChildAt)
                .firstNotNullOfOrNull { child ->
                    when {
                        child is Button -> child
                        child === centerSlot -> findFirstDescendant(child) { it is Button } as? Button
                        else -> null
                    }
                }
        }

        val bottomSpacer = mainFooterContainer?.let { container ->
            val panelIndex = container.indexOfChild(chatFooterBottom)
            if (panelIndex > 0) {
                (panelIndex - 1 downTo 0).asSequence()
                    .map(container::getChildAt)
                    .firstOrNull { view ->
                        view !is ViewGroup &&
                            view.id == View.NO_ID &&
                            (view.layoutParams?.height ?: 0) in 1..64
                    }
            } else {
                null
            }
        }

        return ChatFooterViewRefs(
            chatFooter = footerGroup,
            chattingScrollLayout = scrollLayout,
            chattingContent = chattingContent,
            scrollList = scrollList,
            rootContainer = rootContainer,
            topAreaView = topAreaView,
            mainFooterContainer = mainFooterContainer,
            inputRowContainer = inputRowContainer,
            inputRowBar = inputRowBar,
            centerSlot = centerSlot,
            inputEditPill = inputEditPill,
            inputEditText = inputEditText,
            voiceRecordButton = voiceRecordButton,
            voiceButton = voiceButton,
            emojiContainer = emojiContainer,
            emojiButton = emojiButton,
            plusContainer = plusContainer,
            plusButton = plusButton,
            sendButton = sendButton,
            bottomSpacer = bottomSpacer,
            chatFooterBottom = chatFooterBottom
        )
    }

    private fun findInputRowBar(maxHeightScroll: View): LinearLayout? {
        var current: View? = maxHeightScroll.parent as? View
        var depth = 0
        while (current is ViewGroup && depth < 6) {
            if (current is LinearLayout &&
                current.orientation == LinearLayout.HORIZONTAL &&
                current.childCount >= 3
            ) {
                val hasLeftIcon = findFirstDescendant(current.getChildAt(0)) { it is ImageButton } != null
                val hasRightIcon = findFirstDescendant(current.getChildAt(current.childCount - 1)) {
                    it is ImageButton || it is Button
                } != null
                if (hasLeftIcon && hasRightIcon) return current
            }
            current = current.parent as? View
            depth++
        }
        return null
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

    private fun findDescendantByClassSuffix(root: View, suffix: String): View? =
        findFirstDescendant(root) { it.javaClass.name.endsWith(suffix) }

    private fun findFirstDescendant(root: View, predicate: (View) -> Boolean): View? {
        if (root === host) return null
        if (predicate(root)) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findFirstDescendant(root.getChildAt(index), predicate)?.let { return it }
            }
        }
        return null
    }

    private fun isDescendant(ancestor: View, target: View): Boolean {
        var current: Any? = target
        while (current is View) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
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

    private fun saveMarginIfNeeded(
        view: View,
        lp: ViewGroup.MarginLayoutParams,
        restoreLeft: Boolean = false,
        restoreTop: Boolean = false,
        restoreRight: Boolean = false,
        restoreBottom: Boolean = false
    ): SavedMargin {
        val existing = savedMargins[view]
        if (existing != null) {
            if (restoreLeft) existing.restoreLeft = true
            if (restoreTop) existing.restoreTop = true
            if (restoreRight) existing.restoreRight = true
            if (restoreBottom) existing.restoreBottom = true
            return existing
        }
        return SavedMargin(
            left = lp.leftMargin,
            top = lp.topMargin,
            right = lp.rightMargin,
            bottom = lp.bottomMargin,
            restoreLeft = restoreLeft,
            restoreTop = restoreTop,
            restoreRight = restoreRight,
            restoreBottom = restoreBottom
        ).also { savedMargins[view] = it }
    }

    private fun saveHeightIfNeeded(view: View) {
        if (!savedHeights.containsKey(view)) {
            savedHeights[view] = view.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
        }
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
    private class SavedMargin(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        var restoreLeft: Boolean,
        var restoreTop: Boolean,
        var restoreRight: Boolean,
        var restoreBottom: Boolean
    )

    companion object {
        const val FOOTER_GLASS_HOST_TAG = "Hchat_FloatingChatFooterGlassHost"
        private const val PANEL_KIND_NONE = 0
        private const val PANEL_KIND_PLUS = 1
        private const val PANEL_KIND_EMOJI = 2
    }
}

@Composable
private fun FloatingChatFooterGlassContent(
    sourceView: View,
    scrollTrackView: View?,
    opaqueBackgroundColor: Color,
    refreshToken: Int,
    capsules: List<FooterGlassCapsule>,
    panelGlassActive: Boolean,
    config: FloatingChatFooterConfig,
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
    val backdropBand = if (panelGlassActive) ChatBackdropBand.BOTTOM_PANEL else ChatBackdropBand.BOTTOM
    val backdrop = if (effectiveGlass) {
        rememberOpaqueViewBackdrop(
            sourceView = sourceView,
            scrollTrackView = scrollTrackView,
            fillColorArgb = opaqueBackgroundColor.toArgb(),
            blurRadiusDp = config.blurRadius,
            band = backdropBand,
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
