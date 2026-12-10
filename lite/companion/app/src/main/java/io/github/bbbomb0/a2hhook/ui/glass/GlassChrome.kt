// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.shader.isRenderEffectSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

val LocalGlassIntensity = staticCompositionLocalOf { GlassIntensity.STANDARD }
val LocalReduceMotion = staticCompositionLocalOf { false }

@Composable
fun rememberChromeBackdrop(
    intensity: GlassIntensity = LocalGlassIntensity.current,
    reduceMotion: Boolean = LocalReduceMotion.current,
): LayerBackdrop? {
    if (intensity == GlassIntensity.OFF || reduceMotion) return null
    if (!isRenderEffectSupported() && !isRuntimeShaderSupported()) return null
    val surfaceColor = MiuixTheme.colorScheme.surface
    return rememberLayerBackdrop {
        drawRect(surfaceColor)
        drawContent()
    }
}

@Composable
fun BlurredTopBar(
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
    scrollBehavior: ScrollBehavior? = null,
    content: @Composable () -> Unit,
) {
    val intensity = LocalGlassIntensity.current
    val surface = MiuixTheme.colorScheme.surface
    val isSubtle = intensity == GlassIntensity.SUBTLE
    val blurRadius = if (isSubtle) 18f else 28f
    val scrimAlpha = if (isSubtle) 0.90f else 0.84f

    Box(modifier = modifier) {
        if (backdrop != null) {
            // Uniform full-height Gaussian frost + surface scrim fades in smoothly as the TopAppBar
            // collapses or content scrolls, preventing scrolled text from bleeding behind title/subtitle.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        alpha = scrollBehavior?.state?.let { state ->
                            val offsetFrac = (-state.contentOffset / 24.dp.toPx()).coerceIn(0f, 1f)
                            maxOf(state.collapsedFraction.coerceIn(0f, 1f), offsetFrac)
                        } ?: 1f
                    }
                    .textureBlur(
                        backdrop = backdrop,
                        shape = RectangleShape,
                        blurRadius = blurRadius,
                        colors = BlurDefaults.blurColors(
                            blendColors = listOf(
                                BlendColorEntry(color = surface.copy(alpha = scrimAlpha)),
                            ),
                        ),
                    ),
            )
        }
        content()
    }
}
