package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.material3.ListItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.tencent.mm.pluginsdk.ui.chat.ChatFooter
import com.tencent.mm.ui.chatting.ChattingUI
import com.Johnny.wcx.loader.compat.XC_MethodHook
import com.Johnny.wcx.loader.compat.XposedBridge
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.ILateAttach
import com.Johnny.wcx.features.items.chat.FloatingChatFooter.bottomGapDp
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.getTopMostActivity
import com.Johnny.wcx.utils.android.constructor
import kotlin.math.roundToInt

@Feature(
    name = "悬浮输入框",
    categories = ["聊天"],
    description = "将聊天输入框改为悬浮卡片形式, 带有圆角、阴影和侧边距"
)
object FloatingChatFooter : ClickableFeature(), IResolveDex, ILateAttach {

    private const val TAG = "FloatingChatFooter"

    private const val DEFAULT_CORNER_RADIUS = 24
    private const val DEFAULT_SIDE_MARGIN = 12
    private const val DEFAULT_BOTTOM_GAP = 4
    private const val DEFAULT_ELEVATION = 4

    private const val MIN_CORNER_RADIUS = 0
    private const val MAX_CORNER_RADIUS = 32
    private const val MIN_SIDE_MARGIN = 0
    private const val MAX_SIDE_MARGIN = 32
    private const val MIN_BOTTOM_GAP = 0
    private const val MAX_BOTTOM_GAP = 24
    private const val MIN_ELEVATION = 0
    private const val MAX_ELEVATION = 16

    // ── 外观样式 ────────────────────────────────────────────────────────────
    // 0 = 跟随微信（默认，不动背景）；1 = Telegram 浅色（半透明白胶囊 + 细描边）；
    // 2 = Telegram 深色；3 = 液态玻璃（跟随深浅色，高透明白 + 白描边，效果接近悬浮标题栏）。
    private const val STYLE_FOLLOW_SYSTEM = 0
    private const val STYLE_TG_LIGHT = 1
    private const val STYLE_TG_DARK = 2
    private const val STYLE_GLASS = 3

    private val STYLE_NAMES = arrayOf(
        "跟随微信",
        "Telegram 浅色",
        "Telegram 深色",
        "液态玻璃（跟随深浅色）"
    )

    private var styleIndex by prefOption("floating_chat_footer_style", STYLE_FOLLOW_SYSTEM)

    private var cornerRadiusDp by prefOption("floating_chat_footer_corner_radius", DEFAULT_CORNER_RADIUS)
    private var sideMarginDp by prefOption("floating_chat_footer_side_margin", DEFAULT_SIDE_MARGIN)
    private var bottomGapDp by prefOption("floating_chat_footer_bottom_gap", DEFAULT_BOTTOM_GAP)
    private var elevationDp by prefOption("floating_chat_footer_elevation", DEFAULT_ELEVATION)

    /**
     * Locates ChatFooter.refreshBottomHeight() by the unique log string WeChat emits at the
     * start of the method. The intentional typo "keyborPx" is WeChat's own, copied faithfully.
     */
    private val methodRefreshBottomHeight by dexMethod {
        searchPackages("com.tencent.mm.pluginsdk.ui.chat")
        matcher {
            usingEqStrings("MicroMsg.ChatFooter", "[refreshBottomHeight] keyborPx:%d")
        }
    }

    /** 自检回执：开着但没生效时的原因（null = 没问题或还没进过聊天页）。 */
    @Volatile
    private var healthIssue: String? = null

    override fun runtimeIssue(): String? = if (isEnabled) healthIssue else null

    override fun onEnable() {
        healthIssue = null
        val reflekt = ChatFooter::class.reflekt()

        // Outline + elevation can be set immediately after construction (no LayoutParams needed).
        //
        // 不能用 ChatFooter::class.constructor：reflekt 默认按「无参构造器」匹配，而 ChatFooter
        // 只有 (Context, AttributeSet) / (Context, AttributeSet, int)，会抛
        // "No constructor matching conditions" —— onEnable 直接失败，整个悬浮输入框就不生效。
        // 这里直接遍历所有构造器逐个挂（和聊天工具栏那次踩的是同一个坑）。
        runCatching {
            ChatFooter::class.java.declaredConstructors.forEach { ctor ->
                runCatching {
                    XposedBridge.hookMethod(
                        ctor,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                                (param.thisObject as? ChatFooter)?.let {
                                    applyDrawingStyle(it)
                                    watchBottomGap(it)
                                }
                            }
                        },
                    )
                }
            }
        }.onFailure {
            com.Johnny.wcx.utils.WeLogger.w(TAG, "挂 ChatFooter 构造器失败", it)
            healthIssue = "挂 ChatFooter 构造器失败：${it.message}"
        }

        // Side margins must wait until onAttachedToWindow: LayoutParams is set by the parent
        // ViewGroup (ChattingScrollLayout) when it calls addView(), which happens after the
        // constructor returns. It is guaranteed to be non-null by the time the view attaches.
        runCatching {
            reflekt.firstMethod { name = "onAttachedToWindow" }.hookAfter {
                applySideMargins(thisObject as ChatFooter)
            }
        }.onFailure { com.Johnny.wcx.utils.WeLogger.w(TAG, "挂 onAttachedToWindow 失败", it) }

        // Shift the footer upward after WeChat writes its negative bottomMargin so the
        // rounded bottom corners clear the keyboard edge
        runCatching {
            methodRefreshBottomHeight.hookAfter {
                applyBottomGap(thisObject as ChatFooter)
            }
        }.onFailure { com.Johnny.wcx.utils.WeLogger.w(TAG, "挂 refreshBottomHeight 失败", it) }

        // Notification jump (and other non-standard entry paths) can bypass the normal
        // ChatFooter creation lifecycle. Re-check on every ChattingUI.onResume and re-apply
        // the floating style if the footer exists but hasn't been styled yet.
        runCatching {
        ChattingUI::class.reflekt().firstMethod { name = "onResume" }.hookAfter {
            val activity = thisObject as? ChattingUI ?: return@hookAfter
            val footer = findChatFooter(activity) ?: return@hookAfter
            applyDrawingStyle(footer)
            applySideMargins(footer)
            watchBottomGap(footer)
        }
        }.onFailure { com.Johnny.wcx.utils.WeLogger.w(TAG, "挂 ChattingUI.onResume 失败", it) }

        // footer 销毁时摘掉逐帧监听，否则会话关掉后监听仍挂在游离 observer 上空转
        runCatching {
            ChatFooter::class.reflekt().firstMethod { name = "onDetachedFromWindow" }.hookAfter {
                (thisObject as? ChatFooter)?.let { unwatchBottomGap(it) }
            }
        }.onFailure { com.Johnny.wcx.utils.WeLogger.w(TAG, "挂 onDetachedFromWindow 失败", it) }

        WeLogger.i(
            TAG,
            "悬浮输入框 hooks 已挂载：ctor=${ChatFooter::class.java.declaredConstructors.size} " +
                "style=$styleIndex corner=${cornerRadiusDp}dp side=${sideMarginDp}dp gap=${bottomGapDp}dp"
        )
    }

    /**
     * 装载完成后的补挂（见 [ILateAttach]）：v349 起装载在后台线程进行，冷启动时
     * ChatFooter 可能先于我们的 hook 建好 —— 构造器 / attach / refreshBottomHeight
     * 三个 hook 全部错过，悬浮样式就一直不生效。这里对当前已存在的 ChatFooter
     * 补一次完整应用（不在聊天页时 findChatFooter 返回 null，无害）。
     */
    override fun onLoaderReady() {
        if (!isActive) return
        runCatching {
            val activity = getTopMostActivity() ?: return@runCatching
            // 只在聊天页做遍历：首页等其他页面的视图树不扫（避免无谓的主线程开销）。
            if (!activity.javaClass.name.contains("Chatting")) return@runCatching
            val footer = findChatFooter(activity) ?: return@runCatching
            applyDrawingStyle(footer)
            applySideMargins(footer)
            watchBottomGap(footer)
            WeLogger.i(TAG, "late attach: applied floating style to existing footer (${activity.javaClass.simpleName})")
        }.onFailure { WeLogger.w(TAG, "onLoaderReady failed", it) }
    }

    /** Sets the outline provider, corner clipping, and elevation — all drawing properties
     *  that don't require LayoutParams. Safe to call from the constructor hook. */
    private fun applyDrawingStyle(footer: ChatFooter) {
        val density = footer.resources.displayMetrics.density
        footer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                // Use the view's full measured height as the outline bounds.
                //
                // When AppPanel is closed ChatFooterBottom is GONE so view.height equals
                // just the input row (~56dp). When AppPanel is open ChatFooterBottom
                // becomes VISIBLE and contributes its height, so view.height expands to
                // include it. In both cases view.height is the correct clip boundary.
                //
                // 注意：height / width 为 0（刚 attach、还没测量）时不能把 0 喂给
                // setRoundRect —— 之前 coerceIn(1, height) 在 height==0 时会构造出
                // coerceIn(1, 0) 直接抛 IllegalArgumentException 把微信带走。
                // 这里统一兜底画 1px，并对整个回调 runCatching。
                runCatching {
                    val r = view.resources.displayMetrics.density * cornerRadiusDp
                    val w = view.width.coerceAtLeast(1)
                    val h = view.height
                    if (h <= 0) outline.setRoundRect(0, 0, w, 1, r)
                    else outline.setRoundRect(0, 0, w, h, r)
                }.onFailure { outline.setRoundRect(0, 0, 1, 1, 0f) }
            }
        }
        footer.clipToOutline = true
        footer.elevation = elevationDp * density
        applyBackgroundStyle(footer)
        WeLogger.d(TAG, "applied drawing style: corner=${cornerRadiusDp}dp elev=${elevationDp}dp")
    }

    /** Applies left/right margins so the footer appears as a floating card inset from the
     *  screen edges. Called from onAttachedToWindow where LayoutParams is guaranteed non-null. */
    private fun applySideMargins(footer: ChatFooter) {
        val lp = footer.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val sideMarginPx = (sideMarginDp * footer.resources.displayMetrics.density).toInt()
        lp.leftMargin = sideMarginPx
        lp.rightMargin = sideMarginPx
        footer.requestLayout()
        WeLogger.d(TAG, "applied side margins: side=${sideMarginDp}dp")
    }

    /**
     * 微信在键盘弹出/面板切换时会重建 footer 的 LayoutParams，之前只在 onAttachedToWindow
     * 设置一次的左右边距会被清掉，看起来就「不是悬浮卡片」了。每帧比对一次，丢了就补回。
     */
    private fun ensureSideMargins(footer: ChatFooter) {
        runCatching {
            val lp = footer.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            val sideMarginPx = (sideMarginDp * footer.resources.displayMetrics.density).toInt()
            if (lp.leftMargin == sideMarginPx && lp.rightMargin == sideMarginPx) return
            applySideMargins(footer)
        }
    }

    /** 圆角裁剪/描边属性同样可能被宿主重置，丢失时重新应用。 */
    private fun ensureDrawingStyle(footer: ChatFooter) {
        runCatching {
            if (!footer.clipToOutline) applyDrawingStyle(footer)
            ensureBackgroundStyle(footer)
        }
    }

    /** footer → 上一次应用的 (样式*1000+圆角)，避免每帧都新建 GradientDrawable。 */
    private val appliedStyle = java.util.WeakHashMap<ChatFooter, Int>()

    /** footer → 我们最后写给 footer.background 的 drawable（宿主重置背景时据此重新套用）。 */
    private val appliedBackground =
        java.util.WeakHashMap<ChatFooter, android.graphics.drawable.Drawable?>()

    private fun styleKey(): Int = styleIndex * 1000 + cornerRadiusDp

    private fun ensureBackgroundStyle(footer: ChatFooter) {
        if (styleIndex == STYLE_FOLLOW_SYSTEM) {
            appliedStyle[footer] = styleKey()
            return
        }
        // 8.0.81：微信会在布局/主题刷新时自己重设 ChatFooter.background，
        // 只比较 styleKey 会以为「还是我们设的」而不补回 —— 三种样式看起来全都一样（等于没换）。
        // 每帧额外确认 footer.background 还是我们上次写进去的那个 drawable，被冲掉就重设。
        val sameStyle = appliedStyle[footer] == styleKey()
        val stillOurs = footer.background === appliedBackground[footer]
        if (sameStyle && stillOurs) return
        applyBackgroundStyle(footer)
    }

    /**
     * 按「外观样式」给输入框换背景。
     *
     * 微信自带的 footer 背景是主题色纯色块，想做出 Telegram 那种胶囊感，只能自己塞一个
     * 半透明圆角 drawable；圆角裁剪由 clipToOutline 负责，这里只需要颜色 / 描边 / 圆角半径。
     * 0（跟随微信）时不动背景，保证默认行为与以前完全一致。
     */
    private fun applyBackgroundStyle(footer: ChatFooter) {
        appliedStyle[footer] = styleKey()
        if (styleIndex == STYLE_FOLLOW_SYSTEM) return
        runCatching {
            val density = footer.resources.displayMetrics.density
            val night = (footer.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val fill: Int
            val stroke: Int
            when (styleIndex) {
                STYLE_TG_LIGHT -> {
                    fill = 0xF7FFFFFF.toInt()
                    stroke = 0x1F000000
                }
                STYLE_TG_DARK -> {
                    fill = 0xE62B2B2B.toInt()
                    stroke = 0x33FFFFFF
                }
                else -> {
                    fill = if (night) 0xCC1F1F1F.toInt() else 0xD9FFFFFF.toInt()
                    stroke = 0x4DFFFFFF
                }
            }
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusDp * density
                setColor(fill)
                setStroke(density.toInt().coerceAtLeast(1), stroke)
            }
            footer.background = bg
            appliedBackground[footer] = bg
            WeLogger.d(TAG, "applied background style=$styleIndex night=$night")
        }.onFailure { WeLogger.w(TAG, "applyBackgroundStyle failed", it) }
    }

    private fun styleDisplayName(style: Int): String =
        STYLE_NAMES.getOrElse(style) { STYLE_NAMES[STYLE_FOLLOW_SYSTEM] }

    /** footer → 我们上一次写进去的 translationY（用来区分「微信改过」和「还是我们写的」）。 */
    private val appliedShift = java.util.WeakHashMap<ChatFooter, Float>()

    /** footer → 上一次用掉的 gap 像素，用于把 translationY 还原成微信的基准值。 */
    private val appliedGap = java.util.WeakHashMap<ChatFooter, Float>()

    /** footer → 已挂的逐帧监听。observer 必须一起存：footer detach 后 getViewTreeObserver() 拿到的是游离对象，摘不掉。 */
    private class WatchedGap(
        val observer: ViewTreeObserver,
        val preDraw: ViewTreeObserver.OnPreDrawListener,
        val onLayout: View.OnLayoutChangeListener,
    )

    private val watchedGap = java.util.WeakHashMap<ChatFooter, WatchedGap>()

    private fun gapPx(footer: ChatFooter): Float =
        bottomGapDp * footer.resources.displayMetrics.density

    /**
     * 悬浮间距：用渲染层平移（translationY），不改 bottomMargin。
     *
     * bottomMargin 参与父容器测量，父容器会为它让出空间，露出来的是父容器背景，看起来只是
     * 「底下空一条」；translationY 只是绘制偏移，底下的聊天内容能从间隙透出来，才是真浮起。
     *
     * translationY 同时被微信用于表情面板展开和键盘避让，所以不能写死：
     * - 当前值仍等于我们上次写的值（微信没动过）→ 先还原基准（加回上次的 gap）
     * - 当前值变了（微信在动）→ 直接用当前值当新基准
     * 每帧按这个规则跟随，微信整段动画会整体平移，不会跳变。
     */
    private fun applyBottomGap(footer: ChatFooter) {
        runCatching {
            val gap = gapPx(footer)
            val current = footer.translationY
            val lastShift = appliedShift[footer]
            val base = if (lastShift != null && current == lastShift) {
                current + (appliedGap[footer] ?: 0f)
            } else {
                current
            }
            if (gap <= 0f && lastShift == null) return
            val target = base - gap
            appliedShift[footer] = target
            appliedGap[footer] = gap
            if (footer.translationY != target) footer.translationY = target
        }.onFailure { WeLogger.d(TAG, "applyBottomGap failed: ${it.message}") }
    }

    /** 逐帧跟随：表情面板开合、键盘升降都是微信在改 translationY，必须每帧对齐。 */
    private fun watchBottomGap(footer: ChatFooter) {
        if (watchedGap.containsKey(footer)) {
            applyBottomGap(footer)
            return
        }
        runCatching {
            val observer = footer.viewTreeObserver
            val preDraw = ViewTreeObserver.OnPreDrawListener {
                if (footer.isAttachedToWindow) {
                    applyBottomGap(footer)
                    ensureSideMargins(footer)
                    ensureDrawingStyle(footer)
                }
                true
            }
            val onLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                applyBottomGap(footer)
            }
            observer.addOnPreDrawListener(preDraw)
            footer.addOnLayoutChangeListener(onLayout)
            watchedGap[footer] = WatchedGap(observer, preDraw, onLayout)
            applyBottomGap(footer)
        }.onFailure { WeLogger.w(TAG, "watchBottomGap failed", it) }
    }

    private fun unwatchBottomGap(footer: ChatFooter) {
        runCatching {
            val w = watchedGap.remove(footer) ?: return
            if (w.observer.isAlive) w.observer.removeOnPreDrawListener(w.preDraw)
            footer.removeOnLayoutChangeListener(w.onLayout)
            appliedShift.remove(footer)
            appliedGap.remove(footer)
        }
    }

    /** 设置页改完后立即对当前还活着的输入框生效，不用退出聊天页。 */
    private fun reapplyToLiveFooters() {
        runCatching {
            appliedShift.keys.toList().forEach { footer ->
                if (!footer.isAttachedToWindow) return@forEach
                applyDrawingStyle(footer)
                applySideMargins(footer)
                applyBottomGap(footer)
            }
        }.onFailure { WeLogger.w(TAG, "reapplyToLiveFooters failed", it) }
    }

    /** Walks the view hierarchy of [activity] to find the ChatFooter instance. */
    private fun findChatFooter(activity: Activity): ChatFooter? {
        val root = activity.window?.decorView ?: return null
        return findChatFooterInView(root)
    }

    private fun findChatFooterInView(view: View): ChatFooter? {
        if (view is ChatFooter) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val result = findChatFooterInView(view.getChildAt(i))
                if (result != null) return result
            }
        }
        return null
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var cornerInput by remember { mutableFloatStateOf(cornerRadiusDp.toFloat()) }
            var sideInput by remember { mutableFloatStateOf(sideMarginDp.toFloat()) }
            var gapInput by remember { mutableFloatStateOf(bottomGapDp.toFloat()) }
            var elevInput by remember { mutableFloatStateOf(elevationDp.toFloat()) }
            var styleInput by remember { mutableIntStateOf(styleIndex) }
            var styleExpanded by remember { mutableStateOf(false) }

            AlertDialogContent(
                title = { Text("悬浮输入框") },
                text = {
                    // 5 个设置项高度超过弹窗 400dp 上限，必须开滚动，否则下面几项被裁掉划不动
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable { styleExpanded = !styleExpanded },
                            headlineContent = { Text("外观样式: ${styleDisplayName(styleInput)}") },
                            supportingContent = {
                                Text(if (styleExpanded) "点击下面的样式直接选择" else "点击展开样式列表")
                            },
                            trailingContent = { Text(if (styleExpanded) "收起" else "选择") }
                        )
                        if (styleExpanded) {
                            STYLE_NAMES.forEachIndexed { index, name ->
                                ListItem(
                                    modifier = Modifier.clickable {
                                        styleInput = index
                                        styleExpanded = false
                                    },
                                    leadingContent = {
                                        RadioButton(
                                            selected = styleInput == index,
                                            onClick = {
                                                styleInput = index
                                                styleExpanded = false
                                            }
                                        )
                                    },
                                    headlineContent = { Text(name) }
                                )
                            }
                        }
                        ListItem(
                            headlineContent = { Text("圆角半径: ${cornerInput.roundToInt()} dp") },
                            supportingContent = {
                                Slider(
                                    value = cornerInput,
                                    onValueChange = { cornerInput = it },
                                    valueRange = MIN_CORNER_RADIUS.toFloat()..MAX_CORNER_RADIUS.toFloat(),
                                    steps = MAX_CORNER_RADIUS - MIN_CORNER_RADIUS - 1
                                )
                            }
                        )
                        ListItem(
                            headlineContent = { Text("侧边距: ${sideInput.roundToInt()} dp") },
                            supportingContent = {
                                Slider(
                                    value = sideInput,
                                    onValueChange = { sideInput = it },
                                    valueRange = MIN_SIDE_MARGIN.toFloat()..MAX_SIDE_MARGIN.toFloat(),
                                    steps = MAX_SIDE_MARGIN - MIN_SIDE_MARGIN - 1
                                )
                            }
                        )
                        ListItem(
                            headlineContent = { Text("底部间距: ${gapInput.roundToInt()} dp") },
                            supportingContent = {
                                Slider(
                                    value = gapInput,
                                    onValueChange = { gapInput = it },
                                    valueRange = MIN_BOTTOM_GAP.toFloat()..MAX_BOTTOM_GAP.toFloat(),
                                    steps = MAX_BOTTOM_GAP - MIN_BOTTOM_GAP - 1
                                )
                            }
                        )
                        ListItem(
                            headlineContent = { Text("阴影强度: ${elevInput.roundToInt()} dp") },
                            supportingContent = {
                                Slider(
                                    value = elevInput,
                                    onValueChange = { elevInput = it },
                                    valueRange = MIN_ELEVATION.toFloat()..MAX_ELEVATION.toFloat(),
                                    steps = MAX_ELEVATION - MIN_ELEVATION - 1
                                )
                            }
                        )
                    }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
                confirmButton = {
                    Button(onClick = {
                        cornerRadiusDp = cornerInput.roundToInt()
                        sideMarginDp = sideInput.roundToInt()
                        bottomGapDp = gapInput.roundToInt()
                        elevationDp = elevInput.roundToInt()
                        styleIndex = styleInput.coerceIn(0, STYLE_NAMES.lastIndex)
                        reapplyToLiveFooters()
                        onDismiss()
                    }) { Text("确定") }
                }
            )
        }
    }
}
