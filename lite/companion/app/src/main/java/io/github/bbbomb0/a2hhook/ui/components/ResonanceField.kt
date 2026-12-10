// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.components

import android.graphics.RuntimeShader
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import org.intellij.lang.annotations.Language
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * State mode uniform mapping locked in CONTRACT_V2.md Section 5.1:
 * `0 = idle, 1 = global, 2 = whitelist, 3 = applying/resyncing, 4 = unsupported/error`.
 */
enum class ResonanceVisualMode(val shaderId: Float) {
    IDLE(0f),
    GLOBAL(1f),
    WHITELIST(2f),
    APPLYING(3f),
    ERROR(4f),
}

/**
 * Fixed-capacity ring buffer for concurrent AGSL touch shockwaves.
 * Zero per-tap or per-frame heap allocations; rapid taps spawn overlapping waves without
 * erasing in-flight ripples.
 */
internal class ResonanceRippleRingBuffer(
    val capacity: Int = MAX_CONCURRENT_RIPPLES,
    val maxAgeSec: Float = RIPPLE_MAX_AGE_SEC,
) {
    // Packed [x, y, age, strength] per slot; age < 0 means inactive.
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
    var timeSec by mutableFloatStateOf(0f)
    var viewWidth: Float = 1f
    var viewHeight: Float = 1f
    var lastUploadedRippleActive: Boolean = true
    val ripples = ResonanceRippleRingBuffer()
}

private val RIPPLE_UNIFORM_NAMES = arrayOf(
    "uRipple0",
    "uRipple1",
    "uRipple2",
    "uRipple3",
    "uRipple4",
    "uRipple5",
    "uRipple6",
    "uRipple7",
)

private val REDUCE_MOTION_RING_FACTORS = floatArrayOf(0.28f, 0.50f, 0.72f)

@Language("AGSL")
private const val RESONANCE_FIELD_AGSL = """
uniform float2 uResolution;
uniform float uTime;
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
uniform float3 uBgColor;

float2 evalRipple(float2 uv, float2 uvScale, float4 r) {
    float age = r.z;
    if (age < 0.0 || age > 2.45) {
        return float2(0.0);
    }
    float2 touchVec = (uv - r.xy) * uvScale;
    float waveRadius = age * 1.18;
    float maxReach = waveRadius + 0.36;
    float distSq = dot(touchVec, touchVec);
    if (distSq > maxReach * maxReach) {
        return float2(0.0);
    }
    float touchDist = sqrt(distSq);
    float ringDelta = touchDist - waveRadius;
    float attack = smoothstep(0.0, 0.035, age);
    float env = exp(-age * 2.18) * (0.38 + 0.62 * attack) * r.w;
    float crest = exp(-ringDelta * ringDelta * 340.0) * env * 1.12;
    float trail = exp(-abs(touchDist - waveRadius * 0.78) * 19.0) * env * 0.34;
    return float2(crest, trail);
}

half4 main(float2 fragCoord) {
    float2 res = max(uResolution, float2(1.0));
    float2 uv = fragCoord / res;
    float2 uvScale = float2(res.x / res.y, 1.0);
    float2 centered = (uv - float2(0.5, 0.46)) * uvScale;
    float distSq = dot(centered, centered);
    float dist = sqrt(distSq);
    float angle = atan(centered.y, centered.x);

    // State-aware speed and harmonic richness
    float speed = (uStateMode == 3.0) ? 2.4 : ((uStateMode == 0.0) ? 0.52 : (1.02 + uEnergy * 1.10));
    float freq = (uStateMode == 1.0) ? 16.5 : ((uStateMode == 2.0) ? 13.5 : 10.5);
    float t = uTime * speed;

    // Layered acoustic standing waves + angular phase modulation
    float harmonic = sin(angle * 3.0 + t * 0.65) * 0.042 * (0.4 + uEnergy);
    float wave1 = sin(dist * freq - t * 2.1 + harmonic * 7.5);
    float wave2 = sin(dist * (freq * 0.58) + t * 1.30 - sin(angle * 2.0 - t * 0.4) * 0.55);
    float rings = smoothstep(0.34, 0.98, 0.5 + 0.5 * wave1) * exp(-dist * 1.90);
    float caustic = (0.5 + 0.5 * wave2) * exp(-dist * 1.40);

    // Fine concentric acoustic contour lines (c^9 via squaring avoids pow/log2/exp2)
    float c = max(0.0, 1.0 - abs(fract(dist * 5.0 - t * 0.15) - 0.5) * 2.0);
    float c2 = c * c;
    float c4 = c2 * c2;
    float contour = (c4 * c4 * c) * exp(-dist * 1.50);

    // Soft core breathing bloom
    float breathe = 0.74 + 0.26 * sin(t * 1.35);
    float core = exp(-distSq * (3.1 - uEnergy * 0.75)) * (0.32 + 0.32 * uEnergy) * breathe;

    // Warp-coherent fast skip when no touch ripples are active
    float shockwave = 0.0;
    float shockTrail = 0.0;
    if (uRippleActive > 0.5) {
        float2 rippleSum = float2(0.0);
        rippleSum += evalRipple(uv, uvScale, uRipple0);
        rippleSum += evalRipple(uv, uvScale, uRipple1);
        rippleSum += evalRipple(uv, uvScale, uRipple2);
        rippleSum += evalRipple(uv, uvScale, uRipple3);
        rippleSum += evalRipple(uv, uvScale, uRipple4);
        rippleSum += evalRipple(uv, uvScale, uRipple5);
        rippleSum += evalRipple(uv, uvScale, uRipple6);
        rippleSum += evalRipple(uv, uvScale, uRipple7);
        shockwave = 1.0 - exp(-rippleSum.x * 1.15);
        shockTrail = 1.0 - exp(-rippleSum.y * 1.25);
    }

    // Blend OkLCH primary & harmonic palette (integer angle multiplier avoids atan ±pi seam)
    float colorMix = clamp(0.5 + 0.5 * sin(dist * 3.8 - t * 0.65 + angle), 0.0, 1.0);
    float3 accent = mix(uColorA, uColorB, colorMix);

    float intensityScale = (uStateMode == 0.0) ? 0.42 : ((uStateMode == 4.0) ? 0.68 : (0.66 + 0.38 * uEnergy));
    float bgLuma = dot(uBgColor, float3(0.299, 0.587, 0.114));
    float3 field = uBgColor;

    if (bgLuma > 0.55) {
        // HyperOS Light (#FFFFFF surfaceContainer): silky watercolor wash preserving > 7:1 headline legibility
        float3 deepAccent = mix(accent, accent * 0.76, 0.30);
        float washAlpha = clamp((core * 0.36 + caustic * 0.14) * intensityScale, 0.0, 0.24);
        field = mix(field, accent, washAlpha);
        float ringAlpha = clamp((rings * 0.22 + contour * (0.18 + 0.16 * uEnergy)) * intensityScale, 0.0, 0.36);
        field = mix(field, deepAccent, ringAlpha);
        if (uRippleActive > 0.5) {
            float shockAlpha = clamp((shockwave * 0.58 + shockTrail * 0.30), 0.0, 0.62);
            field = mix(field, mix(uColorA * 0.80, uColorB * 0.76, 0.28), shockAlpha);
        }
        float topWash = exp(-uv.y * 5.2) * 0.05;
        field = mix(field, uColorA, topWash);
    } else {
        // HyperOS OLED Dark (#242424 surfaceContainer): restrained HyperLight atmospheric shimmer (0.78x)
        float darkScale = intensityScale * 0.78;
        field += accent * core * darkScale;
        field += mix(uColorA, uColorB, 0.35) * rings * 0.22 * darkScale;
        field += uColorB * caustic * 0.13 * darkScale;
        field += mix(uColorA, float3(1.0), 0.28) * contour * (0.16 + 0.16 * uEnergy) * darkScale;
        if (uRippleActive > 0.5) {
            field += mix(uColorA, float3(1.0), 0.42) * shockwave * 0.82;
            field += mix(uColorA, uColorB, 0.45) * shockTrail * 0.78;
        }
        float topGlow = exp(-uv.y * 5.6) * 0.055;
        field += uColorA * topGlow;
    }

    return half4(clamp(field, 0.0, 1.0), 1.0);
}
"""

/**
 * GPU-accelerated AGSL Resonance Field harmonized with MiuixTheme primary & OkLCH harmonics:
 * - Zero Compose recompositions per frame (frame time & animated energy read only in draw lambda)
 * - Automatic GPU frame-clock pause when off-page (`!isActivePage`), paused (`!RESUMED`), or `reduceMotion`
 * - 8-slot overlapping multi-ripple shockwave ring buffer with zero-allocation draw path
 * - Graceful static harmonic fallback when `reduceMotion` is enabled
 */
@Composable
fun ResonanceFieldBox(
    mode: ResonanceVisualMode,
    targetEnergy: Float,
    reduceMotion: Boolean,
    isActivePage: Boolean,
    onTapPulse: (energy: Float) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val semantic = AcousticTheme.colors
    val bgColor = MiuixTheme.colorScheme.surfaceContainer
    val currentOnTapPulse by rememberUpdatedState(onTapPulse)

    val colorA = when (mode) {
        ResonanceVisualMode.GLOBAL -> semantic.primary
        ResonanceVisualMode.WHITELIST -> semantic.primary
        ResonanceVisualMode.APPLYING -> semantic.warning
        ResonanceVisualMode.ERROR -> semantic.error
        ResonanceVisualMode.IDLE -> lerp(bgColor, semantic.primary, 0.45f)
    }
    val colorB = when (mode) {
        ResonanceVisualMode.GLOBAL -> semantic.waveHarmonic
        ResonanceVisualMode.WHITELIST -> semantic.success
        ResonanceVisualMode.APPLYING -> semantic.primary
        ResonanceVisualMode.ERROR -> semantic.warning
        ResonanceVisualMode.IDLE -> lerp(bgColor, semantic.waveAura, 0.35f)
    }

    val energyState = animateFloatAsState(
        targetValue = targetEnergy.coerceIn(0f, 1f),
        animationSpec = AcousticMotion.defaultEffects(),
        label = "resonance_energy",
    )

    val holder = remember { ResonanceFrameHolder() }
    var isResumed by remember { mutableStateOf(true) }

    LifecycleResumeEffect(Unit) {
        isResumed = true
        onPauseOrDispose { isResumed = false }
    }

    val runtimeShader = remember {
        runCatching { RuntimeShader(RESONANCE_FIELD_AGSL) }.getOrNull()
    }
    val shaderBrush = remember(runtimeShader) {
        runtimeShader?.let { ShaderBrush(it) }
    }

    // Frame clock runs STRICTLY when Console page is visible, Activity is RESUMED, and reduceMotion is OFF.
    // Mutates holder.timeSec directly; drawBehind reads it with zero Compose recomposition!
    LaunchedEffect(isResumed, isActivePage, reduceMotion, runtimeShader) {
        if (!isResumed || !isActivePage || reduceMotion || runtimeShader == null) return@LaunchedEffect
        var lastNanos = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastNanos = now
            holder.ripples.advance(dt)
            holder.timeSec = (holder.timeSec + dt) % 3600f
        }
    }

    val drawModifier = if (reduceMotion || runtimeShader == null || shaderBrush == null) {
        Modifier.drawBehind {
            holder.viewWidth = size.width.coerceAtLeast(1f)
            holder.viewHeight = size.height.coerceAtLeast(1f)
            drawRect(bgColor)
            val center = Offset(size.width * 0.5f, size.height * 0.46f)
            val maxR = size.minDimension * 0.92f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colorA.copy(alpha = if (semantic.isDark) 0.22f else 0.18f),
                        colorB.copy(alpha = if (semantic.isDark) 0.08f else 0.07f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = maxR,
                ),
                radius = maxR,
                center = center,
            )
            val baseRingAlpha = if (semantic.isDark) 0.14f else 0.20f
            for (idx in REDUCE_MOTION_RING_FACTORS.indices) {
                drawCircle(
                    color = colorA.copy(alpha = (baseRingAlpha - idx * 0.04f).coerceAtLeast(0.05f)),
                    radius = maxR * REDUCE_MOTION_RING_FACTORS[idx],
                    center = center,
                    style = Stroke(width = 1.5f),
                )
            }
        }
    } else {
        Modifier.drawBehind {
            holder.viewWidth = size.width.coerceAtLeast(1f)
            holder.viewHeight = size.height.coerceAtLeast(1f)
            val ripples = holder.ripples
            val hasRipples = ripples.activeCount() > 0

            runtimeShader.setFloatUniform("uResolution", size.width, size.height)
            runtimeShader.setFloatUniform("uTime", holder.timeSec)
            runtimeShader.setFloatUniform("uEnergy", energyState.value)
            runtimeShader.setFloatUniform("uStateMode", mode.shaderId)
            runtimeShader.setFloatUniform("uRippleActive", if (hasRipples) 1f else 0f)

            // Skip 8 JNI uniform uploads completely when no touch ripples are active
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
            runtimeShader.setFloatUniform("uBgColor", bgColor.red, bgColor.green, bgColor.blue)
            drawRect(brush = shaderBrush)
        }
    }

    Box(
        modifier = modifier
            .then(drawModifier)
            .pointerInput(holder) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { change ->
                            if (change.changedToDownIgnoreConsumed()) {
                                val pos = change.position
                                val energy = energyState.value
                                holder.ripples.spawn(
                                    normX = pos.x / holder.viewWidth,
                                    normY = pos.y / holder.viewHeight,
                                    strength = 0.85f + 0.30f * energy,
                                )
                                currentOnTapPulse(energy)
                            }
                        }
                    }
                }
            },
        content = content,
    )
}
