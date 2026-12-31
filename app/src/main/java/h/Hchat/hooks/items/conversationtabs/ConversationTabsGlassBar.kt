package h.Hchat.hooks.items.conversationtabs

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.ui.miuix.FloatingBottomBar
import h.Hchat.ui.miuix.FloatingBottomBarHorizontalItem
import h.Hchat.ui.miuix.ScrollableFloatingLiquidBar
import h.Hchat.ui.miuix.rememberViewBackdrop
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

@Immutable
internal data class ConversationTabsBarState(
    val tabs: List<ConversationTab> = emptyList(),
    val selectedId: String = "all",
    val icons: Map<String, Bitmap> = emptyMap(),
    val unreadCounts: Map<String, Int> = emptyMap(),
    val showUnreadBadges: Boolean = true,
    val isDark: Boolean = false,
    val backdropSource: View? = null,
    val pageBgColor: Int = android.graphics.Color.WHITE
)

internal val CONVERSATION_TABS_BAR_HEIGHT_DP: Dp = 48.dp
internal val CONVERSATION_TABS_INDICATOR_HEIGHT_DP: Dp = 40.dp
internal val CONVERSATION_TABS_SPACER_HEIGHT_DP: Dp = 60.dp
private const val INLINE_FLOATING_BAR_MAX_TABS = 5
private val TAB_BADGE_RED = Color(0xFFFF3B30)

@Composable
internal fun ConversationTabsGlassBar(
    state: ConversationTabsBarState,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    externalBackdrop: Backdrop? = null
) {
    if (state.tabs.isEmpty()) return
    val isDark = state.isDark
    MiuixTheme(
        colors = if (isDark) darkColorScheme() else lightColorScheme(),
        content = {
            val backdrop = externalBackdrop ?: resolveMiuixBackdrop(
                sourceView = state.backdropSource,
                fallbackFill = Color(state.pageBgColor)
            )
            val hostView = LocalView.current
            val selectedIndex = state.tabs.indexOfFirst { it.id == state.selectedId }.coerceAtLeast(0)
            val selectedColor = MiuixTheme.colorScheme.primary
            val unselectedTextColor = if (isDark) Color(0xFFE8E8E8) else Color(0xFF202020)
            val unselectedIconColor = if (isDark) Color(0xFFA0A0A5) else Color(0xFF8A8A8A)
            val compact = state.tabs.size >= 5
            val allIconOnly = state.tabs.all { it.display == ConversationTabDisplay.ICON }

            val handleSelectIndex: (Int) -> Unit = { index ->
                state.tabs.getOrNull(index)?.let { tab ->
                    if (tab.id != state.selectedId) {
                        hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelect(tab.id)
                    }
                }
            }

            val badgesOverlay: (@Composable RowScope.() -> Unit)? = if (state.showUnreadBadges) {
                {
                    state.tabs.forEach { tab ->
                        val unread = state.unreadCounts[tab.id] ?: 0
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight(1f)
                        ) {
                            if (unread > 0) {
                                TabUnreadBadge(
                                    count = unread,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = (-1).dp, y = (-3).dp)
                                )
                            }
                        }
                    }
                }
            } else {
                null
            }

            val itemsContent: @Composable RowScope.((Int) -> Unit) -> Unit = { selectTab ->
                state.tabs.forEachIndexed { index, tab ->
                    val selected = index == selectedIndex
                    val unread = if (state.showUnreadBadges) state.unreadCounts[tab.id] ?: 0 else 0
                    val textColor = if (selected) selectedColor else unselectedTextColor
                    val iconColor = if (selected) selectedColor else unselectedIconColor
                    FloatingBottomBarHorizontalItem(
                        onClick = { selectTab(index) },
                        modifier = Modifier.padding(horizontal = if (compact) 3.dp else 6.dp)
                    ) {
                        if (tab.display != ConversationTabDisplay.NAME) {
                            ConversationTabIconGlyph(
                                icon = tab.icon,
                                kind = tab.kind,
                                bitmap = state.icons[tab.iconPath],
                                selected = selected,
                                tintColor = iconColor,
                                size = when {
                                    tab.display == ConversationTabDisplay.ICON -> 18.dp
                                    compact -> 14.dp
                                    else -> 15.dp
                                },
                                showBadgeDot = unread <= 0
                            )
                        }
                        if (tab.display != ConversationTabDisplay.ICON) {
                            BasicText(
                                text = tab.name,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = textColor,
                                    fontSize = if (compact) 12.sp else 13.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            )
                        }
                    }
                }
            }

            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                if (state.tabs.size <= INLINE_FLOATING_BAR_MAX_TABS) {
                    FloatingBottomBar(
                        modifier = Modifier.widthIn(max = 420.dp),
                        selectedIndex = selectedIndex,
                        onSelected = handleSelectIndex,
                        backdrop = backdrop,
                        tabsCount = state.tabs.size,
                        isBlurEnabled = true,
                        blurRadius = 4.dp,
                        floating = false,
                        barHeight = CONVERSATION_TABS_BAR_HEIGHT_DP,
                        indicatorHeight = CONVERSATION_TABS_INDICATOR_HEIGHT_DP,
                        refractionHeight = 16.dp,
                        refractionAmount = 18.dp,
                        overlayContent = badgesOverlay,
                        content = itemsContent
                    )
                } else {
                    ScrollableFloatingLiquidBar(
                        modifier = Modifier.widthIn(max = 420.dp),
                        selectedIndex = selectedIndex,
                        onSelected = handleSelectIndex,
                        backdrop = backdrop,
                        tabsCount = state.tabs.size,
                        itemWidth = if (allIconOnly) 58.dp else 78.dp,
                        isBlurEnabled = true,
                        blurRadius = 4.dp,
                        barHeight = CONVERSATION_TABS_BAR_HEIGHT_DP,
                        indicatorHeight = CONVERSATION_TABS_INDICATOR_HEIGHT_DP,
                        refractionHeight = 16.dp,
                        refractionAmount = 18.dp,
                        overlayContent = badgesOverlay,
                        content = itemsContent
                    )
                }
            }
        }
    )
}

@Composable
private fun TabUnreadBadge(count: Int, modifier: Modifier = Modifier) {
    val label = if (count > 99) "99+" else count.toString()
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
            .background(TAB_BADGE_RED, CircleShape)
            .padding(horizontal = 3.5.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = Color.White,
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            ),
            maxLines = 1
        )
    }
}

@Composable
private fun resolveMiuixBackdrop(
    sourceView: View?,
    fallbackFill: Color
): Backdrop {
    if (sourceView == null) return rememberLayerBackdrop()
    val live = rememberViewBackdrop(sourceView)
    return remember(live, fallbackFill) {
        FilledViewBackdrop(live, fallbackFill)
    }
}

private class FilledViewBackdrop(
    private val delegate: Backdrop,
    private val fallbackFill: Color
) : Backdrop {
    override val isCoordinatesDependent: Boolean get() = delegate.isCoordinatesDependent
    override val offsetResidualX: Float get() = delegate.offsetResidualX
    override val offsetResidualY: Float get() = delegate.offsetResidualY

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Int
    ) {
        drawRect(fallbackFill)
        with(delegate) {
            drawBackdrop(density, coordinates, layerBlock, downscaleFactor)
        }
    }
}
