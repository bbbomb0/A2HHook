// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.data.CustomBackgroundManager
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CropRectF(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

data class CropTransformState(
    val zoom: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/**
 * Pure-JVM testable focal-point pinch-zoom, pan clamping, and source-crop projection math
 * guaranteeing 0 black bars and exact viewport aspect parity at every zoom/pan coordinate.
 */
object CropTransformMath {
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 4f

    fun minCoverScale(imgW: Float, imgH: Float, frameW: Float, frameH: Float): Float {
        val safeImgW = imgW.coerceAtLeast(1f)
        val safeImgH = imgH.coerceAtLeast(1f)
        val safeFrameW = frameW.coerceAtLeast(1f)
        val safeFrameH = frameH.coerceAtLeast(1f)
        return max(safeFrameW / safeImgW, safeFrameH / safeImgH)
    }

    fun maxPanBounds(
        imgW: Float,
        imgH: Float,
        frameW: Float,
        frameH: Float,
        zoom: Float,
    ): Pair<Float, Float> {
        val z = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val totalScale = minCoverScale(imgW, imgH, frameW, frameH) * z
        val maxX = max(0f, (imgW * totalScale - frameW) * 0.5f)
        val maxY = max(0f, (imgH * totalScale - frameH) * 0.5f)
        return maxX to maxY
    }

    fun clampState(
        state: CropTransformState,
        imgW: Float,
        imgH: Float,
        frameW: Float,
        frameH: Float,
    ): CropTransformState {
        val z = if (state.zoom.isFinite()) state.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM
        val (maxX, maxY) = maxPanBounds(imgW, imgH, frameW, frameH, z)
        val ox = if (state.offsetX.isFinite()) state.offsetX.coerceIn(-maxX, maxX) else 0f
        val oy = if (state.offsetY.isFinite()) state.offsetY.coerceIn(-maxY, maxY) else 0f
        return CropTransformState(zoom = z, offsetX = ox, offsetY = oy)
    }

    fun applyTransformGesture(
        current: CropTransformState,
        centroidRelX: Float,
        centroidRelY: Float,
        panX: Float,
        panY: Float,
        zoomChange: Float,
        imgW: Float,
        imgH: Float,
        frameW: Float,
        frameH: Float,
    ): CropTransformState {
        val safeCurZoom = current.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val nextZoom = (safeCurZoom * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val ratio = nextZoom / safeCurZoom
        val rawOffsetX = (current.offsetX - centroidRelX) * ratio + centroidRelX + panX
        val rawOffsetY = (current.offsetY - centroidRelY) * ratio + centroidRelY + panY
        return clampState(
            state = CropTransformState(zoom = nextZoom, offsetX = rawOffsetX, offsetY = rawOffsetY),
            imgW = imgW,
            imgH = imgH,
            frameW = frameW,
            frameH = frameH,
        )
    }

    /**
     * Projects the current cropper preview frame back onto exact source-bitmap pixel coordinates.
     * Guaranteed strictly inside `[0..imgW] x [0..imgH]` with zero out-of-bounds black margins.
     */
    fun computeSourceCropRect(
        state: CropTransformState,
        imgW: Int,
        imgH: Int,
        frameW: Float,
        frameH: Float,
    ): CropRectF {
        val safeW = imgW.coerceAtLeast(1).toFloat()
        val safeH = imgH.coerceAtLeast(1).toFloat()
        val safeFrameW = frameW.coerceAtLeast(1f)
        val safeFrameH = frameH.coerceAtLeast(1f)
        val clamped = clampState(state, safeW, safeH, safeFrameW, safeFrameH)
        val totalScale = minCoverScale(safeW, safeH, safeFrameW, safeFrameH) * clamped.zoom
        val srcW = (safeFrameW / totalScale).coerceIn(1f, safeW)
        val srcH = (safeFrameH / totalScale).coerceIn(1f, safeH)
        val srcLeft = (safeW * 0.5f - (safeFrameW * 0.5f + clamped.offsetX) / totalScale)
            .coerceIn(0f, (safeW - srcW).coerceAtLeast(0f))
        val srcTop = (safeH * 0.5f - (safeFrameH * 0.5f + clamped.offsetY) / totalScale)
            .coerceIn(0f, (safeH - srcH).coerceAtLeast(0f))
        return CropRectF(left = srcLeft, top = srcTop, width = srcW, height = srcH)
    }

    /**
     * Computes crisp output WebP resolution preserving exact cropped aspect ratio, capped by
     * `CustomBackgroundManager.MAX_SHORT_EDGE x MAX_LONG_EDGE` and never wastefully upscaling
     * beyond the source crop region.
     */
    fun computeCropOutputSize(
        srcCropW: Float,
        srcCropH: Float,
        viewportW: Int,
        viewportH: Int,
    ): Pair<Int, Int> {
        val cw = srcCropW.coerceAtLeast(1f)
        val ch = srcCropH.coerceAtLeast(1f)
        val aspect = cw / ch
        val desiredShort = min(
            min(cw, ch),
            min(
                min(viewportW.coerceAtLeast(360), viewportH.coerceAtLeast(360)).toFloat(),
                CustomBackgroundManager.MAX_SHORT_EDGE.toFloat(),
            ),
        ).coerceAtLeast(1f)

        val rawW: Float
        val rawH: Float
        if (aspect <= 1f) {
            rawW = desiredShort
            rawH = desiredShort / aspect
        } else {
            rawH = desiredShort
            rawW = desiredShort * aspect
        }
        return CustomBackgroundManager.computeScaledDimensions(
            srcWidth = rawW.roundToInt().coerceAtLeast(1),
            srcHeight = rawH.roundToInt().coerceAtLeast(1),
        )
    }
}

/**
 * 100% offline bespoke Compose full-screen interactive viewport cropper.
 * Supports focal-point pinch-zoom (`1.0x..4.0x`), 2D pan clamping with zero black bars,
 * double-tap toggle zoom/reset, rule-of-thirds overlay, and exact screen-aspect framing.
 */
@Composable
fun CustomBgCropperOverlay(
    bitmap: ImageBitmap?,
    isLoading: Boolean,
    isSaving: Boolean,
    predictiveBackEnabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: (cropRect: CropRectF, viewportW: Int, viewportH: Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var offsetX by remember(bitmap) { mutableFloatStateOf(0f) }
    var offsetY by remember(bitmap) { mutableFloatStateOf(0f) }
    var gestureTouchSeq by remember { mutableStateOf(0) }
    var gridBright by remember { mutableStateOf(false) }

    LaunchedEffect(gestureTouchSeq) {
        if (gestureTouchSeq > 0) {
            gridBright = true
            delay(550L)
            gridBright = false
        }
    }

    val gridAlpha by animateFloatAsState(
        targetValue = if (gridBright) 0.48f else 0.16f,
        animationSpec = if (reduceMotion) snap() else tween(220),
        label = "crop_grid_alpha",
    )

    PredictiveBackContainer(
        canPop = true,
        predictiveEnabled = predictiveBackEnabled,
        reduceMotion = reduceMotion,
        onPop = { if (!isSaving) onCancel() },
    ) { backMod ->
        BoxWithConstraints(
            modifier = backMod
                .fillMaxSize()
                .background(Color.Black),
        ) {
            val fullW = constraints.maxWidth.coerceAtLeast(1)
            val fullH = constraints.maxHeight.coerceAtLeast(1)
            val viewportAspect = fullW.toFloat() / fullH.toFloat()

            // Fit an exact screen-aspect preview viewport cleanly between top & bottom toolbars
            val topChromePx = with(density) { 104.dp.toPx() }
            val bottomChromePx = with(density) { 140.dp.toPx() }
            val horizMarginPx = with(density) { 28.dp.toPx() }
            val availW = (fullW - horizMarginPx * 2f).coerceAtLeast(120f)
            val availH = (fullH - topChromePx - bottomChromePx).coerceAtLeast(160f)

            val frameW: Float
            val frameH: Float
            if (availW / availH > viewportAspect) {
                frameH = availH
                frameW = availH * viewportAspect
            } else {
                frameW = availW
                frameH = availW / viewportAspect
            }
            val frameLeft = (fullW - frameW) * 0.5f
            val frameTop = topChromePx + (availH - frameH) * 0.5f
            val frameCx = frameLeft + frameW * 0.5f
            val frameCy = frameTop + frameH * 0.5f

            fun animateToState(target: CropTransformState) {
                if (reduceMotion) {
                    zoom = target.zoom
                    offsetX = target.offsetX
                    offsetY = target.offsetY
                    return
                }
                val startZoom = zoom
                val startOx = offsetX
                val startOy = offsetY
                scope.launch {
                    val anim = Animatable(0f)
                    anim.animateTo(1f, folmeSpring(damping = 0.84f, response = 0.30f)) {
                        val t = value
                        zoom = startZoom + (target.zoom - startZoom) * t
                        offsetX = startOx + (target.offsetX - startOx) * t
                        offsetY = startOy + (target.offsetY - startOy) * t
                    }
                }
            }

            if (bitmap != null) {
                val imgW = bitmap.width.coerceAtLeast(1).toFloat()
                val imgH = bitmap.height.coerceAtLeast(1).toFloat()
                val minScale = CropTransformMath.minCoverScale(imgW, imgH, frameW, frameH)
                val baseDisplayW = with(density) { (imgW * minScale).toDp() }
                val baseDisplayH = with(density) { (imgH * minScale).toDp() }

                // Gesture-interactive canvas
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(bitmap, frameW, frameH, frameCx, frameCy) {
                            detectTransformGestures { centroid, pan, zoomChange, _ ->
                                val next = CropTransformMath.applyTransformGesture(
                                    current = CropTransformState(zoom, offsetX, offsetY),
                                    centroidRelX = centroid.x - frameCx,
                                    centroidRelY = centroid.y - frameCy,
                                    panX = pan.x,
                                    panY = pan.y,
                                    zoomChange = zoomChange,
                                    imgW = imgW,
                                    imgH = imgH,
                                    frameW = frameW,
                                    frameH = frameH,
                                )
                                zoom = next.zoom
                                offsetX = next.offsetX
                                offsetY = next.offsetY
                                gestureTouchSeq++
                            }
                        }
                        .pointerInput(bitmap, frameW, frameH, frameCx, frameCy) {
                            detectTapGestures(
                                onDoubleTap = { tapPos ->
                                    tactile?.tabSwitch()
                                    val target = if (zoom > 1.08f) {
                                        CropTransformState(1f, 0f, 0f)
                                    } else {
                                        CropTransformMath.applyTransformGesture(
                                            current = CropTransformState(zoom, offsetX, offsetY),
                                            centroidRelX = tapPos.x - frameCx,
                                            centroidRelY = tapPos.y - frameCy,
                                            panX = 0f,
                                            panY = 0f,
                                            zoomChange = 1.85f,
                                            imgW = imgW,
                                            imgH = imgH,
                                            frameW = frameW,
                                            frameH = frameH,
                                        )
                                    }
                                    animateToState(target)
                                    gestureTouchSeq++
                                },
                            )
                        },
                ) {
                    val shiftToFrameCenterX = frameCx - fullW * 0.5f
                    val shiftToFrameCenterY = frameCy - fullH * 0.5f
                    Image(
                        bitmap = bitmap,
                        contentDescription = "裁剪背景预览",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(width = baseDisplayW, height = baseDisplayH)
                            .graphicsLayer {
                                translationX = shiftToFrameCenterX + offsetX
                                translationY = shiftToFrameCenterY + offsetY
                                scaleX = zoom
                                scaleY = zoom
                            },
                    )
                }

                // Scrim mask with exact rounded BlendMode.Clear cutout + crisp frame & 3x3 rule-of-thirds grid
                val cornerRadiusPx = with(density) { 22.dp.toPx() }
                val borderWidthPx = with(density) { 1.5.dp.toPx() }
                val bracketWidthPx = with(density) { 2.6.dp.toPx() }
                val bracketLenPx = with(density) { 16.dp.toPx() }
                val gridStrokePx = with(density) { 0.6.dp.toPx() }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
                ) {
                    drawRect(Color.Black.copy(alpha = 0.64f))
                    drawRoundRect(
                        color = Color.Transparent,
                        topLeft = Offset(frameLeft, frameTop),
                        size = Size(frameW, frameH),
                        cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                        blendMode = BlendMode.Clear,
                    )
                    // 3x3 rule-of-thirds guides
                    val gridColor = Color.White.copy(alpha = gridAlpha)
                    for (i in 1..2) {
                        val x = frameLeft + frameW * (i / 3f)
                        drawLine(
                            color = gridColor,
                            start = Offset(x, frameTop + 6f),
                            end = Offset(x, frameTop + frameH - 6f),
                            strokeWidth = gridStrokePx,
                        )
                        val y = frameTop + frameH * (i / 3f)
                        drawLine(
                            color = gridColor,
                            start = Offset(frameLeft + 6f, y),
                            end = Offset(frameLeft + frameW - 6f, y),
                            strokeWidth = gridStrokePx,
                        )
                    }
                    // Outer crisp viewport border
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.88f),
                        topLeft = Offset(frameLeft, frameTop),
                        size = Size(frameW, frameH),
                        cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                        style = Stroke(width = borderWidthPx),
                    )
                    // Subtle corner alignment ticks inside bezel
                    val inset = cornerRadiusPx * 0.45f
                    val rRight = frameLeft + frameW
                    val rBottom = frameTop + frameH
                    val bracketColor = Color.White
                    // Top-left
                    drawLine(bracketColor, Offset(frameLeft + inset, frameTop), Offset(frameLeft + inset + bracketLenPx, frameTop), bracketWidthPx, StrokeCap.Round)
                    drawLine(bracketColor, Offset(frameLeft, frameTop + inset), Offset(frameLeft, frameTop + inset + bracketLenPx), bracketWidthPx, StrokeCap.Round)
                    // Top-right
                    drawLine(bracketColor, Offset(rRight - inset - bracketLenPx, frameTop), Offset(rRight - inset, frameTop), bracketWidthPx, StrokeCap.Round)
                    drawLine(bracketColor, Offset(rRight, frameTop + inset), Offset(rRight, frameTop + inset + bracketLenPx), bracketWidthPx, StrokeCap.Round)
                    // Bottom-left
                    drawLine(bracketColor, Offset(frameLeft + inset, rBottom), Offset(frameLeft + inset + bracketLenPx, rBottom), bracketWidthPx, StrokeCap.Round)
                    drawLine(bracketColor, Offset(frameLeft, rBottom - inset - bracketLenPx), Offset(frameLeft, rBottom - inset), bracketWidthPx, StrokeCap.Round)
                    // Bottom-right
                    drawLine(bracketColor, Offset(rRight - inset - bracketLenPx, rBottom), Offset(rRight - inset, rBottom), bracketWidthPx, StrokeCap.Round)
                    drawLine(bracketColor, Offset(rRight, rBottom - inset - bracketLenPx), Offset(rRight, rBottom - inset), bracketWidthPx, StrokeCap.Round)
                }
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isLoading) "正在载入背景原图…" else "无法载入图片",
                        color = Color.White.copy(alpha = 0.82f),
                        style = MiuixTheme.textStyles.body2,
                    )
                }
            }

            // Top Chrome Bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .tactileClickable(enabled = !isSaving, pressedScale = 0.93f) {
                            tactile?.tabSwitch()
                            onCancel()
                        }
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "取消",
                        color = Color.White,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "裁剪背景区域",
                        color = Color.White,
                        style = MiuixTheme.textStyles.body2.copy(
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = String.format(Locale.US, "%.1f×", zoom),
                            color = Color.White.copy(alpha = 0.92f),
                            style = MiuixTheme.textStyles.footnote1.tabular().copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .tactileClickable(enabled = !isSaving && bitmap != null, pressedScale = 0.93f) {
                            tactile?.tabSwitch()
                            animateToState(CropTransformState(1f, 0f, 0f))
                        }
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "重置",
                        color = Color.White,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }

            // Bottom Chrome Bar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "双指缩放 · 拖动调整构图 · 双击复原",
                    color = Color.White.copy(alpha = 0.72f),
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                    textAlign = TextAlign.Center,
                )
                Button(
                    onClick = {
                        val bmp = bitmap ?: return@Button
                        tactile?.modeSwitch()
                        val cropRect = CropTransformMath.computeSourceCropRect(
                            state = CropTransformState(zoom, offsetX, offsetY),
                            imgW = bmp.width,
                            imgH = bmp.height,
                            frameW = frameW,
                            frameH = frameH,
                        )
                        onConfirm(cropRect, fullW, fullH)
                    },
                    enabled = bitmap != null && !isLoading && !isSaving,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = if (isSaving) "正在保存裁切…" else "应用背景",
                        color = scheme.onPrimary,
                        style = MiuixTheme.textStyles.button.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
