package h.Hchat.ui.miuix.liquid

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Coordinates the optional standalone floating chat top bar, floating chat footer, and
 * quick toolbar for a given `ChatFooter` so all three share `ChattingContent` backdrop
 * metadata and reconcile one unified `paddingBottom` on the chat list.
 *
 * Padding is derived strictly from layout-space heights (`footerCoverPx`, `toolbarStackPx`)
 * rather than window positions so WeChat's bounce/pull-down animations never cause jitter.
 * `paddingTop` is intentionally never modified because WeChat's `MMChattingListView` atTop
 * callback hardcodes `firstChild.getTop() == 0` for pull-down history loading.
 */
internal object ChatFooterChromeCoordinator {
    private const val BOTTOM_BREATHING_GAP_DP = 10f
    private const val MAX_BOTTOM_EXTRA_DP = 220f
    private const val REVEAL_EXTRA_SLOP_DP = 24f

    internal class FooterMetrics(
        val floatingActive: Boolean,
        val topAnchorInWindow: Int?,
        val backdropSourceView: View?,
        val scrollTrackView: View?
    )

    private class Entry {
        var topBarActive: Boolean = false
        var topBarCoverPx: Int = 0
        var topBarListRef: WeakReference<View>? = null

        var floatingActive: Boolean = false
        var footerTopInWindow: Int? = null
        var footerCoverPx: Int = 0
        var backdropSourceRef: WeakReference<View>? = null
        var footerListRef: WeakReference<View>? = null

        var toolbarActive: Boolean = false
        var toolbarStackPx: Int = 0
        var toolbarListRef: WeakReference<View>? = null
    }

    private class ListPaddingRecord(
        val basePaddingBottom: Int,
        var lastAppliedBottomExtra: Int,
        var pendingScrollListener: View.OnLayoutChangeListener? = null
    )

    private val entries = WeakHashMap<View, Entry>()
    private val listPaddings = WeakHashMap<View, ListPaddingRecord>()
    private val savedBottomOverlayMargins = WeakHashMap<View, Int>()

    fun footerMetrics(chatFooter: View): FooterMetrics? {
        val entry = entries[chatFooter] ?: return null
        if (!entry.floatingActive) return null
        return FooterMetrics(
            floatingActive = true,
            topAnchorInWindow = entry.footerTopInWindow,
            backdropSourceView = entry.backdropSourceRef?.get(),
            scrollTrackView = entry.footerListRef?.get()
        )
    }

    fun isFloatingFooterActive(chatFooter: View): Boolean =
        entries[chatFooter]?.floatingActive == true

    fun floatingFooterTopAnchor(chatFooter: View): Int? {
        val entry = entries[chatFooter] ?: return null
        return if (entry.floatingActive) entry.footerTopInWindow else null
    }

    fun updateTopBar(
        chatFooter: View,
        active: Boolean,
        topCoverPx: Int,
        scrollList: View?
    ) {
        val entry = entries.getOrPut(chatFooter) { Entry() }
        val prevList = entry.topBarListRef?.get()
        entry.topBarActive = active
        entry.topBarCoverPx = if (active) topCoverPx.coerceAtLeast(0) else 0
        entry.topBarListRef = if (active) scrollList?.let(::WeakReference) else null
        reconcile(entry, prevList)
    }

    fun clearTopBar(chatFooter: View) {
        val entry = entries[chatFooter] ?: return
        val prevList = entry.topBarListRef?.get()
        entry.topBarActive = false
        entry.topBarCoverPx = 0
        entry.topBarListRef = null
        reconcile(entry, prevList)
        pruneIfIdle(chatFooter, entry)
    }

    fun updateFooter(
        chatFooter: View,
        active: Boolean,
        topAnchorInWindow: Int?,
        footerCoverPx: Int,
        backdropSourceView: View?,
        scrollList: View?
    ) {
        val entry = entries.getOrPut(chatFooter) { Entry() }
        val prevList = entry.footerListRef?.get()
        entry.floatingActive = active
        entry.footerTopInWindow = if (active) topAnchorInWindow else null
        entry.footerCoverPx = if (active) footerCoverPx.coerceAtLeast(0) else 0
        entry.backdropSourceRef = if (active) backdropSourceView?.let(::WeakReference) else null
        entry.footerListRef = if (active) scrollList?.let(::WeakReference) else null
        reconcile(entry, prevList)
    }

    fun clearFooter(chatFooter: View) {
        val entry = entries[chatFooter] ?: return
        val prevList = entry.footerListRef?.get()
        entry.floatingActive = false
        entry.footerTopInWindow = null
        entry.footerCoverPx = 0
        entry.backdropSourceRef = null
        entry.footerListRef = null
        reconcile(entry, prevList)
        pruneIfIdle(chatFooter, entry)
    }

    fun updateToolbar(
        chatFooter: View,
        active: Boolean,
        scrollList: View?,
        toolbarStackPx: Int
    ) {
        val entry = entries.getOrPut(chatFooter) { Entry() }
        val prevList = entry.toolbarListRef?.get()
        entry.toolbarActive = active
        entry.toolbarListRef = if (active) scrollList?.let(::WeakReference) else null
        entry.toolbarStackPx = if (active) toolbarStackPx.coerceAtLeast(0) else 0
        reconcile(entry, prevList)
    }

    fun clearToolbar(chatFooter: View) {
        val entry = entries[chatFooter] ?: return
        val prevList = entry.toolbarListRef?.get()
        entry.toolbarActive = false
        entry.toolbarListRef = null
        entry.toolbarStackPx = 0
        reconcile(entry, prevList)
        pruneIfIdle(chatFooter, entry)
    }

    private fun reconcile(entry: Entry, previousList: View?) {
        val targetList = (if (entry.floatingActive) entry.footerListRef?.get() else null)
            ?: (if (entry.toolbarActive) entry.toolbarListRef?.get() else null)
            ?: (if (entry.topBarActive) entry.topBarListRef?.get() else null)
            ?: previousList

        if (previousList != null && previousList !== targetList) {
            restoreListPadding(previousList)
        }
        val list = targetList ?: return
        if (!list.isAttachedToWindow || list.windowVisibility != View.VISIBLE) return

        val density = list.resources.displayMetrics.density
        val maxBottomPadding = (MAX_BOTTOM_EXTRA_DP * density).roundToInt().let { dpCap ->
            if (list.height > 0) minOf(list.height / 3, dpCap) else dpCap
        }

        val desiredBottomExtra = if (entry.floatingActive || entry.toolbarActive) {
            val bottomGapPx = (BOTTOM_BREATHING_GAP_DP * density).roundToInt()
            val footerPx = if (entry.floatingActive) entry.footerCoverPx else 0
            val toolbarPx = if (entry.toolbarActive) entry.toolbarStackPx else 0
            val raw = footerPx + toolbarPx
            if (raw > 0) (raw + bottomGapPx).coerceIn(0, maxBottomPadding) else 0
        } else {
            0
        }

        if (desiredBottomExtra <= 0 &&
            !entry.topBarActive && !entry.floatingActive && !entry.toolbarActive
        ) {
            restoreListPadding(list)
            return
        }

        if (desiredBottomExtra > 0) {
            (list as? ViewGroup)?.let { group ->
                if (group.clipToPadding) group.clipToPadding = false
            }
            (list.parent as? ViewGroup)?.let { parent ->
                if (parent.clipToPadding) parent.clipToPadding = false
            }
        }

        val record = listPaddings.getOrPut(list) {
            ListPaddingRecord(
                basePaddingBottom = list.paddingBottom,
                lastAppliedBottomExtra = 0
            )
        }

        val desiredBottom = record.basePaddingBottom + desiredBottomExtra
        val hysteresisPx = (2f * density).roundToInt()
        val currentBottom = list.paddingBottom
        val bottomChanged = currentBottom != desiredBottom && (
            record.lastAppliedBottomExtra == 0 ||
                desiredBottomExtra == 0 ||
                abs(desiredBottom - currentBottom) > hysteresisPx
            )

        if (bottomChanged) {
            val bottomDelta = desiredBottom - currentBottom
            val wasAtBottom = bottomDelta > 0 && !list.isPressed && list.isShown && (
                !list.canScrollVertically(1) ||
                    (record.pendingScrollListener != null && isListNearBottom(list, currentBottom))
                )
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, desiredBottom)
            record.lastAppliedBottomExtra = desiredBottomExtra
            if (wasAtBottom) {
                schedulePostLayoutReveal(list, record, desiredBottom, bottomDelta)
            }
        }

        val chattingContent = (entry.backdropSourceRef?.get() as? ViewGroup)
            ?: findChattingContent(list)
        if (chattingContent != null) {
            syncBottomAnchoredOverlays(chattingContent, list, desiredBottomExtra)
        }
    }

    private fun isListNearBottom(list: View, currentPaddingBottom: Int): Boolean {
        if (!list.canScrollVertically(1)) return true
        val group = list as? ViewGroup ?: return false
        if (group.childCount == 0) return false
        val lastChild = group.getChildAt(group.childCount - 1) ?: return false
        val contentBottomLimit = list.height - currentPaddingBottom
        val tolerancePx = (16f * list.resources.displayMetrics.density).roundToInt()
        return lastChild.bottom <= contentBottomLimit + tolerancePx
    }

    private fun schedulePostLayoutReveal(
        list: View,
        record: ListPaddingRecord,
        targetPaddingBottom: Int,
        fallbackDelta: Int
    ) {
        record.pendingScrollListener?.let(list::removeOnLayoutChangeListener)
        val performReveal = {
            if (list.isAttachedToWindow &&
                list.windowVisibility == View.VISIBLE &&
                list.isShown &&
                !list.isPressed
            ) {
                val density = list.resources.displayMetrics.density
                val maxReveal = (fallbackDelta + (REVEAL_EXTRA_SLOP_DP * density).roundToInt())
                    .coerceAtLeast(0)
                val group = list as? ViewGroup
                val overflow = if (group != null && group.childCount > 0) {
                    val lastChild = group.getChildAt(group.childCount - 1)
                    val targetLimit = list.height - targetPaddingBottom
                    (lastChild.bottom - targetLimit).coerceIn(0, maxReveal)
                } else {
                    fallbackDelta.coerceIn(0, maxReveal)
                }
                if (overflow > 0) {
                    if (list is AbsListView) {
                        list.smoothScrollBy(overflow, 0)
                    } else {
                        list.scrollBy(0, overflow)
                    }
                }
            }
        }
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int
            ) {
                v.removeOnLayoutChangeListener(this)
                if (record.pendingScrollListener === this) {
                    record.pendingScrollListener = null
                }
                v.post { performReveal() }
            }
        }
        record.pendingScrollListener = listener
        list.addOnLayoutChangeListener(listener)
        list.postOnAnimation {
            if (record.pendingScrollListener === listener) {
                list.removeOnLayoutChangeListener(listener)
                record.pendingScrollListener = null
                performReveal()
            }
        }
    }

    private fun restoreListPadding(list: View) {
        findChattingContent(list)?.let(::restoreBottomAnchoredOverlays)
        val record = listPaddings.remove(list) ?: return
        record.pendingScrollListener?.let(list::removeOnLayoutChangeListener)
        record.pendingScrollListener = null
        if (record.lastAppliedBottomExtra != 0) {
            list.setPadding(
                list.paddingLeft,
                list.paddingTop,
                list.paddingRight,
                record.basePaddingBottom
            )
        }
    }

    private fun findChattingContent(view: View): ViewGroup? {
        var cur: Any? = view.parent
        var depth = 0
        while (cur is ViewGroup && depth < 12) {
            if (cur.javaClass.name.endsWith("ChattingContent")) {
                return cur
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun syncBottomAnchoredOverlays(
        chattingContent: ViewGroup,
        scrollList: View,
        desiredBottomExtraPx: Int
    ) {
        for (i in 0 until chattingContent.childCount) {
            val child = chattingContent.getChildAt(i)
            if (!isBottomAnchoredFloatingPill(child, scrollList)) continue
            val flp = child.layoutParams as? FrameLayout.LayoutParams ?: continue
            if (desiredBottomExtraPx <= 0) {
                val saved = savedBottomOverlayMargins.remove(child)
                if (saved != null && flp.bottomMargin != saved) {
                    flp.bottomMargin = saved
                    child.layoutParams = flp
                }
                continue
            }
            val saved = savedBottomOverlayMargins.getOrPut(child) { flp.bottomMargin }
            val targetBottom = saved + desiredBottomExtraPx
            if (flp.bottomMargin != targetBottom) {
                flp.bottomMargin = targetBottom
                child.layoutParams = flp
            }
        }
    }

    private fun restoreBottomAnchoredOverlays(chattingContent: ViewGroup) {
        for (i in 0 until chattingContent.childCount) {
            val child = chattingContent.getChildAt(i)
            val saved = savedBottomOverlayMargins.remove(child) ?: continue
            val flp = child.layoutParams as? FrameLayout.LayoutParams ?: continue
            if (flp.bottomMargin != saved) {
                flp.bottomMargin = saved
                child.layoutParams = flp
            }
        }
    }

    private fun isBottomAnchoredFloatingPill(child: View, scrollList: View): Boolean {
        if (child !is ViewGroup) return false
        if ((child.tag as? String)?.startsWith("Hchat_") == true) return false
        if (child === scrollList || isAncestorOf(child, scrollList)) return false
        val flp = child.layoutParams as? FrameLayout.LayoutParams ?: return false
        if (flp.width == ViewGroup.LayoutParams.MATCH_PARENT ||
            flp.height == ViewGroup.LayoutParams.MATCH_PARENT
        ) {
            return false
        }
        val vGravity = flp.gravity and Gravity.VERTICAL_GRAVITY_MASK
        return vGravity == Gravity.BOTTOM
    }

    private fun isAncestorOf(ancestor: View, target: View): Boolean {
        var cur: Any? = target.parent
        while (cur is View) {
            if (cur === ancestor) return true
            cur = cur.parent
        }
        return false
    }

    private fun pruneIfIdle(chatFooter: View, entry: Entry) {
        if (!entry.topBarActive && !entry.floatingActive && !entry.toolbarActive) {
            entries.remove(chatFooter)
        }
    }
}
