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
import h.Hchat.hooks.items.liquidglassmenu.LiquidGlassMenuSettings
import h.Hchat.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun LiquidGlassMenuMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val sp = remember { LiquidGlassMenuSettings.preferences(context) }
    val initial = remember { LiquidGlassMenuSettings.read(sp) }
    val glassSupported = remember { Build.VERSION.SDK_INT >= 33 }

    var enabled by remember { mutableStateOf(initial.enabled) }
    var glassEnabled by remember { mutableStateOf(initial.glassEnabled) }
    var blurRadius by remember { mutableIntStateOf(initial.blurRadius) }
    var glassAlpha by remember { mutableIntStateOf(initial.glassAlpha) }
    var refraction by remember { mutableIntStateOf(initial.refraction) }
    var dispersion by remember { mutableStateOf(initial.dispersion) }
    var cornerRadius by remember { mutableIntStateOf(initial.cornerRadius) }
    var adaptiveLightMode by remember { mutableStateOf(initial.adaptiveLightMode) }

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
                        title = "启用液态玻璃长按菜单",
                        summary = "将聊天消息长按菜单与会话长按弹出菜单替换为液态玻璃悬浮卡片",
                        onCheckedChange = {
                            enabled = it
                            sp.edit().putBoolean(LiquidGlassMenuSettings.KEY_ENABLE, it).apply()
                        }
                    )
                    if (enabled) {
                        InsetDivider()
                        SwitchRow(
                            checked = adaptiveLightMode,
                            title = "浅色模式自适应白玻璃",
                            summary = "开启后在浅色模式下显示清透白玻璃与深色图文；关闭后始终保持深色熏黑玻璃",
                            onCheckedChange = {
                                adaptiveLightMode = it
                                sp.edit().putBoolean(LiquidGlassMenuSettings.KEY_ADAPTIVE_LIGHT_MODE, it).apply()
                            }
                        )
                    }
                }
            }

            if (enabled) {
                item { SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "玻璃效果") }
                item {
                    SettingsCard {
                        SwitchRow(
                            checked = glassEnabled,
                            title = "背景模糊与折射",
                            summary = if (glassSupported) {
                                "截取菜单下方实时画面并进行模糊与边缘折射，关闭后改用半透明光泽卡片"
                            } else {
                                "当前系统不支持 GPU 实时折射，将使用背景模糊与半透明光泽卡片"
                            },
                            onCheckedChange = {
                                glassEnabled = it
                                sp.edit().putBoolean(LiquidGlassMenuSettings.KEY_GLASS, it).apply()
                            }
                        )
                        if (glassEnabled) {
                            InsetDivider()
                            LiquidGlassSliderRow(
                                label = "模糊强度 ${blurRadius}dp",
                                value = blurRadius,
                                valueRange = LiquidGlassMenuSettings.MIN_BLUR_RADIUS..LiquidGlassMenuSettings.MAX_BLUR_RADIUS,
                                keyPoints = listOf(0f, 8f, 16f, 24f, 32f, 40f),
                                onValueChange = {
                                    blurRadius = LiquidGlassMenuSettings.normalizeBlurRadius(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(LiquidGlassMenuSettings.KEY_BLUR_RADIUS, blurRadius).apply()
                                }
                            )
                            InsetDivider()
                            LiquidGlassSliderRow(
                                label = "边缘折射 ${refraction}dp",
                                value = refraction,
                                valueRange = LiquidGlassMenuSettings.MIN_REFRACTION..LiquidGlassMenuSettings.MAX_REFRACTION,
                                keyPoints = listOf(0f, 9f, 18f, 27f, 36f),
                                onValueChange = {
                                    refraction = LiquidGlassMenuSettings.normalizeRefraction(it)
                                },
                                onValueChangeFinished = {
                                    sp.edit().putInt(LiquidGlassMenuSettings.KEY_REFRACTION, refraction).apply()
                                }
                            )
                            InsetDivider()
                            SwitchRow(
                                checked = dispersion,
                                title = "边缘色散",
                                summary = "给菜单玻璃边缘添加细微彩边光晕",
                                onCheckedChange = {
                                    dispersion = it
                                    sp.edit().putBoolean(LiquidGlassMenuSettings.KEY_DISPERSION, it).apply()
                                }
                            )
                        }
                        InsetDivider()
                        LiquidGlassSliderRow(
                            label = "表面不透明度 ${glassAlpha}%",
                            value = glassAlpha,
                            valueRange = LiquidGlassMenuSettings.MIN_GLASS_ALPHA..LiquidGlassMenuSettings.MAX_GLASS_ALPHA,
                            keyPoints = listOf(0f, 25f, 50f, 75f, 100f),
                            onValueChange = {
                                glassAlpha = LiquidGlassMenuSettings.normalizeGlassAlpha(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(LiquidGlassMenuSettings.KEY_GLASS_ALPHA, glassAlpha).apply()
                            }
                        )
                        InsetDivider()
                        LiquidGlassSliderRow(
                            label = "菜单圆角 ${cornerRadius}dp",
                            value = cornerRadius,
                            valueRange = LiquidGlassMenuSettings.MIN_CORNER_RADIUS..LiquidGlassMenuSettings.MAX_CORNER_RADIUS,
                            keyPoints = listOf(8f, 13f, 18f, 23f, 28f),
                            onValueChange = {
                                cornerRadius = LiquidGlassMenuSettings.normalizeCornerRadius(it)
                            },
                            onValueChangeFinished = {
                                sp.edit().putInt(LiquidGlassMenuSettings.KEY_CORNER_RADIUS, cornerRadius).apply()
                            }
                        )
                        InsetDivider()
                        ActionRow(
                            title = "恢复默认样式",
                            summary = "还原模糊强度、折射、透明度、圆角与浅色自适应",
                            onClick = {
                                LiquidGlassMenuSettings.resetVisualStyle(sp)
                                glassEnabled = LiquidGlassMenuSettings.DEFAULT_GLASS
                                blurRadius = LiquidGlassMenuSettings.DEFAULT_BLUR_RADIUS
                                glassAlpha = LiquidGlassMenuSettings.DEFAULT_GLASS_ALPHA
                                refraction = LiquidGlassMenuSettings.DEFAULT_REFRACTION
                                dispersion = LiquidGlassMenuSettings.DEFAULT_DISPERSION
                                cornerRadius = LiquidGlassMenuSettings.DEFAULT_CORNER_RADIUS
                                adaptiveLightMode = LiquidGlassMenuSettings.DEFAULT_ADAPTIVE_LIGHT_MODE
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LiquidGlassSliderRow(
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
