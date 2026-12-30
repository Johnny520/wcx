package h.Hchat.ui.miuix

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 页面持有草稿，标签只负责选择编辑区域和记录各自的列表位置。
internal class SettingsTabsState(val titles: List<String>, initialIndex: Int = 0) {
    var selectedIndex by mutableIntStateOf(initialIndex)
    private val listStates = List(titles.size) { lazy { LazyListState() } }
    val listState: LazyListState get() = listStates[selectedIndex].value
}

@Composable
internal fun rememberTabSearch(tabs: SettingsTabsState) = remember(tabs) {
    List(tabs.titles.size) { mutableStateOf("") }
}[tabs.selectedIndex]

@Composable
internal fun rememberSettingsTabs(vararg titles: String): SettingsTabsState {
    val labels = titles.toList()
    return remember(labels) { SettingsTabsState(labels) }
}

// 原生标签等宽，预留普通和选中粗体两种字形的空间，切换时保持宽度稳定。
private fun TextMeasurer.measureTabLabels(titles: List<String>, style: TextStyle): IntSize {
    var width = 0
    var height = 0
    for (weight in listOf(FontWeight.Normal, FontWeight.Bold)) {
        val labelStyle = style.copy(fontWeight = weight)
        for (title in titles) {
            val size = measure(title, style = labelStyle, maxLines = 1, softWrap = false).size
            width = maxOf(width, size.width)
            height = maxOf(height, size.height)
        }
    }
    return IntSize(width, height)
}

@Composable
internal fun SettingsTabRow(tabs: SettingsTabsState, modifier: Modifier = Modifier) {
    if (tabs.titles.size < 2) return
    val styles = MiuixTheme.textStyles
    val regularStyle = styles.main.copy(fontSize = styles.footnote1.fontSize)
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val spacing = 2.dp
    val labelPadding = 4.dp
    // Miuix 0.9.4 的 TabRowWithContour 在四周各留 5dp。
    val contourPadding = 5.dp
    BoxWithConstraints(modifier.padding(bottom = 8.dp)) {
        val density = LocalDensity.current
        val count = tabs.titles.size
        val cellWidth = (maxWidth - contourPadding * 2 - spacing * (count - 1)) / count
        val textWidthPx = with(density) { (cellWidth - labelPadding).toPx() }
        val (labelStyle, size) = remember(tabs.titles, measurer, regularStyle, textWidthPx) {
            val regularSize = measurer.measureTabLabels(tabs.titles, regularStyle)
            if (regularSize.width <= textWidthPx) {
                regularStyle to regularSize
            } else {
                val compactStyle = regularStyle.copy(fontSize = 12.sp)
                compactStyle to measurer.measureTabLabels(tabs.titles, compactStyle)
            }
        }
        val minWidth = with(density) { maxOf(44.dp, size.width.toDp() + labelPadding) }
        val height = with(density) { maxOf(36.dp, size.height.toDp() + contourPadding * 2 + 6.dp) }
        // 原生轮廓标签从 body2 取字号，样式仅作用于标签栏。
        val tabStyles = remember(styles, labelStyle) { styles.copy(body2 = labelStyle) }
        MiuixTheme(textStyles = tabStyles) {
            TabRowWithContour(
                tabs = tabs.titles,
                selectedTabIndex = tabs.selectedIndex,
                onTabSelected = { tabs.selectedIndex = it },
                colors = TabRowDefaults.tabRowColors(
                    backgroundColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                ),
                minWidth = minWidth,
                maxWidth = maxOf(minWidth, TabRowDefaults.TabRowWithContourMaxWidth),
                height = height,
                itemSpacing = spacing
            )
        }
    }
}

@Composable
internal fun SettingsTabColumn(
    tabs: SettingsTabsState,
    modifier: Modifier,
    contentPadding: PaddingValues,
    showTabs: Boolean = true,
    state: LazyListState = tabs.listState,
    content: LazyListScope.() -> Unit
) {
    Column(modifier.padding(top = contentPadding.calculateTopPadding())) {
        if (showTabs) {
            SettingsTabRow(tabs, Modifier.padding(horizontal = 12.dp))
        }
        // 同一位置的开关、文本框等不能沿用上一个标签的 remember 状态。
        key(state) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = state,
                contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
                content = content
            )
        }
    }
}
