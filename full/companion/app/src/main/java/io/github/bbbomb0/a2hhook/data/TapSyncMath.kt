// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure JVM-testable Bluetooth codec latency lookup & interactive Tap-Sync Calibrator math.
 * Matches `CONTRACT_V3_FULL.md` Section 3.4 Bluetooth Auto-Codec Default Delay Table.
 */
object TapSyncMath {
    const val MIN_BT_OFFSET_MS = 0
    const val MAX_BT_OFFSET_MS = 500
    const val MIN_USB_OFFSET_MS = 0
    const val MAX_USB_OFFSET_MS = 200
    const val DEFAULT_BEAT_INTERVAL_MS = 600L

    private val codecDelayTable: Map<String, Int> = mapOf(
        "LC3" to 25,
        "APTX_LL" to 35,
        "LHDC_LL" to 45,
        "APTX_ADAPTIVE" to 65,
        "MIHC" to 80,
        "APTX" to 100,
        "LHDC" to 120,
        "APTX_HD" to 155,
        "AAC" to 160,
        "SBC" to 190,
        "LDAC" to 240,
    )

    fun defaultDelayForCodec(codec: String?): Int? {
        if (codec.isNullOrBlank()) return null
        val normalized = codec.trim().uppercase(Locale.ROOT)
            .replace('-', '_')
            .replace(' ', '_')
        codecDelayTable[normalized]?.let { return it }
        return when {
            normalized.contains("LC3") -> 25
            normalized.contains("APTX_LL") -> 35
            normalized.contains("LHDC_LL") -> 45
            normalized.contains("APTX_ADAPTIVE") -> 65
            normalized.contains("MIHC") -> 80
            normalized.contains("APTX_HD") -> 155
            normalized.contains("APTX") -> 100
            normalized.contains("LHDC") -> 120
            normalized.contains("AAC") -> 160
            normalized.contains("SBC") -> 190
            normalized.contains("LDAC") -> 240
            else -> null
        }
    }

    fun effectiveBluetoothDelayMs(
        config: BluetoothRouteConfig,
        activeCodec: String?,
        activeDevice: String?,
    ): Int {
        val devKey = activeDevice?.trim().orEmpty()
        if (devKey.isNotEmpty()) {
            config.deviceOffsets[devKey]?.let {
                return it.coerceIn(MIN_BT_OFFSET_MS, MAX_BT_OFFSET_MS)
            }
        }
        if (config.autoCodecCompensation) {
            defaultDelayForCodec(activeCodec)?.let { return it }
        }
        return config.latencyOffsetMs.coerceIn(MIN_BT_OFFSET_MS, MAX_BT_OFFSET_MS)
    }

    fun effectiveUsbDelayMs(
        config: UsbRouteConfig,
        activeDevice: String?,
    ): Int {
        val devKey = activeDevice?.trim().orEmpty()
        if (devKey.isNotEmpty()) {
            config.deviceOffsets[devKey]?.let {
                return it.coerceIn(MIN_USB_OFFSET_MS, MAX_USB_OFFSET_MS)
            }
        }
        return config.latencyOffsetMs.coerceIn(MIN_USB_OFFSET_MS, MAX_USB_OFFSET_MS)
    }

    /**
     * Given a visual/haptic beat clock starting at [beatOriginMs] with period [beatIntervalMs]
     * and user tap timestamps [tapTimestampsMs] when the user hears each beat on Bluetooth headphones,
     * computes the signed phase offset (positive = audio arrived AFTER visual/local cue, so haptic
     * delay line must delay local LRA by that many ms) using outlier-rejected median estimation.
     */
    fun computeCalibration(
        beatOriginMs: Long,
        tapTimestampsMs: List<Long>,
        beatIntervalMs: Long = DEFAULT_BEAT_INTERVAL_MS,
        baseOffsetMs: Int = 0,
    ): TapSyncResult {
        if (tapTimestampsMs.isEmpty() || beatIntervalMs <= 100L) {
            return TapSyncResult(
                sampleCount = 0,
                acceptedCount = 0,
                rawMedianDeltaMs = 0,
                recommendedOffsetMs = baseOffsetMs.coerceIn(MIN_BT_OFFSET_MS, MAX_BT_OFFSET_MS),
                jitterMs = 0,
                confident = false,
            )
        }

        // Convert each tap timestamp to a phase offset relative to the beat cycle.
        // Because BT audio latency is typically in [0..500ms] (< beatIntervalMs = 600ms),
        // we compute mod-interval phase in [0, beatIntervalMs), then fold late-anticipatory
        // taps within [-100ms, 0) cleanly when baseOffsetMs > 0.
        val deltas = tapTimestampsMs.mapNotNull { ts ->
            val elapsed = ts - beatOriginMs
            if (elapsed < 0L) return@mapNotNull null
            val phase = (elapsed % beatIntervalMs).toInt()
            if (baseOffsetMs > 0) {
                // Relative adjustment mode: wrap to [-interval/2, +interval/2]
                val half = (beatIntervalMs / 2L).toInt()
                if (phase > half) phase - beatIntervalMs.toInt() else phase
            } else {
                // Direct absolute latency mode: taps in [500..600) are likely slight early taps (-100..0)
                if (phase > MAX_BT_OFFSET_MS) phase - beatIntervalMs.toInt() else phase
            }
        }

        if (deltas.isEmpty()) {
            return TapSyncResult(
                sampleCount = 0,
                acceptedCount = 0,
                rawMedianDeltaMs = 0,
                recommendedOffsetMs = baseOffsetMs.coerceIn(MIN_BT_OFFSET_MS, MAX_BT_OFFSET_MS),
                jitterMs = 0,
                confident = false,
            )
        }

        val initialMedian = medianOf(deltas)
        val absDevs = deltas.map { abs(it - initialMedian) }
        val mad = medianOf(absDevs).coerceAtLeast(15)
        val threshold = (mad * 2.5f).roundToInt().coerceIn(35, 110)

        val filtered = deltas.filter { abs(it - initialMedian) <= threshold }.ifEmpty { deltas }
        val finalMedian = medianOf(filtered)
        val jitter = if (filtered.size >= 2) {
            (filtered.sumOf { abs(it - finalMedian) }.toFloat() / filtered.size).roundToInt()
        } else {
            0
        }
        val recommended = (baseOffsetMs + finalMedian).coerceIn(MIN_BT_OFFSET_MS, MAX_BT_OFFSET_MS)

        return TapSyncResult(
            sampleCount = deltas.size,
            acceptedCount = filtered.size,
            rawMedianDeltaMs = finalMedian,
            recommendedOffsetMs = recommended,
            jitterMs = jitter,
            confident = filtered.size >= 4 && jitter <= 55,
        )
    }

    private fun medianOf(values: List<Int>): Int {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) {
            sorted[n / 2]
        } else {
            ((sorted[n / 2 - 1] + sorted[n / 2]) / 2.0).roundToInt()
        }
    }
}

@Immutable
data class TapSyncResult(
    val sampleCount: Int,
    val acceptedCount: Int,
    val rawMedianDeltaMs: Int,
    val recommendedOffsetMs: Int,
    val jitterMs: Int,
    val confident: Boolean,
)

/**
 * Pure-JVM sample-accurate continuous PCM metronome carrier math (Bug 9 permanent fix).
 * Eliminates Android `AudioFlinger` start-threshold starvation (~1.8–2.4 s silence on Beat #0)
 * by streaming continuous 10 ms silence frames as soon as the sheet opens, then injecting
 * raised-cosine Hanning-windowed 880 Hz 24 ms clicks directly on exact sample-counter boundaries
 * so Beat #1 fires in < 10 ms with zero drift and zero pop/click artifacts.
 */
object TapSyncAudioEngineMath {
    const val SAMPLE_RATE_HZ = 48_000
    const val CHUNK_MS = 10
    const val CHUNK_SAMPLES = (SAMPLE_RATE_HZ * CHUNK_MS) / 1000 // 480 mono PCM16 samples (960 B)
    const val CLICK_FREQ_HZ = 880.0
    const val CLICK_DURATION_MS = 24
    const val CLICK_SAMPLES = (SAMPLE_RATE_HZ * CLICK_DURATION_MS) / 1000 // 1152 samples
    const val BEAT_INTERVAL_SAMPLES: Long = (SAMPLE_RATE_HZ.toLong() * TapSyncMath.DEFAULT_BEAT_INTERVAL_MS) / 1000L // 28,800

    /** Generates a zero-endpoint raised-cosine Hanning-windowed 880 Hz click (0 pop/DC step). */
    fun generateHanningClickPcm(
        sampleRate: Int = SAMPLE_RATE_HZ,
        freqHz: Double = CLICK_FREQ_HZ,
        durationMs: Int = CLICK_DURATION_MS,
    ): ShortArray {
        val count = ((sampleRate * durationMs) / 1000).coerceAtLeast(2)
        val out = ShortArray(count)
        val denom = (count - 1).toDouble()
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate.toDouble()
            // Raised-cosine Hanning window: exact 0.0 at i=0 and i=count-1
            val env = 0.5 * (1.0 - cos(2.0 * PI * i.toDouble() / denom))
            val sample = sin(2.0 * PI * freqHz * t) * env * 0.52
            out[i] = (sample * Short.MAX_VALUE)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    /**
     * Estimates the `SystemClock.elapsedRealtime()` timestamp at which [beatStartFrame] exits the
     * local audio pipeline, using `AudioTrack.getTimestamp()` when available (or queued frame
     * projection fallback on the very first warm frame).
     */
    fun estimateBeatOriginElapsedMs(
        nowElapsedMs: Long,
        totalWrittenFrames: Long,
        beatStartFrame: Long,
        tsFramePosition: Long?,
        tsNanoTime: Long?,
        nowNanoTime: Long,
        sampleRate: Int = SAMPLE_RATE_HZ,
        fallbackPipelineLatencyMs: Long = 20L,
    ): Long {
        if (tsFramePosition != null && tsNanoTime != null && tsFramePosition >= 0L && tsNanoTime > 0L) {
            val deltaFrames = beatStartFrame - tsFramePosition
            val beatPlayNano = tsNanoTime + (deltaFrames * 1_000_000_000L) / sampleRate.toLong()
            val deltaMs = (beatPlayNano - nowNanoTime) / 1_000_000L
            return nowElapsedMs + deltaMs.coerceIn(-250L, 500L)
        }
        val queuedFrames = (beatStartFrame - totalWrittenFrames).coerceAtLeast(0L)
        val queuedMs = (queuedFrames * 1000L) / sampleRate.toLong()
        return nowElapsedMs + queuedMs + fallbackPipelineLatencyMs
    }
}

/**
 * Pure-JVM deterministic chunk renderer for the continuous warm `MODE_STREAM` carrier.
 * Returns the sample offset (`0 until out.size`) where a beat began in this chunk, or `-1` if none.
 */
class TapSyncPcmStreamRenderer(
    private val clickPcm: ShortArray = TapSyncAudioEngineMath.generateHanningClickPcm(),
    private val beatIntervalSamples: Long = TapSyncAudioEngineMath.BEAT_INTERVAL_SAMPLES,
) {
    var beatSampleCursor: Long = 0L
        private set

    fun reset() {
        beatSampleCursor = 0L
    }

    fun renderChunk(out: ShortArray, running: Boolean): Int {
        if (!running) {
            out.fill(0)
            return -1
        }
        var beatStartOffset = -1
        val clickLen = clickPcm.size.toLong()
        for (i in out.indices) {
            val phase = beatSampleCursor % beatIntervalSamples
            if (phase == 0L && beatStartOffset < 0) {
                beatStartOffset = i
            }
            out[i] = if (phase < clickLen) clickPcm[phase.toInt()] else 0
            beatSampleCursor++
        }
        return beatStartOffset
    }
}
