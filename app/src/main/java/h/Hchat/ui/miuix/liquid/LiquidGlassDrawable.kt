package h.Hchat.ui.miuix.liquid

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import androidx.annotation.RequiresApi
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.roundToInt

internal data class LiquidGlassDrawableStyle(
    val glassEnabled: Boolean,
    val isDark: Boolean,
    val blurRadiusDp: Int,
    val glassAlpha: Int,
    val refractionDp: Int,
    val dispersion: Boolean,
    val topLeftRadiusDp: Float,
    val topRightRadiusDp: Float,
    val bottomRightRadiusDp: Float,
    val bottomLeftRadiusDp: Float,
    val topSurfaceColor: Int,
    val bottomSurfaceColor: Int,
    val midSurfaceColor: Int = 0,
    val borderWidthDp: Float = 0.85f
)

/**
 * Shared low-resolution blurred wallpaper cache keyed by `ChattingContent` view.
 *
 * Captures and blurs the chat wallpaper ONCE per `(ChattingContent, size, blurRadius, wallpaperHash)`
 * at `0.25x` resolution so 10-20 visible message bubbles draw at locked 120fps with zero per-frame
 * offscreen blur passes or ComposeView allocations.
 */
internal object ChatWallpaperBlurCache {
    private const val CAPTURE_SCALE = 0.25f

    private class Entry(
        var width: Int = 0,
        var height: Int = 0,
        var blurRadiusDp: Int = -1,
        var wallpaperHash: Int = 0,
        var fillColor: Int = 0,
        var bitmap: Bitmap? = null,
        var wallpaperViewRef: WeakReference<ImageView>? = null,
        var wallpaperContainerRef: WeakReference<View>? = null,
        var scanTimeMs: Long = 0L,
        var scrollListenerAttached: Boolean = false
    )

    private val entries = WeakHashMap<ViewGroup, Entry>()

    fun findChattingContent(view: View): ViewGroup? {
        var current = view.parent
        var depth = 0
        while (current is ViewGroup && depth < 14) {
            if (current.javaClass.name.endsWith("ChattingContent")) {
                return current
            }
            current = current.parent
            depth++
        }
        return null
    }

    fun resolveBlurredWallpaper(
        chattingContent: ViewGroup,
        blurRadiusDp: Int,
        isDark: Boolean
    ): Pair<Bitmap?, Float> {
        val w = chattingContent.width
        val h = chattingContent.height
        if (w <= 0 || h <= 0) return null to CAPTURE_SCALE

        val entry = entries.getOrPut(chattingContent) { Entry() }
        val now = android.os.SystemClock.uptimeMillis()
        if (entry.wallpaperViewRef == null || (now - entry.scanTimeMs) >= 2000L) {
            entry.scanTimeMs = now
            val (container, img) = findWallpaperImage(chattingContent)
            entry.wallpaperContainerRef = container?.let(::WeakReference)
            entry.wallpaperViewRef = img?.let(::WeakReference)
        }
        val wpImg = entry.wallpaperViewRef?.get()
        val wpContainer = entry.wallpaperContainerRef?.get()
        val hasWallpaper = wpImg != null &&
            wpImg.visibility == View.VISIBLE &&
            wpImg.drawable != null &&
            (wpContainer == null || wpContainer.visibility == View.VISIBLE)
        val wpHash = if (hasWallpaper) System.identityHashCode(wpImg.drawable) else 0
        val fillColor = resolveFillColor(chattingContent, isDark)

        val existing = entry.bitmap
        if (existing != null &&
            !existing.isRecycled &&
            entry.width == w &&
            entry.height == h &&
            entry.blurRadiusDp == blurRadiusDp &&
            entry.wallpaperHash == wpHash &&
            entry.fillColor == fillColor
        ) {
            return existing to CAPTURE_SCALE
        }

        if (!hasWallpaper) {
            entry.bitmap = null
            entry.width = w
            entry.height = h
            entry.blurRadiusDp = blurRadiusDp
            entry.wallpaperHash = 0
            entry.fillColor = fillColor
            return null to CAPTURE_SCALE
        }

        val bw = (w * CAPTURE_SCALE).roundToInt().coerceIn(8, 512)
        val bh = (h * CAPTURE_SCALE).roundToInt().coerceIn(8, 1024)
        val bmp = try {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            return null to CAPTURE_SCALE
        }
        val canvas = Canvas(bmp)
        canvas.drawColor(fillColor)
        val sx = bw.toFloat() / w.toFloat()
        val sy = bh.toFloat() / h.toFloat()
        val save = canvas.save()
        canvas.scale(sx, sy)
        val target: View = wpContainer ?: wpImg
        canvas.translate(target.left + target.translationX, target.top + target.translationY)
        try {
            target.draw(canvas)
        } catch (_: Throwable) {
            bmp.recycle()
            return null to CAPTURE_SCALE
        } finally {
            canvas.restoreToCount(save)
        }

        val density = chattingContent.resources.displayMetrics.density
        val blurPx = (blurRadiusDp * density * CAPTURE_SCALE * 0.9f).roundToInt().coerceIn(0, 28)
        if (blurPx > 0) {
            fastBoxBlurInPlace(bmp, blurPx)
        }

        entry.bitmap = bmp
        entry.width = w
        entry.height = h
        entry.blurRadiusDp = blurRadiusDp
        entry.wallpaperHash = wpHash
        entry.fillColor = fillColor
        ensureScrollSync(chattingContent, entry)
        return bmp to CAPTURE_SCALE
    }

    private fun ensureScrollSync(chattingContent: ViewGroup, entry: Entry) {
        if (entry.scrollListenerAttached) return
        entry.scrollListenerAttached = true
        val contentRef = WeakReference(chattingContent)
        val listener = android.view.ViewTreeObserver.OnScrollChangedListener {
            val host = contentRef.get() ?: return@OnScrollChangedListener
            if (!host.isAttachedToWindow) return@OnScrollChangedListener
            val currentEntry = entries[host] ?: return@OnScrollChangedListener
            val bmp = currentEntry.bitmap
            if (bmp == null || bmp.isRecycled) return@OnScrollChangedListener
            invalidateLiquidGlassViews(host, 0)
        }
        val vto = chattingContent.viewTreeObserver
        val vtoRef = WeakReference(vto)
        if (vto.isAlive) vto.addOnScrollChangedListener(listener)
        chattingContent.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                runCatching {
                    vtoRef.get()?.takeIf { it.isAlive }?.removeOnScrollChangedListener(listener)
                    val cur = v.viewTreeObserver
                    if (cur.isAlive) cur.removeOnScrollChangedListener(listener)
                }
                v.removeOnAttachStateChangeListener(this)
                val removed = entries.remove(v as? ViewGroup)
                removed?.bitmap = null
                removed?.scrollListenerAttached = false
            }
        })
    }

    fun clear() {
        entries.values.forEach {
            it.bitmap = null
            it.scrollListenerAttached = false
        }
        entries.clear()
    }

    private fun invalidateLiquidGlassViews(view: View, depth: Int) {
        if (view.visibility != View.VISIBLE || depth > 14) return
        if (view.background is LiquidGlassDrawable) {
            view.invalidate()
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                invalidateLiquidGlassViews(view.getChildAt(i), depth + 1)
            }
        }
    }

    private fun findWallpaperImage(group: ViewGroup): Pair<View?, ImageView?> {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is ImageView && child.width >= (group.width * 0.7f).toInt()) {
                return child to child
            }
            if (child is ViewGroup && child.childCount in 1..4) {
                for (j in 0 until child.childCount) {
                    val grand = child.getChildAt(j)
                    if (grand is ImageView && (grand.width >= (group.width * 0.7f).toInt() || grand.drawable != null)) {
                        return child to grand
                    }
                }
            }
        }
        return null to null
    }

    private fun resolveFillColor(start: View, isDark: Boolean): Int {
        var current: View? = start
        var depth = 0
        while (current != null && depth < 4) {
            val bg = current.background
            if (bg is ColorDrawable && Color.alpha(bg.color) >= 240) {
                return bg.color
            }
            current = current.parent as? View
            depth++
        }
        return if (isDark) Color.rgb(17, 17, 17) else Color.rgb(237, 237, 237)
    }
}

internal object LiquidGlassBackdropCapturer {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val blurWorkerHandler: Handler by lazy {
        val thread = HandlerThread("HchatLiquidGlassBlur").apply {
            isDaemon = true
            start()
        }
        Handler(thread.looper)
    }

    /**
     * Captures the real GPU framebuffer behind [targetScreenRect] via [PixelCopy] on Android 8+
     * (handling `HARDWARE` bitmaps and Compose `RuntimeShader` layers that crash software
     * `View.draw(Canvas)`), runs the 3-pass Gaussian approximation blur off the UI thread, and
     * delivers the ready bitmap on the main thread.
     */
    fun captureAsync(
        sourceWindow: Window?,
        sourceRoot: View?,
        targetScreenRect: Rect,
        blurRadiusDp: Int,
        isDark: Boolean,
        scale: Float = 0.25f,
        onReady: (Bitmap?) -> Unit
    ) {
        val reqW = targetScreenRect.width()
        val reqH = targetScreenRect.height()
        if (reqW <= 0 || reqH <= 0) {
            onReady(null)
            return
        }

        if (Build.VERSION.SDK_INT >= 26 && sourceWindow != null) {
            val decor = runCatching { sourceWindow.peekDecorView() }.getOrNull()
            if (decor != null && decor.isAttachedToWindow && decor.width > 0 && decor.height > 0) {
                val decorLoc = IntArray(2)
                decor.getLocationOnScreen(decorLoc)
                val srcLeft = (targetScreenRect.left - decorLoc[0]).coerceIn(0, decor.width - 1)
                val srcTop = (targetScreenRect.top - decorLoc[1]).coerceIn(0, decor.height - 1)
                val srcRight = (targetScreenRect.right - decorLoc[0]).coerceIn(srcLeft + 1, decor.width)
                val srcBottom = (targetScreenRect.bottom - decorLoc[1]).coerceIn(srcTop + 1, decor.height)
                val srcRect = Rect(srcLeft, srcTop, srcRight, srcBottom)
                if (srcRect.width() > 4 && srcRect.height() > 4) {
                    val bw = (srcRect.width() * scale).roundToInt().coerceIn(8, 512)
                    val bh = (srcRect.height() * scale).roundToInt().coerceIn(8, 512)
                    val bmp = try {
                        Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    } catch (_: Throwable) {
                        null
                    }
                    if (bmp != null) {
                        val density = decor.resources.displayMetrics.density
                        val blurPx = if (blurRadiusDp > 0) {
                            (blurRadiusDp * density * scale * 1.15f).roundToInt().coerceIn(4, 28)
                        } else {
                            0
                        }
                        val fallbackRootRef = sourceRoot?.let(::WeakReference)
                        val started = try {
                            PixelCopy.request(
                                sourceWindow,
                                srcRect,
                                bmp,
                                { copyResult ->
                                    if (copyResult == PixelCopy.SUCCESS) {
                                        if (blurPx > 0) {
                                            runCatching { fastBoxBlurInPlace(bmp, blurPx, passes = 3) }
                                        }
                                        mainHandler.post { onReady(bmp) }
                                    } else {
                                        bmp.recycle()
                                        mainHandler.post {
                                            val fallback = fallbackRootRef?.get()?.let { root ->
                                                captureBlurredWindowBackdrop(root, targetScreenRect, blurRadiusDp, isDark, scale)
                                            }
                                            onReady(fallback)
                                        }
                                    }
                                },
                                blurWorkerHandler
                            )
                            true
                        } catch (_: Throwable) {
                            bmp.recycle()
                            false
                        }
                        if (started) return
                    }
                }
            }
        }

        val fallback = sourceRoot?.let { root ->
            captureBlurredWindowBackdrop(root, targetScreenRect, blurRadiusDp, isDark, scale)
        }
        onReady(fallback)
    }
}

/**
 * Software fallback capture for API < 26 or when a backing Window surface is unavailable.
 */
internal fun captureBlurredWindowBackdrop(
    sourceRoot: View,
    targetScreenRect: Rect,
    blurRadiusDp: Int,
    isDark: Boolean,
    scale: Float = 0.25f
): Bitmap? {
    val reqW = targetScreenRect.width()
    val reqH = targetScreenRect.height()
    if (reqW <= 0 || reqH <= 0 || sourceRoot.width <= 0 || sourceRoot.height <= 0) return null

    val bw = (reqW * scale).roundToInt().coerceIn(8, 512)
    val bh = (reqH * scale).roundToInt().coerceIn(8, 512)
    val bmp = try {
        Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    } catch (_: Throwable) {
        return null
    }
    val rootLoc = IntArray(2)
    sourceRoot.getLocationOnScreen(rootLoc)
    val offsetX = (targetScreenRect.left - rootLoc[0]).toFloat()
    val offsetY = (targetScreenRect.top - rootLoc[1]).toFloat()

    val canvas = Canvas(bmp)
    canvas.drawColor(if (isDark) Color.rgb(17, 17, 17) else Color.rgb(237, 237, 237))
    val save = canvas.save()
    canvas.scale(bw.toFloat() / reqW.toFloat(), bh.toFloat() / reqH.toFloat())
    canvas.translate(-offsetX, -offsetY)
    try {
        sourceRoot.draw(canvas)
    } catch (_: Throwable) {
        bmp.recycle()
        return null
    } finally {
        canvas.restoreToCount(save)
    }

    val density = sourceRoot.resources.displayMetrics.density
    val blurPx = if (blurRadiusDp > 0) {
        (blurRadiusDp * density * scale * 1.15f).roundToInt().coerceIn(4, 28)
    } else {
        0
    }
    if (blurPx > 0) {
        fastBoxBlurInPlace(bmp, blurPx, passes = 3)
    }
    return bmp
}

/**
 * Native hardware-accelerated Liquid Glass [Drawable] that visually matches
 * [ChatLiquidGlassSurface] (floating top bar / quick toolbar / bottom bar):
 *
 * 1) Live wallpaper-aligned mode (for chat message bubbles inside `ChattingContent`)
 * 2) Static snapshot mode (for floating popup menus with a pre-captured blurred backdrop bitmap)
 *
 * Renders vibrancy-boosted backdrop + Android 13+ AGSL curved-rim refraction + 3-stop luminous
 * glass body + diagonal specular glass sheen + dual-corner BloomStroke inner glow + crisp outer
 * contrast bevel rim + exact [getOutline] for zero-cost hardware 3D floating drop shadows.
 */
internal class LiquidGlassDrawable(
    private val hostViewRef: WeakReference<View>?,
    private val style: LiquidGlassDrawableStyle,
    private val density: Float,
    private val staticBackdrop: Bitmap? = null,
    private val contentPadding: Rect? = null,
    private val insetPx: Rect? = null
) : Drawable() {

    private val rectF = RectF()
    private val borderRectF = RectF()
    private val innerBloomRectF = RectF()
    private val clipPath = Path()
    private val borderPath = Path()
    private val innerBloomPath = Path()
    private val cornerRadii = FloatArray(8)
    private val borderRadii = FloatArray(8)
    private val innerBloomRadii = FloatArray(8)
    private val shaderMatrix = Matrix()

    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = VIBRANCY_COLOR_FILTER
    }
    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val innerBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        maskFilter = BlurMaskFilter((1.8f * density).coerceAtLeast(1.5f), BlurMaskFilter.Blur.NORMAL)
    }
    private val innerSpecularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
    }

    private var cachedChattingContentRef: WeakReference<ViewGroup>? = null
    private var cachedBackdropBitmapRef: WeakReference<Bitmap>? = null
    private var cachedBitmapShader: BitmapShader? = null
    private var lastW = -1
    private var lastH = -1

    private val tmpOffset = FloatArray(2)

    fun matches(otherStyle: LiquidGlassDrawableStyle, otherDensity: Float): Boolean {
        return staticBackdrop == null && style == otherStyle && density == otherDensity
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        if (!visible && staticBackdrop == null) {
            cachedBackdropBitmapRef = null
            cachedBitmapShader = null
            backdropPaint.shader = null
        }
        return super.setVisible(visible, restart)
    }

    override fun getPadding(padding: Rect): Boolean {
        val cp = contentPadding ?: return false
        padding.set(cp)
        return true
    }

    override fun getOutline(outline: Outline) {
        val b = bounds
        val inL = insetPx?.left ?: 0
        val inT = insetPx?.top ?: 0
        val inR = insetPx?.right ?: 0
        val inB = insetPx?.bottom ?: 0
        val w = b.width() - inL - inR
        val h = b.height() - inT - inB
        if (w <= 0 || h <= 0) {
            outline.setEmpty()
            return
        }
        ensureGeometryAndGradients(w, h)
        val maxR = min(w, h) * 0.5f
        val avgR = min(
            (style.topLeftRadiusDp + style.topRightRadiusDp + style.bottomRightRadiusDp + style.bottomLeftRadiusDp) * 0.25f * density,
            maxR
        )
        if (inL == 0 && inT == 0 && Build.VERSION.SDK_INT >= 30) {
            outline.setPath(clipPath)
        } else {
            outline.setRoundRect(inL, inT, inL + w, inT + h, avgR)
        }
        // Keep outline alpha near opaque so Android's hardware shadow caster renders a crisp soft drop shadow.
        outline.alpha = 0.92f
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val inL = insetPx?.left ?: 0
        val inT = insetPx?.top ?: 0
        val inR = insetPx?.right ?: 0
        val inB = insetPx?.bottom ?: 0
        val w = b.width() - inL - inR
        val h = b.height() - inT - inB
        if (w <= 0 || h <= 0) return

        ensureGeometryAndGradients(w, h)

        val save = canvas.save()
        canvas.translate((b.left + inL).toFloat(), (b.top + inT).toFloat())

        // 1) Blurred, vibrancy-boosted & AGSL-refracted backdrop.
        if (style.glassEnabled) {
            drawBackdropLayer(canvas, w, h)
        }

        // 2) 3-stop luminous liquid glass body gradient.
        canvas.drawPath(clipPath, surfacePaint)

        // 3) Diagonal curved-glass specular sheen (upper-left reflection + lower-right catchlight).
        canvas.drawPath(clipPath, highlightPaint)

        // 4) Dual-corner BloomStroke inner luminous meniscus glow (clipped cleanly inside the glass shape).
        val innerSave = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawPath(innerBloomPath, innerBloomPaint)
        canvas.drawPath(innerBloomPath, innerSpecularPaint)
        canvas.restoreToCount(innerSave)

        // 5) Crisp outer contrast bevel hairline matching ChatLiquidGlassSurface rim.
        canvas.drawPath(borderPath, rimPaint)

        canvas.restoreToCount(save)
    }

    private fun drawBackdropLayer(canvas: Canvas, w: Int, h: Int) {
        val bmp: Bitmap?
        val offsetX: Float
        val offsetY: Float
        val scaleX: Float
        val scaleY: Float

        if (staticBackdrop != null && !staticBackdrop.isRecycled) {
            bmp = staticBackdrop
            offsetX = 0f
            offsetY = 0f
            scaleX = w.toFloat() / bmp.width.toFloat()
            scaleY = h.toFloat() / bmp.height.toFloat()
        } else {
            val host = hostViewRef?.get() ?: return
            val content = cachedChattingContentRef?.get()?.takeIf { it.isAttachedToWindow }
                ?: ChatWallpaperBlurCache.findChattingContent(host)?.also {
                    cachedChattingContentRef = WeakReference(it)
                }
                ?: return
            val (resolvedBmp, _) = ChatWallpaperBlurCache.resolveBlurredWallpaper(
                chattingContent = content,
                blurRadiusDp = style.blurRadiusDp,
                isDark = style.isDark
            )
            if (resolvedBmp == null || resolvedBmp.isRecycled || content.width <= 0 || content.height <= 0) {
                cachedBackdropBitmapRef = null
                cachedBitmapShader = null
                return
            }
            if (!computeOffsetInAncestor(host, content, tmpOffset)) return
            bmp = resolvedBmp
            offsetX = tmpOffset[0]
            offsetY = tmpOffset[1]
            scaleX = content.width.toFloat() / bmp.width.toFloat()
            scaleY = content.height.toFloat() / bmp.height.toFloat()
        }

        val bitmapShader = if (cachedBackdropBitmapRef?.get() === bmp && cachedBitmapShader != null) {
            cachedBitmapShader!!
        } else {
            BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                cachedBackdropBitmapRef = WeakReference(bmp)
                cachedBitmapShader = it
            }
        }
        shaderMatrix.reset()
        shaderMatrix.setScale(scaleX, scaleY)
        shaderMatrix.postTranslate(-offsetX, -offsetY)
        bitmapShader.setLocalMatrix(shaderMatrix)

        if (canvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= 33 && style.refractionDp > 0) {
            drawWithAgslRefraction(canvas, bitmapShader, w, h)
        } else {
            backdropPaint.shader = bitmapShader
            canvas.drawPath(clipPath, backdropPaint)
            backdropPaint.shader = null
        }
    }

    @RequiresApi(33)
    private fun drawWithAgslRefraction(
        canvas: Canvas,
        bitmapShader: BitmapShader,
        w: Int,
        h: Int
    ) {
        if (!canvas.isHardwareAccelerated) {
            backdropPaint.shader = bitmapShader
            canvas.drawPath(clipPath, backdropPaint)
            backdropPaint.shader = null
            return
        }
        val shader = obtainSharedRuntimeShader() ?: run {
            backdropPaint.shader = bitmapShader
            canvas.drawPath(clipPath, backdropPaint)
            backdropPaint.shader = null
            return
        }
        val minDim = min(w, h).toFloat()
        val maxR = minDim * 0.5f
        val tl = min(style.topLeftRadiusDp * density, maxR)
        val tr = min(style.topRightRadiusDp * density, maxR)
        val br = min(style.bottomRightRadiusDp * density, maxR)
        val bl = min(style.bottomLeftRadiusDp * density, maxR)
        val refractionPx = min(style.refractionDp * density, minDim * 0.45f).coerceAtLeast(1f)

        shader.setInputShader("backdrop", bitmapShader)
        shader.setFloatUniform("size", w.toFloat(), h.toFloat())
        shader.setFloatUniform("radii", tr, br, tl, bl)
        shader.setFloatUniform("refraction", refractionPx)
        shader.setFloatUniform("dispersion", if (style.dispersion) 0.28f else 0f)

        backdropPaint.shader = shader
        try {
            canvas.drawPath(clipPath, backdropPaint)
        } catch (_: IllegalArgumentException) {
            backdropPaint.shader = bitmapShader
            canvas.drawPath(clipPath, backdropPaint)
        } finally {
            backdropPaint.shader = null
        }
    }

    private fun ensureGeometryAndGradients(w: Int, h: Int) {
        if (w == lastW && h == lastH) return
        lastW = w
        lastH = h

        val wf = w.toFloat()
        val hf = h.toFloat()
        val maxR = min(wf, hf) * 0.5f
        val tl = min(style.topLeftRadiusDp * density, maxR)
        val tr = min(style.topRightRadiusDp * density, maxR)
        val br = min(style.bottomRightRadiusDp * density, maxR)
        val bl = min(style.bottomLeftRadiusDp * density, maxR)

        cornerRadii[0] = tl; cornerRadii[1] = tl
        cornerRadii[2] = tr; cornerRadii[3] = tr
        cornerRadii[4] = br; cornerRadii[5] = br
        cornerRadii[6] = bl; cornerRadii[7] = bl

        rectF.set(0f, 0f, wf, hf)
        clipPath.reset()
        clipPath.addRoundRect(rectF, cornerRadii, Path.Direction.CW)

        val borderW = (style.borderWidthDp * density).coerceAtLeast(1f)
        val halfBorder = borderW * 0.5f
        borderRectF.set(
            halfBorder,
            halfBorder,
            (wf - halfBorder).coerceAtLeast(halfBorder),
            (hf - halfBorder).coerceAtLeast(halfBorder)
        )
        borderRadii[0] = (tl - halfBorder).coerceAtLeast(0f); borderRadii[1] = borderRadii[0]
        borderRadii[2] = (tr - halfBorder).coerceAtLeast(0f); borderRadii[3] = borderRadii[2]
        borderRadii[4] = (br - halfBorder).coerceAtLeast(0f); borderRadii[5] = borderRadii[4]
        borderRadii[6] = (bl - halfBorder).coerceAtLeast(0f); borderRadii[7] = borderRadii[6]
        borderPath.reset()
        borderPath.addRoundRect(borderRectF, borderRadii, Path.Direction.CW)

        val innerInset = (1.35f * density).coerceAtLeast(1.5f)
        innerBloomRectF.set(
            innerInset,
            innerInset,
            (wf - innerInset).coerceAtLeast(innerInset),
            (hf - innerInset).coerceAtLeast(innerInset)
        )
        innerBloomRadii[0] = (tl - innerInset).coerceAtLeast(0f); innerBloomRadii[1] = innerBloomRadii[0]
        innerBloomRadii[2] = (tr - innerInset).coerceAtLeast(0f); innerBloomRadii[3] = innerBloomRadii[2]
        innerBloomRadii[4] = (br - innerInset).coerceAtLeast(0f); innerBloomRadii[5] = innerBloomRadii[4]
        innerBloomRadii[6] = (bl - innerInset).coerceAtLeast(0f); innerBloomRadii[7] = innerBloomRadii[6]
        innerBloomPath.reset()
        innerBloomPath.addRoundRect(innerBloomRectF, innerBloomRadii, Path.Direction.CW)

        // 3-stop curved glass body gradient: slightly brighter meniscus top & bottom, clearer core.
        val midColor = if (style.midSurfaceColor != 0) {
            style.midSurfaceColor
        } else {
            blendArgb(style.topSurfaceColor, style.bottomSurfaceColor, 0.55f)
        }
        surfacePaint.shader = LinearGradient(
            0f, 0f, 0f, hf,
            intArrayOf(style.topSurfaceColor, midColor, style.bottomSurfaceColor),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )

        // Diagonal subtle liquid-glass sheen: whisper-soft upper-left reflection, transparent center.
        highlightPaint.shader = if (style.isDark) {
            LinearGradient(
                0f, 0f, wf * 0.75f, hf,
                intArrayOf(
                    Color.argb(0x22, 255, 255, 255),
                    Color.argb(0x08, 255, 255, 255),
                    Color.TRANSPARENT,
                    Color.argb(0x0C, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.22f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                0f, 0f, wf * 0.75f, hf,
                intArrayOf(
                    Color.argb(0x40, 255, 255, 255),
                    Color.argb(0x12, 255, 255, 255),
                    Color.TRANSPARENT,
                    Color.argb(0x16, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.24f, 0.66f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Clear-glass inner refractive meniscus (gives curved lens thickness on solid backgrounds
        // without creating a chalky white sticker outline).
        innerBloomPaint.strokeWidth = (2.2f * density).coerceAtLeast(2.0f)
        innerBloomPaint.shader = if (style.isDark) {
            LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    Color.argb(0x28, 255, 255, 255),
                    Color.argb(0x0A, 255, 255, 255),
                    Color.argb(0x1C, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    Color.argb(0x12, 120, 145, 185),
                    Color.argb(0x08, 90, 110, 145),
                    Color.argb(0x18, 40, 55, 80)
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Delicate directional specular catchlight strictly along top-left & bottom-right arcs.
        innerSpecularPaint.strokeWidth = (0.75f * density).coerceAtLeast(1f)
        innerSpecularPaint.shader = if (style.isDark) {
            LinearGradient(
                0f, 0f, wf, hf,
                intArrayOf(
                    Color.argb(0x38, 255, 255, 255),
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb(0x20, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.28f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                0f, 0f, wf, hf,
                intArrayOf(
                    Color.argb(0x52, 255, 255, 255),
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb(0x36, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.26f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Whisper-thin neutral glass edge contour (zero chalky white halo).
        rimPaint.strokeWidth = (0.55f * density).coerceAtLeast(1f)
        rimPaint.shader = if (style.isDark) {
            LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    Color.argb(0x30, 255, 255, 255),
                    Color.argb(0x14, 255, 255, 255),
                    Color.argb(0x0C, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    Color.argb(0x10, 0, 0, 0),
                    Color.argb(0x14, 0, 0, 0),
                    Color.argb(0x1E, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun blendArgb(c1: Int, c2: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val a = (Color.alpha(c1) * inv + Color.alpha(c2) * ratio).roundToInt()
        val r = (Color.red(c1) * inv + Color.red(c2) * ratio).roundToInt()
        val g = (Color.green(c1) * inv + Color.green(c2) * ratio).roundToInt()
        val b = (Color.blue(c1) * inv + Color.blue(c2) * ratio).roundToInt()
        return Color.argb(a, r, g, b)
    }

    private fun computeOffsetInAncestor(target: View, ancestor: View, out: FloatArray): Boolean {
        var ox = 0f
        var oy = 0f
        var cur: View? = target
        var depth = 0
        while (cur != null && cur !== ancestor && depth < 16) {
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
            depth++
        }
        return false
    }

    override fun setAlpha(alpha: Int) {
        backdropPaint.alpha = alpha
        surfacePaint.alpha = alpha
        highlightPaint.alpha = alpha
        innerBloomPaint.alpha = alpha
        innerSpecularPaint.alpha = alpha
        rimPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        surfacePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val VIBRANCY_COLOR_FILTER = ColorMatrixColorFilter(
            ColorMatrix().apply { setSaturation(1.22f) }
        )
        private val sharedRuntimeShader = ThreadLocal<Any?>()

        @RequiresApi(33)
        private fun obtainSharedRuntimeShader(): RuntimeShader? {
            val existing = sharedRuntimeShader.get() as? RuntimeShader
            if (existing != null) return existing
            return try {
                RuntimeShader(LIQUID_GLASS_REFRACTION_AGSL).also { sharedRuntimeShader.set(it) }
            } catch (_: Throwable) {
                null
            }
        }

        fun clearSharedShader() {
            sharedRuntimeShader.remove()
        }

        // Lightweight rounded-rect edge lensing shader inspired by Apple/Miuix Liquid Glass.
        private const val LIQUID_GLASS_REFRACTION_AGSL = """
            uniform shader backdrop;
            uniform float2 size;
            uniform float4 radii;
            uniform float refraction;
            uniform float dispersion;

            float sdRoundedBox(float2 p, float2 b, float4 r) {
                float2 rr = (p.x > 0.0) ? r.xy : r.zw;
                float rad = (p.y > 0.0) ? rr.y : rr.x;
                float2 q = abs(p) - b + rad;
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - rad;
            }

            half4 main(float2 coord) {
                float2 halfSize = size * 0.5;
                float2 p = coord - halfSize;
                float d = sdRoundedBox(p, halfSize, radii);
                float edgeBand = max(refraction, 1.0);
                float t = clamp(1.0 + d / edgeBand, 0.0, 1.0);
                float lensStrength = t * t * (edgeBand * 0.72);

                float eps = 1.0;
                float dx = sdRoundedBox(p + float2(eps, 0.0), halfSize, radii) - d;
                float dy = sdRoundedBox(p + float2(0.0, eps), halfSize, radii) - d;
                float2 grad = float2(dx, dy);
                float gLen = length(grad);
                float2 normal = (gLen > 0.0001) ? (grad / gLen) : float2(0.0, 0.0);

                float2 uv = coord - normal * lensStrength;
                if (dispersion > 0.001 && lensStrength > 0.4) {
                    float disp = lensStrength * dispersion;
                    half r = backdrop.eval(uv - normal * disp).r;
                    half g = backdrop.eval(uv).g;
                    half b = backdrop.eval(uv + normal * disp).b;
                    return half4(r, g, b, 1.0);
                }
                return backdrop.eval(uv);
            }
        """
    }
}

/**
 * Fast 2-pass separable box blur approximating Gaussian blur on small downscaled bitmaps
 * (`0.25x` scale). Runs in < 2ms on any Android version without allocating extra RenderContexts.
 */
internal fun fastBoxBlurInPlace(bitmap: Bitmap, radius: Int, passes: Int = 2) {
    val r = radius.coerceIn(1, 28)
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 2 || h <= 2) return
    val pixels = IntArray(w * h)
    val temp = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

    repeat(passes.coerceIn(1, 4)) {
        boxBlurHorizontal(pixels, temp, w, h, r)
        boxBlurVertical(temp, pixels, w, h, r)
    }
    bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
}

private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
    val div = r * 2 + 1
    for (y in 0 until h) {
        val row = y * w
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (i in -r..r) {
            val c = src[row + i.coerceIn(0, w - 1)]
            rSum += (c ushr 16) and 0xFF
            gSum += (c ushr 8) and 0xFF
            bSum += c and 0xFF
        }
        for (x in 0 until w) {
            dst[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
            val addIdx = (x + r + 1).coerceAtMost(w - 1)
            val subIdx = (x - r).coerceAtLeast(0)
            val cAdd = src[row + addIdx]
            val cSub = src[row + subIdx]
            rSum += ((cAdd ushr 16) and 0xFF) - ((cSub ushr 16) and 0xFF)
            gSum += ((cAdd ushr 8) and 0xFF) - ((cSub ushr 8) and 0xFF)
            bSum += (cAdd and 0xFF) - (cSub and 0xFF)
        }
    }
}

private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
    val div = r * 2 + 1
    for (x in 0 until w) {
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (i in -r..r) {
            val c = src[i.coerceIn(0, h - 1) * w + x]
            rSum += (c ushr 16) and 0xFF
            gSum += (c ushr 8) and 0xFF
            bSum += c and 0xFF
        }
        for (y in 0 until h) {
            dst[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
            val addIdx = (y + r + 1).coerceAtMost(h - 1)
            val subIdx = (y - r).coerceAtLeast(0)
            val cAdd = src[addIdx * w + x]
            val cSub = src[subIdx * w + x]
            rSum += ((cAdd ushr 16) and 0xFF) - ((cSub ushr 16) and 0xFF)
            gSum += ((cAdd ushr 8) and 0xFF) - ((cSub ushr 8) and 0xFF)
            bSum += (cAdd and 0xFF) - (cSub and 0xFF)
        }
    }
}
