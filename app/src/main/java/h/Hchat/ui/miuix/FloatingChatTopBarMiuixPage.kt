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
import h.Hchat.hooks.items.floatingchattopbar.FloatingChatTopBarSettings
import h.Hchat.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun FloatingChatTopBarMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val sp = remember { FloatingChatTopBarSettings.preferences(context) }
    val initial = remember { FloatingChatTopBarSettings.read(sp) }
    val glassSupported = remember { Build.VERSION.SDK_INT >= 33 }

    var enabled by remember { mutableStateOf(initial.enabled) }
    var separatedPills by remember { mutableStateOf(initial.separatedPills) }
    var extendStatusBar by remember { mutableStateOf(initial.extendStatusBar) }
    var glassEnabled by remember { mutableStateOf(initial.glassEnabled) }
    var blurRadius by remember { mutableIntStateOf(initial.blurRadius) }
    var glassAlpha by remember { mutableIntStateOf(initial.glassAlpha) }
    var refraction by remember { mutableIntStateOf(initial.refraction) }
    var dispersion by remember { mutableStateOf(initial.dispersion) }
    var cornerRadius by remember { mutableIntStateOf(initial.cornerRadius) }
    var topMargin by remember { mutableIntStateOf(initial.topMargin) }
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
                        title = "启用悬浮聊天顶栏",
                        summary = "把聊天顶栏改成悬浮胶囊，消息可从下方滑过",
                        onCheckedChange = {
                            enabled = it
                            sp.edit().putBoolean(FloatingChatTopBarSettings.KEY_ENABLE, it).apply()
                        }
                    )
                    if (enabled) {
                        InsetDivider()
                        SwitchRow(
                            checked = separatedPills,
                            title = "分离胶囊样式",
                            summary = "开启后返回、标题、更多拆成三个独立胶囊，关闭后合并为一条",
                            onCheckedChange = {
                                separatedPills = it
                                sp.edit().putBoolean(FloatingChatTopBarSettings.KEY_SEPARATED_PILLS, it).apply()
                            }
                        )
                        InsetDivider()
                        SwitchRow(
                            checked = extendStatusBar,
                            title = "状态栏透明",
                            summary = "去掉聊天页顶部状态栏底色，让画面延伸到屏幕最上方",
                            onCheckedChange = {
                                extendStatusBar = it
                                sp.edit().putBoolean(FloatingChatTopBarSettings.KEY_EXTEND_STATUS_BAR, it).apply()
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
                                sp.edit().putBoolean(FloatingChatTopBarSettings.KEY_GLASS, it).apply()
                            }
                        )
                        if (glassEnabled) {
                            InsetDivider()
                            FloatingTopBarSliderRow(
                                label = "模糊强度 ${blurRadius}dp",
                                value = blurRadius,
                                valueRange = FloatingChatTopBarSettings.MIN_BLUR_RADIUS..FloatingChatTopBarSettings.MAX_BLUR_RADIUS,
                                keyPoints = listOf(0f, 8f, 16f, 24f, 32f, 40f),
                                onValueChange = {
                                    blurRadius = FloatingChatTopBarSettings.normalizeBlurRadius(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatTopBarSettings.KEY_BLUR_RADIUS, blurRadius).apply()
                                }
                            )
                            InsetDivider()
                            FloatingTopBarSliderRow(
                                label = "边缘折射 ${refraction}dp",
                                value = refraction,
                                valueRange = FloatingChatTopBarSettings.MIN_REFRACTION..FloatingChatTopBarSettings.MAX_REFRACTION,
                                keyPoints = listOf(0f, 9f, 18f, 27f, 36f),
                                onValueChange = {
                                    refraction = FloatingChatTopBarSettings.normalizeRefraction(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatTopBarSettings.KEY_REFRACTION, refraction).apply()
                                }
                            )
                            InsetDivider()
                            FloatingTopBarSliderRow(
                                label = "表面不透明度 ${glassAlpha}%",
                                value = glassAlpha,
                                valueRange = FloatingChatTopBarSettings.MIN_GLASS_ALPHA..FloatingChatTopBarSettings.MAX_GLASS_ALPHA,
                                keyPoints = listOf(0f, 25f, 50f, 75f, 100f),
                                onValueChange = {
                                    glassAlpha = FloatingChatTopBarSettings.normalizeGlassAlpha(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatTopBarSettings.KEY_GLASS_ALPHA, glassAlpha).apply()
                                }
                            )
                            InsetDivider()
                            SwitchRow(
                                checked = dispersion,
                                title = "边缘色散",
                                summary = "给玻璃边缘加上细微彩边，会略微增加耗电",
                                onCheckedChange = {
                                    dispersion = it
                                    sp.edit().putBoolean(FloatingChatTopBarSettings.KEY_DISPERSION, it).apply()
                                }
                            )
                        } else {
                            InsetDivider()
                            FloatingTopBarSliderRow(
                                label = "背景不透明度 ${glassAlpha}%",
                                value = glassAlpha,
                                valueRange = FloatingChatTopBarSettings.MIN_GLASS_ALPHA..FloatingChatTopBarSettings.MAX_GLASS_ALPHA,
                                keyPoints = listOf(0f, 25f, 50f, 75f, 100f),
                                onValueChange = {
                                    glassAlpha = FloatingChatTopBarSettings.normalizeGlassAlpha(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(FloatingChatTopBarSettings.KEY_GLASS_ALPHA, glassAlpha).apply()
                                }
                            )
                        }
                    }
                }

                item { SmallTitle(text = "尺寸与间距") }
                item {
                    SettingsCard {
                        FloatingTopBarSliderRow(
                            label = "圆角 ${cornerRadius}dp",
                            value = cornerRadius,
                            valueRange = FloatingChatTopBarSettings.MIN_CORNER_RADIUS..FloatingChatTopBarSettings.MAX_CORNER_RADIUS,
                            keyPoints = listOf(8f, 13f, 18f, 23f, 28f),
                            onValueChange = {
                                cornerRadius = FloatingChatTopBarSettings.normalizeCornerRadius(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(FloatingChatTopBarSettings.KEY_CORNER_RADIUS, cornerRadius).apply()
                            }
                        )
                        InsetDivider()
                        FloatingTopBarSliderRow(
                            label = "顶部间距 ${topMargin}dp",
                            value = topMargin,
                            valueRange = FloatingChatTopBarSettings.MIN_TOP_MARGIN..FloatingChatTopBarSettings.MAX_TOP_MARGIN,
                            keyPoints = listOf(0f, 5f, 10f, 15f, 20f),
                            onValueChange = {
                                topMargin = FloatingChatTopBarSettings.normalizeTopMargin(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(FloatingChatTopBarSettings.KEY_TOP_MARGIN, topMargin).apply()
                            }
                        )
                        InsetDivider()
                        FloatingTopBarSliderRow(
                            label = "左右边距 ${sideMargin}dp",
                            value = sideMargin,
                            valueRange = FloatingChatTopBarSettings.MIN_SIDE_MARGIN..FloatingChatTopBarSettings.MAX_SIDE_MARGIN,
                            keyPoints = listOf(0f, 6f, 12f, 18f),
                            onValueChange = {
                                sideMargin = FloatingChatTopBarSettings.normalizeSideMargin(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(FloatingChatTopBarSettings.KEY_SIDE_MARGIN, sideMargin).apply()
                            }
                        )
                        InsetDivider()
                        ActionRow(
                            title = "恢复默认样式",
                            summary = "还原圆角、间距和玻璃参数",
                            onClick = {
                                FloatingChatTopBarSettings.resetVisualStyle(sp)
                                separatedPills = FloatingChatTopBarSettings.DEFAULT_SEPARATED_PILLS
                                extendStatusBar = FloatingChatTopBarSettings.DEFAULT_EXTEND_STATUS_BAR
                                glassEnabled = FloatingChatTopBarSettings.DEFAULT_GLASS
                                blurRadius = FloatingChatTopBarSettings.DEFAULT_BLUR_RADIUS
                                glassAlpha = FloatingChatTopBarSettings.DEFAULT_GLASS_ALPHA
                                refraction = FloatingChatTopBarSettings.DEFAULT_REFRACTION
                                dispersion = FloatingChatTopBarSettings.DEFAULT_DISPERSION
                                cornerRadius = FloatingChatTopBarSettings.DEFAULT_CORNER_RADIUS
                                topMargin = FloatingChatTopBarSettings.DEFAULT_TOP_MARGIN
                                sideMargin = FloatingChatTopBarSettings.DEFAULT_SIDE_MARGIN
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingTopBarSliderRow(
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
