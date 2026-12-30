package h.Hchat.hooks.items.liquidglassmenu

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import com.Johnny.wcx.loader.compat.XC_MethodHook
import h.Hchat.dexkit.DexMethodCache
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.ui.miuix.liquid.LiquidGlassBackdropCapturer
import h.Hchat.ui.miuix.liquid.LiquidGlassDrawable
import h.Hchat.ui.miuix.liquid.LiquidGlassDrawableStyle
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class LiquidGlassMenuFeature : BaseFeature() {
    private var controller: LiquidGlassMenuController? = null

    override fun featureId(): String = ID

    override fun name(): String = "液态玻璃长按菜单"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(LiquidGlassMenuSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        controller = LiquidGlassMenuController(context)
        DexInstallScheduler.schedule(ID, name()) {
            controller?.install() == true
        }
    }

    companion object {
        const val ID = LiquidGlassMenuSettings.FEATURE_ID
    }
}

private class LiquidGlassMenuController(
    private val context: FeatureContext
) {
    private val prefs = LiquidGlassMenuSettings.preferences(context.hostContext())
    private val methodPrefs = DexMethodCache.prefs(context.hostContext(), METHOD_CACHE_PREFS)
    private val popupFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    private val viewFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    @Volatile private var installed = false

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        val tryShowMethod = locateTryShowMethod() ?: run {
            HLog.e("$TAG 定位 MMPopupMenu.tryShow 方法失败")
            return false
        }
        return runCatching {
            HookRegistry.get().hook(tryShowMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val instance = param.thisObject ?: return
                    val config = LiquidGlassMenuSettings.read(prefs)
                    if (!config.enabled) return
                    runCatching {
                        styleShowingPopups(instance, config)
                    }.onFailure { error ->
                        HLog.e("$TAG 应用长按菜单液态玻璃失败: ${error.message}", error)
                    }
                }
            })
            installed = true
            true
        }.getOrElse { error ->
            HLog.e("$TAG 安装长按菜单 Hook 失败: ${error.message}", error)
            false
        }
    }

    private fun styleShowingPopups(popupMenu: Any, config: LiquidGlassMenuConfig) {
        val showingPopups = collectShowingPopups(popupMenu)
        if (showingPopups.isEmpty()) return
        val sourceRoot = resolveBackdropSourceRoot(popupMenu, showingPopups)
        val sourceWindow = resolveBackdropSourceWindow(sourceRoot)
        showingPopups.forEach { entry ->
            stylePopupWindow(entry.popupWindow, entry.isListPopup, sourceWindow, sourceRoot, config)
        }
    }

    private fun stylePopupWindow(
        popupWindow: PopupWindow,
        isListPopup: Boolean,
        sourceWindow: Window?,
        sourceRoot: View?,
        config: LiquidGlassMenuConfig
    ) {
        runCatching {
            popupWindow.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            popupWindow.elevation = 0f
        }

        val contentView = popupWindow.contentView ?: return
        val density = contentView.resources.displayMetrics.density
        val isDarkMode = isDarkMode(contentView.context)
        val useDarkGlass = isDarkMode || !config.adaptiveLightMode

        val targetCard: View = if (isListPopup) {
            prepareListPopupCard(contentView, useDarkGlass, density)
        } else {
            prepareGridPopupCard(contentView, useDarkGlass, density)
        }

        val preservedPadding = Rect(
            targetCard.paddingLeft,
            targetCard.paddingTop,
            targetCard.paddingRight,
            targetCard.paddingBottom
        )
        // Use a legible high-frost fallback until the async GPU backdrop finishes (or if blur is disabled),
        // so sharp underlying chat rows never bleed through and clash with menu labels.
        val fallbackStyle = buildMenuGlassStyle(config, useDarkGlass, hasBackdrop = false)
        val cornerPx = config.cornerRadius * density

        applyRoundedOutline(targetCard, cornerPx)
        targetCard.background = LiquidGlassDrawable(
            hostViewRef = null,
            style = fallbackStyle,
            density = density,
            staticBackdrop = null,
            contentPadding = preservedPadding
        )
        targetCard.setPadding(
            preservedPadding.left,
            preservedPadding.top,
            preservedPadding.right,
            preservedPadding.bottom
        )
        targetCard.invalidate()

        if (!config.glassEnabled || (sourceWindow == null && sourceRoot == null)) return

        val cardRef = WeakReference(targetCard)
        val windowRef = sourceWindow?.let(::WeakReference)
        val rootRef = sourceRoot?.let(::WeakReference)
        var captured = false

        fun captureAndApply() {
            if (captured) return
            val card = cardRef.get() ?: return
            if (!card.isAttachedToWindow || card.width <= 0 || card.height <= 0) return
            val win = windowRef?.get()
            val root = rootRef?.get()
            if (win == null && (root == null || root.width <= 0 || root.height <= 0)) return
            captured = true

            val loc = IntArray(2)
            card.getLocationOnScreen(loc)
            val cardRect = Rect(loc[0], loc[1], loc[0] + card.width, loc[1] + card.height)
            LiquidGlassBackdropCapturer.captureAsync(
                sourceWindow = win,
                sourceRoot = root,
                targetScreenRect = cardRect,
                blurRadiusDp = config.blurRadius,
                isDark = useDarkGlass
            ) { backdrop ->
                if (backdrop == null) return@captureAsync
                val currentCard = cardRef.get()
                if (currentCard == null || !currentCard.isAttachedToWindow) {
                    if (!backdrop.isRecycled) backdrop.recycle()
                    return@captureAsync
                }
                val glassStyle = buildMenuGlassStyle(config, useDarkGlass, hasBackdrop = true)
                val glassDrawable = LiquidGlassDrawable(
                    hostViewRef = null,
                    style = glassStyle,
                    density = density,
                    staticBackdrop = backdrop,
                    contentPadding = preservedPadding
                )
                currentCard.background = glassDrawable
                currentCard.setPadding(
                    preservedPadding.left,
                    preservedPadding.top,
                    preservedPadding.right,
                    preservedPadding.bottom
                )
                currentCard.invalidate()
                attachBitmapCleanup(currentCard, backdrop)
            }
        }

        val vto = targetCard.viewTreeObserver
        if (vto.isAlive) {
            vto.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val card = cardRef.get()
                    if (card != null && card.viewTreeObserver.isAlive) {
                        card.viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    captureAndApply()
                    return true
                }
            })
        }
        targetCard.post { captureAndApply() }
    }

    private fun prepareGridPopupCard(
        contentView: View,
        useDarkGlass: Boolean,
        density: Float
    ): View {
        val rootGroup = contentView as? ViewGroup ?: return contentView
        var container: ViewGroup = rootGroup
        var unwrapDepth = 0
        // MMPopupWindow wraps contentView in an internal FrameLayout; unwrap single-child wrappers
        // until we reach the grid popup LinearLayout holding [topArrow, card, bottomArrow].
        while (unwrapDepth < 3 && container.childCount == 1) {
            val onlyChild = container.getChildAt(0) as? ViewGroup ?: break
            val isAlreadyCard = container is LinearLayout && container.background != null && onlyChild.background == null
            if (isAlreadyCard) break
            container.background = null
            container.clipChildren = false
            container.clipToPadding = false
            container = onlyChild
            unwrapDepth++
        }

        var cardView: View = container

        // WeChat's grid popup root is a vertical LinearLayout: [top arrow WeImageView, card LinearLayout, bottom arrow WeImageView].
        if (container is LinearLayout && container.childCount >= 2) {
            var bestCard: ViewGroup? = null
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child is ImageView) {
                    // Preserve arrow's measured space so popup anchor position never shifts, just hide the opaque triangle.
                    if (child.visibility == View.VISIBLE) {
                        child.visibility = View.INVISIBLE
                    }
                    child.alpha = 0f
                } else if (child is ViewGroup && child.childCount > 0) {
                    if (bestCard == null || child.childCount >= bestCard.childCount) {
                        bestCard = child
                    }
                }
            }
            if (bestCard != null) {
                container.background = null
                container.clipChildren = false
                container.clipToPadding = false
                cardView = bestCard
            }
        }

        val dividerColor = if (useDarkGlass) {
            Color.argb(46, 255, 255, 255)
        } else {
            Color.argb(34, 0, 0, 0)
        }
        val lightModeInkColor = Color.rgb(28, 28, 30)
        val thinPx = (2.5f * density).roundToInt().coerceAtLeast(3)

        styleGridChildren(
            view = cardView,
            cardRoot = cardView,
            useDarkGlass = useDarkGlass,
            dividerColor = dividerColor,
            lightModeInkColor = lightModeInkColor,
            thinPx = thinPx,
            depth = 0
        )
        return cardView
    }

    private fun styleGridChildren(
        view: View,
        cardRoot: View,
        useDarkGlass: Boolean,
        dividerColor: Int,
        lightModeInkColor: Int,
        thinPx: Int,
        depth: Int
    ) {
        if (depth > 10) return
        if (view !== cardRoot) {
            val lp = view.layoutParams
            val isThinHorizontal = (lp != null && lp.height in 1..thinPx) ||
                (view.height in 1..thinPx && view !is TextView && view !is ImageView)
            val isThinVertical = (lp != null && lp.width in 1..thinPx) ||
                (view.width in 1..thinPx && view !is TextView && view !is ImageView)
            if (view !is ViewGroup && (isThinHorizontal || isThinVertical) && view.background != null) {
                view.setBackgroundColor(dividerColor)
            } else if (view is ViewGroup && view.background != null) {
                view.background = null
            }
        }

        if (!useDarkGlass) {
            if (view is TextView && isLightColor(view.currentTextColor)) {
                view.setTextColor(lightModeInkColor)
            } else if (view is ImageView && view.javaClass.name.contains("WeImageView")) {
                KavaReflector.invokeMethod(view, "setIconColor", lightModeInkColor)
                view.setColorFilter(lightModeInkColor, PorterDuff.Mode.SRC_IN)
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                styleGridChildren(
                    view = view.getChildAt(i),
                    cardRoot = cardRoot,
                    useDarkGlass = useDarkGlass,
                    dividerColor = dividerColor,
                    lightModeInkColor = lightModeInkColor,
                    thinPx = thinPx,
                    depth = depth + 1
                )
            }
        }
    }

    private fun prepareListPopupCard(
        contentView: View,
        useDarkGlass: Boolean,
        density: Float
    ): View {
        val dividerColor = if (useDarkGlass) {
            Color.argb(42, 255, 255, 255)
        } else {
            Color.argb(28, 0, 0, 0)
        }
        val lightModeInkColor = Color.rgb(28, 28, 30)
        val darkModeInkColor = Color.rgb(242, 242, 247)

        fun cleanListTree(view: View, depth: Int) {
            if (depth > 8) return
            if (view !== contentView && view is ViewGroup && view.background != null) {
                view.background = null
            }
            if (view is ListView) {
                view.background = null
                view.cacheColorHint = Color.TRANSPARENT
                if (view.dividerHeight > 0) {
                    view.divider = ColorDrawable(dividerColor)
                    view.dividerHeight = (0.6f * density).roundToInt().coerceAtLeast(1)
                }
            }
            if (view is TextView) {
                val color = view.currentTextColor
                if (!useDarkGlass && isLightColor(color)) {
                    view.setTextColor(lightModeInkColor)
                } else if (useDarkGlass && !isLightColor(color)) {
                    view.setTextColor(darkModeInkColor)
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    cleanListTree(view.getChildAt(i), depth + 1)
                }
            }
        }

        cleanListTree(contentView, 0)
        return contentView
    }

    private fun buildMenuGlassStyle(
        config: LiquidGlassMenuConfig,
        useDarkGlass: Boolean,
        hasBackdrop: Boolean
    ): LiquidGlassDrawableStyle {
        val alphaFactor = config.glassAlpha / 100f
        fun argb(alpha: Float, r: Int, g: Int, b: Int): Int {
            return Color.argb((alpha.coerceIn(0f, 1f) * 255f).roundToInt(), r, g, b)
        }
        val t = alphaFactor.coerceIn(0.05f, 1f)
        val (topColor, midColor, bottomColor) = if (hasBackdrop) {
            // With a real GPU-blurred backdrop, use balanced translucent frosted milk/smoked glass
            // so the blurred background + AGSL curved-rim refraction shine through while text stays crisp.
            if (useDarkGlass) {
                Triple(
                    argb((t * 0.44f + 0.48f).coerceIn(0.46f, 0.88f), 46, 50, 60),
                    argb((t * 0.38f + 0.36f).coerceIn(0.36f, 0.80f), 26, 28, 34),
                    argb((t * 0.42f + 0.42f).coerceIn(0.40f, 0.84f), 36, 40, 48)
                )
            } else {
                Triple(
                    argb((t * 0.42f + 0.50f).coerceIn(0.48f, 0.88f), 255, 255, 255),
                    argb((t * 0.36f + 0.38f).coerceIn(0.36f, 0.80f), 242, 246, 253),
                    argb((t * 0.40f + 0.44f).coerceIn(0.42f, 0.84f), 250, 252, 255)
                )
            }
        } else {
            // Clean frosted fallback (before async PixelCopy completes or when blur is off):
            // high enough opacity that sharp unblurred rows underneath never clash with menu labels.
            if (useDarkGlass) {
                Triple(
                    argb((t * 0.14f + 0.82f).coerceIn(0.80f, 0.94f), 44, 48, 56),
                    argb((t * 0.14f + 0.78f).coerceIn(0.76f, 0.92f), 28, 30, 36),
                    argb((t * 0.14f + 0.80f).coerceIn(0.78f, 0.93f), 36, 40, 48)
                )
            } else {
                Triple(
                    argb((t * 0.12f + 0.86f).coerceIn(0.84f, 0.95f), 255, 255, 255),
                    argb((t * 0.12f + 0.82f).coerceIn(0.80f, 0.93f), 244, 247, 252),
                    argb((t * 0.12f + 0.84f).coerceIn(0.82f, 0.94f), 250, 252, 255)
                )
            }
        }
        val r = config.cornerRadius.toFloat()
        return LiquidGlassDrawableStyle(
            glassEnabled = config.glassEnabled && hasBackdrop,
            isDark = useDarkGlass,
            blurRadiusDp = config.blurRadius,
            glassAlpha = config.glassAlpha,
            refractionDp = config.refraction,
            dispersion = config.dispersion,
            topLeftRadiusDp = r,
            topRightRadiusDp = r,
            bottomRightRadiusDp = r,
            bottomLeftRadiusDp = r,
            topSurfaceColor = topColor,
            midSurfaceColor = midColor,
            bottomSurfaceColor = bottomColor,
            borderWidthDp = 0.55f
        )
    }

    private fun applyRoundedOutline(view: View, cornerPx: Float) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                if (v.width > 0 && v.height > 0) {
                    outline.setRoundRect(0, 0, v.width, v.height, cornerPx)
                }
            }
        }
        view.clipToOutline = true
        // Avoid casting an elevation drop shadow inside a tightly sized PopupWindow, otherwise
        // the downward shadow gets hard-clipped into sharp rectangular bottom corners.
        view.elevation = 0f
    }

    private fun attachBitmapCleanup(card: View, bitmap: Bitmap) {
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        })
    }

    private fun collectShowingPopups(popupMenu: Any): List<ShowingPopupEntry> {
        val result = ArrayList<ShowingPopupEntry>(2)
        val seen = HashSet<Int>(4)
        val fields = candidatePopupFields(popupMenu.javaClass)
        for (field in fields) {
            val value = KavaReflector.readField(field, popupMenu) ?: continue
            if (value is PopupWindow) {
                if (value.isShowing && seen.add(System.identityHashCode(value))) {
                    result += ShowingPopupEntry(value, isListPopup = false)
                }
            } else if (value.javaClass.name.endsWith("MMListPopupWindow")) {
                for (innerField in candidatePopupFields(value.javaClass)) {
                    val inner = KavaReflector.readField(innerField, value)
                    if (inner is PopupWindow && inner.isShowing && seen.add(System.identityHashCode(inner))) {
                        result += ShowingPopupEntry(inner, isListPopup = true)
                    }
                }
            }
        }
        return result
    }

    private fun resolveBackdropSourceRoot(
        popupMenu: Any,
        popups: List<ShowingPopupEntry>
    ): View? {
        val popupRoots = popups.mapNotNull { it.popupWindow.contentView?.rootView }.toSet()
        for (field in candidateViewFields(popupMenu.javaClass)) {
            val view = KavaReflector.readField(field, popupMenu) as? View ?: continue
            val root = view.rootView
            if (root != null && root !in popupRoots && root.width > 0 && root.height > 0) {
                return root
            }
        }
        val activityDecor = WeChatApis.currentActivity()?.currentActivity()?.window?.decorView
        if (activityDecor != null && activityDecor !in popupRoots && activityDecor.width > 0 && activityDecor.height > 0) {
            return activityDecor
        }
        return null
    }

    private fun resolveBackdropSourceWindow(sourceRoot: View?): Window? {
        findActivity(sourceRoot?.context)?.window?.let { return it }
        return WeChatApis.currentActivity()?.currentActivity()?.window
    }

    private fun findActivity(ctx: Context?): Activity? {
        var cur = ctx
        var depth = 0
        while (cur is ContextWrapper && depth < 12) {
            if (cur is Activity) return cur
            cur = cur.baseContext
            depth++
        }
        return cur as? Activity
    }

    private fun candidatePopupFields(clazz: Class<*>): List<Field> {
        return popupFieldsCache[clazz] ?: run {
            val result = ArrayList<Field>()
            var current: Class<*>? = clazz
            while (current != null && current != Any::class.java) {
                result += KavaReflector.declaredFields(current).filter { field ->
                    PopupWindow::class.java.isAssignableFrom(field.type) ||
                        field.type.name.endsWith("MMListPopupWindow")
                }
                current = current.superclass
            }
            result.also { popupFieldsCache.putIfAbsent(clazz, it) }
        }
    }

    private fun candidateViewFields(clazz: Class<*>): List<Field> {
        return viewFieldsCache[clazz] ?: run {
            val result = ArrayList<Field>()
            var current: Class<*>? = clazz
            while (current != null && current != Any::class.java) {
                result += KavaReflector.declaredFields(current).filter { field ->
                    View::class.java.isAssignableFrom(field.type)
                }
                current = current.superclass
            }
            result.also { viewFieldsCache.putIfAbsent(clazz, it) }
        }
    }

    private fun locateTryShowMethod(): Method? {
        val cacheKey = methodCacheKey()
        DexMethodCache.load(methodPrefs, cacheKey, context.hostClassLoader(), CACHE_TRY_SHOW)
            ?.takeIf(::isTryShowCandidate)
            ?.let { return it }
        val method = runCatching {
            context.dexKitBridge().findMethod(
                FindMethod().apply {
                    matcher(MethodMatcher().apply {
                        usingStrings(listOf("MicroMsg.MMPopupMenu", "is swiping, PASS tryShow"))
                    })
                }
            ).mapNotNull { data ->
                runCatching { data.getMethodInstance(context.hostClassLoader()) }.getOrNull()
            }.firstOrNull(::isTryShowCandidate)
        }.getOrElse { error ->
            HLog.e("$TAG DexKit 搜索 MMPopupMenu.tryShow 异常: ${error.message}", error)
            null
        }
        if (method != null) {
            DexMethodCache.save(methodPrefs, cacheKey, CACHE_TRY_SHOW, method)
        } else {
            DexMethodCache.clear(methodPrefs, cacheKey, CACHE_TRY_SHOW)
        }
        return method
    }

    private fun isTryShowCandidate(method: Method): Boolean {
        val params = method.parameterTypes
        return params.size == 2 &&
            params[0] == Integer.TYPE &&
            params[1] == Integer.TYPE &&
            method.returnType == java.lang.Boolean.TYPE
    }

    private fun methodCacheKey(): String {
        return DexMethodCache.runtimeKey(context.hostContext(), context.hostClassLoader())
            .takeIf { it.isNotBlank() }
            ?.let { "$it|$CACHE_SCHEMA" }
            .orEmpty()
    }

    private fun isLightColor(color: Int): Boolean {
        val r = Color.red(color) / 255.0
        val g = Color.green(color) / 255.0
        val b = Color.blue(color) / 255.0
        val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return luminance >= 0.55
    }

    private fun isDarkMode(context: Context): Boolean {
        return (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private data class ShowingPopupEntry(
        val popupWindow: PopupWindow,
        val isListPopup: Boolean
    )

    private companion object {
        const val TAG = "[Hchat:LiquidGlassMenu]"
        const val METHOD_CACHE_PREFS = "Hchat_liquid_glass_menu_method_cache"
        const val CACHE_SCHEMA = "liquid_glass_menu_v1"
        const val CACHE_TRY_SHOW = "mm_popup_menu_try_show"
    }
}
