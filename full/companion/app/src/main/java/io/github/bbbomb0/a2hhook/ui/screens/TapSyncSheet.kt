// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.TapSyncAudioEngineMath
import io.github.bbbomb0.a2hhook.data.TapSyncMath
import io.github.bbbomb0.a2hhook.data.TapSyncPcmStreamRenderer
import io.github.bbbomb0.a2hhook.ui.components.NonPredictiveBackGuard
import io.github.bbbomb0.a2hhook.ui.components.PredictiveBackPolicy
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.haptics.TactilePrimitive
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.monoTabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Interactive Bluetooth Tap-Sync Calibrator (Bug 9 permanent fix):
 * - Pre-warms a continuous `MODE_STREAM` + `PERFORMANCE_MODE_LOW_LATENCY` silence carrier on
 *   `Dispatchers.IO` as soon as the sheet opens (satisfying AudioFlinger's start threshold and
 *   waking Bluetooth A2DP BEFORE the user taps「开始打拍」).
 * - Injects raised-cosine Hanning-windowed 880 Hz 24 ms clicks directly on exact 28,800-sample
 *   boundaries so Beat #1 fires in < 10 ms with `AudioTrack.getTimestamp()` phase alignment!
 * - Decouples visual `beatPulse` asynchronously so UI animation never stalls PCM writes.
 */
@Composable
internal fun TapSyncCalibratorSheet(
    show: Boolean,
    currentOffsetMs: Int,
    connectedBtDevice: String?,
    connectedBtCodec: String?,
    predictiveBackEnabled: Boolean,
    onApply: (offsetMs: Int, deviceKey: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val uiScope = rememberCoroutineScope()

    var running by remember { mutableStateOf(false) }
    var beatOriginMs by remember { mutableLongStateOf(0L) }
    val tapTimes = remember { mutableStateListOf<Long>() }
    val beatPulse = remember { Animatable(0f) }

    // Lock-free control shared between UI and warm Dispatchers.IO carrier loop
    val runningFlag = remember { AtomicBoolean(false) }
    val startSessionSeq = remember { AtomicLong(0L) }

    val calibration = remember(tapTimes.size, beatOriginMs) {
        TapSyncMath.computeCalibration(
            beatOriginMs = beatOriginMs,
            tapTimestampsMs = tapTimes.toList(),
            beatIntervalMs = TapSyncMath.DEFAULT_BEAT_INTERVAL_MS,
            baseOffsetMs = 0,
        )
    }

    fun stopCalibrator(clearTaps: Boolean) {
        running = false
        runningFlag.set(false)
        beatOriginMs = 0L
        if (clearTaps) tapTimes.clear()
    }

    LaunchedEffect(show) {
        if (!show) {
            stopCalibrator(clearTaps = true)
            return@LaunchedEffect
        }

        // Pre-warm continuous low-latency MODE_STREAM silence carrier immediately on sheet open!
        withContext(Dispatchers.IO) {
            val sampleRate = TapSyncAudioEngineMath.SAMPLE_RATE_HZ
            val renderer = TapSyncPcmStreamRenderer()
            val chunk = ShortArray(TapSyncAudioEngineMath.CHUNK_SAMPLES)
            val audioTimestamp = AudioTimestamp()

            val audioTrack = runCatching {
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(TapSyncAudioEngineMath.CHUNK_SAMPLES * 2)
                val targetBuf = maxOf(minBuf, (sampleRate * 2 * 40) / 1000)
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(targetBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build()
            }.getOrNull()

            if (audioTrack == null) return@withContext

            var totalWrittenFrames = 0L
            var observedSeq = startSessionSeq.get()
            var beatOriginPublishedForSeq = -1L

            try {
                audioTrack.play()
                while (isActive) {
                    val active = runningFlag.get()
                    val latestSeq = startSessionSeq.get()
                    if (active && latestSeq != observedSeq) {
                        observedSeq = latestSeq
                        renderer.reset()
                        beatOriginPublishedForSeq = -1L
                    }

                    val beatOffsetInChunk = renderer.renderChunk(chunk, running = active)
                    val written = runCatching {
                        audioTrack.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                    }.getOrDefault(-1)
                    if (written < 0) break

                    val chunkStartFrame = totalWrittenFrames
                    totalWrittenFrames += written.toLong()

                    if (active && beatOffsetInChunk >= 0) {
                        val beatStartFrame = chunkStartFrame + beatOffsetInChunk.toLong()
                        if (beatOriginPublishedForSeq != observedSeq) {
                            beatOriginPublishedForSeq = observedSeq
                            val hasTs = runCatching { audioTrack.getTimestamp(audioTimestamp) }.getOrDefault(false)
                            val origin = TapSyncAudioEngineMath.estimateBeatOriginElapsedMs(
                                nowElapsedMs = SystemClock.elapsedRealtime(),
                                totalWrittenFrames = totalWrittenFrames,
                                beatStartFrame = beatStartFrame,
                                tsFramePosition = if (hasTs) audioTimestamp.framePosition else null,
                                tsNanoTime = if (hasTs) audioTimestamp.nanoTime else null,
                                nowNanoTime = System.nanoTime(),
                                sampleRate = sampleRate,
                            )
                            uiScope.launch {
                                if (runningFlag.get() && startSessionSeq.get() == observedSeq) {
                                    beatOriginMs = origin
                                }
                            }
                        }
                        // Fire visual beat pulse asynchronously so UI animation never stalls audio!
                        uiScope.launch {
                            if (runningFlag.get()) {
                                beatPulse.snapTo(1f)
                                beatPulse.animateTo(0f, tween(if (reduceMotion) 0 else 220))
                            }
                        }
                    }
                }
            } finally {
                runCatching { audioTrack.pause() }
                runCatching { audioTrack.flush() }
                runCatching { audioTrack.stop() }
                runCatching { audioTrack.release() }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runningFlag.set(false)
        }
    }

    OverlayBottomSheet(
        show = show,
        title = "蓝牙对拍 (Tap-Sync)",
        startAction = {
            IconButton(
                onClick = {
                    stopCalibrator(clearTaps = false)
                    tactile?.tabSwitch()
                    onDismiss()
                },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_x),
                    contentDescription = "关闭",
                    tint = scheme.onSurface,
                )
            }
        },
        onDismissRequest = {
            stopCalibrator(clearTaps = false)
            onDismiss()
        },
    ) {
        NonPredictiveBackGuard(
            enabled = PredictiveBackPolicy.shouldGuardWithoutPreview(
                canPop = show,
                predictiveEnabled = predictiveBackEnabled,
                reduceMotion = reduceMotion,
            ),
            onBack = {
                stopCalibrator(clearTaps = false)
                onDismiss()
            },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = buildString {
                    append("听到耳机「滴」声就戳下面圆圈，连戳 6–8 次最准。")
                    if (connectedBtDevice != null) {
                        append(" 当前：$connectedBtDevice")
                        if (connectedBtCodec != null) append(" ($connectedBtCodec)")
                    }
                },
                color = scheme.onSurfaceVariantSummary,
                style = MiuixTheme.textStyles.footnote1,
                textAlign = TextAlign.Center,
            )

            val scale = 1f + 0.08f * beatPulse.value
            Box(
                modifier = Modifier.size(152.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (running && beatPulse.value > 0.01f) {
                    val haloScale = 1.02f + 0.14f * (1f - beatPulse.value)
                    Box(
                        modifier = Modifier
                            .size(136.dp)
                            .graphicsLayer {
                                scaleX = haloScale
                                scaleY = haloScale
                                alpha = beatPulse.value * 0.55f
                            }
                            .border(
                                width = 2.dp,
                                color = scheme.primary,
                                shape = CircleShape,
                            ),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(136.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .clip(CircleShape)
                        .background(
                            if (running) scheme.primary.copy(alpha = 0.14f + 0.24f * beatPulse.value)
                            else semantic.nestedWell,
                        )
                        .border(
                            width = if (running) 1.dp else 0.5.dp,
                            color = if (running) scheme.primary.copy(alpha = 0.36f) else semantic.cardHairline,
                            shape = CircleShape,
                        )
                        .clickable(enabled = running, role = Role.Button) {
                            tapTimes.add(SystemClock.elapsedRealtime())
                            tactile?.primitiveTest(TactilePrimitive.TICK)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (calibration.sampleCount > 0) "${calibration.recommendedOffsetMs} ms" else "$currentOffsetMs ms",
                            color = if (running) scheme.primary else scheme.onSurface,
                            style = MiuixTheme.textStyles.title2.monoTabular().copy(fontWeight = FontWeight.Bold),
                        )
                        Text(
                            text = if (running) "听到就点 (${tapTimes.size})" else "先点下方开始",
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CalibStatCell(
                    label = "有效次数",
                    value = "${calibration.acceptedCount} / ${calibration.sampleCount}",
                    modifier = Modifier.weight(1f),
                )
                CalibStatCell(
                    label = "抖动",
                    value = if (calibration.sampleCount >= 2) "±${calibration.jitterMs} ms" else "—",
                    modifier = Modifier.weight(1f),
                )
                CalibStatCell(
                    label = "手感判定",
                    value = when {
                        calibration.confident -> "很稳"
                        calibration.sampleCount > 0 -> "再戳几下"
                        else -> "待开始"
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = if (running) "停止重置" else "开始打拍",
                    onClick = {
                        tactile?.tabSwitch()
                        if (running) {
                            stopCalibrator(clearTaps = true)
                        } else {
                            tapTimes.clear()
                            beatOriginMs = SystemClock.elapsedRealtime()
                            startSessionSeq.incrementAndGet()
                            runningFlag.set(true)
                            running = true
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        stopCalibrator(clearTaps = false)
                        tactile?.verifiedLockIn()
                        onApply(calibration.recommendedOffsetMs, connectedBtDevice)
                    },
                    enabled = calibration.sampleCount >= 2,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("就用 ${calibration.recommendedOffsetMs} ms", color = scheme.onPrimary)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun CalibStatCell(label: String, value: String, modifier: Modifier = Modifier) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .squircleSurface(color = semantic.nestedWell, cornerRadius = 11.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, color = scheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1.copy(fontSize = 10.5.sp))
        Text(value, color = scheme.onSurface, style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontWeight = FontWeight.SemiBold))
    }
}
