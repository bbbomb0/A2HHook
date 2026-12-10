// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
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

/**
 * Monotonically incremented on Activity `ON_START` / `ON_RESUME` so custom AGSL `RuntimeShader`
 * instances recreate cleanly after MediaTek / Mali Vulkan backgrounding.
 */
val LocalShaderEpoch = staticCompositionLocalOf { 0 }

@Composable
fun rememberChromeBackdrop(
    intensity: GlassIntensity = LocalGlassIntensity.current,
    reduceMotion: Boolean = LocalReduceMotion.current,
    drawOpaqueSurface: Boolean = true,
): LayerBackdrop? {
    if (intensity == GlassIntensity.OFF || reduceMotion) return null
    if (!isRenderEffectSupported() && !isRuntimeShaderSupported()) return null
    val surfaceColor = MiuixTheme.colorScheme.surface
    return rememberLayerBackdrop {
        if (drawOpaqueSurface) {
            drawRect(surfaceColor)
        }
        drawContent()
    }
}

/**
 * Uniform frosted glass TopAppBar backdrop:
 * - Fixes collapsed `smallSubtitle` bleed-through by keeping full uniform frost & scrim all the way
 *   to the bottom edge of the collapsed top bar (instead of fading to 0% right behind `smallSubtitle`),
 *   finished with a crisp `0.5.dp` hairline divider when scrolled.
 * - Accepts any `Backdrop` (including `CombinedBackdrop(customBgBackdrop, pageBackdrop)`) so custom
 *   background images physically blur behind the top bar in real time!
 */
@Composable
fun BlurredTopBar(
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    scrollBehavior: ScrollBehavior? = null,
    content: @Composable () -> Unit,
) {
    val intensity = LocalGlassIntensity.current
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val surface = scheme.surface
    val isSubtle = intensity == GlassIntensity.SUBTLE
    val isDark = semantic.isDark
    val customBgActive = semantic.customBgActive
    val blurRadius = if (isSubtle) 18f else 26f
    val scrimAlpha = when {
        customBgActive -> if (isDark) 0.58f else 0.64f
        isSubtle -> if (isDark) 0.88f else 0.90f
        isDark -> 0.82f
        else -> 0.86f
    }

    val isScrolled by remember(scrollBehavior) {
        derivedStateOf {
            scrollBehavior?.state?.let { state ->
                state.collapsedFraction > 0.005f || -state.contentOffset > 1f
            } ?: true
        }
    }

    Box(modifier = modifier) {
        // Luminance-aware resting top readability veil when custom background is active:
        // protects light titles over dark wallpapers AND dark-mode white titles over bright pastel art!
        if (customBgActive && !isScrolled) {
            val bgLum = semantic.customBgLuminance
            val (topAlpha, midAlpha) = when {
                !isDark && bgLum < 0.48f -> 0.64f to 0.28f
                isDark && bgLum > 0.60f -> 0.66f to 0.30f
                isDark -> 0.42f to 0.16f
                else -> 0.46f to 0.18f
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to surface.copy(alpha = topAlpha),
                            0.72f to surface.copy(alpha = midAlpha),
                            1.0f to Color.Transparent,
                        ),
                    ),
            )
        }

        if (isScrolled) {
            if (backdrop != null) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = scrollBehavior?.state?.let { state ->
                                val offsetFrac = (-state.contentOffset / 20.dp.toPx()).coerceIn(0f, 1f)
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
                            enabled = true,
                        ),
                )
            } else if (customBgActive) {
                // Clean translucent bar scrim when blur is OFF but custom background is active
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = scrollBehavior?.state?.let { state ->
                                val offsetFrac = (-state.contentOffset / 20.dp.toPx()).coerceIn(0f, 1f)
                                maxOf(state.collapsedFraction.coerceIn(0f, 1f), offsetFrac)
                            } ?: 1f
                        }
                        .background(surface.copy(alpha = if (isDark) 0.88f else 0.90f)),
                )
            }

            // Crisp hairline bottom edge separates collapsed `smallSubtitle` from scrolling cards
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .graphicsLayer {
                        val frac = scrollBehavior?.state?.collapsedFraction?.coerceIn(0f, 1f) ?: 1f
                        alpha = frac * (if (isDark) 0.65f else 0.75f)
                    }
                    .background(scheme.dividerLine),
            )
        }
        content()
    }
}
