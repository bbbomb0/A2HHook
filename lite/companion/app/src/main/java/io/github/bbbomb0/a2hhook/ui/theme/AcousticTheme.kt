// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import top.yukonga.miuix.kmp.color.api.toOkLch
import top.yukonga.miuix.kmp.color.space.OkLch
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavSettleSpec
import top.yukonga.miuix.kmp.nav.transition.NavTransition
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

/** Curated HyperOS & Acoustic key colors (index 0 = null -> system wallpaper Monet). */
val HyperAccentSeeds: List<Pair<String, Color?>> = listOf(
    "跟随壁纸" to null,
    "澎湃蓝" to Color(0xFF3482FF),
    "晴空青" to Color(0xFF0EA5E9),
    "松石绿" to Color(0xFF22B563),
    "星云紫" to Color(0xFF7C4DFF),
    "落日橙" to Color(0xFFFF6B35),
    "绯樱粉" to Color(0xFFE91E63),
)

@Immutable
data class AcousticSemanticColors(
    val isDark: Boolean,
    val primary: Color,          // = MiuixTheme.colorScheme.primary
    val waveHarmonic: Color,     // OkLCH analogous wave partner (-30° hue shift)
    val waveAura: Color,         // OkLCH luminous contour partner (+28° hue shift)
    val success: Color,          // Verified active / A2H live
    val successContainer: Color,
    val warning: Color,          // Applying / System haptics hint
    val warningContainer: Color,
    val error: Color,            // = MiuixTheme.colorScheme.error
    val errorContainer: Color,
    val nestedWell: Color,       // Subtle recessed fill inside borderless Cards
    val chipNeutralBg: Color,    // Unselected pill / badge surface
)

internal fun deriveHarmonicColor(base: Color, hueDeltaDeg: Float, isDark: Boolean): Color {
    val lch = base.toOkLch()
    // Preserve monochrome wallpapers cleanly without injecting phantom saturation
    if (lch.c < 6f) {
        return OkLch(
            l = if (isDark) (lch.l + 10f).coerceAtMost(88f) else (lch.l - 10f).coerceAtLeast(28f),
            c = lch.c,
            h = lch.h,
        ).toColor()
    }
    val targetL = if (isDark) lch.l.coerceIn(62f, 80f) else lch.l.coerceIn(48f, 66f)
    val targetC = (lch.c * 0.92f).coerceIn(22f, 48f)
    return OkLch(l = targetL, c = targetC, h = lch.h + hueDeltaDeg).toColor()
}

val LocalAcousticColors = staticCompositionLocalOf {
    AcousticSemanticColors(
        isDark = false,
        primary = Color(0xFF3482FF),
        waveHarmonic = Color(0xFF28A8F5),
        waveAura = Color(0xFF6B7CFF),
        success = Color(0xFF22B563),
        successContainer = Color(0xFFE7F7EE),
        warning = Color(0xFFEB8A0F),
        warningContainer = Color(0xFFFFF3E0),
        error = Color(0xFFE94634),
        errorContainer = Color(0xFFFDF6F4),
        nestedWell = Color(0xFFF3F4F6),
        chipNeutralBg = Color(0xFFF0F1F3),
    )
}

object AcousticTheme {
    val colors: AcousticSemanticColors
        @Composable @ReadOnlyComposable
        get() = LocalAcousticColors.current
}

/** Locked spatial & effects spring tokens. */
object AcousticMotion {
    fun <T> fastSpatial(): SpringSpec<T> = spring(dampingRatio = 0.60f, stiffness = 800f)
    fun <T> defaultSpatial(): SpringSpec<T> = spring(dampingRatio = 0.80f, stiffness = 380f)
    fun <T> slowSpatial(): SpringSpec<T> = spring(dampingRatio = 0.80f, stiffness = 200f)
    fun <T> fastEffects(): SpringSpec<T> = spring(dampingRatio = 1.00f, stiffness = 3800f)
    fun <T> defaultEffects(): SpringSpec<T> = spring(dampingRatio = 1.00f, stiffness = 1600f)
    fun <T> tactilePress(): SpringSpec<T> = spring(dampingRatio = 0.55f, stiffness = 1100f)
}

fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

fun TextStyle.monoTabular(): TextStyle = copy(
    fontFamily = FontFamily.Monospace,
    fontFeatureSettings = "tnum",
)

private val immediateSettle = NavSettleSpec.Tween(0, LinearEasing)
val ImmediateNavTransition = navGraphicsTransition(
    motion = NavMotion(commit = immediateSettle, cancel = immediateSettle, programmatic = immediateSettle),
) {}
val OrdinaryNavMotion = NavMotion(programmatic = NavSettleSpec.Tween(160, FastOutSlowInEasing))
val OrdinaryNavTransition = object : NavTransition by NavTransitions.MiuixDefault {
    override val motion = OrdinaryNavMotion
}

@Composable
fun HyperAcousticTheme(
    preferences: AppearancePreferences,
    paletteEpoch: Int,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (preferences.theme) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }
    val mode = when (preferences.theme) {
        "light" -> if (preferences.monet) ColorSchemeMode.MonetLight else ColorSchemeMode.Light
        "dark" -> if (preferences.monet) ColorSchemeMode.MonetDark else ColorSchemeMode.Dark
        else -> if (preferences.monet) ColorSchemeMode.MonetSystem else ColorSchemeMode.System
    }
    val seedColor = if (preferences.monet) {
        HyperAccentSeeds.getOrNull(preferences.accentSeedIndex)?.second
    } else null
    val paletteStyle = when (preferences.paletteStyle) {
        "vibrant" -> ThemePaletteStyle.Vibrant
        "neutral" -> ThemePaletteStyle.Neutral
        else -> ThemePaletteStyle.TonalSpot
    }

    // Native Miuix lightColorScheme() & darkColorScheme() — authentic HyperOS Light (#F7F7F7/#FFFFFF/#3482FF)
    // and OLED Dark (#000000/#242424/#277AF7), plus native Monet dynamic palettes!
    val controller = remember(mode, seedColor, paletteStyle, paletteEpoch, useDark) {
        ThemeController(
            colorSchemeMode = mode,
            keyColor = seedColor,
            paletteStyle = paletteStyle,
            colorSpec = ThemeColorSpec.Spec2025,
            isDark = useDark,
        )
    }

    MiuixTheme(controller = controller) {
        val scheme = MiuixTheme.colorScheme
        val isDark = scheme.surface.luminance() < 0.5f
        val semantic = remember(scheme.primary, scheme.surface, scheme.surfaceContainer, scheme.error, scheme.errorContainer, isDark) {
            AcousticSemanticColors(
                isDark = isDark,
                primary = scheme.primary,
                waveHarmonic = deriveHarmonicColor(scheme.primary, -30f, isDark),
                waveAura = deriveHarmonicColor(scheme.primary, +28f, isDark),
                success = if (isDark) Color(0xFF30D158) else Color(0xFF22B563),
                successContainer = if (isDark) Color(0xFF162B1E) else Color(0xFFE7F7EE),
                warning = if (isDark) Color(0xFFFFA726) else Color(0xFFEB8A0F),
                warningContainer = if (isDark) Color(0xFF2D2112) else Color(0xFFFFF3E0),
                error = scheme.error,
                errorContainer = scheme.errorContainer,
                nestedWell = if (isDark) Color(0xFF18181A) else Color(0xFFF3F4F6),
                chipNeutralBg = if (isDark) scheme.surfaceContainerHighest else scheme.secondaryVariant,
            )
        }
        CompositionLocalProvider(
            LocalAcousticColors provides semantic,
            content = content,
        )
    }
}
