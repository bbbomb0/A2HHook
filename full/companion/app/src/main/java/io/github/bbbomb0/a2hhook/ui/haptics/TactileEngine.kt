// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.haptics

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

enum class TactilePrimitive(val label: String, val desc: String) {
    TICK("TICK", "轻触刻度"),
    CLICK("CLICK", "干脆确认"),
    THUD("THUD", "低频闷响"),
}

enum class TactileDriverTier {
    PWLE_ENVELOPE,
    COMPOSITION_PRIMITIVES,
    AMPLITUDE_WAVEFORM,
    PREDEFINED_EFFECTS,
}

/**
 * Hardware-capability-gated LRA Haptic Choreography Engine (CS40L26-aware).
 *
 * Strictly gates:
 * - Android 16/17 PWLE `BasicEnvelopeBuilder` on `vibrator.areEnvelopeEffectsSupported()`
 * - `VibrationEffect.Composition` primitives on `vibrator.areAllPrimitivesSupported(...)`
 *
 * On devices like Redmi K80 Ultra (HyperOS 4.0 / CS40L26) where `supportedPrimitives == []`
 * and PWLE is absent, automatically drives live-verified Prebaked effects and amplitude-scaled
 * `OneShot`/`Waveform` envelopes (`AMPLITUDE_CONTROL`) so every interaction delivers crisp,
 * unmistakable X-axis LRA feedback. Never emits `HapticFeedbackConstants.TEXT_HANDLE_MOVE` (9).
 */
class TactileEngine(context: Context) {
    private val vibrator: Vibrator? = runCatching {
        val manager = context.applicationContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    }.getOrNull()

    @Volatile
    var enabled: Boolean = true

    @Volatile
    private var lastToggleUptimeMs: Long = 0L

    @Volatile
    private var lastToggleChecked: Boolean = false

    val hasVibrator: Boolean
        get() = vibrator?.hasVibrator() == true

    val hasAmplitudeControl: Boolean by lazy {
        val vib = vibrator ?: return@lazy false
        runCatching { vib.hasAmplitudeControl() }.getOrDefault(false)
    }

    val supportsPrimitives: Boolean by lazy {
        val vib = vibrator ?: return@lazy false
        runCatching {
            vib.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_TICK,
                VibrationEffect.Composition.PRIMITIVE_CLICK,
                VibrationEffect.Composition.PRIMITIVE_THUD,
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
                VibrationEffect.Composition.PRIMITIVE_SLOW_RISE,
            )
        }.getOrDefault(false)
    }

    val supportsPwleEnvelope: Boolean by lazy {
        if (Build.VERSION.SDK_INT < 36) return@lazy false
        val vib = vibrator ?: return@lazy false
        runCatching {
            vib.areEnvelopeEffectsSupported()
        }.getOrDefault(false)
    }

    val driverTier: TactileDriverTier
        get() = when {
            supportsPwleEnvelope -> TactileDriverTier.PWLE_ENVELOPE
            supportsPrimitives -> TactileDriverTier.COMPOSITION_PRIMITIVES
            hasAmplitudeControl -> TactileDriverTier.AMPLITUDE_WAVEFORM
            else -> TactileDriverTier.PREDEFINED_EFFECTS
        }

    val sweepDurationMs: Int
        get() = when (driverTier) {
            TactileDriverTier.PWLE_ENVELOPE -> 390
            TactileDriverTier.COMPOSITION_PRIMITIVES -> 390
            TactileDriverTier.AMPLITUDE_WAVEFORM -> 370
            TactileDriverTier.PREDEFINED_EFFECTS -> 220
        }

    private val touchAttributes: VibrationAttributes by lazy {
        VibrationAttributes.Builder()
            .setUsage(VibrationAttributes.USAGE_TOUCH)
            .build()
    }

    private val mediaTestAttributes: VibrationAttributes by lazy {
        VibrationAttributes.Builder()
            .setUsage(VibrationAttributes.USAGE_MEDIA)
            .build()
    }

    /** Mode switch detent: crisp two-step mechanical snap. */
    fun modeSwitch() {
        if (!enabled) return
        if (supportsPrimitives) {
            vibrateComposition(touchAttributes) {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.40f, 0)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.75f, 16)
            }
        } else if (hasAmplitudeControl) {
            vibrateEffect(
                VibrationEffect.createWaveform(
                    longArrayOf(10L, 22L, 16L),
                    intArrayOf(130, 0, 220),
                    -1,
                ),
                touchAttributes,
            )
        } else {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), touchAttributes)
        }
    }

    /**
     * Toggle ON vs Toggle OFF with distinct tactile strength.
     * Deduplicates back-to-back identical calls within 35 ms (e.g. Miuix Switch internal
     * `LocalHapticFeedback` + explicit `onCheckedChange` handler).
     */
    fun appToggle(checked: Boolean) {
        if (!enabled) return
        val now = SystemClock.uptimeMillis()
        if (checked == lastToggleChecked && now - lastToggleUptimeMs in 0L..35L) {
            return
        }
        lastToggleUptimeMs = now
        lastToggleChecked = checked

        if (supportsPrimitives) {
            vibrateComposition(touchAttributes) {
                if (checked) {
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.65f, 0)
                } else {
                    addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.35f, 0)
                }
            }
        } else if (checked) {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), touchAttributes)
        } else if (hasAmplitudeControl) {
            vibrateEffect(VibrationEffect.createOneShot(11L, 105), touchAttributes)
        } else {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK), touchAttributes)
        }
    }

    /** Verified lock-in confirmation after daemon readback verification completes. */
    fun verifiedLockIn() {
        if (!enabled) return
        if (supportsPrimitives) {
            vibrateComposition(touchAttributes) {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f, 0)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.70f, 42)
            }
        } else if (hasAmplitudeControl) {
            vibrateEffect(
                VibrationEffect.createWaveform(
                    longArrayOf(10L, 38L, 20L),
                    intArrayOf(120, 0, 210),
                    -1,
                ),
                touchAttributes,
            )
        } else {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK), touchAttributes)
        }
    }

    /** Light crisp nav, tab, chip, or card tap. */
    fun tabSwitch() {
        if (!enabled) return
        if (supportsPrimitives) {
            vibrateComposition(touchAttributes) {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.32f, 0)
            }
        } else if (hasAmplitudeControl) {
            vibrateEffect(VibrationEffect.createOneShot(10L, 88), touchAttributes)
        } else {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK), touchAttributes)
        }
    }

    /** Resonance Field tap ripple — fires immediately on every rapid tap (idle & during music). */
    fun shockwavePulse(energy: Float) {
        if (!enabled) return
        val e = energy.coerceIn(0f, 1f)
        if (supportsPrimitives) {
            val scaled = (0.55f + 0.30f * e).coerceIn(0.45f, 0.90f)
            vibrateComposition(touchAttributes) {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.42f, 0)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, scaled, 14)
            }
        } else if (hasAmplitudeControl) {
            val amp1 = (110 + 70 * e).toInt().coerceIn(1, 255)
            val amp2 = (165 + 85 * e).toInt().coerceIn(1, 255)
            vibrateEffect(
                VibrationEffect.createWaveform(
                    longArrayOf(12L, 16L, 22L),
                    intArrayOf(amp1, 0, amp2),
                    -1,
                ),
                touchAttributes,
            )
        } else {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), touchAttributes)
        }
    }

    /** Error / capacity-full reject pulse (never deduplicated). */
    fun reject(view: View? = null) {
        if (!enabled) return
        if (view != null && view.performHapticFeedback(HapticFeedbackConstants.REJECT)) {
            return
        }
        if (supportsPrimitives) {
            vibrateComposition(touchAttributes) {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.75f, 0)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.65f, 28)
            }
        } else if (hasAmplitudeControl) {
            vibrateEffect(
                VibrationEffect.createWaveform(
                    longArrayOf(18L, 26L, 22L),
                    intArrayOf(220, 0, 255),
                    -1,
                ),
                touchAttributes,
            )
        } else {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK), touchAttributes)
        }
    }

    /** Firm confirmation click for long-press gestures. */
    fun heavyClick() {
        if (!enabled) return
        if (supportsPrimitives) {
            vibrateComposition(touchAttributes) {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f, 0)
            }
        } else {
            vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK), touchAttributes)
        }
    }

    /** Discrete Lab actuator bench chips — 3 unmistakably distinct LRA feels. */
    fun primitiveTest(primitive: TactilePrimitive) {
        if (!enabled) return
        if (supportsPrimitives) {
            vibrateComposition(touchAttributes) {
                when (primitive) {
                    TactilePrimitive.TICK -> addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.75f, 0)
                    TactilePrimitive.CLICK -> addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f, 0)
                    TactilePrimitive.THUD -> addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.90f, 0)
                }
            }
            return
        }

        when (primitive) {
            TactilePrimitive.TICK -> {
                if (hasAmplitudeControl) {
                    vibrateEffect(VibrationEffect.createOneShot(9L, 95), touchAttributes)
                } else {
                    vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK), touchAttributes)
                }
            }
            TactilePrimitive.CLICK -> {
                vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), touchAttributes)
            }
            TactilePrimitive.THUD -> {
                if (hasAmplitudeControl) {
                    vibrateEffect(
                        VibrationEffect.createWaveform(
                            longArrayOf(26L, 20L),
                            intArrayOf(245, 115),
                            -1,
                        ),
                        touchAttributes,
                    )
                } else {
                    vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK), touchAttributes)
                }
            }
        }
    }

    /**
     * Lab Resonance Sweep Self-Test (`USAGE_MEDIA`):
     * 1. API 36+ PWLE `BasicEnvelopeBuilder` when `areEnvelopeEffectsSupported()` (390 ms)
     * 2. Composition primitives when `supportsPrimitives` (390 ms)
     * 3. Multi-stage ascending-peak-decay amplitude waveform when `hasAmplitudeControl` (370 ms, K80U-verified!)
     * 4. Predefined `EFFECT_DOUBLE_CLICK` fallback
     */
    fun resonanceSweep(): Boolean {
        if (!enabled) return false
        val vib = vibrator ?: return false
        if (!vib.hasVibrator()) return false

        if (supportsPwleEnvelope && Build.VERSION.SDK_INT >= 36) {
            val playedEnvelope = runCatching {
                val effect = VibrationEffect.BasicEnvelopeBuilder()
                    .setInitialSharpness(0.2f)
                    .addControlPoint(0.85f, 0.25f, 90L)
                    .addControlPoint(0.55f, 0.65f, 110L)
                    .addControlPoint(1.00f, 0.95f, 70L)
                    .addControlPoint(0.00f, 0.30f, 120L)
                    .build()
                vib.vibrate(effect, mediaTestAttributes)
                true
            }.getOrDefault(false)
            if (playedEnvelope) return true
        }

        if (supportsPrimitives) {
            vibrateComposition(mediaTestAttributes) {
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE, 0.80f, 0)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.92f, 22)
                addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.78f, 38)
            }
            return true
        }

        if (hasAmplitudeControl) {
            vibrateEffect(
                VibrationEffect.createWaveform(
                    longArrayOf(30L, 18L, 42L, 18L, 52L, 20L, 60L, 75L, 55L),
                    intArrayOf(65, 0, 145, 0, 220, 0, 255, 155, 65),
                    -1,
                ),
                mediaTestAttributes,
            )
            return true
        }

        vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK), mediaTestAttributes)
        return true
    }

    /**
     * Compose `LocalHapticFeedback` bridge routing every Miuix Switch / Button / Component
     * through hardware-supported Prebaked / Amplitude effects (never `TEXT_HANDLE_MOVE` = 9).
     */
    fun asComposeHapticFeedback(): HapticFeedback = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (!enabled) return
            when (hapticFeedbackType) {
                HapticFeedbackType.LongPress -> heavyClick()
                HapticFeedbackType.Confirm -> verifiedLockIn()
                HapticFeedbackType.Reject -> reject()
                HapticFeedbackType.ToggleOn -> appToggle(true)
                HapticFeedbackType.ToggleOff -> appToggle(false)
                else -> tabSwitch()
            }
        }
    }

    private fun vibrateEffect(
        effect: VibrationEffect,
        attrs: VibrationAttributes,
    ) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        runCatching {
            vib.vibrate(effect, attrs)
        }
    }

    private fun vibrateComposition(
        attrs: VibrationAttributes,
        build: VibrationEffect.Composition.() -> Unit,
    ) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        runCatching {
            val effect = VibrationEffect.startComposition().apply(build).compose()
            vib.vibrate(effect, attrs)
        }.onFailure {
            runCatching {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), attrs)
            }
        }
    }
}

val LocalTactileEngine = staticCompositionLocalOf<TactileEngine?> { null }
