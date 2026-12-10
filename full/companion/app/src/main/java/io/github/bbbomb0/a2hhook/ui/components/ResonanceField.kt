// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.components

import android.app.Activity
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.ui.glass.LocalShaderEpoch
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import org.intellij.lang.annotations.Language
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import kotlin.math.PI

enum class ResonanceVisualMode(val shaderId: Float) {
    IDLE(0f),
    GLOBAL(1f),
    WHITELIST(2f),
    APPLYING(3f),
    ERROR(4f),
}

internal data class DisplayModeCandidate(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

/**
 * Selects the lowest display mode at the current physical resolution whose refresh rate satisfies
 * `targetFps` (`>= targetFps - 0.5f`), falling back to the highest available mode at that resolution
 * if `targetFps` exceeds panel max (e.g. requesting 144 FPS on a 120 Hz screen).
 */
internal fun selectPreferredDisplayMode(
    modes: List<DisplayModeCandidate>,
    currentWidth: Int,
    currentHeight: Int,
    targetFps: Int,
): DisplayModeCandidate? {
    if (targetFps <= 0 || modes.isEmpty()) return null
    val sameRes = modes.filter { it.width == currentWidth && it.height == currentHeight }
        .ifEmpty { modes }
    val threshold = targetFps.toFloat() - 0.5f
    val matching = sameRes.filter { it.refreshRate >= threshold }
    return if (matching.isNotEmpty()) {
        matching.minByOrNull { it.refreshRate }
    } else {
        sameRes.maxByOrNull { it.refreshRate }
    }
}

/**
 * Fractional phase-locked frame accumulator governing BOTH ambient acoustic waves and tap ripples.
 * Unlike `lastEmitNs = nowNs` quantization (which collapses 90 FPS -> 60 FPS on 120 Hz panels and
 * 45 FPS -> 30 FPS on 60 Hz panels), advancing `nextTargetNs += periodNs` delivers exact average
 * 30 / 45 / 60 / 90 / 120 / 144 FPS with automatic catch-up after pauses or stalls.
 */
internal class ResonanceFramePacer(val effectiveFps: Int) {
    val periodNs: Long = resonanceFramePeriodNs(effectiveFps)
    private val toleranceNs: Long = if (periodNs > 0L) {
        minOf((periodNs * 0.35).toLong(), 3_000_000L)
    } else {
        0L
    }
    private var nextTargetNs: Long = Long.MIN_VALUE
    private var lastEmitNs: Long = Long.MIN_VALUE

    /**
     * Evaluates a VSync frame timestamp in nanoseconds.
     * Returns physics `dtSec` (`>= 0f`) when this frame should advance & draw, or `-1f` to skip
     * cleanly without touching Compose state (0 wasted GPU work).
     */
    fun onFrame(nowNs: Long): Float {
        if (periodNs <= 0L) return -1f
        if (nextTargetNs == Long.MIN_VALUE) {
            nextTargetNs = nowNs + periodNs
            lastEmitNs = nowNs
            return 0f
        }
        if (nowNs + toleranceNs < nextTargetNs) {
            return -1f
        }
        nextTargetNs += periodNs
        if (nowNs - nextTargetNs > periodNs * 2L) {
            nextTargetNs = nowNs + periodNs
        }
        val dtSec = ((nowNs - lastEmitNs) * 1e-9f).coerceIn(0f, RESONANCE_MAX_DT_SEC)
        lastEmitNs = nowNs
        return dtSec
    }
}

internal class ResonanceRippleRingBuffer(
    val capacity: Int = MAX_CONCURRENT_RIPPLES,
    val maxAgeSec: Float = RIPPLE_MAX_AGE_SEC,
) {
    private val data = FloatArray(capacity * 4) { idx ->
        when (idx % 4) {
            0, 1 -> 0.5f
            2 -> -1f
            else -> 0f
        }
    }

    private var activeSlots: Int = 0

    fun spawn(normX: Float, normY: Float, strength: Float = 1f): Int {
        var targetSlot = -1
        var oldestSlot = 0
        var oldestAge = -1f
        for (i in 0 until capacity) {
            val age = data[i * 4 + 2]
            if (age < 0f || age >= maxAgeSec) {
                targetSlot = i
                break
            }
            if (age > oldestAge) {
                oldestAge = age
                oldestSlot = i
            }
        }
        val slot = if (targetSlot >= 0) targetSlot else oldestSlot
        val base = slot * 4
        val wasInactive = data[base + 2] < 0f || data[base + 2] >= maxAgeSec
        data[base] = normX.coerceIn(0f, 1f)
        data[base + 1] = normY.coerceIn(0f, 1f)
        data[base + 2] = 0f
        data[base + 3] = strength.coerceIn(0.4f, 1.35f)
        if (wasInactive) {
            activeSlots = (activeSlots + 1).coerceAtMost(capacity)
        }
        return slot
    }

    fun advance(dtSec: Float) {
        if (dtSec <= 0f || activeSlots == 0) return
        var active = 0
        for (i in 0 until capacity) {
            val ageIdx = i * 4 + 2
            val age = data[ageIdx]
            if (age >= 0f) {
                val next = age + dtSec
                if (next > maxAgeSec) {
                    data[ageIdx] = -1f
                } else {
                    data[ageIdx] = next
                    active++
                }
            }
        }
        activeSlots = active
    }

    fun clear() {
        for (i in 0 until capacity) {
            data[i * 4 + 2] = -1f
        }
        activeSlots = 0
    }

    fun activeCount(): Int = activeSlots
    fun x(slot: Int): Float = data[slot * 4]
    fun y(slot: Int): Float = data[slot * 4 + 1]
    fun age(slot: Int): Float = data[slot * 4 + 2]
    fun strength(slot: Int): Float = data[slot * 4 + 3]

    companion object {
        const val MAX_CONCURRENT_RIPPLES = 8
        const val RIPPLE_MAX_AGE_SEC = 2.45f
    }
}

private class ResonanceFrameHolder {
    var phaseRad: Float = INITIAL_STATIC_PHASE
    var frameSeq by mutableIntStateOf(0)
    var viewWidth: Float = 1f
    var viewHeight: Float = 1f
    var lastUploadedRippleActive: Boolean = true
    val ripples = ResonanceRippleRingBuffer()

    companion object {
        const val INITIAL_STATIC_PHASE = 1.85f
    }
}

internal const val RESONANCE_PHASE_WRAP_RAD = (PI * 200.0).toFloat()
internal const val RESONANCE_MAX_DT_SEC = 0.05f
internal const val RESONANCE_VSYNC_TOLERANCE_NS = 1_500_000L

/** Nominal nanosecond period for a ripple FPS tier (`<= 0` means paused / 0 Hz). */
internal fun resonanceFramePeriodNs(effectiveFps: Int): Long {
    if (effectiveFps <= 0) return -1L
    return (1_000_000_000.0 / effectiveFps.toDouble()).toLong()
}

/** Nominal VSync gate interval kept for diagnostic inspection (`period - 1.5 ms`). */
internal fun resonanceFrameGateNs(effectiveFps: Int): Long {
    val period = resonanceFramePeriodNs(effectiveFps)
    if (period < 0L) return -1L
    return (period - RESONANCE_VSYNC_TOLERANCE_NS).coerceAtLeast(0L)
}

/**
 * Unified animation clock predicate:
 * - `effectiveFps <= 0` (ripple OFF or reduceMotion): strictly 0 Hz static field for BOTH ambient waves & ripples.
 * - `effectiveFps > 0`: BOTH continuous ambient acoustic waves AND tap shockwaves advance together on
 *   the exact same `effectiveFps` clock (pauses automatically when off-tab or backgrounded).
 */
internal fun shouldAnimateResonance(
    @Suppress("UNUSED_PARAMETER") mode: ResonanceVisualMode,
    @Suppress("UNUSED_PARAMETER") hasRipples: Boolean,
    effectiveFps: Int,
): Boolean = effectiveFps > 0

/**
 * Angular phase speed (rad/s) calibrated so ambient acoustic contours glide with clearly perceptible
 * fluidity across 30 / 45 / 60 / 90 / 120 / 144 FPS while staying calm in IDLE and energetic when live.
 */
internal fun resonancePhaseSpeed(mode: ResonanceVisualMode, energy: Float): Float {
    val e = energy.coerceIn(0f, 1f)
    return when (mode) {
        ResonanceVisualMode.APPLYING -> 2.65f
        ResonanceVisualMode.IDLE -> 1.20f
        ResonanceVisualMode.ERROR -> 1.30f
        ResonanceVisualMode.GLOBAL, ResonanceVisualMode.WHITELIST -> 1.60f + e * 1.25f
    }
}

/** C1-continuous monotonic phase integrator with `dt <= 50 ms` clamp (resumes cleanly after backgrounding). */
internal fun advanceResonancePhase(currentPhaseRad: Float, dtSec: Float, speed: Float): Float {
    val clampedDt = dtSec.coerceIn(0f, RESONANCE_MAX_DT_SEC)
    val safeSpeed = speed.coerceAtLeast(0f)
    return (currentPhaseRad + clampedDt * safeSpeed) % RESONANCE_PHASE_WRAP_RAD
}

/** Concise descriptor shown in Settings for each of the 6 high-refresh ripple tiers. */
fun rippleFpsTierCaption(fps: Int): String = when (fps) {
    30 -> "30 FPS · 省电续航"
    45 -> "45 FPS · 均衡节能"
    60 -> "60 FPS · 流畅均衡"
    90 -> "90 FPS · 高刷丝滑"
    120 -> "120 FPS · 原生高刷"
    144 -> "144 FPS · 满血高刷"
    else -> "${AppearancePreferences.sanitizeRippleFps(fps)} FPS"
}

private val RIPPLE_UNIFORM_NAMES = arrayOf(
    "uRipple0", "uRipple1", "uRipple2", "uRipple3",
    "uRipple4", "uRipple5", "uRipple6", "uRipple7",
)

// Golden-ratio concentric acoustic rings for the 0 Hz static field
private val STATIC_RING_FACTORS = floatArrayOf(0.24f, 0.44f, 0.65f, 0.86f)
private val STATIC_RING_STROKES = floatArrayOf(1.65f, 1.35f, 1.15f, 0.95f)

@Language("AGSL")
private const val RESONANCE_FIELD_AGSL = """
uniform float2 uResolution;
uniform float uPhase;
uniform float uEnergy;
uniform float uStateMode;
uniform float uRippleActive;
uniform float4 uRipple0;
uniform float4 uRipple1;
uniform float4 uRipple2;
uniform float4 uRipple3;
uniform float4 uRipple4;
uniform float4 uRipple5;
uniform float4 uRipple6;
uniform float4 uRipple7;
uniform float3 uColorA;
uniform float3 uColorB;
uniform float3 uColorC;
uniform float3 uBgColor;
uniform float uBgAlpha;

float3 evalRipple(float2 uv, float2 uvScale, float4 r) {
    float age = r.z;
    if (age < 0.0 || age > 2.45) {
        return float3(0.0);
    }
    float2 touchVec = (uv - r.xy) * uvScale;
    float waveRadius = age * 1.16;
    float maxReach = waveRadius + 0.40;
    float distSq = dot(touchVec, touchVec);
    if (distSq > maxReach * maxReach) {
        return float3(0.0);
    }
    float touchDist = sqrt(distSq);
    float ringDelta = touchDist - waveRadius;
    float attack = smoothstep(0.0, 0.032, age);
    float env = exp(-age * 2.12) * (0.40 + 0.60 * attack) * r.w;
    float crest = exp(-ringDelta * ringDelta * 390.0) * env * 1.18;
    float echoDelta = touchDist - waveRadius * 0.74;
    float trail = exp(-echoDelta * echoDelta * 145.0) * env * 0.44 +
                  exp(-abs(touchDist - waveRadius * 0.56) * 24.0) * env * 0.24;
    float flash = exp(-distSq * 42.0) * exp(-age * 9.5) * r.w * 0.65;
    return float3(crest, trail, flash);
}

half4 main(float2 fragCoord) {
    float2 res = max(uResolution, float2(1.0));
    float2 uv = fragCoord / res;
    float2 uvScale = float2(res.x / res.y, 1.0);
    float2 centered = (uv - float2(0.50, 0.45)) * uvScale;
    float distSq = dot(centered, centered);
    float dist = sqrt(distSq);
    float angle = atan(centered.y, centered.x);

    // Pre-integrated monotonic phase from Kotlin (zero rewind on energy transitions!)
    float p = uPhase;
    float freq = (uStateMode == 1.0) ? 16.0 : ((uStateMode == 2.0) ? 13.6 : 11.4);

    // Multi-harmonic concentric acoustic interference with silky fluid phase flow
    float h3 = sin(angle * 3.0 + p * 0.86) * 0.042 * (0.45 + uEnergy);
    float h5 = cos(angle * 5.0 - p * 0.58 + dist * 2.4) * 0.018 * (0.30 + uEnergy * 0.85);
    float wave1 = sin(dist * freq - p * 2.55 + (h3 + h5) * 8.4);
    float wave2 = sin(dist * (freq * 0.56) + p * 1.55 - sin(angle * 2.0 - p * 0.48) * 0.54);
    float rings = smoothstep(0.28, 0.98, 0.5 + 0.5 * wave1) * exp(-dist * 1.72);
    float caustic = (0.5 + 0.5 * wave2) * exp(-dist * 1.28);

    // Silky fine outward-gliding acoustic isobar contours (clearly perceptible across FPS tiers!)
    float c = max(0.0, 1.0 - abs(fract(dist * 4.8 - p * 0.28) - 0.5) * 2.0);
    float c2 = c * c;
    float c4 = c2 * c2;
    float contour = (c4 * c4 * c) * exp(-dist * 1.38);

    // Secondary delicate outer harmonic ring
    float cSub = max(0.0, 1.0 - abs(fract(dist * 2.4 - p * 0.15 + 0.35) - 0.5) * 2.0);
    float cSub4 = (cSub * cSub) * (cSub * cSub);
    float subContour = (cSub4 * cSub4) * exp(-dist * 1.08) * 0.52;

    // Breathing central resonator core + smooth orbital aura lobe
    float breathe = 0.76 + 0.24 * sin(p * 1.42);
    float core = exp(-distSq * (2.90 - uEnergy * 0.72)) * (0.36 + 0.30 * uEnergy) * breathe;
    float2 auraOffset = float2(0.25 * cos(p * 0.44), -0.14 + 0.10 * sin(p * 0.52));
    float2 auraVec = centered - auraOffset;
    float auraBloom = exp(-dot(auraVec, auraVec) * 2.40) * (0.20 + 0.16 * uEnergy);

    // Upper-right specular acoustic glint
    float arcMask = smoothstep(-0.2, 0.85, uv.x) * exp(-uv.y * 3.8);
    float arcRim = exp(-pow(dist - 0.52, 2.0) * 68.0) * arcMask * (0.22 + 0.15 * uEnergy);

    // Responsive dual-ring tap shockwaves stepped on the exact same clock
    float shockwave = 0.0;
    float shockTrail = 0.0;
    float shockFlash = 0.0;
    if (uRippleActive > 0.5) {
        float3 rippleSum = float3(0.0);
        rippleSum += evalRipple(uv, uvScale, uRipple0);
        rippleSum += evalRipple(uv, uvScale, uRipple1);
        rippleSum += evalRipple(uv, uvScale, uRipple2);
        rippleSum += evalRipple(uv, uvScale, uRipple3);
        rippleSum += evalRipple(uv, uvScale, uRipple4);
        rippleSum += evalRipple(uv, uvScale, uRipple5);
        rippleSum += evalRipple(uv, uvScale, uRipple6);
        rippleSum += evalRipple(uv, uvScale, uRipple7);
        shockwave = 1.0 - exp(-rippleSum.x * 1.18);
        shockTrail = 1.0 - exp(-rippleSum.y * 1.26);
        shockFlash = 1.0 - exp(-rippleSum.z * 1.15);
    }

    // Tri-color harmonic blend (uColorA primary, uColorB harmonic, uColorC aura)
    float mixAB = clamp(0.5 + 0.5 * sin(dist * 3.4 - p * 0.68 + angle), 0.0, 1.0);
    float mixC = clamp(0.5 + 0.5 * cos(dist * 2.2 + p * 0.42 - angle * 1.5), 0.0, 1.0) * 0.44;
    float3 accent = mix(mix(uColorA, uColorB, mixAB), uColorC, mixC);

    float intensityScale = (uStateMode == 0.0) ? 0.52 : ((uStateMode == 4.0) ? 0.72 : (0.72 + 0.36 * uEnergy));
    float bgLuma = dot(uBgColor, float3(0.299, 0.587, 0.114));
    float3 field = uBgColor;

    if (bgLuma > 0.55) {
        float3 deepAccent = mix(accent, accent * 0.74, 0.28);
        float washAlpha = clamp((core * 0.34 + caustic * 0.14 + auraBloom * 0.19) * intensityScale, 0.0, 0.26);
        field = mix(field, accent, washAlpha);
        field = mix(field, uColorC, clamp(auraBloom * 0.17 * intensityScale, 0.0, 0.13));
        float ringAlpha = clamp((rings * 0.22 + (contour + subContour) * (0.20 + 0.16 * uEnergy)) * intensityScale, 0.0, 0.38);
        field = mix(field, deepAccent, ringAlpha);
        field = mix(field, float3(1.0), clamp(arcRim * 0.52, 0.0, 0.26));
        if (uRippleActive > 0.5) {
            float shockAlpha = clamp(shockwave * 0.56 + shockTrail * 0.28 + shockFlash * 0.24, 0.0, 0.62);
            float3 shockTint = mix(uColorA * 0.82, mix(uColorB, uColorC, 0.35) * 0.78, 0.34);
            field = mix(field, shockTint, shockAlpha);
        }
        float topWash = exp(-uv.y * 5.0) * 0.048;
        field = mix(field, uColorA, topWash);
    } else {
        float darkScale = intensityScale * 0.78;
        field += accent * core * darkScale;
        field += uColorC * auraBloom * 0.48 * darkScale;
        field += mix(uColorA, uColorB, 0.38) * rings * 0.24 * darkScale;
        field += uColorB * caustic * 0.14 * darkScale;
        field += mix(uColorA, float3(1.0), 0.28) * (contour + subContour) * (0.19 + 0.16 * uEnergy) * darkScale;
        field += mix(uColorB, float3(1.0), 0.55) * arcRim * 0.28;
        if (uRippleActive > 0.5) {
            field += mix(uColorA, float3(1.0), 0.42) * shockwave * 0.78;
            field += mix(uColorB, uColorC, 0.40) * shockTrail * 0.68;
            field += mix(uColorA, float3(1.0), 0.55) * shockFlash * 0.38;
        }
        float topGlow = exp(-uv.y * 5.4) * 0.052;
        field += mix(uColorA, uColorC, 0.30) * topGlow;
    }

    // ±0.5/255 hash dither eliminates 8-bit OLED gradient banding in dark obsidian shadows
    float dither = fract(sin(dot(fragCoord, float2(12.9898, 78.233))) * 43758.5453) - 0.5;
    field = clamp(field + dither / 255.0, 0.0, 1.0);

    // Premultiplied alpha allows frosted translucency when custom background image is active
    float energyGlowAlpha = clamp((core * 0.22 + (contour + subContour) * 0.20 + shockwave * 0.45), 0.0, 0.25);
    float outAlpha = clamp(uBgAlpha + energyGlowAlpha * (1.0 - uBgAlpha), uBgAlpha, 1.0);
    return half4(field * outAlpha, outAlpha);
}
"""

private fun applyViewRequestedFrameRate(view: View, fps: Float) {
    if (Build.VERSION.SDK_INT >= 35) {
        runCatching {
            view.requestedFrameRate = fps
        }
    }
}

/**
 * 6-tier high-refresh-rate (`OFF` + `30/45/60/90/120/144` FPS) Mali Vulkan lifecycle-safe AGSL
 * acoustic resonance field:
 *
 * - Unified fractional phase-locked `ResonanceFramePacer` governs BOTH continuous ambient waves
 *   and tap shockwaves on the exact same FPS tier (`0` = 0 Hz static artful field).
 * - Selects exact `preferredDisplayModeId` + `preferredRefreshRate` + Android 15+/17
 *   `View.setRequestedFrameRate` while animating so HyperOS LTPO panels lock onto 90/120/144 Hz
 *   even hands-off, and cleanly resets to default when paused, backgrounded, or off-tab.
 * - Tapping NEVER cancels or restarts the `LaunchedEffect` animation loop (zero `window.attributes`
 *   flapping!).
 */
@Composable
fun ResonanceFieldBox(
    mode: ResonanceVisualMode,
    targetEnergy: Float,
    effectiveFps: Int,
    isActivePage: Boolean,
    onTapPulse: (energy: Float) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val semantic = AcousticTheme.colors
    val bgColor = semantic.cardSurface
    val shaderEpoch = LocalShaderEpoch.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val currentOnTapPulse by rememberUpdatedState(onTapPulse)

    val isStaticField = effectiveFps <= 0

    val colorA = when (mode) {
        ResonanceVisualMode.GLOBAL -> semantic.primary
        ResonanceVisualMode.WHITELIST -> semantic.primary
        ResonanceVisualMode.APPLYING -> semantic.warning
        ResonanceVisualMode.ERROR -> semantic.error
        ResonanceVisualMode.IDLE -> lerp(bgColor.copy(alpha = 1f), semantic.primary, 0.52f)
    }
    val colorB = when (mode) {
        ResonanceVisualMode.GLOBAL -> semantic.waveHarmonic
        ResonanceVisualMode.WHITELIST -> lerp(semantic.waveHarmonic, semantic.success, 0.42f)
        ResonanceVisualMode.APPLYING -> semantic.primary
        ResonanceVisualMode.ERROR -> semantic.warning
        ResonanceVisualMode.IDLE -> lerp(bgColor.copy(alpha = 1f), semantic.waveHarmonic, 0.42f)
    }
    val colorC = when (mode) {
        ResonanceVisualMode.GLOBAL -> semantic.waveAura
        ResonanceVisualMode.WHITELIST -> semantic.waveAura
        ResonanceVisualMode.APPLYING -> semantic.waveHarmonic
        ResonanceVisualMode.ERROR -> semantic.error
        ResonanceVisualMode.IDLE -> lerp(bgColor.copy(alpha = 1f), semantic.waveAura, 0.38f)
    }

    val energyState = animateFloatAsState(
        targetValue = targetEnergy.coerceIn(0f, 1f),
        animationSpec = AcousticMotion.defaultEffects(),
        label = "resonance_energy",
    )

    val holder = remember { ResonanceFrameHolder() }
    var isStarted by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> isStarted = true
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_PAUSE -> isStarted = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Clear stale tap ripples cleanly if user switches ripple animation OFF.
    LaunchedEffect(isStaticField) {
        if (isStaticField) {
            holder.ripples.clear()
            holder.lastUploadedRippleActive = false
        }
    }

    val runtimeShader = remember(shaderEpoch, isStaticField) {
        if (isStaticField || !isRuntimeShaderSupported()) {
            null
        } else {
            runCatching { RuntimeShader(RESONANCE_FIELD_AGSL) }.getOrNull()
        }
    }
    val shaderBrush = remember(runtimeShader) {
        runtimeShader?.let { ShaderBrush(it) }
    }

    val currentMode by rememberUpdatedState(mode)

    // Unified phase-locked clock + LTPO DisplayMode & Android 15+/17 View frame-rate hint.
    // Intentionally excludes tap counters from keys so tapping NEVER restarts the loop or flaps Window!
    LaunchedEffect(isStarted, isActivePage, effectiveFps, runtimeShader) {
        if (!isStarted || !isActivePage || effectiveFps <= 0 || runtimeShader == null) return@LaunchedEffect

        val window = (view.context as? Activity)?.window
        var appliedWindowVote = false
        if (window != null) {
            runCatching {
                val display = view.display ?: window.decorView.display
                val currentModeInfo = display?.mode
                val candidates = display?.supportedModes?.map { m ->
                    DisplayModeCandidate(
                        modeId = m.modeId,
                        width = m.physicalWidth,
                        height = m.physicalHeight,
                        refreshRate = m.refreshRate,
                    )
                }.orEmpty()
                val chosen = if (currentModeInfo != null && candidates.isNotEmpty()) {
                    selectPreferredDisplayMode(
                        modes = candidates,
                        currentWidth = currentModeInfo.physicalWidth,
                        currentHeight = currentModeInfo.physicalHeight,
                        targetFps = effectiveFps,
                    )
                } else {
                    null
                }
                val lp = window.attributes
                val desiredModeId = chosen?.modeId ?: 0
                val desiredRate = chosen?.refreshRate ?: effectiveFps.toFloat()
                if (lp.preferredDisplayModeId != desiredModeId || lp.preferredRefreshRate != desiredRate) {
                    lp.preferredDisplayModeId = desiredModeId
                    lp.preferredRefreshRate = desiredRate
                    window.attributes = lp
                }
                appliedWindowVote = true
            }
        }
        applyViewRequestedFrameRate(view, effectiveFps.toFloat())

        try {
            val pacer = ResonanceFramePacer(effectiveFps)
            while (true) {
                val nowNs = withFrameNanos { it }
                val dt = pacer.onFrame(nowNs)
                if (dt < 0f) continue

                val speed = resonancePhaseSpeed(currentMode, energyState.value)
                holder.ripples.advance(dt)
                holder.phaseRad = advanceResonancePhase(holder.phaseRad, dt, speed)
                holder.frameSeq++ // Single draw-phase state read — ZERO recompositions!
            }
        } finally {
            applyViewRequestedFrameRate(view, 0f)
            if (appliedWindowVote && window != null) {
                runCatching {
                    val lp = window.attributes
                    if (lp.preferredDisplayModeId != 0 || lp.preferredRefreshRate != 0f) {
                        lp.preferredDisplayModeId = 0
                        lp.preferredRefreshRate = 0f
                        window.attributes = lp
                    }
                }
            }
        }
    }

    val drawModifier = if (isStaticField || runtimeShader == null || shaderBrush == null) {
        // Elegant 0 Hz static harmonic acoustic field (3-layer glow + 4 golden-ratio rings + specular arc)
        Modifier.drawBehind {
            holder.viewWidth = size.width.coerceAtLeast(1f)
            holder.viewHeight = size.height.coerceAtLeast(1f)
            drawRect(bgColor)

            val center = Offset(size.width * 0.50f, size.height * 0.45f)
            val maxR = size.minDimension * 0.94f
            val isDark = semantic.isDark
            val modeScale = when (mode) {
                ResonanceVisualMode.IDLE -> 0.58f
                ResonanceVisualMode.ERROR -> 0.85f
                else -> 1.0f
            }

            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to colorA.copy(alpha = (if (isDark) 0.24f else 0.16f) * modeScale),
                    0.46f to colorB.copy(alpha = (if (isDark) 0.11f else 0.08f) * modeScale),
                    0.78f to colorC.copy(alpha = (if (isDark) 0.04f else 0.03f) * modeScale),
                    1.0f to Color.Transparent,
                    center = center,
                    radius = maxR,
                ),
                radius = maxR,
                center = center,
            )

            val auraCenter = Offset(size.width * 0.72f, size.height * 0.26f)
            val auraR = size.minDimension * 0.68f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colorC.copy(alpha = (if (isDark) 0.14f else 0.09f) * modeScale),
                        Color.Transparent,
                    ),
                    center = auraCenter,
                    radius = auraR,
                ),
                radius = auraR,
                center = auraCenter,
            )

            drawRect(
                brush = Brush.verticalGradient(
                    0.0f to colorA.copy(alpha = if (isDark) 0.055f else 0.042f),
                    0.38f to Color.Transparent,
                ),
            )

            val baseAlpha = (if (isDark) 0.20f else 0.22f) * modeScale
            for (idx in STATIC_RING_FACTORS.indices) {
                val ringColor = if (idx % 2 == 0) colorA else colorB
                val alpha = (baseAlpha * (1f - idx * 0.21f)).coerceAtLeast(0.04f)
                drawCircle(
                    color = ringColor.copy(alpha = alpha),
                    radius = maxR * STATIC_RING_FACTORS[idx],
                    center = center,
                    style = Stroke(width = STATIC_RING_STROKES[idx] * density * 0.55f),
                )
            }

            val arcRadius = maxR * STATIC_RING_FACTORS[1]
            drawArc(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = if (isDark) 0.22f else 0.58f),
                        Color.Transparent,
                    ),
                    start = Offset(center.x, center.y - arcRadius),
                    end = Offset(center.x + arcRadius, center.y),
                ),
                startAngle = -72f,
                sweepAngle = 64f,
                useCenter = false,
                topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                size = Size(arcRadius * 2f, arcRadius * 2f),
                style = Stroke(width = 1.6f * density * 0.65f, cap = StrokeCap.Round),
            )
        }
    } else {
        Modifier.drawBehind {
            @Suppress("UNUSED_VARIABLE")
            val seq = holder.frameSeq

            holder.viewWidth = size.width.coerceAtLeast(1f)
            holder.viewHeight = size.height.coerceAtLeast(1f)
            val ripples = holder.ripples
            val hasRipples = ripples.activeCount() > 0

            runtimeShader.setFloatUniform("uResolution", size.width, size.height)
            runtimeShader.setFloatUniform("uPhase", holder.phaseRad)
            runtimeShader.setFloatUniform("uEnergy", energyState.value)
            runtimeShader.setFloatUniform("uStateMode", mode.shaderId)
            runtimeShader.setFloatUniform("uRippleActive", if (hasRipples) 1f else 0f)

            if (hasRipples || holder.lastUploadedRippleActive) {
                for (i in 0 until ResonanceRippleRingBuffer.MAX_CONCURRENT_RIPPLES) {
                    runtimeShader.setFloatUniform(
                        RIPPLE_UNIFORM_NAMES[i],
                        ripples.x(i),
                        ripples.y(i),
                        ripples.age(i),
                        ripples.strength(i),
                    )
                }
                holder.lastUploadedRippleActive = hasRipples
            }

            runtimeShader.setFloatUniform("uColorA", colorA.red, colorA.green, colorA.blue)
            runtimeShader.setFloatUniform("uColorB", colorB.red, colorB.green, colorB.blue)
            runtimeShader.setFloatUniform("uColorC", colorC.red, colorC.green, colorC.blue)
            runtimeShader.setFloatUniform("uBgColor", bgColor.red, bgColor.green, bgColor.blue)
            runtimeShader.setFloatUniform("uBgAlpha", bgColor.alpha.coerceIn(0.45f, 1f))
            drawRect(brush = shaderBrush)
        }
    }

    Box(
        modifier = modifier
            .graphicsLayer { clip = true }
            .then(drawModifier)
            .pointerInput(holder, isStaticField) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { change ->
                            if (change.changedToDownIgnoreConsumed()) {
                                val energy = energyState.value
                                if (!isStaticField) {
                                    val pos = change.position
                                    holder.ripples.spawn(
                                        normX = pos.x / holder.viewWidth,
                                        normY = pos.y / holder.viewHeight,
                                        strength = 0.85f + 0.30f * energy,
                                    )
                                    holder.frameSeq++
                                }
                                currentOnTapPulse(energy)
                            }
                        }
                    }
                }
            },
        content = content,
    )
}
