package h.Hchat.ui.miuix.liquid

import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import h.Hchat.ui.miuix.EmbeddedComposeOwnerInstaller
import h.Hchat.ui.miuix.EmbeddedComposeRuntime
import h.Hchat.ui.miuix.lens
import java.lang.ref.WeakReference
import java.util.EnumMap
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.BloomStroke
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.highlight.LightPosition
import top.yukonga.miuix.kmp.blur.highlight.LightSource

internal enum class ChatBackdropBand(val maxHeightDp: Float) {
    TOP(184f),
    BOTTOM(156f),
    BOTTOM_PANEL(460f)
}

@Immutable
internal data class ChatLiquidGlassParams(
    val blurRadiusDp: Int,
    val refractionDp: Int,
    val dispersion: Boolean
)

internal val chatLiquidGlassSpecular: Highlight = Highlight(
    width = 0.75.dp,
    alpha = 1f,
    style = BloomStroke(
        color = Color.White.copy(alpha = 0.04f),
        innerBlurRadius = 1.0.dp,
        primaryLight = LightSource(
            position = LightPosition(0.5f, -0.3f, -0.05f),
            color = Color.White,
            intensity = 0.45f
        ),
        secondaryLight = LightSource(
            position = LightPosition(0.5f, 0.8f, -0.5f),
            color = Color.White,
            intensity = 0.18f
        ),
        dualPeak = true
    )
)

private const val CHAT_LIGHT_REF_X = 0.5f
private const val CHAT_LIGHT_REF_Y = 0.7f
private const val BACKDROP_CAPTURE_SCALE = 0.25f
private const val SLOW_SCROLL_CAPTURE_INTERVAL_MS = 56L
private const val FAST_FLING_CAPTURE_INTERVAL_MS = 100L
private const val FAST_FLING_DELTA_DP = 26f
private const val MIN_CROSS_BAND_GAP_MS = 28L
private const val SCROLL_SETTLE_CAPTURE_DELAY_MS = 32L
private const val WALLPAPER_CHECK_INTERVAL_MS = 1800L
private const val BAND_OVERLAP_SLOP_PX = 24f

@Composable
internal fun rememberChatLiquidGlassHighlight(
    base: Highlight = chatLiquidGlassSpecular,
    extraDegrees: Float = -35f,
    alpha: Float = 1f
): Highlight = remember(base, extraDegrees, alpha) {
    val tunedAlpha = (alpha * 0.52f).coerceIn(0.15f, 0.58f)
    val baseStyle = base.style as? BloomStroke ?: return@remember base.copy(alpha = tunedAlpha)
    val rad = extraDegrees * PI / 180.0
    val c = cos(rad).toFloat()
    val s = sin(rad).toFloat()
    val lx = s
    val ly = -c
    val rotatedPrimary = baseStyle.primaryLight.copy(
        position = LightPosition(
            x = CHAT_LIGHT_REF_X + lx,
            y = CHAT_LIGHT_REF_Y + ly,
            z = baseStyle.primaryLight.position.z
        )
    )
    base.copy(
        alpha = tunedAlpha,
        style = baseStyle.copy(primaryLight = rotatedPrimary)
    )
}

@Composable
internal fun rememberChatLiquidGlassRimBrush(isDark: Boolean): Brush = remember(isDark) {
    if (isDark) {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.07f),
                Color.White.copy(alpha = 0.04f)
            )
        )
    } else {
        // Subtle neutral glass contour with zero chalky white outline.
        Brush.verticalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.04f),
                Color.Black.copy(alpha = 0.06f),
                Color.Black.copy(alpha = 0.10f)
            )
        )
    }
}

@Composable
internal fun rememberChatLiquidGlassSurfaceBrush(
    topSurfaceColor: Color,
    bottomSurfaceColor: Color
): Brush = remember(topSurfaceColor, bottomSurfaceColor) {
    Brush.verticalGradient(colors = listOf(topSurfaceColor, bottomSurfaceColor))
}

@Composable
internal fun rememberChatFallbackSurfaceBrush(
    topSurfaceColor: Color,
    bottomSurfaceColor: Color
): Brush = remember(topSurfaceColor, bottomSurfaceColor) {
    Brush.verticalGradient(
        colors = listOf(
            topSurfaceColor.copy(alpha = topSurfaceColor.alpha.coerceAtLeast(0.84f)),
            bottomSurfaceColor.copy(alpha = bottomSurfaceColor.alpha.coerceAtLeast(0.80f))
        )
    )
}

/**
 * Applies the cached drop shadow modifier separately from [chatLiquidGlassBackground] so
 * scrolling backdrop ticks never re-rasterize drop shadows or foreground content.
 */
internal fun Modifier.chatLiquidGlassDropShadow(
    shape: Shape,
    isDark: Boolean,
    shadowRadius: Dp = 7.dp,
    shadowAlphaLight: Float = 0.08f,
    shadowAlphaDark: Float = 0.28f
): Modifier = dropShadow(
    shape = shape,
    shadow = Shadow(
        radius = shadowRadius,
        color = Color.Black,
        alpha = if (isDark) shadowAlphaDark else shadowAlphaLight
    )
)

/**
 * Liquid glass surface backed by a band-level pre-blurred [OpaqueViewBackdrop].
 *
 * Because blur + vibrancy are applied ONCE on the tiny `0.25×` shared band layer inside
 * [OpaqueViewBackdrop], individual capsules never execute per-pill Gaussian blur or miuix's
 * dual-level crossfade (`primary` + `secondary` + `crossfadeResultLayer`). Each capsule only
 * applies a single `downscaleFactor = 2` lens refraction shader (or zero offscreen FBO passes
 * when refraction is 0).
 */
@Composable
internal fun Modifier.chatLiquidGlassBackground(
    shape: Shape,
    backdrop: OpaqueViewBackdrop?,
    highlight: Highlight?,
    params: ChatLiquidGlassParams,
    surfaceBrush: Brush,
    fallbackSurfaceBrush: Brush,
    rimBrush: Brush,
    borderWidth: Dp = 0.65.dp
): Modifier {
    val surfaceModifier = when {
        backdrop != null && highlight != null && params.refractionDp > 0 -> {
            Modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    // Backdrop is already blurred + vibrant once per band at 0.25x resolution.
                    // Only run a single half-resolution lens refraction pass per capsule.
                    downscaleFactor = 2
                    val refractionPx = params.refractionDp.dp.toPx()
                    val maxRim = (size.minDimension * 0.45f).coerceAtLeast(0f)
                    val rimHeight = refractionPx.coerceAtMost(maxRim)
                    val rimAmount = (refractionPx * 0.85f).coerceAtMost(maxRim)
                    lens(
                        refractionHeight = rimHeight,
                        refractionAmount = rimAmount,
                        depthEffect = false,
                        chromaticAberration = if (params.dispersion) 0.25f else 0f
                    )
                },
                highlight = { highlight },
                onDrawSurface = {
                    drawRect(brush = surfaceBrush)
                }
            )
        }
        backdrop != null -> {
            // Fast direct path when refraction == 0: zero DrawBackdropNode FBO passes!
            val coordsRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
            Modifier
                .clip(shape)
                .onGloballyPositioned { coordsRef[0] = it }
                .drawBehind {
                    with(backdrop) {
                        drawBackdrop(
                            density = this@drawBehind,
                            coordinates = coordsRef[0],
                            layerBlock = null,
                            downscaleFactor = 1
                        )
                    }
                    drawRect(brush = surfaceBrush)
                }
        }
        else -> {
            Modifier.background(brush = fallbackSurfaceBrush, shape = shape)
        }
    }

    return this
        .graphicsLayer()
        .then(surfaceModifier)
        .border(width = borderWidth.coerceAtMost(0.5.dp), brush = rimBrush, shape = shape)
}

internal fun resolveOpaqueChatBackgroundColor(
    start: View,
    isDark: Boolean,
    defaultColor: Color
): Color {
    var current: View? = start
    var depth = 0
    while (current != null && depth < 4) {
        val bg = current.background
        if (bg is ColorDrawable && AndroidColor.alpha(bg.color) >= 240) {
            val r = AndroidColor.red(bg.color) / 255f
            val g = AndroidColor.green(bg.color) / 255f
            val b = AndroidColor.blue(bg.color) / 255f
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val matchesTheme = if (isDark) lum <= 0.35f else lum >= 0.65f
            if (matchesTheme) {
                return Color(bg.color)
            }
        }
        current = current.parent as? View
        depth++
    }
    return defaultColor
}

/**
 * Acquires a shared, band-scoped [OpaqueViewBackdrop] for `(sourceView, band)` with
 * band-level pre-blur (`blurRadiusDp`) applied once on the tiny `0.25×` layer.
 *
 * - Floating footer and quick toolbar share ONE raw `BOTTOM` capture & `OnPreDrawListener`.
 * - `OnPreDrawListener` performs only an O(1) 5-integer dirty check and schedules captures
 *   via `postOnAnimation` so Snapshot state is never mutated mid-preDraw.
 * - Scroll velocity adapts capture cadence (~120ms during fast fling, ~56ms slow drag, 40ms settle).
 */
@Composable
internal fun rememberOpaqueViewBackdrop(
    sourceView: View,
    scrollTrackView: View?,
    fillColorArgb: Int,
    blurRadiusDp: Int,
    band: ChatBackdropBand = ChatBackdropBand.BOTTOM,
    refreshToken: Int = 0
): OpaqueViewBackdrop {
    val graphicsContext = LocalGraphicsContext.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    val lease = remember(sourceView, band) {
        SharedChatBackdropHub.acquire(
            sourceView = sourceView,
            band = band,
            graphicsContext = graphicsContext
        )
    }
    lease.updateParams(
        scrollTrackView = scrollTrackView,
        fillColorArgb = fillColorArgb,
        blurRadiusDp = blurRadiusDp,
        density = density,
        layoutDirection = layoutDirection
    )

    DisposableEffect(lease) {
        onDispose {
            SharedChatBackdropHub.release(lease)
        }
    }

    val lastRefreshTokenRef = remember(lease) { intArrayOf(refreshToken) }
    if (lastRefreshTokenRef[0] != refreshToken) {
        lastRefreshTokenRef[0] = refreshToken
        lease.triggerExternalRefresh()
    }
    return lease.backdrop
}

private object SharedChatBackdropHub {
    private val hubs = WeakHashMap<View, EnumMap<ChatBackdropBand, SharedBandSession>>()
    var lastAnyBandCaptureMs: Long = 0L
    var lastCapturedBand: ChatBackdropBand? = null

    fun acquire(
        sourceView: View,
        band: ChatBackdropBand,
        graphicsContext: GraphicsContext
    ): SharedBandLease {
        val byBand = hubs.getOrPut(sourceView) { EnumMap(ChatBackdropBand::class.java) }
        val session = byBand.getOrPut(band) {
            SharedBandSession(
                sourceView = sourceView,
                band = band,
                graphicsContext = graphicsContext
            ).also { it.start() }
        }
        return session.createLease(graphicsContext)
    }

    fun release(lease: SharedBandLease) {
        if (lease.released) return
        lease.released = true
        val session = lease.session
        session.releaseLease(lease)
        if (session.leaseCount <= 0) {
            session.dispose()
            hubs[session.sourceView]?.let { byBand ->
                if (byBand[session.band] === session) {
                    byBand.remove(session.band)
                }
                if (byBand.isEmpty()) {
                    hubs.remove(session.sourceView)
                }
            }
        }
    }
}

private class SharedBandLease(
    val session: SharedBandSession,
    private val graphicsContext: GraphicsContext,
    val blurredLayer: GraphicsLayer,
    val backdrop: OpaqueViewBackdrop
) {
    var released: Boolean = false
    var blurRadiusDp: Int = 6

    fun updateParams(
        scrollTrackView: View?,
        fillColorArgb: Int,
        blurRadiusDp: Int,
        density: Density,
        layoutDirection: LayoutDirection
    ) {
        val blurChanged = this.blurRadiusDp != blurRadiusDp
        this.blurRadiusDp = blurRadiusDp
        backdrop.updateBlurConfig(blurRadiusDp = blurRadiusDp, density = density)
        session.updateParams(scrollTrackView, fillColorArgb, density, layoutDirection)
        if (blurChanged && !released) {
            backdrop.bumpBlurVersion()
        }
    }

    fun triggerExternalRefresh() {
        session.scheduleRefresh(includeDelayedSettle = true)
    }

    fun disposeLayer() {
        runCatching { graphicsContext.releaseGraphicsLayer(blurredLayer) }
    }
}

private class SharedBandSession(
    val sourceView: View,
    val band: ChatBackdropBand,
    private val graphicsContext: GraphicsContext
) {
    private val rawLayer: GraphicsLayer = graphicsContext.createGraphicsLayer()
    private val leases = ArrayList<SharedBandLease>(2)
    val leaseCount: Int get() = leases.size

    private var scrollTrackView: View? = null
    private var fillColorArgb: Int = AndroidColor.rgb(237, 237, 237)
    private var density: Density = Density(1f)
    private var layoutDirection: LayoutDirection = LayoutDirection.Ltr

    private val tmpLoc = IntArray(2)
    private val tmpOffset = FloatArray(2)
    private var cachedWallpaperChildRef: WeakReference<View>? = null
    private var cachedWallpaperImageRef: WeakReference<ImageView>? = null
    private var wallpaperScanDone = false

    private var cachedSourceX: Int = 0
    private var cachedSourceY: Int = 0
    private var hasCachedOrigin: Boolean = false

    // Lightweight O(1) preDraw tracking state (zero loops/allocations per VSync)
    private var prevTrackChildCount = -1
    private var prevFirstTop = Int.MIN_VALUE
    private var prevLastBottom = Int.MIN_VALUE
    private var prevFirstId = 0
    private var prevLastId = 0
    private var prevTrackScrollY = Int.MIN_VALUE
    private var prevParentTransY = Float.NaN
    private var prevParentScrollY = Int.MIN_VALUE
    private var recentMaxMovePx = 0

    // Last committed capture state
    private var hasRawRecorded = false
    private var recordedWidth = 0
    private var recordedHeight = 0
    private var recordedBandTopPx = 0
    private var recordedBandHeightPx = 0
    private var recordedScaleX = BACKDROP_CAPTURE_SCALE
    private var recordedScaleY = BACKDROP_CAPTURE_SCALE
    private var recordedFillColor = 0
    private var lastX = Int.MIN_VALUE
    private var lastY = Int.MIN_VALUE
    private var lastBandSignature = 0
    private var lastWallpaperHash = 0
    private var lastWallpaperCheckMs = 0L
    private var lastCaptureMs = 0L
    private var wasWindowHidden = false
    private var captureScheduled = false
    private var pendingForce = false
    private var pendingPreDrawCapture = false
    private var versionBumpScheduled = false
    private var scrollSettlePending = false
    private var subscribedObserver: ViewTreeObserver? = null
    private var settleTask: Runnable? = null
    private var scrollSettleTask: Runnable? = null
    private var externalRefreshTask: Runnable? = null
    private var recording = false
    private var disposed = false

    private val frameCaptureRunnable = Runnable {
        captureScheduled = false
        val force = pendingForce
        pendingForce = false
        captureIfNeeded(force = force, fromPreDraw = false)
    }

    private val versionBumpRunnable = Runnable {
        versionBumpScheduled = false
        if (disposed) return@Runnable
        for (i in 0 until leases.size) {
            leases[i].backdrop.bumpVersionOnly()
        }
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        onPreDrawCheck()
        true
    }

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (!disposed) {
            updateCachedSourceLocation()
            scheduleFrameCapture(force = true)
        }
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            ensurePreDrawRegistered()
            updateCachedSourceLocation()
            scheduleRefresh(includeDelayedSettle = true)
        }

        override fun onViewDetachedFromWindow(v: View) {
            cancelPendingTasks()
            subscribedObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDrawListener)
            subscribedObserver = null
        }
    }

    fun createLease(leaseContext: GraphicsContext): SharedBandLease {
        val blurredLayer = leaseContext.createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
        val backdrop = OpaqueViewBackdrop(
            rawLayer = rawLayer,
            blurredLayer = blurredLayer,
            band = band
        )
        backdrop.sourceView = sourceView
        backdrop.fillColorArgb = fillColorArgb
        backdrop.density = density
        backdrop.layoutDirection = layoutDirection
        if (hasCachedOrigin) {
            backdrop.updateCachedSourceOrigin(cachedSourceX, cachedSourceY)
        }
        if (hasRawRecorded) {
            backdrop.syncRecordedMetadata(
                width = recordedWidth,
                height = recordedHeight,
                bandTopPx = recordedBandTopPx,
                bandHeightPx = recordedBandHeightPx,
                scaleX = recordedScaleX,
                scaleY = recordedScaleY,
                fillColor = recordedFillColor
            )
        }
        val lease = SharedBandLease(this, leaseContext, blurredLayer, backdrop)
        leases.add(lease)
        return lease
    }

    fun releaseLease(lease: SharedBandLease) {
        leases.remove(lease)
        lease.disposeLayer()
    }

    fun start() {
        sourceView.addOnAttachStateChangeListener(attachListener)
        sourceView.addOnLayoutChangeListener(layoutListener)
        if (sourceView.isAttachedToWindow) {
            ensurePreDrawRegistered()
            updateCachedSourceLocation()
            scheduleRefresh(includeDelayedSettle = true)
        }
    }

    fun updateParams(
        scrollTrackView: View?,
        fillColorArgb: Int,
        density: Density,
        layoutDirection: LayoutDirection
    ) {
        val changed = this.scrollTrackView !== scrollTrackView || this.fillColorArgb != fillColorArgb
        this.scrollTrackView = scrollTrackView
        this.fillColorArgb = fillColorArgb
        this.density = density
        this.layoutDirection = layoutDirection
        for (i in 0 until leases.size) {
            val b = leases[i].backdrop
            b.sourceView = sourceView
            b.fillColorArgb = fillColorArgb
            b.density = density
            b.layoutDirection = layoutDirection
        }
        if (changed && !disposed && sourceView.isAttachedToWindow) {
            scheduleFrameCapture(force = true)
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        cancelPendingTasks()
        sourceView.removeOnAttachStateChangeListener(attachListener)
        sourceView.removeOnLayoutChangeListener(layoutListener)
        subscribedObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDrawListener)
        val current = sourceView.viewTreeObserver
        if (current.isAlive) {
            current.removeOnPreDrawListener(preDrawListener)
        }
        subscribedObserver = null
        leases.clear()
        runCatching { graphicsContext.releaseGraphicsLayer(rawLayer) }
    }

    fun scheduleRefresh(includeDelayedSettle: Boolean) {
        if (disposed || !sourceView.isAttachedToWindow) return
        externalRefreshTask?.let(sourceView::removeCallbacks)
        val task = Runnable {
            externalRefreshTask = null
            captureIfNeeded(force = true)
        }
        externalRefreshTask = task
        sourceView.postOnAnimation(task)
        if (includeDelayedSettle) {
            settleTask?.let(sourceView::removeCallbacks)
            val delayed = Runnable {
                settleTask = null
                captureIfNeeded(force = true)
            }
            settleTask = delayed
            sourceView.postDelayed(delayed, 260L)
        }
    }

    private fun cancelPendingTasks() {
        if (captureScheduled) {
            sourceView.removeCallbacks(frameCaptureRunnable)
            captureScheduled = false
            pendingForce = false
        }
        pendingPreDrawCapture = false
        if (versionBumpScheduled) {
            sourceView.removeCallbacks(versionBumpRunnable)
            versionBumpScheduled = false
        }
        settleTask?.let(sourceView::removeCallbacks)
        settleTask = null
        if (scrollSettlePending) {
            scrollSettleTask?.let(sourceView::removeCallbacks)
            scrollSettlePending = false
        }
        externalRefreshTask?.let(sourceView::removeCallbacks)
        externalRefreshTask = null
    }

    private fun ensurePreDrawRegistered() {
        val current = sourceView.viewTreeObserver
        if (current.isAlive && current !== subscribedObserver) {
            subscribedObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDrawListener)
            current.addOnPreDrawListener(preDrawListener)
            subscribedObserver = current
        }
    }

    private fun updateCachedSourceLocation() {
        if (!sourceView.isAttachedToWindow) return
        sourceView.getLocationInWindow(tmpLoc)
        cachedSourceX = tmpLoc[0]
        cachedSourceY = tmpLoc[1]
        hasCachedOrigin = true
        for (i in 0 until leases.size) {
            leases[i].backdrop.updateCachedSourceOrigin(cachedSourceX, cachedSourceY)
        }
    }

    private fun scheduleFrameCapture(force: Boolean) {
        pendingForce = pendingForce || force
        if (!captureScheduled) {
            captureScheduled = true
            sourceView.postOnAnimation(frameCaptureRunnable)
        }
    }

    private fun scheduleVersionBump() {
        if (!versionBumpScheduled && !disposed) {
            versionBumpScheduled = true
            sourceView.post(versionBumpRunnable)
        }
    }

    /**
     * Executed in OnPreDrawListener right after measure/layout has settled (`isLayoutRequested == false`).
     * Captures the GPU RenderNode directly when due (never starved by next-frame layout requests) and
     * defers Compose Snapshot `version++` via `sourceView.post` so traversal stays re-entrancy free.
     */
    private fun onPreDrawCheck() {
        if (disposed || !sourceView.isAttachedToWindow) return
        if (sourceView.windowVisibility != View.VISIBLE || !sourceView.isShown) {
            wasWindowHidden = true
            cancelPendingTasks()
            return
        }
        if (wasWindowHidden) {
            wasWindowHidden = false
            updateCachedSourceLocation()
            captureIfNeeded(force = true, fromPreDraw = true)
            return
        }
        if (!hasRawRecorded ||
            recordedWidth != sourceView.width ||
            recordedHeight != sourceView.height ||
            recordedFillColor != fillColorArgb
        ) {
            captureIfNeeded(force = true, fromPreDraw = true)
            return
        }
        if (pendingPreDrawCapture) {
            val force = pendingForce
            pendingPreDrawCapture = false
            pendingForce = false
            captureIfNeeded(force = force, fromPreDraw = true)
            return
        }

        val tracker = scrollTrackView
        val trackerGroup = tracker as? ViewGroup
        val cc = trackerGroup?.childCount ?: 0
        val firstChild = if (cc > 0) trackerGroup!!.getChildAt(0) else null
        val lastChild = if (cc > 0) trackerGroup!!.getChildAt(cc - 1) else null
        val firstTop = firstChild?.top ?: 0
        val lastBottom = lastChild?.bottom ?: 0
        val firstId = if (firstChild != null) System.identityHashCode(firstChild) else 0
        val lastId = if (lastChild != null) System.identityHashCode(lastChild) else 0
        val scrollY = tracker?.scrollY ?: sourceView.scrollY
        val parentView = tracker?.parent as? View
        val parentTransY = parentView?.translationY ?: 0f
        val parentScrollY = parentView?.scrollY ?: 0

        if (cc == prevTrackChildCount &&
            firstTop == prevFirstTop &&
            lastBottom == prevLastBottom &&
            firstId == prevFirstId &&
            lastId == prevLastId &&
            scrollY == prevTrackScrollY &&
            parentTransY == prevParentTransY &&
            parentScrollY == prevParentScrollY
        ) {
            return
        }

        // Track decayed frame-to-frame scroll velocity so slowing scrolls immediately regain crisp cadence.
        val dFirst = if (prevFirstTop != Int.MIN_VALUE && firstId == prevFirstId) abs(firstTop - prevFirstTop) else 0
        val dLast = if (prevLastBottom != Int.MIN_VALUE && lastId == prevLastId) abs(lastBottom - prevLastBottom) else 0
        val frameMove = maxOf(dFirst, dLast)
        recentMaxMovePx = maxOf(frameMove, (recentMaxMovePx * 3) / 4)

        prevTrackChildCount = cc
        prevFirstTop = firstTop
        prevLastBottom = lastBottom
        prevFirstId = firstId
        prevLastId = lastId
        prevTrackScrollY = scrollY
        prevParentTransY = parentTransY
        prevParentScrollY = parentScrollY

        // Always keep a crisp settle timer running whenever motion occurs.
        armScrollSettleTimer()

        val now = SystemClock.uptimeMillis()
        val fastFlingThresholdPx = (FAST_FLING_DELTA_DP * density.density).roundToInt()
        val intervalMs = if (recentMaxMovePx >= fastFlingThresholdPx) {
            FAST_FLING_CAPTURE_INTERVAL_MS
        } else {
            SLOW_SCROLL_CAPTURE_INTERVAL_MS
        }
        val sinceAny = now - SharedChatBackdropHub.lastAnyBandCaptureMs
        val canTakeTurn = sinceAny >= MIN_CROSS_BAND_GAP_MS &&
            (SharedChatBackdropHub.lastCapturedBand != band || sinceAny >= MIN_CROSS_BAND_GAP_MS * 2)
        if ((now - lastCaptureMs) >= intervalMs && canTakeTurn) {
            captureIfNeeded(force = false, fromPreDraw = true)
        }
    }

    private fun armScrollSettleTimer() {
        val task = scrollSettleTask ?: Runnable {
            scrollSettlePending = false
            recentMaxMovePx = 0
            captureIfNeeded(force = false)
        }.also { scrollSettleTask = it }
        if (scrollSettlePending) {
            sourceView.removeCallbacks(task)
        }
        scrollSettlePending = true
        sourceView.postDelayed(task, SCROLL_SETTLE_CAPTURE_DELAY_MS)
    }

    private fun resolveWallpaperViews(): Pair<View?, ImageView?> {
        val cachedChild = cachedWallpaperChildRef?.get()
        val cachedImg = cachedWallpaperImageRef?.get()
        if (wallpaperScanDone && (cachedImg == null || cachedImg.isAttachedToWindow)) {
            return cachedChild to cachedImg
        }
        wallpaperScanDone = true
        val group = sourceView as? ViewGroup ?: return null to null
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is ImageView) {
                cachedWallpaperChildRef = WeakReference(child)
                cachedWallpaperImageRef = WeakReference(child)
                return child to child
            }
            if (child is ViewGroup && child.childCount in 1..4) {
                for (j in 0 until child.childCount) {
                    val grand = child.getChildAt(j)
                    if (grand is ImageView) {
                        cachedWallpaperChildRef = WeakReference(child)
                        cachedWallpaperImageRef = WeakReference(grand)
                        return child to grand
                    }
                }
            }
        }
        cachedWallpaperChildRef = null
        cachedWallpaperImageRef = null
        return null to null
    }

    private fun computeBandSignature(viewHeight: Int, bandTopPx: Int, bandHeightPx: Int): Int {
        val tracker = scrollTrackView as? ViewGroup ?: return sourceView.scrollY * 31 + viewHeight
        val hasOffset = computeOffsetInSource(tracker, sourceView, tmpOffset)
        val oy = if (hasOffset) tmpOffset[1] else 0f
        val minY = bandTopPx - BAND_OVERLAP_SLOP_PX
        val maxY = bandTopPx + bandHeightPx + BAND_OVERLAP_SLOP_PX
        val count = tracker.childCount
        var sig = 17
        sig = sig * 31 + count
        sig = sig * 31 + oy.roundToInt()
        sig = sig * 31 + tracker.scrollY
        if (band == ChatBackdropBand.TOP) {
            for (i in 0 until count) {
                val child = tracker.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                val top = oy + child.top + child.translationY
                val bottom = top + child.height
                if (bottom < minY) continue
                if (top > maxY) break
                sig = sig * 31 + System.identityHashCode(child)
                sig = sig * 31 + top.roundToInt()
                sig = sig * 31 + bottom.roundToInt()
            }
        } else {
            for (i in count - 1 downTo 0) {
                val child = tracker.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                val top = oy + child.top + child.translationY
                val bottom = top + child.height
                if (top > maxY) continue
                if (bottom < minY) break
                sig = sig * 31 + System.identityHashCode(child)
                sig = sig * 31 + top.roundToInt()
                sig = sig * 31 + bottom.roundToInt()
            }
        }
        return sig
    }

    private fun captureIfNeeded(force: Boolean, fromPreDraw: Boolean = false) {
        if (disposed || recording || !sourceView.isAttachedToWindow) return
        if (sourceView.windowVisibility != View.VISIBLE || !sourceView.isShown) {
            wasWindowHidden = true
            cancelPendingTasks()
            return
        }
        if (sourceView.isLayoutRequested || sourceView.isInLayout) {
            // A layout pass is already queued; capture immediately in the upcoming OnPreDrawListener
            // right after layout finishes instead of bouncing endlessly in CALLBACK_ANIMATION.
            pendingPreDrawCapture = true
            pendingForce = pendingForce || force
            return
        }
        val w = sourceView.width
        val h = sourceView.height
        if (w <= 0 || h <= 0) return

        val bandHeightPx = minOf(h, (band.maxHeightDp * density.density).roundToInt().coerceAtLeast(1))
        val bandTopPx = if (band == ChatBackdropBand.TOP) 0 else (h - bandHeightPx).coerceAtLeast(0)
        val notReady = !hasRawRecorded ||
            recordedWidth != w ||
            recordedHeight != h ||
            recordedBandHeightPx != bandHeightPx ||
            recordedFillColor != fillColorArgb

        if (force || notReady || !hasCachedOrigin) {
            updateCachedSourceLocation()
        }
        val bandSig = computeBandSignature(h, bandTopPx, bandHeightPx)
        val now = SystemClock.uptimeMillis()

        val wallpaperHash = if (force || notReady ||
            (now - lastWallpaperCheckMs) >= WALLPAPER_CHECK_INTERVAL_MS
        ) {
            lastWallpaperCheckMs = now
            val (_, img) = resolveWallpaperViews()
            if (img != null && img.visibility == View.VISIBLE) {
                System.identityHashCode(img.drawable)
            } else {
                0
            }
        } else {
            lastWallpaperHash
        }

        val changed = force ||
            notReady ||
            cachedSourceX != lastX ||
            cachedSourceY != lastY ||
            bandSig != lastBandSignature ||
            wallpaperHash != lastWallpaperHash

        if (!changed) return

        val (wpContainer, wpImg) = resolveWallpaperViews()
        val hasWallpaper = wpContainer != null &&
            wpContainer.visibility == View.VISIBLE &&
            wpImg != null &&
            wpImg.visibility == View.VISIBLE &&
            wpImg.drawable != null

        val layerWidth = (w * BACKDROP_CAPTURE_SCALE).roundToInt().coerceAtLeast(1)
        val layerHeight = (bandHeightPx * BACKDROP_CAPTURE_SCALE).roundToInt().coerceAtLeast(1)
        val scaleX = layerWidth.toFloat() / w.toFloat()
        val scaleY = layerHeight.toFloat() / bandHeightPx.toFloat()

        recording = true
        val recordedOk = try {
            rawLayer.record(density, layoutDirection, IntSize(layerWidth, layerHeight)) {
                drawIntoCanvas { canvas ->
                    val nativeCanvas = canvas.nativeCanvas
                    nativeCanvas.drawColor(fillColorArgb)
                    val saveCount = nativeCanvas.save()
                    nativeCanvas.scale(scaleX, scaleY)
                    nativeCanvas.translate(
                        -sourceView.scrollX.toFloat(),
                        -(sourceView.scrollY + bandTopPx).toFloat()
                    )
                    nativeCanvas.clipRect(
                        sourceView.scrollX,
                        sourceView.scrollY + bandTopPx,
                        sourceView.scrollX + w,
                        sourceView.scrollY + bandTopPx + bandHeightPx
                    )
                    val wp = if (hasWallpaper) wpContainer else null
                    if (!drawBandDirectly(nativeCanvas, sourceView, scrollTrackView, wp, band, bandTopPx, bandHeightPx, tmpOffset)) {
                        sourceView.draw(nativeCanvas)
                    }
                    nativeCanvas.restoreToCount(saveCount)
                }
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            recording = false
        }

        if (recordedOk) {
            hasRawRecorded = true
            recordedWidth = w
            recordedHeight = h
            recordedBandTopPx = bandTopPx
            recordedBandHeightPx = bandHeightPx
            recordedScaleX = scaleX
            recordedScaleY = scaleY
            recordedFillColor = fillColorArgb
            lastCaptureMs = now
            SharedChatBackdropHub.lastAnyBandCaptureMs = now
            SharedChatBackdropHub.lastCapturedBand = band
            lastX = cachedSourceX
            lastY = cachedSourceY
            lastBandSignature = bandSig
            lastWallpaperHash = wallpaperHash
            for (i in 0 until leases.size) {
                leases[i].backdrop.syncRecordedMetadata(
                    width = w,
                    height = h,
                    bandTopPx = bandTopPx,
                    bandHeightPx = bandHeightPx,
                    scaleX = scaleX,
                    scaleY = scaleY,
                    fillColor = fillColorArgb,
                    deferVersionBump = fromPreDraw
                )
            }
            if (fromPreDraw) {
                scheduleVersionBump()
            }
        }
    }
}

private fun drawBandDirectly(
    canvas: Canvas,
    source: View,
    scrollTrackView: View?,
    wallpaperContainer: View?,
    band: ChatBackdropBand,
    bandTopPx: Int,
    bandHeightPx: Int,
    tmpOffset: FloatArray
): Boolean {
    val sourceGroup = source as? ViewGroup ?: return false
    val list = scrollTrackView as? ViewGroup ?: return false
    if (!list.isAttachedToWindow || list.visibility != View.VISIBLE) return false
    if (!computeOffsetInSource(list, source, tmpOffset)) return false

    val bg = source.background
    if (bg != null && bg !is ColorDrawable) {
        bg.draw(canvas)
    }
    if (wallpaperContainer != null && wallpaperContainer.parent === sourceGroup) {
        val wpSave = canvas.save()
        canvas.translate(
            wallpaperContainer.left + wallpaperContainer.translationX,
            wallpaperContainer.top + wallpaperContainer.translationY
        )
        wallpaperContainer.draw(canvas)
        canvas.restoreToCount(wpSave)
    }

    val ox = tmpOffset[0]
    val oy = tmpOffset[1]
    val minY = bandTopPx - BAND_OVERLAP_SLOP_PX
    val maxY = bandTopPx + bandHeightPx + BAND_OVERLAP_SLOP_PX
    val childCount = list.childCount

    if (band == ChatBackdropBand.TOP) {
        for (i in 0 until childCount) {
            val item = list.getChildAt(i)
            if (item.visibility != View.VISIBLE || item.alpha <= 0.01f) continue
            val top = oy + item.top + item.translationY
            val bottom = top + item.height
            if (bottom < minY) continue
            if (top > maxY) break
            val childSave = canvas.save()
            canvas.translate(ox + item.left + item.translationX, top)
            item.draw(canvas)
            canvas.restoreToCount(childSave)
        }
    } else {
        var firstIdx = childCount
        for (i in childCount - 1 downTo 0) {
            val item = list.getChildAt(i)
            if (item.visibility != View.VISIBLE || item.alpha <= 0.01f) continue
            val top = oy + item.top + item.translationY
            val bottom = top + item.height
            if (top > maxY) continue
            if (bottom < minY) break
            firstIdx = i
        }
        for (i in firstIdx until childCount) {
            val item = list.getChildAt(i)
            if (item.visibility != View.VISIBLE || item.alpha <= 0.01f) continue
            val top = oy + item.top + item.translationY
            val bottom = top + item.height
            if (top > maxY) break
            if (bottom < minY) continue
            val childSave = canvas.save()
            canvas.translate(ox + item.left + item.translationX, top)
            item.draw(canvas)
            canvas.restoreToCount(childSave)
        }
    }

    if (band == ChatBackdropBand.TOP) {
        val listBranch = findDirectChildContaining(sourceGroup, list)
        for (i in 0 until sourceGroup.childCount) {
            val child = sourceGroup.getChildAt(i)
            if (child === wallpaperContainer || child === listBranch) continue
            if (child.visibility != View.VISIBLE || child.height <= 0 || child.alpha <= 0.01f) continue
            if ((child.tag as? String)?.startsWith("Hchat_") == true) continue
            val childClassName = child.javaClass.name
            if (childClassName.endsWith("ChatTipsBarGroup") ||
                childClassName.endsWith("LiveTalkRoomTipsBar") ||
                childClassName.endsWith("TalkRoomPopupNav")
            ) {
                continue
            }
            val top = child.top + child.translationY
            val bottom = top + child.height
            if (bottom < minY || top > maxY) continue
            val childSave = canvas.save()
            canvas.translate(child.left + child.translationX, top)
            child.draw(canvas)
            canvas.restoreToCount(childSave)
        }
    }
    return true
}

private fun computeOffsetInSource(target: View, ancestor: View, out: FloatArray): Boolean {
    var ox = -target.scrollX.toFloat()
    var oy = -target.scrollY.toFloat()
    var cur: View? = target
    while (cur != null && cur !== ancestor) {
        ox += cur.left + cur.translationX
        oy += cur.top + cur.translationY
        val parent = cur.parent as? View ?: return false
        if (parent === ancestor) {
            out[0] = ox
            out[1] = oy
            return true
        }
        ox -= parent.scrollX
        oy -= parent.scrollY
        cur = parent
    }
    return false
}

private fun findDirectChildContaining(parent: ViewGroup, descendant: View): View? {
    var cur: View? = descendant
    while (cur != null) {
        val p = cur.parent
        if (p === parent) return cur
        cur = p as? View
    }
    return null
}

@Stable
internal class OpaqueViewBackdrop(
    private val rawLayer: GraphicsLayer,
    private val blurredLayer: GraphicsLayer,
    private val band: ChatBackdropBand
) : Backdrop {
    var sourceView: View? = null
    var fillColorArgb: Int = AndroidColor.rgb(237, 237, 237)
    var density: Density = Density(1f)
    var layoutDirection: LayoutDirection = LayoutDirection.Ltr

    private var cachedSourceX: Int = 0
    private var cachedSourceY: Int = 0
    private var hasCachedOrigin: Boolean = false

    private var version by mutableIntStateOf(0)
    private var hasRecorded = false
    private var recordedWidth = 0
    private var recordedHeight = 0
    private var recordedBandTopPx = 0
    private var recordedBandHeightPx = 0
    private var recordedScaleX = BACKDROP_CAPTURE_SCALE
    private var recordedScaleY = BACKDROP_CAPTURE_SCALE
    private var recordedFillColor = 0
    private var appliedBlurRadiusDp = -1
    private var appliedBlurDensity = Float.NaN
    private var blurredLayerValid = false
    private val tmpViewLocation = IntArray(2)

    override val isCoordinatesDependent: Boolean = true
    override var offsetResidualX: Float = 0f
        private set
    override var offsetResidualY: Float = 0f
        private set

    internal fun updateCachedSourceOrigin(x: Int, y: Int) {
        cachedSourceX = x
        cachedSourceY = y
        hasCachedOrigin = true
    }

    internal fun updateBlurConfig(blurRadiusDp: Int, density: Density) {
        if (appliedBlurRadiusDp == blurRadiusDp && appliedBlurDensity == density.density) return
        appliedBlurRadiusDp = blurRadiusDp
        appliedBlurDensity = density.density
        if (Build.VERSION.SDK_INT >= 31) {
            val satMatrix = ColorMatrix().apply { setSaturation(1.38f) }
            val satEffect = AndroidRenderEffect.createColorFilterEffect(ColorMatrixColorFilter(satMatrix))
            val combined = if (blurRadiusDp > 0) {
                val radiusInLayerPx = (blurRadiusDp * density.density * BACKDROP_CAPTURE_SCALE * 0.72f)
                    .coerceIn(0.8f, 40f)
                val blurEffect = AndroidRenderEffect.createBlurEffect(
                    radiusInLayerPx,
                    radiusInLayerPx,
                    Shader.TileMode.CLAMP
                )
                AndroidRenderEffect.createChainEffect(blurEffect, satEffect)
            } else {
                satEffect
            }
            blurredLayer.renderEffect = combined.asComposeRenderEffect()
        }
        blurredLayerValid = false
    }

    internal fun bumpBlurVersion() {
        if (hasRecorded) {
            recordBlurredLayer()
            version++
        }
    }

    internal fun bumpVersionOnly() {
        if (hasRecorded) {
            version++
        }
    }

    internal fun syncRecordedMetadata(
        width: Int,
        height: Int,
        bandTopPx: Int,
        bandHeightPx: Int,
        scaleX: Float,
        scaleY: Float,
        fillColor: Int,
        deferVersionBump: Boolean = false
    ) {
        hasRecorded = true
        recordedWidth = width
        recordedHeight = height
        recordedBandTopPx = bandTopPx
        recordedBandHeightPx = bandHeightPx
        recordedScaleX = scaleX
        recordedScaleY = scaleY
        recordedFillColor = fillColor
        recordBlurredLayer()
        if (!deferVersionBump) {
            version++
        }
    }

    private fun recordBlurredLayer() {
        val layerW = (recordedWidth * recordedScaleX).roundToInt().coerceAtLeast(1)
        val layerH = (recordedBandHeightPx * recordedScaleY).roundToInt().coerceAtLeast(1)
        try {
            blurredLayer.record(density, layoutDirection, IntSize(layerW, layerH)) {
                drawLayer(rawLayer)
            }
            blurredLayerValid = true
        } catch (_: Throwable) {
            blurredLayerValid = false
        }
    }

    private fun ensureRecorded(): Boolean {
        val view = sourceView ?: return false
        return hasRecorded &&
            recordedWidth == view.width &&
            recordedHeight == view.height &&
            recordedFillColor == fillColorArgb
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Int
    ) {
        @Suppress("UNUSED_EXPRESSION") version
        val view = sourceView ?: return
        val targetCoordinates = coordinates ?: return
        if (!ensureRecorded()) {
            drawRect(Color(fillColorArgb))
            return
        }

        val targetInWindow = targetCoordinates.positionInWindow()
        val srcX: Int
        val srcY: Int
        if (hasCachedOrigin) {
            srcX = cachedSourceX
            srcY = cachedSourceY
        } else {
            view.getLocationInWindow(tmpViewLocation)
            srcX = tmpViewLocation[0]
            srcY = tmpViewLocation[1]
            cachedSourceX = srcX
            cachedSourceY = srcY
            hasCachedOrigin = true
        }
        val offsetX = targetInWindow.x - srcX
        val offsetY = targetInWindow.y - srcY - recordedBandTopPx
        val drawScaleX = 1f / (downscaleFactor.coerceAtLeast(1) * recordedScaleX)
        val drawScaleY = 1f / (downscaleFactor.coerceAtLeast(1) * recordedScaleY)
        val activeLayer = if (blurredLayerValid) blurredLayer else rawLayer

        drawRect(Color(fillColorArgb))
        if (downscaleFactor > 1) {
            val inverse = 1f / downscaleFactor
            val scaledX = offsetX * inverse
            val scaledY = offsetY * inverse
            val roundedX = round(scaledX * 0.5f).toInt().toFloat() * 2f
            val roundedY = round(scaledY * 0.5f).toInt().toFloat() * 2f
            offsetResidualX = (scaledX - roundedX) * downscaleFactor
            offsetResidualY = (scaledY - roundedY) * downscaleFactor
            translate(-roundedX, -roundedY) {
                scale(drawScaleX, drawScaleY, Offset.Zero) {
                    drawLayer(activeLayer)
                }
            }
        } else {
            offsetResidualX = 0f
            offsetResidualY = 0f
            translate(-offsetX, -offsetY) {
                scale(drawScaleX, drawScaleY, Offset.Zero) {
                    drawLayer(activeLayer)
                }
            }
        }
    }
}

internal class ChatEmbeddedComposeOwner :
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner,
    NavigationEventDispatcherOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private val navigationDispatcher = NavigationEventDispatcher()
    private val composeRuntime = lazy(LazyThreadSafetyMode.NONE) {
        EmbeddedComposeRuntime(lifecycleRegistry)
    }
    private var restored = false

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val navigationEventDispatcher: NavigationEventDispatcher get() = navigationDispatcher

    fun install(view: View) {
        EmbeddedComposeOwnerInstaller.install(view, this, this, this, this)
    }

    fun clear(view: View) {
        EmbeddedComposeOwnerInstaller.clear(view)
    }

    fun installComposition(view: ComposeView) {
        composeRuntime.value.install(view)
    }

    fun attach() {
        if (lifecycleRegistry.currentState == Lifecycle.State.DESTROYED) return
        if (!restored) {
            savedStateRegistryController.performRestore(Bundle.EMPTY)
            restored = true
        }
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.currentState = Lifecycle.State.STARTED
        }
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
    }

    fun destroy() {
        val state = lifecycleRegistry.currentState
        if (state.isAtLeast(Lifecycle.State.CREATED) && state != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        }
        if (composeRuntime.isInitialized()) composeRuntime.value.destroy()
        navigationDispatcher.dispose()
        store.clear()
    }
}
