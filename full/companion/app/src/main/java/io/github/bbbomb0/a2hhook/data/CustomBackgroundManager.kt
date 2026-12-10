// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import io.github.bbbomb0.a2hhook.ui.components.CropRectF
import io.github.bbbomb0.a2hhook.ui.components.CropTransformMath
import io.github.bbbomb0.a2hhook.ui.theme.TrueOkLch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CustomBgImportResult(
    val width: Int,
    val height: Int,
    val dominantAccentArgb: Int,
    val meanLuminance: Float,
    val revision: Long,
)

data class CustomBgMetrics(
    val dominantAccentArgb: Int,
    val meanLuminance: Float,
)

/**
 * 100% offline user-picked custom background image store, non-destructive source/crop pipeline,
 * and pure-Kotlin center-weighted TrueOkLch/HSV dominant accent + luminance extractor.
 * Zero bundled wallpaper assets and zero external image libraries required.
 */
object CustomBackgroundManager {
    const val FILENAME = "custom_bg.webp"
    const val SOURCE_FILENAME = "custom_bg_source.webp"
    private const val TEMP_FILENAME = "custom_bg.webp.tmp"
    private const val TEMP_SOURCE_FILENAME = "custom_bg_source.webp.tmp"
    const val MAX_SHORT_EDGE = 1440
    const val MAX_LONG_EDGE = 3168
    private const val WEBP_QUALITY = 92
    private const val EXTRACT_SAMPLE_DIM = 64
    const val FALLBACK_NEUTRAL_ARGB = 0xFF4B5563.toInt()

    fun backgroundFile(context: Context): File =
        File(context.applicationContext.filesDir, FILENAME)

    fun sourceFile(context: Context): File =
        File(context.applicationContext.filesDir, SOURCE_FILENAME)

    fun hasBackgroundFile(context: Context): Boolean = hasUserCustomFile(context)

    fun hasUserCustomFile(context: Context): Boolean {
        val f = backgroundFile(context)
        return f.isFile && f.length() > 0L
    }

    fun hasUserSourceFile(context: Context): Boolean {
        val f = sourceFile(context)
        return f.isFile && f.length() > 0L
    }

    fun hasActiveBackground(context: Context): Boolean = hasUserCustomFile(context)

    /**
     * Pure-JVM aspect-preserving target bounds fitting strictly within `1440 x 3168`
     * (landscape or portrait) without ever upscaling smaller images.
     */
    internal fun computeScaledDimensions(srcWidth: Int, srcHeight: Int): Pair<Int, Int> {
        val w = srcWidth.coerceAtLeast(1)
        val h = srcHeight.coerceAtLeast(1)
        val shortEdge = min(w, h).toFloat()
        val longEdge = max(w, h).toFloat()
        val scale = min(
            1f,
            min(MAX_SHORT_EDGE / shortEdge, MAX_LONG_EDGE / longEdge),
        )
        val targetW = (w * scale).roundToInt().coerceAtLeast(1)
        val targetH = (h * scale).roundToInt().coerceAtLeast(1)
        return targetW to targetH
    }

    /**
     * Pure-JVM Rec.709 mean relative luminance (`0f..1f`) over opaque pixels.
     * Used for bidirectional TopAppBar veil contrast protection across bright and dark wallpapers.
     */
    internal fun computeMeanLuminance(pixels: IntArray, width: Int, height: Int): Float {
        if (pixels.isEmpty() || width <= 0 || height <= 0) return AppearancePreferences.DEFAULT_CUSTOM_BG_LUMINANCE
        val total = min(pixels.size, width * height)
        if (total <= 0) return AppearancePreferences.DEFAULT_CUSTOM_BG_LUMINANCE
        var sum = 0.0
        var count = 0
        for (i in 0 until total) {
            val argb = pixels[i]
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 128) continue
            val r = ((argb ushr 16) and 0xFF) / 255.0
            val g = ((argb ushr 8) and 0xFF) / 255.0
            val b = (argb and 0xFF) / 255.0
            sum += 0.2126 * r + 0.7152 * g + 0.0722 * b
            count++
        }
        if (count == 0) return AppearancePreferences.DEFAULT_CUSTOM_BG_LUMINANCE
        return (sum / count.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Pure-JVM center-weighted HSV/OkLCH dominant accent color extractor.
     * Scores colorful pixels higher near the visual center and comfortable mid-luminance,
     * combines adjacent 10-degree hue bins to avoid boundary splits, and normalizes the result
     * in OkLCH space so it serves cleanly as both a Monet seed and curated accent.
     */
    internal fun extractDominantAccentArgb(pixels: IntArray, width: Int, height: Int): Int {
        if (pixels.isEmpty() || width <= 0 || height <= 0) return FALLBACK_NEUTRAL_ARGB
        val total = min(pixels.size, width * height)
        if (total <= 0) return FALLBACK_NEUTRAL_ARGB

        val binCount = 36
        val binWeight = FloatArray(binCount)
        val binR = FloatArray(binCount)
        val binG = FloatArray(binCount)
        val binB = FloatArray(binCount)
        var totalChromaticWeight = 0f
        var validPixels = 0

        val invW = 1f / width.toFloat()
        val invH = 1f / height.toFloat()

        for (i in 0 until total) {
            val argb = pixels[i]
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 128) continue
            validPixels++

            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f

            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC
            val v = maxC
            val s = if (maxC > 1e-4f) delta / maxC else 0f

            // Skip crushed shadows, blown-out highlights, and near-gray neutrals
            if (v < 0.12f || s < 0.14f || (s < 0.18f && v > 0.92f)) continue

            val hueDeg = when {
                delta < 1e-5f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }.let { h -> ((h % 360f) + 360f) % 360f }

            val x = i % width
            val y = i / width
            val dx = (x + 0.5f) * invW - 0.5f
            val dy = (y + 0.5f) * invH - 0.5f
            val distSq = dx * dx + dy * dy
            val spatialWeight = 0.45f + 0.55f * exp(-distSq * 2.2f)
            val lumaComfort = (1f - abs(v - 0.56f) * 0.72f).coerceAtLeast(0.18f)
            val chromaBoost = 0.28f + s * s
            val w = spatialWeight * lumaComfort * chromaBoost

            val bin = ((hueDeg / 10f).toInt()).coerceIn(0, binCount - 1)
            binWeight[bin] += w
            binR[bin] += r * w
            binG[bin] += g * w
            binB[bin] += b * w
            totalChromaticWeight += w
        }

        if (validPixels == 0 || totalChromaticWeight < validPixels * 0.008f) {
            return FALLBACK_NEUTRAL_ARGB
        }

        // Smooth 3-bin window prevents dominant hues near a 10° boundary from splitting
        var bestBin = 0
        var bestScore = -1f
        for (i in 0 until binCount) {
            val prev = (i + binCount - 1) % binCount
            val next = (i + 1) % binCount
            val neighborhood = binWeight[i] + (binWeight[prev] + binWeight[next]) * 0.5f
            if (neighborhood > bestScore) {
                bestScore = neighborhood
                bestBin = i
            }
        }

        val prev = (bestBin + binCount - 1) % binCount
        val next = (bestBin + 1) % binCount
        val sumW = binWeight[bestBin] + (binWeight[prev] + binWeight[next]) * 0.5f
        if (sumW <= 1e-5f) return FALLBACK_NEUTRAL_ARGB

        val avgR = ((binR[bestBin] + (binR[prev] + binR[next]) * 0.5f) / sumW).coerceIn(0f, 1f)
        val avgG = ((binG[bestBin] + (binG[prev] + binG[next]) * 0.5f) / sumW).coerceIn(0f, 1f)
        val avgB = ((binB[bestBin] + (binB[prev] + binB[next]) * 0.5f) / sumW).coerceIn(0f, 1f)

        val lch = TrueOkLch.fromColor(Color(avgR, avgG, avgB))
        val refined = TrueOkLch(
            l = lch.l.coerceIn(0.50f, 0.64f),
            c = if (lch.c < 0.03f) lch.c else lch.c.coerceIn(0.11f, 0.19f),
            h = lch.h,
        ).toColor()
        return refined.copy(alpha = 1f).toArgb()
    }

    /** Decodes a gallery URI into a downsampled preview bitmap for the interactive full-screen cropper. */
    suspend fun decodeUriForCropper(context: Context, uri: Uri): Result<ImageBitmap> =
        withContext(Dispatchers.IO) {
            runCatching {
                val decoded = decodeDownsampledBitmap(context.applicationContext, uri)
                    ?: error("无法解码所选图片，请换一张常见格式图片")
                decoded.asImageBitmap()
            }
        }

    /**
     * Loads the full uncropped user source bitmap for the interactive cropper:
     * 1. `custom_bg_source.webp` (full uncropped gallery photo)
     * 2. `custom_bg.webp` (legacy custom photo without separate source)
     */
    suspend fun loadCropperSourceBitmap(context: Context): ImageBitmap? =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val src = sourceFile(appCtx)
            if (src.isFile && src.length() > 0L) {
                decodeFileBitmap(src)?.asImageBitmap()?.let { return@withContext it }
            }
            val active = backgroundFile(appCtx)
            if (active.isFile && active.length() > 0L) {
                decodeFileBitmap(active)?.asImageBitmap()?.let { return@withContext it }
            }
            null
        }

    /**
     * Commits an interactive viewport crop atomically:
     * - When [pendingUri] is non-null, persists the uncropped source to `custom_bg_source.webp`
     *   so the user can re-crop freely anytime without re-picking from gallery.
     * - Crops [sourceCropRect] into viewport-matched `custom_bg.webp` (`WEBP_LOSSY, q = 92`).
     * - Extracts dominant accent & mean luminance from the final cropped region.
     */
    suspend fun applyCropAndSave(
        context: Context,
        pendingUri: Uri?,
        sourceCropRect: CropRectF,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
    ): Result<CustomBgImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            val srcBitmap: Bitmap = when {
                pendingUri != null -> {
                    decodeDownsampledBitmap(appCtx, pendingUri)
                        ?.also { writeBitmapAtomically(it, sourceFile(appCtx), File(appCtx.filesDir, TEMP_SOURCE_FILENAME)) }
                        ?: error("无法解码所选图片，请换一张常见格式图片")
                }
                hasUserSourceFile(appCtx) -> {
                    decodeFileBitmap(sourceFile(appCtx))
                        ?: error("无法读取原图，请重新选择图片")
                }
                hasUserCustomFile(appCtx) -> {
                    decodeFileBitmap(backgroundFile(appCtx))
                        ?: error("无法读取当前背景图")
                }
                else -> error("请先选择一张背景图片")
            }

            try {
                val imgW = srcBitmap.width.coerceAtLeast(1)
                val imgH = srcBitmap.height.coerceAtLeast(1)
                val left = sourceCropRect.left.roundToInt().coerceIn(0, imgW - 1)
                val top = sourceCropRect.top.roundToInt().coerceIn(0, imgH - 1)
                val right = (sourceCropRect.left + sourceCropRect.width).roundToInt().coerceIn(left + 1, imgW)
                val bottom = (sourceCropRect.top + sourceCropRect.height).roundToInt().coerceIn(top + 1, imgH)
                val cropW = (right - left).coerceAtLeast(1)
                val cropH = (bottom - top).coerceAtLeast(1)

                val (outW, outH) = CropTransformMath.computeCropOutputSize(
                    srcCropW = cropW.toFloat(),
                    srcCropH = cropH.toFloat(),
                    viewportW = viewportWidthPx,
                    viewportH = viewportHeightPx,
                )

                val cropped = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(cropped)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                    canvas.drawBitmap(
                        srcBitmap,
                        Rect(left, top, right, bottom),
                        Rect(0, 0, outW, outH),
                        paint,
                    )
                    val metrics = extractMetricsFromBitmap(cropped)
                    writeBitmapAtomically(cropped, backgroundFile(appCtx), File(appCtx.filesDir, TEMP_FILENAME))
                    CustomBgImportResult(
                        width = outW,
                        height = outH,
                        dominantAccentArgb = metrics.dominantAccentArgb,
                        meanLuminance = metrics.meanLuminance,
                        revision = System.currentTimeMillis(),
                    )
                } finally {
                    cropped.recycle()
                }
            } finally {
                srcBitmap.recycle()
            }
        }
    }

    /**
     * Direct import fallback (preserves both uncropped source and active WebP).
     */
    suspend fun importFromUri(context: Context, uri: Uri): Result<CustomBgImportResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val appCtx = context.applicationContext
                val decoded = decodeDownsampledBitmap(appCtx, uri)
                    ?: error("无法解码所选图片，请换一张常见格式图片")
                try {
                    val metrics = extractMetricsFromBitmap(decoded)
                    writeBitmapAtomically(decoded, sourceFile(appCtx), File(appCtx.filesDir, TEMP_SOURCE_FILENAME))
                    writeBitmapAtomically(decoded, backgroundFile(appCtx), File(appCtx.filesDir, TEMP_FILENAME))
                    CustomBgImportResult(
                        width = decoded.width,
                        height = decoded.height,
                        dominantAccentArgb = metrics.dominantAccentArgb,
                        meanLuminance = metrics.meanLuminance,
                        revision = System.currentTimeMillis(),
                    )
                } finally {
                    decoded.recycle()
                }
            }
        }

    /** Loads the user's cropped `filesDir/custom_bg.webp` if present, or `null` when none is set. */
    suspend fun loadBackgroundBitmap(context: Context, maxDimension: Int = 0): ImageBitmap? =
        withContext(Dispatchers.IO) {
            val file = backgroundFile(context.applicationContext)
            if (file.isFile && file.length() > 0L) {
                decodeFileBitmap(file, maxDimension)?.asImageBitmap()
            } else {
                null
            }
        }

    /** Extracts dominant accent & mean luminance from the user's active `filesDir/custom_bg.webp`, or `null`. */
    suspend fun extractActiveMetrics(context: Context): CustomBgMetrics? =
        withContext(Dispatchers.IO) {
            val file = backgroundFile(context.applicationContext)
            if (!file.isFile || file.length() <= 0L) return@withContext null
            val bmp = decodeFileBitmap(file, maxDimension = 128) ?: return@withContext null
            try {
                extractMetricsFromBitmap(bmp)
            } finally {
                bmp.recycle()
            }
        }

    suspend fun clearBackground(context: Context) = withContext(Dispatchers.IO) {
        deleteUserFiles(context.applicationContext)
    }

    private fun deleteUserFiles(appCtx: Context) {
        runCatching { backgroundFile(appCtx).delete() }
        runCatching { sourceFile(appCtx).delete() }
        runCatching { File(appCtx.filesDir, TEMP_FILENAME).delete() }
        runCatching { File(appCtx.filesDir, TEMP_SOURCE_FILENAME).delete() }
    }

    private fun writeBitmapAtomically(bitmap: Bitmap, outFile: File, tmpFile: File) {
        try {
            FileOutputStream(tmpFile).use { fos ->
                val ok = bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, WEBP_QUALITY, fos)
                fos.flush()
                if (!ok) error("保存背景图失败")
            }
            if (outFile.exists()) {
                outFile.delete()
            }
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private fun decodeFileBitmap(file: File, maxDimension: Int = 0): Bitmap? = runCatching {
        if (maxDimension > 0) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            val longest = max(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxDimension * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        } else {
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }
    }.getOrNull()

    private fun decodeDownsampledBitmap(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val viaDecoder = runCatching {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val (tw, th) = computeScaledDimensions(info.size.width, info.size.height)
                decoder.setTargetSize(tw, th)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
        }.getOrNull()
        if (viaDecoder != null) return viaDecoder

        // Fallback via BitmapFactory for exotic document providers
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val (tw, th) = computeScaledDimensions(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= tw && bounds.outHeight / (sample * 2) >= th) {
            sample *= 2
        }
        val raw = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(
                stream,
                null,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        } ?: return null

        if (raw.width <= tw && raw.height <= th) return raw
        val scaled = Bitmap.createScaledBitmap(raw, tw, th, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    private fun extractMetricsFromBitmap(bitmap: Bitmap): CustomBgMetrics {
        val longest = max(bitmap.width, bitmap.height).coerceAtLeast(1)
        val scale = min(1f, EXTRACT_SAMPLE_DIM.toFloat() / longest.toFloat())
        val sw = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val sh = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val sampleBmp = if (sw < bitmap.width || sh < bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        } else {
            bitmap
        }
        return try {
            val pixels = IntArray(sw * sh)
            sampleBmp.getPixels(pixels, 0, sw, 0, 0, sw, sh)
            CustomBgMetrics(
                dominantAccentArgb = extractDominantAccentArgb(pixels, sw, sh),
                meanLuminance = computeMeanLuminance(pixels, sw, sh),
            )
        } finally {
            if (sampleBmp !== bitmap) sampleBmp.recycle()
        }
    }
}
