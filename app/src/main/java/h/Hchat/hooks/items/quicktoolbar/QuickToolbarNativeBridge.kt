package h.Hchat.hooks.items.quicktoolbar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.GridView
import android.widget.ImageView
import android.widget.ListAdapter
import android.widget.TextView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import h.Hchat.utils.KavaReflector
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

internal data class QuickToolbarItem(
    val key: String,
    val label: String,
    val icon: ImageBitmap?,
    val needsIconRetry: Boolean,
    val onClick: () -> Unit
)

internal data class QuickToolbarExtractResult(
    val items: List<QuickToolbarItem>,
    val hasPendingIcons: Boolean
)

/**
 * Extracts live per-conversation items (native icon, native label, and native click action)
 * directly from the current ChatFooter's AppPanel/AppGrid instances.
 */
internal object QuickToolbarNativeBridge {
    private val KEY_PATTERN = Regex("^[a-z][a-z0-9_]{1,63}$")
    private const val ICON_RENDER_RAW_PX = 96
    private const val ICON_NORMALIZED_PX = 72
    private const val ICON_ALPHA_THRESHOLD = 24
    private const val ICON_CACHE_MAX_ENTRIES = 64
    private const val FALLBACK_GRID_HEIGHT_DP = 220f
    private val initializingGrid = ThreadLocal<Boolean>()
    private val pixelScratch = IntArray(ICON_RENDER_RAW_PX * ICON_RENDER_RAW_PX)
    private val iconCache = object : LinkedHashMap<String, ImageBitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
            size > ICON_CACHE_MAX_ENTRIES
    }

    fun isSelfInitializingGrid(): Boolean = initializingGrid.get() == true

    fun extractItems(
        chatFooter: View,
        targets: QuickToolbarTargets,
        logger: (String, Throwable?) -> Unit
    ): QuickToolbarExtractResult {
        val appPanel = KavaReflector.readField(targets.chatFooterAppPanelField, chatFooter) as? ViewGroup
            ?: return QuickToolbarExtractResult(emptyList(), hasPendingIcons = false)

        var grids = findAppGrids(appPanel, targets.appGridClass)
        if (grids.isEmpty() && canSafelyInitAppGrid(appPanel)) {
            if (tryPrepareAppGrids(chatFooter, appPanel, targets, logger)) {
                grids = findAppGrids(appPanel, targets.appGridClass)
            }
        }
        if (grids.isEmpty()) {
            return QuickToolbarExtractResult(emptyList(), hasPendingIcons = false)
        }

        val items = ArrayList<QuickToolbarItem>()
        val seenKeys = HashSet<String>()
        var hasPendingIcons = false
        val appPanelRef = WeakReference(appPanel)
        val uiNight = chatFooter.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK

        for (grid in grids) {
            val adapter = grid.adapter ?: continue
            val count = runCatching { adapter.count }.getOrDefault(0)
            if (count <= 0) continue

            val gridRef = WeakReference(grid)
            for (localPos in 0 until count) {
                val itemView = runCatching { adapter.getView(localPos, null, grid) }.getOrNull()
                    ?: continue
                val label = findPrimaryLabel(itemView).orEmpty()
                val rawItem = runCatching { adapter.getItem(localPos) }.getOrNull()
                val key = resolveStableKey(rawItem, itemView.tag, label)
                if (key.isBlank() || label.isBlank()) continue
                if (!seenKeys.add(key)) continue

                val iconView = findPrimaryIconView(itemView)
                val drawable = iconView?.drawable
                val icon = drawable?.let { d ->
                    val cacheKey = buildIconCacheKey(key, uiNight, d)
                    iconCache[cacheKey] ?: renderDrawableToBitmap(d, chatFooter.context)?.also { bmp ->
                        iconCache[cacheKey] = bmp
                    }
                }
                if (icon == null) {
                    hasPendingIcons = true
                }

                val capturedItemView = WeakReference(itemView)
                val onClick: () -> Unit = {
                    invokeNativeItemClick(
                        grid = gridRef.get(),
                        appPanel = appPanelRef.get(),
                        localPos = localPos,
                        cachedItemView = capturedItemView.get(),
                        label = label,
                        logger = logger
                    )
                }
                items.add(
                    QuickToolbarItem(
                        key = key,
                        label = label,
                        icon = icon,
                        needsIconRetry = icon == null,
                        onClick = onClick
                    )
                )
            }
        }
        return QuickToolbarExtractResult(items = items, hasPendingIcons = hasPendingIcons)
    }

    private fun buildIconCacheKey(itemKey: String, uiNight: Int, drawable: Drawable): String {
        val stateHash = drawable.constantState?.hashCode() ?: System.identityHashCode(drawable)
        return "$itemKey|$uiNight|${drawable.javaClass.simpleName}|${drawable.intrinsicWidth}x${drawable.intrinsicHeight}|$stateHash"
    }

    private fun invokeNativeItemClick(
        grid: GridView?,
        appPanel: ViewGroup?,
        localPos: Int,
        cachedItemView: View?,
        label: String,
        logger: (String, Throwable?) -> Unit
    ) {
        if (grid == null || appPanel == null) return
        val listener = findItemClickListener(grid) ?: run {
            logger("未找到 AppGrid 点击监听器: $label", null)
            return
        }
        val adapter: ListAdapter? = grid.adapter
        val itemView = cachedItemView ?: adapter?.let {
            runCatching { it.getView(localPos, null, grid) }.getOrNull()
        } ?: View(grid.context)
        val itemId = runCatching { adapter?.getItemId(localPos) ?: localPos.toLong() }
            .getOrDefault(localPos.toLong())
        runCatching {
            listener.onItemClick(grid, itemView, localPos, itemId)
        }.onFailure {
            logger("触发微信原生加号功能失败: $label", it)
        }
    }

    private fun findItemClickListener(grid: GridView): AdapterView.OnItemClickListener? {
        grid.onItemClickListener?.let { return it }
        var current: Class<*>? = grid.javaClass
        while (current != null && current != GridView::class.java && current != Any::class.java) {
            for (field in KavaReflector.declaredFields(current)) {
                if (KavaReflector.isStatic(field)) continue
                if (AdapterView.OnItemClickListener::class.java.isAssignableFrom(field.type)) {
                    val value = KavaReflector.readField(field, grid) as? AdapterView.OnItemClickListener
                    if (value != null) return value
                }
            }
            current = current.superclass
        }
        return null
    }

    private fun canSafelyInitAppGrid(appPanel: ViewGroup): Boolean {
        // AppPanel.init() inflates MMFlipper and MMDotView synchronously; ensure both exist.
        return appPanel.childCount > 0 && hasNonNullViewFieldByName(appPanel, "MMFlipper") &&
            hasNonNullViewFieldByName(appPanel, "MMDotView")
    }

    private fun hasNonNullViewFieldByName(owner: Any, simpleName: String): Boolean {
        var current: Class<*>? = owner.javaClass
        while (current != null && current != ViewGroup::class.java && current != Any::class.java) {
            for (field in KavaReflector.declaredFields(current)) {
                if (KavaReflector.isStatic(field)) continue
                if (field.type.simpleName == simpleName && View::class.java.isAssignableFrom(field.type)) {
                    if (KavaReflector.readField(field, owner) != null) return true
                }
            }
            current = current.superclass
        }
        return false
    }

    private fun tryPrepareAppGrids(
        chatFooter: View,
        appPanel: ViewGroup,
        targets: QuickToolbarTargets,
        logger: (String, Throwable?) -> Unit
    ): Boolean {
        val initGridMethod = targets.appPanelInitAppGridMethod ?: return false
        val widthField = targets.appPanelGridWidthField ?: return false
        val heightField = targets.appPanelGridHeightField ?: return false
        val isMeasuredField = targets.appPanelIsMeasuredField ?: return false

        val oldWidth = (KavaReflector.readField(widthField, appPanel) as? Number)?.toInt() ?: 0
        val oldHeight = (KavaReflector.readField(heightField, appPanel) as? Number)?.toInt() ?: 0
        val oldMeasured = (KavaReflector.readField(isMeasuredField, appPanel) as? Boolean) ?: false

        val metrics = chatFooter.resources.displayMetrics
        val targetWidth = maxOf(chatFooter.width, metrics.widthPixels)
        val targetHeight = (FALLBACK_GRID_HEIGHT_DP * metrics.density).toInt().coerceAtLeast(1)

        if (targetWidth <= 0 || targetHeight <= 0) return false
        return try {
            initializingGrid.set(true)
            if (oldWidth <= 0) KavaReflector.writeField(widthField, appPanel, targetWidth)
            if (oldHeight <= 0) KavaReflector.writeField(heightField, appPanel, targetHeight)
            KavaReflector.invokeOrThrow(initGridMethod, null, appPanel)
            // Keep isMeasured as originally observed so WeChat still re-measures when "+" opens.
            if (!oldMeasured) {
                KavaReflector.writeField(isMeasuredField, appPanel, false)
            }
            true
        } catch (error: Throwable) {
            logger("预加载 AppPanel 网格失败", error)
            false
        } finally {
            initializingGrid.remove()
        }
    }

    private fun findAppGrids(appPanel: ViewGroup, appGridClass: Class<*>): List<GridView> {
        val result = ArrayList<GridView>()
        val seen = HashSet<Int>()

        fun collectFromView(view: View) {
            if (appGridClass.isInstance(view) && view is GridView) {
                if (seen.add(System.identityHashCode(view))) {
                    result.add(view)
                }
                return
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    collectFromView(view.getChildAt(index))
                }
            }
        }
        collectFromView(appPanel)
        if (result.isNotEmpty()) return result

        // Fallback: inspect List fields on AppPanel holding AppGrid instances.
        var current: Class<*>? = appPanel.javaClass
        while (current != null && current != ViewGroup::class.java && current != Any::class.java) {
            for (field in KavaReflector.declaredFields(current)) {
                if (KavaReflector.isStatic(field)) continue
                if (!List::class.java.isAssignableFrom(field.type)) continue
                val list = KavaReflector.readField(field, appPanel) as? List<*> ?: continue
                for (entry in list) {
                    if (entry != null && appGridClass.isInstance(entry) && entry is GridView) {
                        if (seen.add(System.identityHashCode(entry))) {
                            result.add(entry)
                        }
                    }
                }
                if (result.isNotEmpty()) return result
            }
            current = current.superclass
        }
        return result
    }

    private fun findPrimaryIconView(root: View): ImageView? {
        var fallback: ImageView? = null
        fun walk(view: View): ImageView? {
            if (view is ImageView && view.visibility == View.VISIBLE) {
                if (view.drawable != null) return view
                if (fallback == null) fallback = view
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }
        return walk(root) ?: fallback
    }

    private fun findPrimaryLabel(root: View): String? {
        var fallback: String? = null
        fun walk(view: View): String? {
            if (view is TextView && view.visibility == View.VISIBLE) {
                val text = view.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    if (!isBadgeText(text)) return text
                    if (fallback == null) fallback = text
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }
        return walk(root) ?: fallback
    }

    private fun isBadgeText(text: String): Boolean {
        return text.equals("NEW", ignoreCase = true) ||
            text == "新" ||
            text.all { it.isDigit() || it == '+' }
    }

    private fun resolveStableKey(rawItem: Any?, holderTag: Any?, label: String): String {
        if (rawItem != null) {
            val appId = (KavaReflector.readField(rawItem, "field_appId") as? String)?.trim()
            if (!appId.isNullOrEmpty()) return "app:$appId"
        }
        if (holderTag != null && holderTag !is View) {
            var current: Class<*>? = holderTag.javaClass
            while (current != null && current != Any::class.java) {
                val candidates = KavaReflector.declaredFields(current)
                    .filter { !KavaReflector.isStatic(it) && it.type == String::class.java }
                    .mapNotNull { field ->
                        (KavaReflector.readField(field, holderTag) as? String)?.trim()
                    }
                    .filter { KEY_PATTERN.matches(it) }
                if (candidates.isNotEmpty()) {
                    return "builtin:${candidates.last()}"
                }
                current = current.superclass
            }
        }
        return if (label.isNotBlank()) "label:$label" else ""
    }

    private fun renderDrawableToBitmap(drawable: Drawable, context: Context): ImageBitmap? {
        return runCatching {
            val copy = drawable.constantState?.newDrawable(context.resources)?.mutate()
                ?: drawable.mutate()
            val rawMax = ICON_RENDER_RAW_PX
            val iw = copy.intrinsicWidth
            val ih = copy.intrinsicHeight
            val rawW: Int
            val rawH: Int
            if (iw > 0 && ih > 0) {
                val maxSide = maxOf(iw, ih).toFloat()
                rawW = ((iw / maxSide) * rawMax).roundToInt().coerceIn(1, rawMax)
                rawH = ((ih / maxSide) * rawMax).roundToInt().coerceIn(1, rawMax)
            } else {
                rawW = rawMax
                rawH = rawMax
            }

            val rawBitmap = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
            val rawCanvas = Canvas(rawBitmap)
            copy.setBounds(0, 0, rawW, rawH)
            copy.draw(rawCanvas)

            // WeChat mixes padded panel_icon_* drawables with full-bleed icons_filled_* vectors.
            // Trimming transparent borders and normalizing into a uniform square keeps every
            // toolbar icon optically the same size across all pages and conversation types.
            val pixels = if (rawW * rawH <= pixelScratch.size) pixelScratch else IntArray(rawW * rawH)
            rawBitmap.getPixels(pixels, 0, rawW, 0, 0, rawW, rawH)
            var minX = rawW
            var minY = rawH
            var maxX = -1
            var maxY = -1
            for (y in 0 until rawH) {
                val rowOffset = y * rawW
                for (x in 0 until rawW) {
                    val alpha = (pixels[rowOffset + x] ushr 24) and 0xFF
                    if (alpha >= ICON_ALPHA_THRESHOLD) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < minX || maxY < minY) {
                rawBitmap.recycle()
                return@runCatching null
            }

            val cropW = maxX - minX + 1
            val cropH = maxY - minY + 1
            var alphaSum = 0L
            for (y in minY..maxY) {
                val rowOffset = y * rawW
                for (x in minX..maxX) {
                    alphaSum += (pixels[rowOffset + x] ushr 24) and 0xFF
                }
            }
            val fillRatio = alphaSum.toDouble() / (cropW.toDouble() * cropH.toDouble() * 255.0)
            val maxCrop = maxOf(cropW, cropH).toFloat()
            val minCrop = minOf(cropW, cropH).toFloat()
            val aspect = minCrop / maxCrop

            val outSize = ICON_NORMALIZED_PX
            val baseTarget = outSize * 0.84f
            // Gently scale down heavy solid/filled square glyphs (e.g. group_tools, filled tiles)
            // and gently boost slim tall/wide icons (e.g. red_packet, location) for optical parity.
            val heavyFactor = if (fillRatio > 0.42 && aspect > 0.78f) {
                (1.0 - (fillRatio - 0.42) * 0.36).coerceIn(0.84, 1.0).toFloat()
            } else {
                1f
            }
            val slimBoost = if (aspect < 0.78f) {
                (1f + (0.78f - aspect) * 0.28f).coerceAtMost(1.06f)
            } else {
                1f
            }
            val targetMax = (baseTarget * heavyFactor * slimBoost)
                .coerceIn(outSize * 0.68f, outSize * 0.92f)
            val scale = targetMax / maxCrop
            val dstW = (cropW * scale).coerceAtLeast(1f)
            val dstH = (cropH * scale).coerceAtLeast(1f)
            val dstLeft = (outSize - dstW) / 2f
            val dstTop = (outSize - dstH) / 2f

            val outBitmap = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
            val outCanvas = Canvas(outBitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            outCanvas.drawBitmap(
                rawBitmap,
                Rect(minX, minY, maxX + 1, maxY + 1),
                RectF(dstLeft, dstTop, dstLeft + dstW, dstTop + dstH),
                paint
            )
            rawBitmap.recycle()
            outBitmap.asImageBitmap()
        }.getOrNull()
    }
}
