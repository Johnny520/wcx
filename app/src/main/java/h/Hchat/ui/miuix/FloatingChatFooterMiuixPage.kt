package h.Hchat.ui.miuix

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import h.Hchat.hooks.items.floatingchatfooter.FloatingChatFooterSettings
import h.Hchat.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun FloatingChatFooterMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val sp = remember { FloatingChatFooterSettings.preferences(context) }
    val initial = remember { FloatingChatFooterSettings.read(sp) }
    val glassSupported = remember { Build.VERSION.SDK_INT >= 33 }

    var enabled by remember { mutableStateOf(initial.enabled) }
    var unifiedBar by remember { mutableStateOf(initial.unifiedBar) }
    var plusPanelGlass by remember { mutableStateOf(initial.plusPanelGlass) }
    var emojiPanelGlass by remember { mutableStateOf(initial.emojiPanelGlass) }
    var glassEnabled by remember { mutableStateOf(initial.glassEnabled) }
    var blurRadius by remember { mutableIntStateOf(initial.blurRadius) }
    var glassAlpha by remember { mutableIntStateOf(initial.glassAlpha) }
    var refraction by remember { mutableIntStateOf(initial.refraction) }
    var dispersion by remember { mutableStateOf(initial.dispersion) }
    var cornerRadius by remember { mutableIntStateOf(initial.cornerRadius) }
    var bottomMargin by remember { mutableIntStateOf(initial.bottomMargin) }
    var sideMargin by remember { mutableIntStateOf(initial.sideMargin) }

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
                        title = "启用悬浮聊天底栏",
                        summary = "把聊天输入底栏改成悬浮胶囊，消息可从下方滑过",
                        onCheckedChange = {
                            enabled = it
                            sp.edit().putBoolean(FloatingChatFooterSettings.KEY_ENABLE, it).apply()
                        }
                    )
                    if (enabled) {
                        InsetDivider()
                        SwitchRow(
                            checked = unifiedBar,
                            title = "合并为整条胶囊",
                            summary = "开启后整排按钮连成一条，关闭后语音、输入框、表情、加号各自分离成独立胶囊",
                            onCheckedChange = {
                                unifiedBar = it
                                sp.edit().putBoolean(FloatingChatFooterSettings.KEY_UNIFIED_BAR, it).apply()
                            }
                        )
                        InsetDivider()
                        SwitchRow(
                            checked = plusPanelGlass,
                            title = "加号面板液态玻璃",
                            summary = "展开「+」功能面板时使用悬浮液态玻璃卡片，透出聊天背景",
                            onCheckedChange = {
                                plusPanelGlass = it
                                sp.edit().putBoolean(FloatingChatFooterSettings.KEY_PLUS_PANEL_GLASS, it).apply()
                            }
                        )
                        InsetDivider()
                        SwitchRow(
                            checked = emojiPanelGlass,
                            title = "表情面板液态玻璃",
                            summary = "展开表情面板时使用悬浮液态玻璃卡片，透出聊天背景",
                            onCheckedChange = {
                                emojiPanelGlass = it
                                sp.edit().putBoolean(FloatingChatFooterSettings.KEY_EMOJI_PANEL_GLASS, it).apply()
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
                                sp.edit().putBoolean(FloatingChatFooterSettings.KEY_GLASS, it).apply()
                            }
                        )
                        if (glassEnabled) {
                            InsetDivider()
                            FloatingFooterSliderRow(
                                label = "模糊强度 ${blurRadius}dp",
                                value = blurRadius,
                                valueRange = FloatingChatFooterSettings.MIN_BLUR_RADIUS..FloatingChatFooterSettings.MAX_BLUR_RADIUS,
                                keyPoints = listOf(0f, 8f, 16f, 24f, 32f, 40f),
                                onValueChange = {
                                    blurRadius = FloatingChatFooterSettings.normalizeBlurRadius(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatFooterSettings.KEY_BLUR_RADIUS, blurRadius).apply()
                                }
                            )
                            InsetDivider()
                            FloatingFooterSliderRow(
                                label = "边缘折射 ${refraction}dp",
                                value = refraction,
                                valueRange = FloatingChatFooterSettings.MIN_REFRACTION..FloatingChatFooterSettings.MAX_REFRACTION,
                                keyPoints = listOf(0f, 9f, 18f, 27f, 36f),
                                onValueChange = {
                                    refraction = FloatingChatFooterSettings.normalizeRefraction(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatFooterSettings.KEY_REFRACTION, refraction).apply()
                                }
                            )
                            InsetDivider()
                            FloatingFooterSliderRow(
                                label = "表面不透明度 ${glassAlpha}%",
                                value = glassAlpha,
                                valueRange = FloatingChatFooterSettings.MIN_GLASS_ALPHA..FloatingChatFooterSettings.MAX_GLASS_ALPHA,
                                keyPoints = listOf(0f, 25f, 50f, 75f, 100f),
                                onValueChange = {
                                    glassAlpha = FloatingChatFooterSettings.normalizeGlassAlpha(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatFooterSettings.KEY_GLASS_ALPHA, glassAlpha).apply()
                                }
                            )
                            InsetDivider()
                            SwitchRow(
                                checked = dispersion,
                                title = "边缘色散",
                                summary = "给玻璃边缘加上细微彩边，会略微增加耗电",
                                onCheckedChange = {
                                    dispersion = it
                                    sp.edit().putBoolean(FloatingChatFooterSettings.KEY_DISPERSION, it).apply()
                                }
                            )
                        } else {
                            InsetDivider()
                            FloatingFooterSliderRow(
                                label = "背景不透明度 ${glassAlpha}%",
                                value = glassAlpha,
                                valueRange = FloatingChatFooterSettings.MIN_GLASS_ALPHA..FloatingChatFooterSettings.MAX_GLASS_ALPHA,
                                keyPoints = listOf(0f, 25f, 50f, 75f, 100f),
                                onValueChange = {
                                    glassAlpha = FloatingChatFooterSettings.normalizeGlassAlpha(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatFooterSettings.KEY_GLASS_ALPHA, glassAlpha).apply()
                                }
                            )
                        }
                    }
                }

                item { SmallTitle(text = "尺寸与间距") }
                item {
                    SettingsCard {
                        FloatingFooterSliderRow(
                            label = "圆角 ${cornerRadius}dp",
                            value = cornerRadius,
                            valueRange = FloatingChatFooterSettings.MIN_CORNER_RADIUS..FloatingChatFooterSettings.MAX_CORNER_RADIUS,
                            keyPoints = listOf(8f, 13f, 18f, 23f, 28f),
                            onValueChange = {
                                cornerRadius = FloatingChatFooterSettings.normalizeCornerRadius(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(FloatingChatFooterSettings.KEY_CORNER_RADIUS, cornerRadius).apply()
                            }
                        )
                        InsetDivider()
                        FloatingFooterSliderRow(
                            label = "底部间距 ${bottomMargin}dp",
                            value = bottomMargin,
                            valueRange = FloatingChatFooterSettings.MIN_BOTTOM_MARGIN..FloatingChatFooterSettings.MAX_BOTTOM_MARGIN,
                            keyPoints = listOf(0f, 6f, 12f, 18f, 24f),
                            onValueChange = {
                                bottomMargin = FloatingChatFooterSettings.normalizeBottomMargin(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(FloatingChatFooterSettings.KEY_BOTTOM_MARGIN, bottomMargin).apply()
                            }
                        )
                        InsetDivider()
                        FloatingFooterSliderRow(
                            label = "左右边距 ${sideMargin}dp",
                            value = sideMargin,
                            valueRange = FloatingChatFooterSettings.MIN_SIDE_MARGIN..FloatingChatFooterSettings.MAX_SIDE_MARGIN,
                            keyPoints = listOf(0f, 6f, 12f, 18f),
                            onValueChange = {
                                sideMargin = FloatingChatFooterSettings.normalizeSideMargin(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(FloatingChatFooterSettings.KEY_SIDE_MARGIN, sideMargin).apply()
                            }
                        )
                        InsetDivider()
                        ActionRow(
                            title = "恢复默认样式",
                            summary = "还原圆角、间距和玻璃参数",
                            onClick = {
                                FloatingChatFooterSettings.resetVisualStyle(sp)
                                unifiedBar = FloatingChatFooterSettings.DEFAULT_UNIFIED_BAR
                                plusPanelGlass = FloatingChatFooterSettings.DEFAULT_PLUS_PANEL_GLASS
                                emojiPanelGlass = FloatingChatFooterSettings.DEFAULT_EMOJI_PANEL_GLASS
                                glassEnabled = FloatingChatFooterSettings.DEFAULT_GLASS
                                blurRadius = FloatingChatFooterSettings.DEFAULT_BLUR_RADIUS
                                glassAlpha = FloatingChatFooterSettings.DEFAULT_GLASS_ALPHA
                                refraction = FloatingChatFooterSettings.DEFAULT_REFRACTION
                                dispersion = FloatingChatFooterSettings.DEFAULT_DISPERSION
                                cornerRadius = FloatingChatFooterSettings.DEFAULT_CORNER_RADIUS
                                bottomMargin = FloatingChatFooterSettings.DEFAULT_BOTTOM_MARGIN
                                sideMargin = FloatingChatFooterSettings.DEFAULT_SIDE_MARGIN
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingFooterSliderRow(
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
