// Adapted from compose-miuix-ui example (IosLiquidGlassNavigationBar) — Apache 2.0.

package h.Hchat.ui.miuix

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import h.Hchat.ui.miuix.liquid.InnerShadow
import h.Hchat.ui.miuix.liquid.innerShadow
import h.Hchat.ui.miuix.lens
import h.Hchat.ui.miuix.liquid.rememberCombinedBackdrop
import h.Hchat.ui.miuix.vibrancy
import h.Hchat.ui.miuix.animation.DampedDragAnimation
import h.Hchat.ui.miuix.animation.InteractiveHighlight
import androidx.compose.foundation.isSystemInDarkTheme
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.BloomStroke
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.highlight.LightPosition
import top.yukonga.miuix.kmp.blur.highlight.LightSource
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.sensor.rememberDeviceTilt
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

val LocalFloatingBottomBarTabScale = staticCompositionLocalOf { { 1f } }
private val LocalFloatingBottomBarItemClickable = staticCompositionLocalOf { true }

private val iosIndicatorSpecular: Highlight = Highlight(
    width = 0.75.dp,
    alpha = 1f,
    style = BloomStroke(
        color = Color.White.copy(alpha = 0.05f),
        innerBlurRadius = 1.2.dp,
        primaryLight = LightSource(
            position = LightPosition(0.5f, -0.3f, -0.05f),
            color = Color.White,
            intensity = 0.55f,
        ),
        secondaryLight = LightSource(
            position = LightPosition(0.5f, 0.8f, -0.5f),
            color = Color.White,
            intensity = 0.22f,
        ),
        dualPeak = true,
    ),
)

// Mirrors miuix-blur HighlightStyle's LIGHT_REF — keep in sync.
private const val LIGHT_REF_X = 0.5f
private const val LIGHT_REF_Y = 0.7f
private const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f // |g_xy| > 0.1, ≈ 6° tilt

/** Tracks gravity for a `dualPeak` highlight's primary light, with an extra UV-clockwise offset on top. */
@Composable
private fun rememberGravityRotatedHighlight(
    base: Highlight,
    extraDegrees: Float = 0f,
): Highlight {
    val baseStyle = base.style as BloomStroke
    val tilt by rememberDeviceTilt()
    val rotatedPrimary = remember(tilt, baseStyle.primaryLight, extraDegrees) {
        val basePrimary = baseStyle.primaryLight
        val gx = tilt.gravityX
        val gy = tilt.gravityY
        val gMagSq = gx * gx + gy * gy
        val (lx0, ly0) = if (gMagSq > GRAVITY_DIR_THRESHOLD_SQ) {
            val invMag = 1f / sqrt(gMagSq)
            (gx * invMag) to (gy * invMag)
        } else {
            0f to -1f
        }
        val rad = extraDegrees * PI / 180.0
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val lx = c * lx0 - s * ly0
        val ly = s * lx0 + c * ly0
        basePrimary.copy(
            position = LightPosition(
                x = LIGHT_REF_X + lx,
                y = LIGHT_REF_Y + ly,
                z = basePrimary.position.z,
            ),
        )
    }
    return remember(base, rotatedPrimary) {
        base.copy(style = baseStyle.copy(primaryLight = rotatedPrimary))
    }
}

@Composable
fun RowScope.FloatingBottomBarItem(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val scale = LocalFloatingBottomBarTabScale.current
    val clickable = LocalFloatingBottomBarItemClickable.current
    Column(
        modifier
            .clip(CircleShape)
            .then(
                if (clickable) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Tab,
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
            .fillMaxHeight()
            .weight(1f)
            .graphicsLayer {
                val scale = scale()
                scaleX = scale
                scaleY = scale
            },
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content
    )
}

@Composable
fun RowScope.FloatingBottomBarHorizontalItem(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val scale = LocalFloatingBottomBarTabScale.current
    val clickable = LocalFloatingBottomBarItemClickable.current
    Row(
        modifier
            .clip(CircleShape)
            .then(
                if (clickable) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Tab,
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
            .fillMaxHeight()
            .weight(1f)
            .graphicsLayer {
                val scale = scale()
                scaleX = scale
                scaleY = scale
            },
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
internal fun FloatingGlassBarSurface(
    backdrop: Backdrop,
    isBlurEnabled: Boolean,
    modifier: Modifier = Modifier,
    blurRadius: Dp = 4.dp,
    refractionHeight: Dp = 24.dp,
    refractionAmount: Dp = 24.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val effectiveBlurEnabled = isBlurEnabled && Build.VERSION.SDK_INT >= 33
    val isInDark = isSystemInDarkTheme()
    val pillShape = remember { CircleShape }
    val surfaceContainer = MiuixTheme.colorScheme.surfaceContainer
    val containerColor = if (effectiveBlurEnabled) surfaceContainer.copy(alpha = 0.4f) else surfaceContainer
    val highlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = -45f)

    Box(
        modifier = modifier
            .dropShadow(
                shape = pillShape,
                shadow = Shadow(
                    radius = 10.dp,
                    color = Color.Black,
                    alpha = if (isInDark) 0.2f else 0.1f,
                ),
            )
            .then(
                if (effectiveBlurEnabled) {
                    Modifier.drawBackdrop(
                        backdrop = backdrop,
                        shape = { pillShape },
                        effects = {
                            vibrancy()
                            blur(blurRadius.toPx(), blurRadius.toPx())
                            lens(
                                refractionHeight = refractionHeight.toPx(),
                                refractionAmount = refractionAmount.toPx(),
                            )
                        },
                        highlight = { highlight.copy(alpha = 0.75f) },
                        onDrawSurface = { drawRect(containerColor) },
                    )
                } else {
                    Modifier.background(containerColor, pillShape)
                }
            )
            .clip(pillShape)
            .padding(4.dp),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
fun FloatingBottomBar(
    modifier: Modifier = Modifier,
    selectedIndex: Int,
    onSelected: (index: Int) -> Unit,
    backdrop: Backdrop,
    tabsCount: Int,
    isBlurEnabled: Boolean = true,
    blurRadius: Dp = 4.dp,
    floating: Boolean = true,
    barHeight: Dp = 64.dp,
    indicatorHeight: Dp = 56.dp,
    refractionHeight: Dp = 24.dp,
    refractionAmount: Dp = 24.dp,
    overlayContent: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable RowScope.((Int) -> Unit) -> Unit
) {
    val effectiveBlurEnabled = isBlurEnabled && Build.VERSION.SDK_INT >= 33
    val isInDark = isSystemInDarkTheme()
    val pillShape = remember { CircleShape }
    val accentColor = MiuixTheme.colorScheme.primary
    val surfaceContainer = MiuixTheme.colorScheme.surfaceContainer
    val containerColor = if (effectiveBlurEnabled) surfaceContainer.copy(0.4f) else surfaceContainer

    val tabsBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    val currentOnSelected = rememberUpdatedState(onSelected)
    val externalSelectedIndex = selectedIndex.fastCoerceIn(0, tabsCount - 1)
    val currentExternalSelectedIndex = rememberUpdatedState(externalSelectedIndex)

    var tabWidthPx by remember { mutableFloatStateOf(0f) }
    var totalWidthPx by remember { mutableFloatStateOf(0f) }

    val offsetAnimation = remember { Animatable(0f) }
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset by remember(rubberBandPx) {
        derivedStateOf {
            if (totalWidthPx == 0f) {
                0f
            } else {
                val fraction = (offsetAnimation.value / totalWidthPx).fastCoerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }

    class DampedDragAnimationHolder {
        var instance: DampedDragAnimation? = null
    }

    val holder = remember { DampedDragAnimationHolder() }
    val pressedPillScale = if (indicatorHeight < 48.dp) 1.24f else 78f / 56f

    val dampedDragAnimation = remember(animationScope, tabsCount, density, isLtr, pressedPillScale) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = externalSelectedIndex.toFloat(),
            valueRange = 0f..(tabsCount - 1).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = pressedPillScale,
            canDrag = { offset ->
                val anim = holder.instance ?: return@DampedDragAnimation true
                if (tabWidthPx == 0f) return@DampedDragAnimation false

                val currentValue = anim.value
                val indicatorX = currentValue * tabWidthPx
                val padding = with(density) { 4.dp.toPx() }
                val globalTouchX = if (isLtr) {
                    padding + indicatorX + offset.x
                } else {
                    totalWidthPx - padding - tabWidthPx - indicatorX + offset.x
                }
                globalTouchX in 0f..totalWidthPx
            },
            onDragStarted = {},
            onDragStopped = {
                val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                val selectedBeforeStop = currentExternalSelectedIndex.value
                currentOnSelected.value(targetIndex)
                if (targetIndex == selectedBeforeStop) {
                    animationScope.launch {
                        animateToValue(targetIndex.toFloat())
                    }
                }
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { _, dragAmount ->
                if (tabWidthPx > 0) {
                    updateValue(
                        (targetValue + dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            }
        ).also { holder.instance = it }
    }

    val selectDirectly: (Int) -> Unit = remember(
        tabsCount
    ) {
        { requestedIndex ->
            val targetIndex = requestedIndex.fastCoerceIn(0, tabsCount - 1)
            currentOnSelected.value(targetIndex)
        }
    }

    LaunchedEffect(externalSelectedIndex, dampedDragAnimation) {
        if (abs(dampedDragAnimation.targetValue - externalSelectedIndex.toFloat()) > 0.001f ||
            abs(dampedDragAnimation.value - externalSelectedIndex) > 0.001f
        ) {
            dampedDragAnimation.animateToValue(externalSelectedIndex.toFloat())
            offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
        }
    }

    val interactiveHighlight = if (effectiveBlurEnabled) {
        remember(animationScope, tabWidthPx) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, _ ->
                    Offset(
                        if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset
                        else size.width - (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset,
                        size.height / 2f
                    )
                }
            )
        }
    } else {
        null
    }

    val baseHighlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = -45f)
    val pillHighlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = 90f)

    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)

    Box(
        modifier = if (floating) modifier.width(IntrinsicSize.Min) else modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            Modifier
                .onGloballyPositioned { coords ->
                    totalWidthPx = coords.size.width.toFloat()
                    val contentWidthPx = totalWidthPx - with(density) { 8.dp.toPx() }
                    tabWidthPx = (contentWidthPx / tabsCount).coerceAtLeast(0f)
                }
                .graphicsLayer { translationX = panelOffset }
                .dropShadow(
                    shape = pillShape,
                    shadow = Shadow(
                        radius = 10.dp,
                        color = Color.Black,
                        alpha = if (isInDark) 0.2f else 0.1f,
                    ),
                )
                .then(
                    if (effectiveBlurEnabled) {
                        Modifier.drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                vibrancy()
                                blur(blurRadius.toPx(), blurRadius.toPx())
                                lens(
                                    refractionHeight = refractionHeight.toPx(),
                                    refractionAmount = refractionAmount.toPx(),
                                )
                            },
                            highlight = { baseHighlight.copy(alpha = 0.75f) },
                            layerBlock = {
                                val width = size.width.coerceAtLeast(1f)
                                val s = lerp(1f, 1f + 16.dp.toPx() / width, dampedDragAnimation.pressProgress)
                                scaleX = s
                                scaleY = s
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                    } else {
                        Modifier.background(containerColor, pillShape)
                    }
                )
                .then(interactiveHighlight?.modifier ?: Modifier)
                .height(barHeight)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            content(selectDirectly)
        }

        if (effectiveBlurEnabled) {
            CompositionLocalProvider(
                LocalFloatingBottomBarTabScale provides {
                    lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
                },
                LocalFloatingBottomBarItemClickable provides false
            ) {
                Row(
                    Modifier
                        .clearAndSetSemantics {}
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .graphicsLayer { translationX = panelOffset }
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                vibrancy()
                                blur(blurRadius.toPx(), blurRadius.toPx())
                                lens(
                                    refractionHeight = refractionHeight.toPx(),
                                    refractionAmount = refractionAmount.toPx(),
                                )
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                        .then(interactiveHighlight?.modifier ?: Modifier)
                        .height(indicatorHeight)
                        .padding(horizontal = 4.dp)
                        .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    content(selectDirectly)
                }
            }
        }

        if (tabWidthPx > 0f) {
            val tabWidthDp = with(density) { tabWidthPx.toDp() }
            if (effectiveBlurEnabled) {
                Box(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .graphicsLayer {
                            val progressOffset = dampedDragAnimation.value * tabWidthPx
                            translationX = if (isLtr) progressOffset + panelOffset else -progressOffset + panelOffset
                        }
                        .then(interactiveHighlight?.gestureModifier ?: Modifier)
                        .then(dampedDragAnimation.modifier)
                        .drawBackdrop(
                            backdrop = combinedBackdrop,
                            shape = { pillShape },
                            effects = {
                                val progress = dampedDragAnimation.pressProgress
                                lens(
                                    refractionHeight = 10.dp.toPx() * progress,
                                    refractionAmount = 14.dp.toPx() * progress,
                                    depthEffect = true,
                                    chromaticAberration = 0.5f,
                                )
                            },
                            highlight = { pillHighlight.copy(alpha = dampedDragAnimation.pressProgress) },
                            layerBlock = {
                                scaleX = dampedDragAnimation.scaleX
                                scaleY = dampedDragAnimation.scaleY
                                val velocity = dampedDragAnimation.velocity / 10f
                                scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                                scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                            },
                            onDrawSurface = {
                                val progress = dampedDragAnimation.pressProgress
                                drawRect(
                                    color = if (!isInDark) Color.Black.copy(alpha = 0.1f) else Color.White.copy(alpha = 0.1f),
                                    alpha = 1f - progress,
                                )
                                drawRect(Color.Black.copy(alpha = 0.03f * progress))
                            },
                        )
                        .innerShadow(shape = pillShape) {
                            InnerShadow(
                                radius = 8.dp * dampedDragAnimation.pressProgress,
                                color = Color.Black.copy(alpha = 0.15f),
                                alpha = dampedDragAnimation.pressProgress,
                            )
                        }
                        .height(indicatorHeight)
                        .width(tabWidthDp)
                )
            } else {
                Box(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .graphicsLayer {
                            val progressOffset = dampedDragAnimation.value * tabWidthPx
                            translationX = if (isLtr) progressOffset + panelOffset else -progressOffset + panelOffset
                        }
                        .then(dampedDragAnimation.modifier)
                        .clip(pillShape)
                        .background(accentColor.copy(alpha = 0.15f), pillShape)
                        .height(indicatorHeight)
                        .width(tabWidthDp)
                )
            }
        }

        if (overlayContent != null) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .clearAndSetSemantics {}
                    .graphicsLayer { translationX = panelOffset }
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = overlayContent
            )
        }
    }
}

@Composable
fun ScrollableFloatingLiquidBar(
    modifier: Modifier = Modifier,
    selectedIndex: Int,
    onSelected: (index: Int) -> Unit,
    backdrop: Backdrop,
    tabsCount: Int,
    itemWidth: Dp = 76.dp,
    isBlurEnabled: Boolean = true,
    blurRadius: Dp = 4.dp,
    barHeight: Dp = 48.dp,
    indicatorHeight: Dp = 40.dp,
    refractionHeight: Dp = 16.dp,
    refractionAmount: Dp = 18.dp,
    overlayContent: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable RowScope.((Int) -> Unit) -> Unit
) {
    val effectiveBlurEnabled = isBlurEnabled && Build.VERSION.SDK_INT >= 33
    val isInDark = isSystemInDarkTheme()
    val pillShape = remember { CircleShape }
    val accentColor = MiuixTheme.colorScheme.primary
    val surfaceContainer = MiuixTheme.colorScheme.surfaceContainer
    val containerColor = if (effectiveBlurEnabled) surfaceContainer.copy(0.4f) else surfaceContainer

    val tabsBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val currentOnSelected = rememberUpdatedState(onSelected)
    val externalSelectedIndex = selectedIndex.fastCoerceIn(0, tabsCount - 1)
    val currentExternalSelectedIndex = rememberUpdatedState(externalSelectedIndex)

    val tabWidthPx = with(density) { itemWidth.toPx() }
    val contentWidthDp = itemWidth * tabsCount
    val totalContentWidthPx = tabWidthPx * tabsCount
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var isDraggingPill by remember { mutableStateOf(false) }

    val offsetAnimation = remember { Animatable(0f) }
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset by remember(rubberBandPx, viewportWidthPx) {
        derivedStateOf {
            if (viewportWidthPx <= 0) {
                0f
            } else {
                val fraction = (offsetAnimation.value / viewportWidthPx.toFloat()).fastCoerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }

    class DragHolder {
        var instance: DampedDragAnimation? = null
    }

    val holder = remember { DragHolder() }
    val pressedPillScale = if (indicatorHeight < 48.dp) 1.24f else 78f / 56f

    val dampedDragAnimation = remember(animationScope, tabsCount, tabWidthPx, isLtr, pressedPillScale) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = externalSelectedIndex.toFloat(),
            valueRange = 0f..(tabsCount - 1).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = pressedPillScale,
            canDrag = { offset ->
                val anim = holder.instance ?: return@DampedDragAnimation true
                if (tabWidthPx <= 0f) return@DampedDragAnimation false
                val indicatorX = anim.value * tabWidthPx
                val globalTouchX = if (isLtr) {
                    indicatorX + offset.x
                } else {
                    totalContentWidthPx - tabWidthPx - indicatorX + offset.x
                }
                globalTouchX in 0f..totalContentWidthPx
            },
            onDragStarted = { isDraggingPill = true },
            onDragStopped = {
                isDraggingPill = false
                val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                val selectedBeforeStop = currentExternalSelectedIndex.value
                currentOnSelected.value(targetIndex)
                if (targetIndex == selectedBeforeStop) {
                    animationScope.launch {
                        animateToValue(targetIndex.toFloat())
                    }
                }
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { _, dragAmount ->
                if (tabWidthPx > 0f) {
                    updateValue(
                        (targetValue + dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            }
        ).also { holder.instance = it }
    }

    val selectDirectly: (Int) -> Unit = remember(tabsCount) {
        { requestedIndex ->
            val targetIndex = requestedIndex.fastCoerceIn(0, tabsCount - 1)
            currentOnSelected.value(targetIndex)
        }
    }

    LaunchedEffect(externalSelectedIndex, dampedDragAnimation) {
        if (abs(dampedDragAnimation.targetValue - externalSelectedIndex.toFloat()) > 0.001f ||
            abs(dampedDragAnimation.value - externalSelectedIndex) > 0.001f
        ) {
            dampedDragAnimation.animateToValue(externalSelectedIndex.toFloat())
            offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
        }
    }

    LaunchedEffect(externalSelectedIndex, viewportWidthPx, tabWidthPx, isDraggingPill) {
        if (isDraggingPill || viewportWidthPx <= 0 || scrollState.maxValue <= 0) return@LaunchedEffect
        val targetCenter = (externalSelectedIndex + 0.5f) * tabWidthPx
        val targetScroll = (targetCenter - viewportWidthPx * 0.5f)
            .fastRoundToInt()
            .coerceIn(0, scrollState.maxValue)
        scrollState.animateScrollTo(
            value = targetScroll,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f)
        )
    }

    LaunchedEffect(isDraggingPill, viewportWidthPx, tabWidthPx, tabsCount) {
        if (!isDraggingPill || viewportWidthPx <= 0 || tabWidthPx <= 0f) return@LaunchedEffect
        val edgeZonePx = with(density) { 28.dp.toPx() }
        val maxStepPx = with(density) { 8.dp.toPx() }
        while (isActive && isDraggingPill) {
            withFrameNanos { }
            val maxScroll = scrollState.maxValue
            if (maxScroll <= 0) continue
            val currentLeft = dampedDragAnimation.value * tabWidthPx - scrollState.value
            val currentRight = currentLeft + tabWidthPx
            val panPx = when {
                currentRight > viewportWidthPx - edgeZonePx && scrollState.value < maxScroll -> {
                    val depth = ((currentRight - (viewportWidthPx - edgeZonePx)) / edgeZonePx).fastCoerceIn(0.25f, 1.5f)
                    (maxStepPx * depth).fastRoundToInt().coerceAtLeast(1)
                }
                currentLeft < edgeZonePx && scrollState.value > 0 -> {
                    val depth = ((edgeZonePx - currentLeft) / edgeZonePx).fastCoerceIn(0.25f, 1.5f)
                    -(maxStepPx * depth).fastRoundToInt().coerceAtLeast(1)
                }
                else -> 0
            }
            if (panPx != 0) {
                val before = scrollState.value
                scrollState.scrollTo((before + panPx).coerceIn(0, maxScroll))
                val moved = (scrollState.value - before).toFloat()
                if (moved != 0f) {
                    val dir = if (isLtr) 1f else -1f
                    dampedDragAnimation.updateValue(
                        (dampedDragAnimation.targetValue + moved / tabWidthPx * dir)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    )
                }
            }
        }
    }

    val interactiveHighlight = if (effectiveBlurEnabled) {
        remember(animationScope, tabWidthPx) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, _ ->
                    val localX = (dampedDragAnimation.value + 0.5f) * tabWidthPx - scrollState.value
                    Offset(
                        if (isLtr) localX + panelOffset else size.width - localX + panelOffset,
                        size.height / 2f
                    )
                }
            )
        }
    } else {
        null
    }

    val baseHighlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = -45f)
    val pillHighlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = 90f)
    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(barHeight)
                .graphicsLayer { translationX = panelOffset }
                .dropShadow(
                    shape = pillShape,
                    shadow = Shadow(
                        radius = 10.dp,
                        color = Color.Black,
                        alpha = if (isInDark) 0.2f else 0.1f,
                    ),
                )
                .then(
                    if (effectiveBlurEnabled) {
                        Modifier.drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                vibrancy()
                                blur(blurRadius.toPx(), blurRadius.toPx())
                                lens(
                                    refractionHeight = refractionHeight.toPx(),
                                    refractionAmount = refractionAmount.toPx(),
                                )
                            },
                            highlight = { baseHighlight.copy(alpha = 0.75f) },
                            layerBlock = {
                                val width = size.width.coerceAtLeast(1f)
                                val s = lerp(1f, 1f + 16.dp.toPx() / width, dampedDragAnimation.pressProgress)
                                scaleX = s
                                scaleY = s
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                    } else {
                        Modifier.background(containerColor, pillShape)
                    }
                )
                .then(interactiveHighlight?.modifier ?: Modifier)
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .padding(horizontal = 4.dp)
                .graphicsLayer { translationX = panelOffset }
                .onGloballyPositioned { viewportWidthPx = it.size.width }
                .horizontalScroll(scrollState, enabled = !isDraggingPill),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .width(contentWidthDp)
                    .height(barHeight),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier
                        .width(contentWidthDp)
                        .height(indicatorHeight),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    content(selectDirectly)
                }

                if (effectiveBlurEnabled) {
                    CompositionLocalProvider(
                        LocalFloatingBottomBarTabScale provides {
                            lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
                        },
                        LocalFloatingBottomBarItemClickable provides false
                    ) {
                        Row(
                            Modifier
                                .clearAndSetSemantics {}
                                .alpha(0f)
                                .layerBackdrop(tabsBackdrop)
                                .drawBackdrop(
                                    backdrop = backdrop,
                                    shape = { pillShape },
                                    effects = {
                                        vibrancy()
                                        blur(blurRadius.toPx(), blurRadius.toPx())
                                        lens(
                                            refractionHeight = refractionHeight.toPx(),
                                            refractionAmount = refractionAmount.toPx(),
                                        )
                                    },
                                    onDrawSurface = { drawRect(containerColor) },
                                )
                                .width(contentWidthDp)
                                .height(indicatorHeight)
                                .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            content(selectDirectly)
                        }
                    }
                }

                val pillConsumeModifier = Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val pointerId = down.id
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) break
                            if (change.position != change.previousPosition) {
                                change.consume()
                            }
                        }
                    }
                }

                Box(
                    Modifier
                        .graphicsLayer {
                            val progressOffset = dampedDragAnimation.value * tabWidthPx
                            translationX = if (isLtr) progressOffset else -progressOffset
                        }
                        .then(pillConsumeModifier)
                        .height(indicatorHeight)
                        .width(itemWidth)
                ) {
                    if (effectiveBlurEnabled) {
                        Box(
                            Modifier
                                .then(interactiveHighlight?.gestureModifier ?: Modifier)
                                .then(dampedDragAnimation.modifier)
                                .drawBackdrop(
                                    backdrop = combinedBackdrop,
                                    shape = { pillShape },
                                    effects = {
                                        val progress = dampedDragAnimation.pressProgress
                                        lens(
                                            refractionHeight = 10.dp.toPx() * progress,
                                            refractionAmount = 14.dp.toPx() * progress,
                                            depthEffect = true,
                                            chromaticAberration = 0.5f,
                                        )
                                    },
                                    highlight = { pillHighlight.copy(alpha = dampedDragAnimation.pressProgress) },
                                    layerBlock = {
                                        scaleX = dampedDragAnimation.scaleX
                                        scaleY = dampedDragAnimation.scaleY
                                        val velocity = dampedDragAnimation.velocity / 10f
                                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                                    },
                                    onDrawSurface = {
                                        val progress = dampedDragAnimation.pressProgress
                                        drawRect(
                                            color = if (!isInDark) Color.Black.copy(alpha = 0.1f) else Color.White.copy(alpha = 0.1f),
                                            alpha = 1f - progress,
                                        )
                                        drawRect(Color.Black.copy(alpha = 0.03f * progress))
                                    },
                                )
                                .innerShadow(shape = pillShape) {
                                    InnerShadow(
                                        radius = 8.dp * dampedDragAnimation.pressProgress,
                                        color = Color.Black.copy(alpha = 0.15f),
                                        alpha = dampedDragAnimation.pressProgress,
                                    )
                                }
                                .height(indicatorHeight)
                                .width(itemWidth)
                        )
                    } else {
                        Box(
                            Modifier
                                .then(dampedDragAnimation.modifier)
                                .clip(pillShape)
                                .background(accentColor.copy(alpha = 0.15f), pillShape)
                                .height(indicatorHeight)
                                .width(itemWidth)
                        )
                    }
                }

                if (overlayContent != null) {
                    Row(
                        modifier = Modifier
                            .width(contentWidthDp)
                            .height(indicatorHeight)
                            .clearAndSetSemantics {},
                        verticalAlignment = Alignment.CenterVertically,
                        content = overlayContent
                    )
                }
            }
        }
    }
}
