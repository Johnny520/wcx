package h.Hchat.ui.miuix

import android.content.Context
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.hooks.items.quicktoolbar.QuickToolbarKnownItem
import h.Hchat.hooks.items.quicktoolbar.QuickToolbarSettings
import h.Hchat.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun QuickToolbarMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val sp = remember { QuickToolbarSettings.preferences(context) }
    val initial = remember { QuickToolbarSettings.read(sp) }
    val glassSupported = remember { Build.VERSION.SDK_INT >= 33 }

    var enabled by remember { mutableStateOf(initial.enabled) }
    var glassEnabled by remember { mutableStateOf(initial.glassEnabled) }
    var blurRadius by remember { mutableIntStateOf(initial.blurRadius) }
    var glassAlpha by remember { mutableIntStateOf(initial.glassAlpha) }
    var refraction by remember { mutableIntStateOf(initial.refraction) }
    var dispersion by remember { mutableStateOf(initial.dispersion) }
    var iconSize by remember { mutableIntStateOf(initial.iconSize) }
    var barHeight by remember { mutableIntStateOf(initial.barHeight) }
    var showLabels by remember { mutableStateOf(initial.showLabels) }
    var cornerRadius by remember { mutableIntStateOf(initial.cornerRadius) }
    var bottomGap by remember { mutableIntStateOf(initial.bottomGap) }
    var horizontalMargin by remember { mutableIntStateOf(initial.horizontalMargin) }
    var hapticEnabled by remember { mutableStateOf(initial.hapticEnabled) }

    val knownRaw = remember { QuickToolbarSettings.readKnownItems(sp) }
    var orderedItems by remember {
        mutableStateOf(QuickToolbarSettings.orderedKnownItems(knownRaw, initial.itemOrder))
    }
    var hiddenItems by remember { mutableStateOf(initial.hiddenItems) }

    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            state = listState,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 84.dp
            )
        ) {
            item { SmallTitle(text = "基础设置") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = enabled,
                        title = "启用快捷工具栏",
                        summary = "在输入框上方直接显示当前会话的常用功能",
                        onCheckedChange = {
                            enabled = it
                            sp.edit().putBoolean(QuickToolbarSettings.KEY_ENABLE, it).apply()
                        }
                    )
                    if (enabled) {
                        InsetDivider()
                        SwitchRow(
                            checked = showLabels,
                            title = "显示文字",
                            summary = "在图标旁显示功能名称，关闭后只显示图标",
                            onCheckedChange = {
                                showLabels = it
                                sp.edit().putBoolean(QuickToolbarSettings.KEY_SHOW_LABELS, it).apply()
                            }
                        )
                        InsetDivider()
                        SwitchRow(
                            checked = hapticEnabled,
                            title = "点击震动",
                            summary = "点击按钮时轻震反馈",
                            onCheckedChange = {
                                hapticEnabled = it
                                sp.edit().putBoolean(QuickToolbarSettings.KEY_HAPTIC, it).apply()
                            }
                        )
                    }
                }
            }

            if (enabled) {
                item { SmallTitle(text = "玻璃效果") }
                item {
                    SettingsCard {
                        SwitchRow(
                            checked = glassEnabled,
                            title = "液态玻璃",
                            summary = if (glassSupported) {
                                "开启背景模糊和折射，关闭后改用半透明底色"
                            } else {
                                "当前系统不支持实时模糊，将使用半透明底色"
                            },
                            onCheckedChange = {
                                glassEnabled = it
                                sp.edit().putBoolean(QuickToolbarSettings.KEY_GLASS, it).apply()
                            }
                        )
                        if (glassEnabled) {
                            InsetDivider()
                            QuickToolbarSliderRow(
                                label = "模糊强度 ${blurRadius}dp",
                                value = blurRadius,
                                valueRange = QuickToolbarSettings.MIN_BLUR_RADIUS..QuickToolbarSettings.MAX_BLUR_RADIUS,
                                keyPoints = listOf(0f, 8f, 16f, 24f, 32f, 40f),
                                onValueChange = {
                                    blurRadius = QuickToolbarSettings.normalizeBlurRadius(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(QuickToolbarSettings.KEY_BLUR_RADIUS, blurRadius).apply()
                                }
                            )
                            InsetDivider()
                            QuickToolbarSliderRow(
                                label = "边缘折射 ${refraction}dp",
                                value = refraction,
                                valueRange = QuickToolbarSettings.MIN_REFRACTION..QuickToolbarSettings.MAX_REFRACTION,
                                keyPoints = listOf(0f, 9f, 18f, 27f, 36f),
                                onValueChange = {
                                    refraction = QuickToolbarSettings.normalizeRefraction(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(QuickToolbarSettings.KEY_REFRACTION, refraction).apply()
                                }
                            )
                            InsetDivider()
                            QuickToolbarSliderRow(
                                label = "表面不透明度 ${glassAlpha}%",
                                value = glassAlpha,
                                valueRange = QuickToolbarSettings.MIN_GLASS_ALPHA..QuickToolbarSettings.MAX_GLASS_ALPHA,
                                keyPoints = listOf(0f, 25f, 50f, 75f, 100f),
                                onValueChange = {
                                    glassAlpha = QuickToolbarSettings.normalizeGlassAlpha(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(QuickToolbarSettings.KEY_GLASS_ALPHA, glassAlpha).apply()
                                }
                            )
                            InsetDivider()
                            SwitchRow(
                                checked = dispersion,
                                title = "边缘色散",
                                summary = "给玻璃边缘加上细微彩边，会略微增加耗电",
                                onCheckedChange = {
                                    dispersion = it
                                    sp.edit().putBoolean(QuickToolbarSettings.KEY_DISPERSION, it).apply()
                                }
                            )
                        } else {
                            InsetDivider()
                            QuickToolbarSliderRow(
                                label = "背景不透明度 ${glassAlpha}%",
                                value = glassAlpha,
                                valueRange = QuickToolbarSettings.MIN_GLASS_ALPHA..QuickToolbarSettings.MAX_GLASS_ALPHA,
                                keyPoints = listOf(0f, 25f, 50f, 75f, 100f),
                                onValueChange = {
                                    glassAlpha = QuickToolbarSettings.normalizeGlassAlpha(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(QuickToolbarSettings.KEY_GLASS_ALPHA, glassAlpha).apply()
                                }
                            )
                        }
                    }
                }

                item { SmallTitle(text = "尺寸与间距") }
                item {
                    SettingsCard {
                        QuickToolbarSliderRow(
                            label = "图标大小 ${iconSize}dp",
                            value = iconSize,
                            valueRange = QuickToolbarSettings.MIN_ICON_SIZE..QuickToolbarSettings.MAX_ICON_SIZE,
                            keyPoints = listOf(14f, 18f, 22f, 26f, 28f),
                            onValueChange = {
                                iconSize = QuickToolbarSettings.normalizeIconSize(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(QuickToolbarSettings.KEY_ICON_SIZE, iconSize).apply()
                            }
                        )
                        InsetDivider()
                        QuickToolbarSliderRow(
                            label = "按钮高度 ${barHeight}dp",
                            value = barHeight,
                            valueRange = QuickToolbarSettings.MIN_BAR_HEIGHT..QuickToolbarSettings.MAX_BAR_HEIGHT,
                            keyPoints = listOf(28f, 35f, 42f, 49f, 56f),
                            onValueChange = {
                                barHeight = QuickToolbarSettings.normalizeBarHeight(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(QuickToolbarSettings.KEY_BAR_HEIGHT, barHeight).apply()
                            }
                        )
                        InsetDivider()
                        QuickToolbarSliderRow(
                            label = "圆角 ${cornerRadius}dp",
                            value = cornerRadius,
                            valueRange = QuickToolbarSettings.MIN_CORNER_RADIUS..QuickToolbarSettings.MAX_CORNER_RADIUS,
                            keyPoints = listOf(8f, 16f, 24f, 32f),
                            onValueChange = {
                                cornerRadius = QuickToolbarSettings.normalizeCornerRadius(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(QuickToolbarSettings.KEY_CORNER_RADIUS, cornerRadius).apply()
                            }
                        )
                        InsetDivider()
                        QuickToolbarSliderRow(
                            label = "与输入框间距 ${bottomGap}dp",
                            value = bottomGap,
                            valueRange = QuickToolbarSettings.MIN_BOTTOM_GAP..QuickToolbarSettings.MAX_BOTTOM_GAP,
                            keyPoints = listOf(0f, 5f, 10f, 15f, 20f),
                            onValueChange = {
                                bottomGap = QuickToolbarSettings.normalizeBottomGap(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(QuickToolbarSettings.KEY_BOTTOM_GAP, bottomGap).apply()
                            }
                        )
                        InsetDivider()
                        QuickToolbarSliderRow(
                            label = "左右边距 ${horizontalMargin}dp",
                            value = horizontalMargin,
                            valueRange = QuickToolbarSettings.MIN_HORIZONTAL_MARGIN..QuickToolbarSettings.MAX_HORIZONTAL_MARGIN,
                            keyPoints = listOf(0f, 6f, 12f, 18f, 24f),
                            onValueChange = {
                                horizontalMargin = QuickToolbarSettings.normalizeHorizontalMargin(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(QuickToolbarSettings.KEY_HORIZONTAL_MARGIN, horizontalMargin).apply()
                            }
                        )
                        InsetDivider()
                        ActionRow(
                            title = "恢复默认样式",
                            summary = "还原大小、圆角和玻璃参数",
                            onClick = {
                                QuickToolbarSettings.resetVisualStyle(sp)
                                glassEnabled = QuickToolbarSettings.DEFAULT_GLASS
                                blurRadius = QuickToolbarSettings.DEFAULT_BLUR_RADIUS
                                glassAlpha = QuickToolbarSettings.DEFAULT_GLASS_ALPHA
                                refraction = QuickToolbarSettings.DEFAULT_REFRACTION
                                dispersion = QuickToolbarSettings.DEFAULT_DISPERSION
                                iconSize = QuickToolbarSettings.DEFAULT_ICON_SIZE
                                barHeight = QuickToolbarSettings.DEFAULT_BAR_HEIGHT
                                showLabels = QuickToolbarSettings.DEFAULT_SHOW_LABELS
                                cornerRadius = QuickToolbarSettings.DEFAULT_CORNER_RADIUS
                                bottomGap = QuickToolbarSettings.DEFAULT_BOTTOM_GAP
                                horizontalMargin = QuickToolbarSettings.DEFAULT_HORIZONTAL_MARGIN
                            }
                        )
                    }
                }

                item { SmallTitle(text = "功能项管理") }
                item {
                    SettingsCard {
                        if (orderedItems.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                            ) {
                                Text(
                                    text = "还没有记录到可用功能",
                                    color = MiuixTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "先打开任意聊天界面一次，再回到这里就能勾选显示或调整顺序。",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        } else {
                            orderedItems.forEachIndexed { index, item ->
                                if (index > 0) InsetDivider()
                                val visible = item.key !in hiddenItems
                                QuickToolbarManageRow(
                                    item = item,
                                    visible = visible,
                                    canMoveUp = index > 0,
                                    canMoveDown = index < orderedItems.lastIndex,
                                    onToggle = {
                                        val nextHidden = hiddenItems.toMutableSet()
                                        if (visible) nextHidden.add(item.key) else nextHidden.remove(item.key)
                                        hiddenItems = nextHidden
                                        QuickToolbarSettings.saveHiddenItems(sp, nextHidden)
                                    },
                                    onMoveUp = {
                                        if (index > 0) {
                                            val next = orderedItems.toMutableList()
                                            val current = next.removeAt(index)
                                            next.add(index - 1, current)
                                            orderedItems = next
                                            QuickToolbarSettings.saveItemOrder(sp, next.map { it.key })
                                        }
                                    },
                                    onMoveDown = {
                                        if (index < orderedItems.lastIndex) {
                                            val next = orderedItems.toMutableList()
                                            val current = next.removeAt(index)
                                            next.add(index + 1, current)
                                            orderedItems = next
                                            QuickToolbarSettings.saveItemOrder(sp, next.map { it.key })
                                        }
                                    }
                                )
                            }
                            InsetDivider()
                            ActionRow(
                                title = "重置显示与顺序",
                                summary = "恢复全部显示并按微信默认顺序排列",
                                onClick = {
                                    QuickToolbarSettings.resetItemCustomization(sp)
                                    hiddenItems = emptySet()
                                    orderedItems = QuickToolbarSettings.readKnownItems(sp)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickToolbarSliderRow(
    label: String,
    value: Int,
    valueRange: IntRange,
    keyPoints: List<Float>,
    onValueChange: (Int) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Text(
            text = label,
            color = MiuixTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            valueRange = valueRange.first.toFloat()..valueRange.last.toFloat(),
            steps = (valueRange.last - valueRange.first - 1).coerceAtLeast(0),
            onValueChangeFinished = onValueChangeFinished,
            showKeyPoints = true,
            keyPoints = keyPoints
        )
    }
}

@Composable
private fun QuickToolbarManageRow(
    item: QuickToolbarKnownItem,
    visible: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggle: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            modifier = Modifier.size(22.dp),
            state = if (visible) ToggleableState.On else ToggleableState.Off,
            onClick = null
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.label,
                color = MiuixTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.key,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(
                text = "上移",
                enabled = canMoveUp,
                onClick = onMoveUp,
                colors = ButtonDefaults.textButtonColorsPrimary()
            )
            TextButton(
                text = "下移",
                enabled = canMoveDown,
                onClick = onMoveDown,
                colors = ButtonDefaults.textButtonColorsPrimary()
            )
        }
    }
}
