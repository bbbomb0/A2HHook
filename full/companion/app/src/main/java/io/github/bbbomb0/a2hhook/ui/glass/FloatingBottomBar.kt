// SPDX-License-Identifier: GPL-3.0-or-later
// Upstream Copyright (c) compose-miuix-ui contributors (IosLiquidGlassNavigationBar, Apache-2.0) & Kyant0 (AndroidLiquidGlass, Apache-2.0).
// Adapted from tiann/KernelSU (10efe6648aa52e0497bbd686f940832ad05848cf, GPL-3.0-or-later);
// 2D elastic jelly rubber-banding inspired by HatsuneMikuUwU/MikuRay (GPL-3.0-or-later).
// Modified 2026 by @bb_bomb (A2HHook).

package io.github.bbbomb0.a2hhook.ui.glass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.bbbomb0.a2hhook.data.TabNavigationMath
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.BackdropEffectScope
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.BloomStroke
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.highlight.LightPosition
import top.yukonga.miuix.kmp.blur.highlight.LightSource
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

val LocalFloatingBottomBarTabScale = staticCompositionLocalOf { { 1f } }

// Verbatim tiann/KernelSU dimensions (64.dp bar, 4.dp inset, 56.dp indicator pill)
private val BAR_HEIGHT = 64.dp
private val BAR_INNER_INSET = 4.dp
private val INDICATOR_HEIGHT = 56.dp // 64.dp - 2 * 4.dp inset
private const val DIAG_REVEAL_THRESHOLD = 0.004f

internal data class JellyScale2D(
    val scaleX: Float,
    val scaleY: Float,
)

/**
 * Pure-JVM unbounded-feel 2D elastic rubber-band & Poisson-coupled liquid jelly stretch physics
 * fusing `HatsuneMikuUwU/MikuRay`'s playful unconstrained 2D pull feel with `tiann/KernelSU`
 * Liquid Glass optics.
 *
 * Uses a C-infinity strictly monotonic hyperbolic + linear-residual curve:
 * `R(d; k, L, p, C_safe) = sign(d) * min(C_safe, (k*|d|*L)/(L + k*|d|) + p*|d|)`
 * so the dock NEVER slams into a frozen brick wall early and keeps yielding silkily as you pull!
 */
internal object ElasticBarPhysics {
    const val X_FOLLOW_K = 0.22f
    const val X_RESIDUAL_P = 0.048f
    const val X_KNEE_DP = 44f
    const val X_SAFE_CAP_DP = 78f

    const val Y_UP_FOLLOW_K = 0.24f
    const val Y_UP_RESIDUAL_P = 0.055f
    const val Y_UP_KNEE_DP = 72f
    const val Y_UP_SAFE_CAP_DP = 124f

    const val Y_DOWN_FOLLOW_K = 0.16f
    const val Y_DOWN_RESIDUAL_P = 0.022f
    const val Y_DOWN_KNEE_DP = 22f
    const val Y_DOWN_SAFE_CAP_DP = 28f

    const val MAX_JELLY_SCALE_X = 1.19f
    const val MAX_JELLY_SCALE_Y = 1.22f
    const val MIN_JELLY_SCALE_X = 0.95f
    const val MIN_JELLY_SCALE_Y = 0.94f

    /** Hyperbolic + residual rubber-band function (strictly monotonic until viewport-safe cap). */
    fun rubberBand(
        dragPx: Float,
        k: Float,
        kneePx: Float,
        residualP: Float,
        safeCapPx: Float,
    ): Float {
        if (!dragPx.isFinite() || dragPx == 0f || kneePx <= 0f || safeCapPx <= 0f) return 0f
        val ad = abs(dragPx)
        val kd = k * ad
        val hyper = (kd * kneePx) / (kneePx + kd)
        val raw = hyper + residualP * ad
        return dragPx.sign * min(safeCapPx, raw)
    }

    fun panelOffsetX(
        accumulatedDragX: Float,
        densityPxPerDp: Float,
    ): Float {
        val d = densityPxPerDp.coerceAtLeast(0.5f)
        return rubberBand(
            dragPx = accumulatedDragX,
            k = X_FOLLOW_K,
            kneePx = X_KNEE_DP * d,
            residualP = X_RESIDUAL_P,
            safeCapPx = X_SAFE_CAP_DP * d,
        )
    }

    fun panelOffsetY(
        accumulatedDragY: Float,
        densityPxPerDp: Float,
    ): Float {
        val d = densityPxPerDp.coerceAtLeast(0.5f)
        return if (accumulatedDragY < 0f) {
            rubberBand(
                dragPx = accumulatedDragY,
                k = Y_UP_FOLLOW_K,
                kneePx = Y_UP_KNEE_DP * d,
                residualP = Y_UP_RESIDUAL_P,
                safeCapPx = Y_UP_SAFE_CAP_DP * d,
            )
        } else {
            rubberBand(
                dragPx = accumulatedDragY,
                k = Y_DOWN_FOLLOW_K,
                kneePx = Y_DOWN_KNEE_DP * d,
                residualP = Y_DOWN_RESIDUAL_P,
                safeCapPx = Y_DOWN_SAFE_CAP_DP * d,
            )
        }
    }

    /**
     * Volume-aware Poisson-coupled 2D liquid jelly stretch:
     * pulling along X stretches X while gently slimming Y, and pulling along Y stretches Y while
     * gently slimming X — never abruptly kinked or clamped early.
     */
    fun jellyScale2D(
        pressProgress: Float,
        basePressScale: Float,
        accumulatedDragXPx: Float,
        accumulatedDragYPx: Float,
        barWidthPx: Float,
        barHeightPx: Float,
        subtle: Boolean = false,
    ): JellyScale2D {
        val p = pressProgress.coerceIn(0f, 1f)
        if (p <= 0.001f) return JellyScale2D(1f, 1f)
        val w = barWidthPx.coerceAtLeast(1f)
        val h = barHeightPx.coerceAtLeast(1f)
        val nx = abs(accumulatedDragXPx) / w
        val ny = abs(accumulatedDragYPx) / (2.0f * h)
        val ex = nx / (1f + 0.65f * nx)
        val ey = ny / (1f + 0.65f * ny)
        val mul = if (subtle) 0.55f else 1f
        val targetX = (basePressScale + (0.14f * ex - 0.036f * ey) * mul)
            .coerceIn(MIN_JELLY_SCALE_X, MAX_JELLY_SCALE_X)
        val targetY = (basePressScale + (0.17f * ey - 0.032f * ex) * mul)
            .coerceIn(MIN_JELLY_SCALE_Y, MAX_JELLY_SCALE_Y)
        return JellyScale2D(
            scaleX = lerp(1f, targetX, p),
            scaleY = lerp(1f, targetY, p),
        )
    }

    /** Returns true when a mostly vertical playful pull should lock the tab index against accidental flips. */
    fun isVerticalPlayPull(
        rawAccumXPx: Float,
        rawAccumYPx: Float,
        unitSlotPx: Float,
        verticalGuardThresholdPx: Float,
    ): Boolean {
        if (unitSlotPx <= 0f) return false
        return abs(rawAccumYPx) > verticalGuardThresholdPx && abs(rawAccumXPx) < 0.35f * unitSlotPx
    }
}

// Verbatim tiann/KernelSU BloomStroke specular highlight (0.12f, 2.0.dp, dualPeak = true)
private val iosIndicatorSpecular: Highlight = Highlight(
    width = 1.dp,
    alpha = 1f,
    style = BloomStroke(
        color = Color.White.copy(alpha = 0.12f),
        innerBlurRadius = 2.0.dp,
        primaryLight = LightSource(
            position = LightPosition(0.5f, -0.3f, -0.05f),
            color = Color.White,
            intensity = 1f,
        ),
        secondaryLight = LightSource(
            position = LightPosition(0.5f, 0.8f, -0.5f),
            color = Color.White,
            intensity = 0.40f,
        ),
        dualPeak = true,
    ),
)

private const val LIGHT_REF_X = 0.5f
private const val LIGHT_REF_Y = 0.7f
private const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f
private const val GRAVITY_ANGLE_STEP_RAD = (3.0 * PI / 180.0).toFloat()

private const val DEFAULT_GRAVITY_ANGLE_RAD = (-PI / 2).toFloat()
private const val TILT_SMOOTHING = 0.18f

private fun DrawScope.drawPillHairline(
    color: Color,
    strokeWidthPx: Float,
    insetPx: Float = strokeWidthPx * 0.5f,
) {
    val w = (size.width - insetPx * 2f).coerceAtLeast(0f)
    val h = (size.height - insetPx * 2f).coerceAtLeast(0f)
    if (w <= 0f || h <= 0f) return
    val radius = h * 0.5f
    drawRoundRect(
        color = color,
        topLeft = Offset(insetPx, insetPx),
        size = Size(w, h),
        cornerRadius = CornerRadius(radius, radius),
        style = Stroke(width = strokeWidthPx),
    )
}

private fun DrawScope.drawPillHairlineBrush(
    brush: Brush,
    strokeWidthPx: Float,
    alpha: Float = 1f,
    insetPx: Float = strokeWidthPx * 0.5f,
) {
    if (alpha <= 0.001f) return
    val w = (size.width - insetPx * 2f).coerceAtLeast(0f)
    val h = (size.height - insetPx * 2f).coerceAtLeast(0f)
    if (w <= 0f || h <= 0f) return
    val radius = h * 0.5f
    drawRoundRect(
        brush = brush,
        topLeft = Offset(insetPx, insetPx),
        size = Size(w, h),
        cornerRadius = CornerRadius(radius, radius),
        alpha = alpha,
        style = Stroke(width = strokeWidthPx),
    )
}

/**
 * Verbatim `tiann/KernelSU` outer glass optical pipeline:
 * - Standard: `40.dp` padding, `vibrancy(1.5f)`, crisp `4.dp` blur, `24.dp / 24.dp` lens!
 * - Subtle: `28.dp` padding, `vibrancy(1.3f)`, balanced `8.dp` blur, `12.dp / 12.dp` lens.
 */
private fun BackdropEffectScope.applyOuterGlassEffects(
    subtleGlass: Boolean,
) {
    if (subtleGlass) {
        padding = maxOf(padding, 28.dp.toPx())
        vibrancy(saturation = 1.30f)
        blur(8.dp.toPx(), 8.dp.toPx())
        lens(
            refractionHeight = 12.dp.toPx(),
            refractionAmount = 12.dp.toPx(),
        )
    } else {
        padding = maxOf(padding, 40.dp.toPx())
        vibrancy(saturation = 1.50f)
        blur(4.dp.toPx(), 4.dp.toPx())
        lens(
            refractionHeight = 24.dp.toPx(),
            refractionAmount = 24.dp.toPx(),
        )
    }
}

@Composable
private fun rememberResumedQuantizedGravityAngle(enabled: Boolean): State<Float> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val quantizedAngle = remember { mutableFloatStateOf(DEFAULT_GRAVITY_ANGLE_RAD) }

    DisposableEffect(context, lifecycleOwner, enabled) {
        if (!enabled) {
            quantizedAngle.floatValue = DEFAULT_GRAVITY_ANGLE_RAD
            return@DisposableEffect onDispose { }
        }
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (sensorManager == null || sensor == null) {
            return@DisposableEffect onDispose { }
        }

        val rotationMatrix = FloatArray(9)
        var smoothGravityX = 0f
        var smoothGravityY = 0f
        var initialized = false
        var registered = false

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                val gravityX = -rotationMatrix[6]
                val gravityY = -rotationMatrix[7]
                if (!initialized) {
                    smoothGravityX = gravityX
                    smoothGravityY = gravityY
                    initialized = true
                } else {
                    smoothGravityX += (gravityX - smoothGravityX) * TILT_SMOOTHING
                    smoothGravityY += (gravityY - smoothGravityY) * TILT_SMOOTHING
                }
                val magSq = smoothGravityX * smoothGravityX + smoothGravityY * smoothGravityY
                val nextAngle = if (magSq > GRAVITY_DIR_THRESHOLD_SQ) {
                    (atan2(smoothGravityY, smoothGravityX) / GRAVITY_ANGLE_STEP_RAD).roundToInt() * GRAVITY_ANGLE_STEP_RAD
                } else {
                    DEFAULT_GRAVITY_ANGLE_RAD
                }
                if (quantizedAngle.floatValue != nextAngle) {
                    quantizedAngle.floatValue = nextAngle
                }
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }

        fun register() {
            if (!registered) {
                sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                sensorManager.unregisterListener(listener)
                registered = false
                initialized = false
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> register()
                Lifecycle.Event.ON_PAUSE -> unregister()
                else -> Unit
            }
        }
        val lifecycle = lifecycleOwner.lifecycle
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            register()
        }

        onDispose {
            lifecycle.removeObserver(observer)
            unregister()
        }
    }

    return quantizedAngle
}

@Composable
private fun rememberGravityRotatedHighlight(
    base: Highlight,
    angle: State<Float>,
    extraDegrees: Float = 0f,
): State<Highlight> {
    val baseStyle = base.style as BloomStroke
    return remember(angle, base, extraDegrees) {
        derivedStateOf {
            val basePrimary = baseStyle.primaryLight
            val rad = angle.value + (extraDegrees * PI / 180.0).toFloat()
            base.copy(
                style = baseStyle.copy(
                    primaryLight = basePrimary.copy(
                        position = LightPosition(
                            x = LIGHT_REF_X + cos(rad),
                            y = LIGHT_REF_Y + sin(rad),
                            z = basePrimary.position.z,
                        ),
                    ),
                ),
            )
        }
    }
}

@Composable
fun RowScope.FloatingBottomBarItem(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    itemWeight: Float = 1f,
    revealProgress: Float = 1f,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scale = LocalFloatingBottomBarTabScale.current
    val safeWeight = itemWeight.coerceAtLeast(0.001f)
    val clampedReveal = revealProgress.coerceIn(0f, 1f)
    Column(
        modifier
            .semantics(mergeDescendants = true) {
                this.selected = selected
                role = Role.Tab
                onClick {
                    onClick()
                    true
                }
            }
            .onKeyEvent { event ->
                val activationKey = event.key == Key.Enter ||
                    event.key == Key.NumPadEnter || event.key == Key.Spacebar
                if (activationKey) {
                    if (event.type == KeyEventType.KeyUp) onClick()
                    true
                } else {
                    false
                }
            }
            .focusable()
            .fillMaxHeight()
            .weight(safeWeight)
            // Clip only while the 4th tab is actively morphing in/out so magnified tabs never clip.
            .then(if (clampedReveal < 0.999f) Modifier.clipToBounds() else Modifier)
            .graphicsLayer {
                val revealScale = lerp(0.74f, 1f, clampedReveal)
                val s = scale() * revealScale
                scaleX = s
                scaleY = s
                alpha = if (clampedReveal >= 0.999f) 1f else ((clampedReveal - 0.14f) / 0.86f).coerceIn(0f, 1f)
            },
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

/**
 * Verbatim `tiann/KernelSU` Liquid Glass Floating Bottom Bar fused with MikuRay-grade
 * unbounded-feel damped 2D elastic stretch:
 *
 * - Stationary outer gesture host (zero translation-feedback jitter!).
 * - Progressive hyperbolic 2D rubber-band (`X: 78dp, Y-up: 124dp, Y-down: 28dp`) + continuous
 *   Poisson-coupled liquid jelly stretch + lush overshoot spring return (`spring(0.48f, 310f)`).
 * - Smart vertical-play guard (vertical jelly play never flips tabs accidentally!).
 * - Double-tapping the active tab triggers smooth scroll-to-top via [onTabDoubleTap].
 * - Preserves 100% verbatim KernelSU Liquid Glass optics & C0 3<->4 morph.
 */
@Composable
fun FloatingBottomBar(
    modifier: Modifier = Modifier,
    selectedIndex: Int,
    onSelected: (index: Int) -> Unit,
    backdrop: Backdrop,
    tabsCount: Int,
    diagReveal: Float = if (tabsCount >= 4) 1f else 0f,
    isBlurEnabled: Boolean = true,
    subtleGlass: Boolean = false,
    reduceMotion: Boolean = false,
    onTabDoubleTap: ((index: Int) -> Unit)? = null,
    content: @Composable RowScope.((Int) -> Unit) -> Unit,
) {
    val shaderEpoch = LocalShaderEpoch.current
    val semantic = AcousticTheme.colors
    val tactile = LocalTactileEngine.current
    val isInDark = semantic.isDark
    val effectiveBlur = isBlurEnabled && !reduceMotion
    val pillShape = remember { CircleShape }
    val accentColor = MiuixTheme.colorScheme.primary
    val tabContentColor = MiuixTheme.colorScheme.onSurface
    val surfaceContainer = MiuixTheme.colorScheme.surfaceContainer

    // Verbatim KernelSU crystal translucency (0.40f dark / 0.42f light in Standard mode)
    val containerColor = when {
        !effectiveBlur -> if (isInDark) Color(0xFF1B1D22) else surfaceContainer
        subtleGlass -> surfaceContainer.copy(alpha = if (isInDark) 0.66f else 0.70f)
        else -> surfaceContainer.copy(alpha = if (isInDark) 0.40f else 0.42f)
    }
    val outerRimColor = when {
        isInDark -> semantic.glassRim.copy(alpha = if (subtleGlass) 0.12f else 0.14f)
        else -> semantic.glassRim.copy(alpha = 0.08f)
    }
    val topSheenBrush = remember(isInDark) {
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = if (isInDark) 0.24f else 0.85f),
            0.48f to Color.White.copy(alpha = if (isInDark) 0.05f else 0.18f),
            1.0f to Color.Transparent,
        )
    }
    val restingPillRimBrush = remember(semantic.glassRestingRimTop, isInDark) {
        Brush.verticalGradient(
            0.0f to semantic.glassRestingRimTop,
            0.55f to Color.White.copy(alpha = if (isInDark) 0.05f else 0.12f),
            1.0f to Color.Transparent,
        )
    }
    // Verbatim KSU droplet expansion: 78f / 56f (1.3929x) in Standard, 66f / 56f in Subtle
    val targetPressedScale = when {
        !effectiveBlur -> 1f
        subtleGlass -> 66f / 56f
        else -> 78f / 56f
    }

    val tabsBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()

    var totalWidthPx by remember { mutableFloatStateOf(0f) }
    val clampedReveal = diagReveal.coerceIn(0f, 1f)
    val showDiagSlot = clampedReveal > DIAG_REVEAL_THRESHOLD
    val effectiveReveal = if (showDiagSlot) clampedReveal else 0f
    val effectiveSlots = 3f + effectiveReveal
    val innerPadPx = with(density) { BAR_INNER_INSET.toPx() }
    val horizontalPadPx = innerPadPx * 2f
    val barHeightPx = with(density) { BAR_HEIGHT.toPx() }
    val unitSlotPx = ((totalWidthPx - horizontalPadPx) / effectiveSlots).coerceAtLeast(0f)
    val verticalGuardPx = with(density) { 56.dp.toPx() }
    val tapSlopPx = viewConfig.touchSlop

    // Synchronous zero-drop 2D elastic accumulators + lively overshoot spring return (0.48f, 310f)
    var isActivelyDragging by remember { mutableStateOf(false) }
    var rawAccumX by remember { mutableFloatStateOf(0f) }
    var rawAccumY by remember { mutableFloatStateOf(0f) }
    val dragOffsetXAnim = remember { Animatable(0f) }
    val dragOffsetYAnim = remember { Animatable(0f) }
    var reboundJob by remember { mutableStateOf<Job?>(null) }
    val jellyReturnSpring = remember {
        spring<Float>(dampingRatio = 0.48f, stiffness = 310f, visibilityThreshold = 0.5f)
    }

    val activeDragX by remember {
        derivedStateOf { if (isActivelyDragging) rawAccumX else dragOffsetXAnim.value }
    }
    val activeDragY by remember {
        derivedStateOf { if (isActivelyDragging) rawAccumY else dragOffsetYAnim.value }
    }
    val panelOffsetX by remember(density.density, reduceMotion) {
        derivedStateOf {
            if (reduceMotion) 0f else ElasticBarPhysics.panelOffsetX(activeDragX, density.density)
        }
    }
    val panelOffsetY by remember(density.density, reduceMotion) {
        derivedStateOf {
            if (reduceMotion) 0f else ElasticBarPhysics.panelOffsetY(activeDragY, density.density)
        }
    }

    var currentIndex by remember { mutableIntStateOf(selectedIndex) }
    var lastTabsCount by remember { mutableIntStateOf(tabsCount) }
    var hoveredDragIndex by remember { mutableIntStateOf(selectedIndex) }
    var dragStartTabIndex by remember { mutableIntStateOf(selectedIndex) }
    var downSlotIndex by remember { mutableIntStateOf(selectedIndex) }
    var cumulativeGestureDx by remember { mutableFloatStateOf(0f) }
    var cumulativeGestureDy by remember { mutableFloatStateOf(0f) }
    var maxGestureTravelSq by remember { mutableFloatStateOf(0f) }
    var lastActiveTapMs by remember { mutableLongStateOf(0L) }
    var lastActiveTapIndex by remember { mutableIntStateOf(-1) }

    val latestTabsCount by rememberUpdatedState(tabsCount)
    val latestUnitSlotPx by rememberUpdatedState(unitSlotPx)
    val latestReveal by rememberUpdatedState(effectiveReveal)
    val latestReduceMotion by rememberUpdatedState(reduceMotion)
    val latestTactile by rememberUpdatedState(tactile)
    val onSelectedUpdated by rememberUpdatedState(onSelected)
    val onTabDoubleTapUpdated by rememberUpdatedState(onTabDoubleTap)

    fun indexAt(positionX: Float): Int {
        val slotW = latestUnitSlotPx
        val count = latestTabsCount
        if (slotW <= 0f) return currentIndex.coerceIn(0, count - 1)
        val logicalX = if (isLtr) positionX else totalWidthPx - positionX
        val relSlot = (logicalX - innerPadPx) / slotW
        return if (count >= 4) {
            when {
                relSlot < 1f -> 0
                relSlot < 2f -> 1
                relSlot < 2f + latestReveal -> 2
                else -> 3
            }
        } else {
            when {
                relSlot < 1f -> 0
                relSlot < 2f + latestReveal * 0.5f -> 1
                else -> 2
            }
        }.coerceIn(0, count - 1)
    }

    fun releaseElasticPanel() {
        val startX = rawAccumX
        val startY = rawAccumY
        reboundJob?.cancel()
        reboundJob = animationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            dragOffsetXAnim.snapTo(startX)
            dragOffsetYAnim.snapTo(startY)
            isActivelyDragging = false
            launch { dragOffsetXAnim.animateTo(0f, jellyReturnSpring) }
            launch { dragOffsetYAnim.animateTo(0f, jellyReturnSpring) }
        }
    }

    val dampedDragAnimation = remember(animationScope, density, isLtr) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = selectedIndex.toFloat(),
            valueRange = 0f..(tabsCount - 1).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = targetPressedScale,
            canDrag = { true },
            onDragStarted = { position ->
                reboundJob?.cancel()
                rawAccumX = dragOffsetXAnim.value
                rawAccumY = dragOffsetYAnim.value
                isActivelyDragging = true
                cumulativeGestureDx = 0f
                cumulativeGestureDy = 0f
                maxGestureTravelSq = 0f
                dragStartTabIndex = currentIndex
                val idx = indexAt(position.x)
                downSlotIndex = idx
                hoveredDragIndex = idx
                if (latestReduceMotion) snapToQuiet(idx.toFloat()) else updateValue(idx.toFloat())
            },
            onDragStopped = {
                val count = latestTabsCount
                val verticalPlay = ElasticBarPhysics.isVerticalPlayPull(
                    rawAccumXPx = cumulativeGestureDx,
                    rawAccumYPx = cumulativeGestureDy,
                    unitSlotPx = latestUnitSlotPx,
                    verticalGuardThresholdPx = verticalGuardPx,
                )
                val targetIndex = if (verticalPlay) {
                    dragStartTabIndex.coerceIn(0, count - 1)
                } else {
                    targetValue.roundToInt().coerceIn(0, count - 1)
                }
                val isCleanTapOnActive = maxGestureTravelSq <= tapSlopPx * tapSlopPx &&
                    targetIndex == currentIndex &&
                    downSlotIndex == currentIndex
                if (currentIndex != targetIndex) {
                    currentIndex = targetIndex
                    lastActiveTapMs = 0L
                    lastActiveTapIndex = -1
                    onSelectedUpdated(targetIndex)
                } else if (isCleanTapOnActive) {
                    val nowMs = SystemClock.uptimeMillis()
                    if (lastActiveTapIndex == currentIndex && (nowMs - lastActiveTapMs) <= 360L) {
                        lastActiveTapMs = 0L
                        lastActiveTapIndex = -1
                        latestTactile?.modeSwitch()
                        onTabDoubleTapUpdated?.invoke(currentIndex)
                    } else {
                        lastActiveTapIndex = currentIndex
                        lastActiveTapMs = nowMs
                    }
                } else {
                    lastActiveTapMs = 0L
                    lastActiveTapIndex = -1
                }
                if (latestReduceMotion) snapToQuiet(targetIndex.toFloat()) else updateValue(targetIndex.toFloat())
                releaseElasticPanel()
            },
            onDragCancelled = {
                val clamped = currentIndex.coerceIn(0, latestTabsCount - 1).toFloat()
                if (latestReduceMotion) snapToQuiet(clamped) else updateValue(clamped)
                releaseElasticPanel()
            },
            onDrag = { _, dragAmount ->
                val slotW = latestUnitSlotPx
                val count = latestTabsCount
                if (slotW > 0f && (dragAmount.x != 0f || dragAmount.y != 0f)) {
                    cumulativeGestureDx += dragAmount.x
                    cumulativeGestureDy += dragAmount.y
                    val distSq = cumulativeGestureDx * cumulativeGestureDx + cumulativeGestureDy * cumulativeGestureDy
                    if (distSq > maxGestureTravelSq) maxGestureTravelSq = distSq

                    val dir = if (isLtr) 1f else -1f
                    val maxIdx = (count - 1).toFloat()
                    val verticalPlay = ElasticBarPhysics.isVerticalPlayPull(
                        rawAccumXPx = cumulativeGestureDx,
                        rawAccumYPx = cumulativeGestureDy,
                        unitSlotPx = slotW,
                        verticalGuardThresholdPx = verticalGuardPx,
                    )
                    val rawNext = if (verticalPlay) {
                        dragStartTabIndex.coerceIn(0, count - 1).toFloat()
                    } else {
                        targetValue + (dragAmount.x / slotW) * dir
                    }
                    val clampedVal = rawNext.coerceIn(0f, maxIdx)

                    // Real-time magnetic detent haptic tick on every tab-boundary crossing!
                    val nextHover = clampedVal.roundToInt().coerceIn(0, count - 1)
                    if (nextHover != hoveredDragIndex) {
                        hoveredDragIndex = nextHover
                        latestTactile?.tabSwitch()
                    }

                    if (latestReduceMotion) {
                        snapToQuiet(clampedVal)
                    } else {
                        updateValue(clampedVal)
                        // Unbounded-feel MikuRay 2D accumulation (synchronous, zero frame drop!)
                        val xGain = if (rawNext < 0f || rawNext > maxIdx) 1.15f else 0.48f
                        rawAccumX += dragAmount.x * xGain
                        rawAccumY += dragAmount.y
                    }
                }
            },
        )
    }

    // Keep valueRange & pressedScale live across 3 <-> 4 morphs and glass intensity changes.
    SideEffect {
        dampedDragAnimation.valueRange = 0f..(tabsCount - 1).toFloat()
        dampedDragAnimation.pressedScale = targetPressedScale
    }

    LaunchedEffect(selectedIndex, tabsCount, reduceMotion) {
        val countChanged = lastTabsCount != tabsCount
        lastTabsCount = tabsCount
        val clampedTarget = selectedIndex.coerceIn(0, tabsCount - 1)
        hoveredDragIndex = clampedTarget
        if (countChanged || reduceMotion) {
            currentIndex = clampedTarget
            dampedDragAnimation.snapToQuiet(clampedTarget.toFloat())
        } else if (currentIndex != clampedTarget) {
            currentIndex = clampedTarget
            dampedDragAnimation.animateToValue(clampedTarget.toFloat())
        }
    }

    fun activateTab(index: Int) {
        val count = latestTabsCount
        if (index !in 0 until count) return
        hoveredDragIndex = index
        if (currentIndex != index) {
            currentIndex = index
            onSelectedUpdated(index)
        }
        if (latestReduceMotion) {
            dampedDragAnimation.snapToQuiet(index.toFloat())
        } else {
            dampedDragAnimation.animateToValue(index.toFloat())
        }
    }

    val interactiveHighlight = remember(animationScope, dampedDragAnimation, shaderEpoch) {
        InteractiveHighlight(
            animationScope = animationScope,
            position = { size, _ ->
                val slotOffset = TabNavigationMath.slotOffsetForMorph(
                    value = dampedDragAnimation.value,
                    tabsCount = latestTabsCount,
                    diagReveal = latestReveal,
                )
                val cx = innerPadPx + (slotOffset + 0.5f) * latestUnitSlotPx
                Offset(
                    if (isLtr) cx else size.width - cx,
                    size.height / 2f,
                )
            },
        )
    }

    val gravityAngle = rememberResumedQuantizedGravityAngle(enabled = effectiveBlur)
    val baseHighlight = if (effectiveBlur) {
        rememberGravityRotatedHighlight(iosIndicatorSpecular, angle = gravityAngle, extraDegrees = -45f)
    } else {
        remember { mutableStateOf(iosIndicatorSpecular) }
    }
    val pillHighlight = if (effectiveBlur) {
        rememberGravityRotatedHighlight(iosIndicatorSpecular, angle = gravityAngle, extraDegrees = 90f)
    } else {
        remember { mutableStateOf(iosIndicatorSpecular) }
    }

    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)

    // Clean KSU-calibrated single dropShadow (10-12.dp, zero muddy heavy shadow!)
    val dropShadowRadius = if (effectiveBlur) 12.dp else 10.dp
    val dropShadowAlpha = if (isInDark) 0.24f else 0.10f
    val baseHighlightAlpha = if (subtleGlass) 0.55f else 0.75f
    val pressSwellDp = if (subtleGlass) 8.dp else 16.dp
    val enableOuterPressScale = effectiveBlur && !reduceMotion

    // STATIONARY outer gesture host: eliminates coordinate-space translation feedback jitter!
    // NO `.animateContentSize()` / `.clipToBounds()` here — 2D elastic float, shadows & 78/56 pill breathe freely!
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (effectiveBlur) interactiveHighlight.gestureModifier else Modifier)
            .then(dampedDragAnimation.modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        // [Layer 1] Base Liquid Glass Capsule (64.dp, 4.dp inner inset)
        Row(
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    totalWidthPx = coords.size.width.toFloat()
                }
                .graphicsLayer {
                    translationX = panelOffsetX
                    translationY = panelOffsetY
                }
                .selectableGroup()
                .dropShadow(
                    shape = pillShape,
                    shadow = Shadow(
                        radius = dropShadowRadius,
                        offset = DpOffset(0.dp, 3.dp),
                        color = Color.Black,
                        alpha = dropShadowAlpha,
                    ),
                )
                .then(
                    if (effectiveBlur) {
                        Modifier.drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                applyOuterGlassEffects(subtleGlass = subtleGlass)
                            },
                            highlight = { baseHighlight.value.copy(alpha = baseHighlightAlpha) },
                            layerBlock = {
                                if (enableOuterPressScale) {
                                    val w = size.width.coerceAtLeast(1f)
                                    val minPress = if (subtleGlass) 1.028f else 1.055f
                                    val basePress = max(minPress, 1f + pressSwellDp.toPx() / w)
                                    val jelly = ElasticBarPhysics.jellyScale2D(
                                        pressProgress = dampedDragAnimation.pressProgress,
                                        basePressScale = basePress,
                                        accumulatedDragXPx = activeDragX,
                                        accumulatedDragYPx = activeDragY,
                                        barWidthPx = w,
                                        barHeightPx = barHeightPx,
                                        subtle = subtleGlass,
                                    )
                                    scaleX = jelly.scaleX
                                    scaleY = jelly.scaleY
                                }
                            },
                            onDrawSurface = { drawRect(containerColor) },
                            onDrawFront = {
                                if (!isInDark) {
                                    drawPillHairlineBrush(
                                        brush = topSheenBrush,
                                        strokeWidthPx = 0.75.dp.toPx(),
                                        alpha = if (subtleGlass) 0.55f else 0.85f,
                                        insetPx = 1.0.dp.toPx(),
                                    )
                                }
                                drawPillHairline(
                                    color = outerRimColor,
                                    strokeWidthPx = 0.75.dp.toPx(),
                                )
                            },
                        )
                    } else {
                        Modifier
                            .background(containerColor, pillShape)
                            .border(width = 0.75.dp, color = outerRimColor, shape = pillShape)
                    },
                )
                .then(if (effectiveBlur) interactiveHighlight.modifier else Modifier)
                .height(BAR_HEIGHT)
                .padding(BAR_INNER_INSET),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalContentColor provides tabContentColor) {
                content(::activateTab)
            }
        }

        // [Layer 2] Off-screen accent-tinted Tab recording layer (EXACT 64.dp + 4.dp + 40.dp + 2D offset pixel-lock!)
        if (effectiveBlur) {
            CompositionLocalProvider(
                // Verbatim KernelSU 1.2f tab magnification inside the magnifying droplet!
                LocalFloatingBottomBarTabScale provides {
                    lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
                },
                LocalContentColor provides accentColor,
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics {}
                        .graphicsLayer {
                            translationX = panelOffsetX
                            translationY = panelOffsetY
                        }
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                applyOuterGlassEffects(subtleGlass = subtleGlass)
                            },
                            layerBlock = {
                                if (enableOuterPressScale) {
                                    val w = size.width.coerceAtLeast(1f)
                                    val minPress = if (subtleGlass) 1.028f else 1.055f
                                    val basePress = max(minPress, 1f + pressSwellDp.toPx() / w)
                                    val jelly = ElasticBarPhysics.jellyScale2D(
                                        pressProgress = dampedDragAnimation.pressProgress,
                                        basePressScale = basePress,
                                        accumulatedDragXPx = activeDragX,
                                        accumulatedDragYPx = activeDragY,
                                        barWidthPx = w,
                                        barHeightPx = barHeightPx,
                                        subtle = subtleGlass,
                                    )
                                    scaleX = jelly.scaleX
                                    scaleY = jelly.scaleY
                                }
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                        .then(interactiveHighlight.modifier)
                        .height(BAR_HEIGHT)
                        .padding(BAR_INNER_INSET),
                    verticalAlignment = Alignment.CenterVertically,
                    content = { content(::activateTab) },
                )
            }
        }

        // [Layer 3] Active Indicator / Magnifying Refraction Droplet (56.dp tall, 4.dp inset, 78/56 swell, 0.5f chromatic!)
        if (unitSlotPx > 0f) {
            val tabWidthDp = with(density) { unitSlotPx.toDp() }
            if (effectiveBlur) {
                Box(
                    Modifier
                        .padding(horizontal = BAR_INNER_INSET)
                        .graphicsLayer {
                            val slotOffset = TabNavigationMath.slotOffsetForMorph(
                                value = dampedDragAnimation.value,
                                tabsCount = tabsCount,
                                diagReveal = effectiveReveal,
                            )
                            val progressOffset = slotOffset * unitSlotPx
                            translationX = (if (isLtr) progressOffset else -progressOffset) + panelOffsetX
                            translationY = panelOffsetY
                        }
                        .drawBackdrop(
                            backdrop = combinedBackdrop,
                            shape = { pillShape },
                            effects = {
                                val p = dampedDragAnimation.pressProgress
                                if (p > 0.001f) {
                                    if (subtleGlass) {
                                        lens(
                                            refractionHeight = 6.dp.toPx() * p,
                                            refractionAmount = 8.dp.toPx() * p,
                                            depthEffect = false,
                                            chromaticAberration = 0.16f,
                                        )
                                    } else {
                                        // Verbatim KernelSU liquid droplet optics (10.dp / 14.dp, depthEffect=true, chromatic=0.5f)
                                        lens(
                                            refractionHeight = 10.dp.toPx() * p,
                                            refractionAmount = 14.dp.toPx() * p,
                                            depthEffect = true,
                                            chromaticAberration = 0.5f,
                                        )
                                    }
                                }
                            },
                            highlight = {
                                val p = dampedDragAnimation.pressProgress
                                pillHighlight.value.copy(alpha = if (subtleGlass) p * 0.65f else p)
                            },
                            layerBlock = {
                                // Verbatim KernelSU velocity squish (0.75f / 0.25f +/- 0.2f)
                                scaleX = dampedDragAnimation.scaleX
                                scaleY = dampedDragAnimation.scaleY
                                val velocity = dampedDragAnimation.velocity / 10f
                                scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                                scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                            },
                            onDrawSurface = {
                                val p = dampedDragAnimation.pressProgress
                                if (p < 0.999f) {
                                    drawRect(
                                        color = semantic.glassRestingPill,
                                        alpha = 1f - p,
                                    )
                                }
                                // Crystal-clear KSU pressed wash so lens refraction & chromatic halo shine vividly
                                if (p > 0.001f) {
                                    drawRect(
                                        color = if (isInDark) Color.Black else Color.White,
                                        alpha = (if (isInDark) 0.03f else 0.06f) * p,
                                    )
                                }
                            },
                            onDrawFront = {
                                val p = dampedDragAnimation.pressProgress
                                if (p < 0.999f) {
                                    drawPillHairlineBrush(
                                        brush = restingPillRimBrush,
                                        strokeWidthPx = 0.6.dp.toPx(),
                                        alpha = 1f - p,
                                    )
                                }
                                if (p > 0.001f && !isInDark) {
                                    drawPillHairline(
                                        color = Color(0xFF0F172A).copy(alpha = 0.07f * p),
                                        strokeWidthPx = 0.6.dp.toPx(),
                                    )
                                }
                            },
                        )
                        .innerShadow(shape = pillShape) {
                            val p = dampedDragAnimation.pressProgress
                            InnerShadow(
                                radius = (if (subtleGlass) 5.dp else 8.dp) * p,
                                color = Color.Black.copy(alpha = if (subtleGlass) 0.12f else 0.15f),
                                alpha = p,
                            )
                        }
                        .height(INDICATOR_HEIGHT)
                        .width(tabWidthDp),
                )
            } else {
                // Crisp solid / reduceMotion pill: retains full icon + Chinese label + exact 4.dp inset
                Box(
                    Modifier
                        .padding(horizontal = BAR_INNER_INSET)
                        .graphicsLayer {
                            val slotOffset = TabNavigationMath.slotOffsetForMorph(
                                value = dampedDragAnimation.value,
                                tabsCount = tabsCount,
                                diagReveal = effectiveReveal,
                            )
                            val progressOffset = slotOffset * unitSlotPx
                            translationX = (if (isLtr) progressOffset else -progressOffset) + panelOffsetX
                            translationY = panelOffsetY
                        }
                        .clip(pillShape)
                        .background(accentColor.copy(alpha = if (isInDark) 0.18f else 0.13f), pillShape)
                        .height(INDICATOR_HEIGHT)
                        .width(tabWidthDp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    CompositionLocalProvider(LocalContentColor provides accentColor) {
                        Row(
                            Modifier
                                .clearAndSetSemantics {}
                                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                .requiredWidth(with(density) { (totalWidthPx - horizontalPadPx).coerceAtLeast(0f).toDp() })
                                .height(INDICATOR_HEIGHT)
                                .graphicsLayer {
                                    val slotOffset = TabNavigationMath.slotOffsetForMorph(
                                        value = dampedDragAnimation.value,
                                        tabsCount = tabsCount,
                                        diagReveal = effectiveReveal,
                                    )
                                    val progressOffset = slotOffset * unitSlotPx
                                    translationX = if (isLtr) -progressOffset else progressOffset
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            content = { content(::activateTab) },
                        )
                    }
                }
            }
        }
    }
}
