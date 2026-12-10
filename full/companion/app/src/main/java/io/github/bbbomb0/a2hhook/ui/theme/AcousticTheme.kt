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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavSettleSpec
import top.yukonga.miuix.kmp.nav.transition.NavTransition
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * WCAG 2.1 AA-calibrated OkLCH/sRGB neutral & semantic tokens matching WebUI (`webroot/index.html`) 1:1.
 */
object AcousticNeutralTokens {
    // Light mode cool-tinted neutrals (H ≈ 258°, C ≈ 0.004–0.008)
    val LightSurface = Color(0xFFF4F5F8)
    val LightCard = Color(0xFFFFFFFF)
    val LightWell = Color(0xFFECEEF2)
    val LightHigh = Color(0xFFE6E9EF)
    val LightHighest = Color(0xFFDCE0E8)
    val LightDivider = Color(0xFFE2E5EC)
    val LightOutline = Color(0xFFCBD2DE)
    val LightInk1 = Color(0xFF111318)
    val LightInkSecondary = Color(0xFF2C313C)
    val LightInk2 = Color(0xFF4E5461)
    val LightInk3 = Color(0xFF6B7280)
    val LightSmallTitle = Color(0xFF5F687D)
    val LightSwitchOff = Color(0xFFD7DCE5)
    val LightSwitchKnobOff = Color(0xFFFFFFFF)
    val LightGlassBase = Color(0xFFF6F7FA)
    val LightGlassRim = Color(0xFF0F172A).copy(alpha = 0.08f)

    // True OLED Dark mode obsidian elevation ladder (#000000 -> #16171B -> #202228 -> #2A2D35)
    val DarkSurface = Color(0xFF000000)
    val DarkCard = Color(0xFF16171B)
    val DarkWell = Color(0xFF0E0F12)
    val DarkHigh = Color(0xFF202228)
    val DarkHighest = Color(0xFF2A2D35)
    val DarkDivider = Color(0xFF282B33)
    val DarkOutline = Color(0xFF353944)
    val DarkInk1 = Color(0xFFF2F4F8)
    val DarkInkSecondary = Color(0xFFD5DAE4)
    val DarkInk2 = Color(0xFFA7AEBC)
    val DarkInk3 = Color(0xFF828A99)
    val DarkSmallTitle = Color(0xFF8C95A8)
    val DarkSwitchOff = Color(0xFF383C47)
    val DarkSwitchKnobOff = Color(0xFFE5E9F0)
    val DarkGlassBase = Color(0xFF1C1E24)
    val DarkGlassRim = Color(0xFFFFFFFF).copy(alpha = 0.14f)

    // WCAG-AA Semantic status pills (fg / container)
    val LightSuccess = Color(0xFF127A43)
    val LightSuccessContainer = Color(0xFFE3F6EC)
    val DarkSuccess = Color(0xFF4ADE80)
    val DarkSuccessContainer = Color(0xFF0E291A)

    val LightWarning = Color(0xFF9A5400)
    val LightWarningContainer = Color(0xFFFFF1DC)
    val DarkWarning = Color(0xFFFBBF24)
    val DarkWarningContainer = Color(0xFF2A1E0A)

    val LightError = Color(0xFFC62828)
    val LightErrorContainer = Color(0xFFFDECEC)
    val DarkError = Color(0xFFFF6B6B)
    val DarkErrorContainer = Color(0xFF2E1114)

    val LightInfo = Color(0xFF1D5FD1)
    val LightInfoContainer = Color(0xFFE6F0FF)
    val DarkInfo = Color(0xFF6EA8FF)
    val DarkInfoContainer = Color(0xFF12243F)
}

@Immutable
data class CuratedAccentTone(
    val primary: Color,
    val onPrimary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
    val waveHarmonic: Color,
    val waveAura: Color,
)

@Immutable
data class CuratedAccentPreset(
    val key: String,
    val label: String,
    val light: CuratedAccentTone,
    val dark: CuratedAccentTone,
) {
    /** HCT seed passed to Miuix Spec2025 when `monet = true` and this curated seed is selected. */
    val seedColor: Color get() = light.primary
    fun tone(isDark: Boolean): CuratedAccentTone = if (isDark) dark else light
}

/**
 * 6 curated WCAG-AA OkLCH themes shared 1:1 with KSUWebUI (`0..5`, never overloaded with wallpaper!).
 * Dark mode tones use reduced chroma and high-contrast dark `onPrimary` (for Miuix Switch & primary Buttons).
 */
val CuratedAccentPresets: List<CuratedAccentPreset> = listOf(
    CuratedAccentPreset(
        key = "blue",
        label = "澎湃蓝",
        light = CuratedAccentTone(
            primary = Color(0xFF256EF0),
            onPrimary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFE6F0FF),
            onTertiaryContainer = Color(0xFF1853BD),
            waveHarmonic = Color(0xFF22A2EC),
            waveAura = Color(0xFF5F72F5),
        ),
        dark = CuratedAccentTone(
            primary = Color(0xFF5E9BFF),
            onPrimary = Color(0xFF081833),
            tertiaryContainer = Color(0xFF132440),
            onTertiaryContainer = Color(0xFF8FB9FF),
            waveHarmonic = Color(0xFF45B8F5),
            waveAura = Color(0xFF7E8DFF),
        ),
    ),
    CuratedAccentPreset(
        key = "teal",
        label = "苍山青",
        light = CuratedAccentTone(
            primary = Color(0xFF0D7D74),
            onPrimary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFE1F4F2),
            onTertiaryContainer = Color(0xFF095E57),
            waveHarmonic = Color(0xFF22A699),
            waveAura = Color(0xFF2E88C7),
        ),
        dark = CuratedAccentTone(
            primary = Color(0xFF3FC4B6),
            onPrimary = Color(0xFF04221F),
            tertiaryContainer = Color(0xFF0F2A28),
            onTertiaryContainer = Color(0xFF7ADED3),
            waveHarmonic = Color(0xFF49B5E8),
            waveAura = Color(0xFF52D19C),
        ),
    ),
    CuratedAccentPreset(
        key = "amber",
        label = "琥珀金",
        light = CuratedAccentTone(
            primary = Color(0xFFA85E00),
            onPrimary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFFFF1DC),
            onTertiaryContainer = Color(0xFF824700),
            waveHarmonic = Color(0xFFD98A1A),
            waveAura = Color(0xFFC96838),
        ),
        dark = CuratedAccentTone(
            primary = Color(0xFFE5A33E),
            onPrimary = Color(0xFF241400),
            tertiaryContainer = Color(0xFF2E200B),
            onTertiaryContainer = Color(0xFFF5C472),
            waveHarmonic = Color(0xFFE8854A),
            waveAura = Color(0xFFF2C55A),
        ),
    ),
    CuratedAccentPreset(
        key = "crimson",
        label = "霞光绯",
        light = CuratedAccentTone(
            primary = Color(0xFFC92A4F),
            onPrimary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFFCE8ED),
            onTertiaryContainer = Color(0xFF9E1D3B),
            waveHarmonic = Color(0xFFE55C73),
            waveAura = Color(0xFFA444B8),
        ),
        dark = CuratedAccentTone(
            primary = Color(0xFFF06B88),
            onPrimary = Color(0xFF2E0712),
            tertiaryContainer = Color(0xFF33141D),
            onTertiaryContainer = Color(0xFFFA9BB0),
            waveHarmonic = Color(0xFFF0886B),
            waveAura = Color(0xFFC878EB),
        ),
    ),
    CuratedAccentPreset(
        key = "violet",
        label = "暮云紫",
        light = CuratedAccentTone(
            primary = Color(0xFF6648D6),
            onPrimary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFEFEAFF),
            onTertiaryContainer = Color(0xFF4C31B0),
            waveHarmonic = Color(0xFF4A78F0),
            waveAura = Color(0xFF9A56DE),
        ),
        dark = CuratedAccentTone(
            primary = Color(0xFF9F87FF),
            onPrimary = Color(0xFF170B3D),
            tertiaryContainer = Color(0xFF21193D),
            onTertiaryContainer = Color(0xFFC3B4FF),
            waveHarmonic = Color(0xFF6B9BFF),
            waveAura = Color(0xFFCE8AFF),
        ),
    ),
    CuratedAccentPreset(
        key = "titanium",
        label = "钛空灰",
        light = CuratedAccentTone(
            primary = Color(0xFF4B5563),
            onPrimary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFE8ECF1),
            onTertiaryContainer = Color(0xFF333C48),
            waveHarmonic = Color(0xFF6B7A90),
            waveAura = Color(0xFF8592A6),
        ),
        dark = CuratedAccentTone(
            primary = Color(0xFF9CA6B5),
            onPrimary = Color(0xFF111419),
            tertiaryContainer = Color(0xFF22262E),
            onTertiaryContainer = Color(0xFFC7CFD9),
            waveHarmonic = Color(0xFF7B8CA6),
            waveAura = Color(0xFFB0BAC8),
        ),
    ),
)

/** Clean mapping of `0..5` -> curated preset; negative sentinel seeds safely fall back to index 0 (`澎湃蓝`). */
fun resolveCuratedPreset(accentSeedIndex: Int): CuratedAccentPreset {
    val idx = if (accentSeedIndex in CuratedAccentPresets.indices) accentSeedIndex else 0
    return CuratedAccentPresets[idx]
}

/** Human-readable label for the active accent selection (works cleanly across Monet, Curated, Wallpaper, and Custom BG). */
fun resolveAccentSeedLabel(preferences: AppearancePreferences): String = when {
    preferences.usesCustomBgSeed -> "背景取色"
    preferences.usesWallpaperSeed -> "跟随壁纸"
    else -> resolveCuratedPreset(preferences.accentSeedIndex).label
}

/** Pure-JVM WCAG 2.1 relative contrast ratio (`1f..21f`). */
fun wcagContrastRatio(foreground: Color, background: Color): Float {
    val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
    val l1 = fg.luminance()
    val l2 = background.luminance()
    val bright = maxOf(l1, l2)
    val dark = minOf(l1, l2)
    return (bright + 0.05f) / (dark + 0.05f)
}

/** Iteratively nudges `candidate` toward `target` until WCAG contrast against `background` >= `minRatio`. */
internal fun ensureContrastAgainst(
    candidate: Color,
    background: Color,
    target: Color,
    minRatio: Float,
): Color {
    if (wcagContrastRatio(candidate, background) >= minRatio) return candidate
    var lo = 0f
    var hi = 1f
    var best = target
    repeat(10) {
        val mid = (lo + hi) * 0.5f
        val mixed = lerp(candidate, target, mid)
        if (wcagContrastRatio(mixed, background) >= minRatio) {
            best = mixed
            hi = mid
        } else {
            lo = mid
        }
    }
    return best
}

/**
 * Standard Björn Ottosson linear-sRGB OkLCH color space (`L` in `0f..1f`, `C >= 0f`, `H` in `0f..360f`).
 * Correctly applies IEC 61966-2-1 sRGB gamma linearization (`srgbToLinear` / `linearToSrgb`) and
 * hue-preserving chroma gamut bisection — permanently fixing Miuix 0.9.4's missing-gamma `toOkLch()`
 * bug that crushed bright sky-blue wallpapers (`#8799C5`) into near-black navy (`#263B87 -> #14266E`).
 */
data class TrueOkLch(
    val l: Float,
    val c: Float,
    val h: Float,
) {
    fun toColor(alpha: Float = 1f): Color {
        val hRad = h.toDouble() * PI / 180.0
        val cosH = cos(hRad).toFloat()
        val sinH = sin(hRad).toFloat()
        val safeL = l.coerceIn(0f, 1f)
        val targetC = c.coerceAtLeast(0f)

        fun linearRgb(chroma: Float): Triple<Float, Float, Float> {
            val a = chroma * cosH
            val b = chroma * sinH
            val lDash = safeL + 0.3963377774f * a + 0.2158037573f * b
            val mDash = safeL - 0.1055613458f * a - 0.0638541728f * b
            val sDash = safeL - 0.0894841775f * a - 1.2914855480f * b
            val lv = lDash * lDash * lDash
            val mv = mDash * mDash * mDash
            val sv = sDash * sDash * sDash
            val lr = +4.0767416621f * lv - 3.3077115913f * mv + 0.2309699292f * sv
            val lg = -1.2684380046f * lv + 2.6097574011f * mv - 0.3413193965f * sv
            val lb = -0.0041960863f * lv - 0.7034186147f * mv + 1.7076147010f * sv
            return Triple(lr, lg, lb)
        }

        var (lr, lg, lb) = linearRgb(targetC)
        if (lr < 0f || lr > 1f || lg < 0f || lg > 1f || lb < 0f || lb > 1f) {
            var lo = 0f
            var hi = targetC
            repeat(14) {
                val mid = (lo + hi) * 0.5f
                val (tr, tg, tb) = linearRgb(mid)
                if (tr in 0f..1f && tg in 0f..1f && tb in 0f..1f) lo = mid else hi = mid
            }
            val inGamut = linearRgb(lo)
            lr = inGamut.first
            lg = inGamut.second
            lb = inGamut.third
        }
        return Color(
            red = linearToSrgb(lr),
            green = linearToSrgb(lg),
            blue = linearToSrgb(lb),
            alpha = alpha.coerceIn(0f, 1f),
        )
    }

    companion object {
        private fun srgbToLinear(c: Float): Float {
            val v = c.coerceIn(0f, 1f)
            return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        }

        private fun linearToSrgb(c: Float): Float {
            val v = c.coerceIn(0f, 1f)
            return if (v <= 0.0031308f) {
                (12.92f * v).coerceIn(0f, 1f)
            } else {
                (1.055f * v.toDouble().pow(1.0 / 2.4).toFloat() - 0.055f).coerceIn(0f, 1f)
            }
        }

        fun fromColor(color: Color): TrueOkLch {
            val lr = srgbToLinear(color.red)
            val lg = srgbToLinear(color.green)
            val lb = srgbToLinear(color.blue)
            val l = 0.4122214708f * lr + 0.5363325363f * lg + 0.0514459929f * lb
            val m = 0.2119034982f * lr + 0.6806995451f * lg + 0.1073969566f * lb
            val s = 0.0883024619f * lr + 0.2817188376f * lg + 0.6299787005f * lb
            val lDash = cbrt(l.toDouble()).toFloat()
            val mDash = cbrt(m.toDouble()).toFloat()
            val sDash = cbrt(s.toDouble()).toFloat()
            val bigL = (0.2104542553f * lDash + 0.7936177850f * mDash - 0.0040720468f * sDash).coerceIn(0f, 1f)
            val a = 1.9779984951f * lDash - 2.4285922050f * mDash + 0.4505937099f * sDash
            val b = 0.0259040371f * lDash + 0.7827717662f * mDash - 0.8086757660f * sDash
            val chroma = hypot(a.toDouble(), b.toDouble()).toFloat()
            val hue = ((atan2(b.toDouble(), a.toDouble()) * 180.0 / PI).toFloat() % 360f + 360f) % 360f
            return TrueOkLch(l = bigL, c = chroma, h = hue)
        }
    }
}

/**
 * Computes WCAG-AA high-contrast slider keypoint dot color drawn on top of the active `primary`
 * filled track. Works identically across ALL 6 curated presets, extracted wallpaper colors,
 * and Monet Light/Dark Spec2025 schemes (eliminating invisible `t.waveHarmonic` & white-on-pastel).
 */
internal fun resolveSliderKeyPointForeground(
    primary: Color,
    onPrimary: Color,
    isDark: Boolean,
): Color {
    val safeOnPrimary = if (wcagContrastRatio(onPrimary, primary) >= 4.5f) {
        onPrimary
    } else {
        val darkInk = Color(0xFF0A0D12)
        if (wcagContrastRatio(darkInk, primary) >= wcagContrastRatio(Color.White, primary)) darkInk else Color.White
    }
    val candidate = safeOnPrimary.copy(alpha = if (isDark) 0.90f else 0.92f).compositeOver(primary)
    return ensureContrastAgainst(
        candidate = candidate,
        background = primary,
        target = safeOnPrimary,
        minRatio = 4.5f,
    )
}

/**
 * Resolves the effective Material You palette style for a given seed.
 * Guards near-achromatic seeds like `钛空灰` (`TrueOkLch.c < 0.042`) from getting chroma-boosted into
 * vivid blue under `TonalSpot`/`Vibrant`, keeping the Monet output 100% faithful to the swatch color.
 */
internal fun effectiveMonetPaletteStyle(
    seed: Color?,
    requestedStyleKey: String,
): ThemePaletteStyle {
    val base = when (requestedStyleKey) {
        "vibrant" -> ThemePaletteStyle.Vibrant
        "neutral" -> ThemePaletteStyle.Neutral
        "expressive" -> ThemePaletteStyle.Expressive
        else -> ThemePaletteStyle.TonalSpot
    }
    if (seed != null && TrueOkLch.fromColor(seed).c < 0.042f && (base == ThemePaletteStyle.TonalSpot || base == ThemePaletteStyle.Vibrant)) {
        return ThemePaletteStyle.Neutral
    }
    return base
}

/**
 * Synthesizes a WCAG-AA Light & True OLED Dark `CuratedAccentPreset` from an arbitrary seed color
 * using true linear-sRGB OkLCH (used when the user taps「提取主色」even with Monet OFF!).
 */
internal fun curatedPresetFromSeedColor(seed: Color, label: String = "背景取色"): CuratedAccentPreset {
    val lch = TrueOkLch.fromColor(seed)
    val isNeutral = lch.c < 0.035f

    val lightPrimaryRaw = TrueOkLch(
        l = lch.l.coerceIn(0.50f, 0.58f),
        c = if (isNeutral) lch.c.coerceAtMost(0.028f) else lch.c.coerceIn(0.12f, 0.20f),
        h = lch.h,
    ).toColor()
    val lightPrimary = ensureContrastAgainst(lightPrimaryRaw, AcousticNeutralTokens.LightCard, Color(0xFF0A0D12), 4.6f)
    val lightOnPrimary = if (wcagContrastRatio(Color.White, lightPrimary) >= 4.5f) Color.White else Color(0xFF0A0D12)
    val lightTertBg = lerp(Color.White, lightPrimary, 0.13f)
    val lightTertFg = ensureContrastAgainst(lerp(lightPrimary, Color.Black, 0.16f), lightTertBg, Color(0xFF0A0D12), 4.6f)

    val darkPrimaryRaw = TrueOkLch(
        l = lch.l.coerceIn(0.72f, 0.80f),
        c = if (isNeutral) lch.c.coerceAtMost(0.028f) else lch.c.coerceIn(0.10f, 0.17f),
        h = lch.h,
    ).toColor()
    val darkPrimary = ensureContrastAgainst(darkPrimaryRaw, AcousticNeutralTokens.DarkCard, Color.White, 4.6f)
    val darkOnPrimaryBase = lerp(Color(0xFF080A0F), darkPrimary, 0.10f)
    val darkOnPrimary = ensureContrastAgainst(darkOnPrimaryBase, darkPrimary, Color.Black, 4.6f)
    val darkTertBg = lerp(AcousticNeutralTokens.DarkCard, darkPrimary, 0.22f)
    val darkTertFg = ensureContrastAgainst(lerp(darkPrimary, Color.White, 0.24f), darkTertBg, Color.White, 4.6f)

    return CuratedAccentPreset(
        key = "custom_bg",
        label = label,
        light = CuratedAccentTone(
            primary = lightPrimary,
            onPrimary = lightOnPrimary,
            tertiaryContainer = lightTertBg,
            onTertiaryContainer = lightTertFg,
            waveHarmonic = deriveHarmonicColor(lightPrimary, -28f, isDark = false),
            waveAura = deriveHarmonicColor(lightPrimary, +26f, isDark = false),
        ),
        dark = CuratedAccentTone(
            primary = darkPrimary,
            onPrimary = darkOnPrimary,
            tertiaryContainer = darkTertBg,
            onTertiaryContainer = darkTertFg,
            waveHarmonic = deriveHarmonicColor(darkPrimary, -28f, isDark = true),
            waveAura = deriveHarmonicColor(darkPrimary, +26f, isDark = true),
        ),
    )
}

fun curatedLightColorScheme(preset: CuratedAccentPreset): Colors {
    val t = preset.light
    val card = AcousticNeutralTokens.LightCard
    val disabledPrimary = t.primary.copy(alpha = 0.34f).compositeOver(card)
    val disabledOnPrimary = t.onPrimary.copy(alpha = 0.72f).compositeOver(disabledPrimary)
    val primaryContainer = lerp(t.primary, Color.White, 0.14f)
    return lightColorScheme(
        primary = t.primary,
        onPrimary = t.onPrimary,
        primaryVariant = lerp(t.primary, Color.Black, 0.10f),
        onPrimaryVariant = t.tertiaryContainer,
        error = AcousticNeutralTokens.LightError,
        onError = Color.White,
        errorContainer = AcousticNeutralTokens.LightErrorContainer,
        onErrorContainer = Color(0xFF8C1D1D),
        disabledPrimary = disabledPrimary,
        disabledOnPrimary = disabledOnPrimary,
        disabledPrimaryButton = disabledPrimary,
        disabledOnPrimaryButton = disabledOnPrimary,
        disabledPrimarySlider = t.primary.copy(alpha = 0.42f).compositeOver(AcousticNeutralTokens.LightHigh),
        primaryContainer = primaryContainer,
        onPrimaryContainer = t.onPrimary,
        secondary = AcousticNeutralTokens.LightSwitchOff,
        onSecondary = AcousticNeutralTokens.LightSwitchKnobOff,
        secondaryVariant = AcousticNeutralTokens.LightWell,
        onSecondaryVariant = AcousticNeutralTokens.LightInkSecondary,
        disabledSecondary = Color(0xFFE4E7EE),
        disabledOnSecondary = Color(0xFFF6F7FA),
        disabledSecondaryVariant = Color(0xFFEAECEF),
        disabledOnSecondaryVariant = Color(0xFF9AA1B0),
        secondaryContainer = AcousticNeutralTokens.LightWell,
        onSecondaryContainer = AcousticNeutralTokens.LightInk2,
        secondaryContainerVariant = AcousticNeutralTokens.LightHigh,
        onSecondaryContainerVariant = AcousticNeutralTokens.LightInk2,
        tertiaryContainer = t.tertiaryContainer,
        onTertiaryContainer = t.onTertiaryContainer,
        tertiaryContainerVariant = AcousticNeutralTokens.LightHigh,
        background = card,
        onBackground = AcousticNeutralTokens.LightInk1,
        onBackgroundVariant = AcousticNeutralTokens.LightSmallTitle,
        surface = AcousticNeutralTokens.LightSurface,
        onSurface = AcousticNeutralTokens.LightInk1,
        surfaceVariant = AcousticNeutralTokens.LightWell,
        onSurfaceSecondary = AcousticNeutralTokens.LightInkSecondary,
        onSurfaceVariantSummary = AcousticNeutralTokens.LightInk2,
        onSurfaceVariantActions = AcousticNeutralTokens.LightInk3,
        disabledOnSurface = Color(0xFF9EA5B2),
        surfaceContainer = card,
        onSurfaceContainer = AcousticNeutralTokens.LightInk1,
        onSurfaceContainerVariant = AcousticNeutralTokens.LightInk3,
        surfaceContainerHigh = AcousticNeutralTokens.LightHigh,
        onSurfaceContainerHigh = AcousticNeutralTokens.LightInk2,
        surfaceContainerHighest = AcousticNeutralTokens.LightHighest,
        onSurfaceContainerHighest = AcousticNeutralTokens.LightInk1,
        outline = AcousticNeutralTokens.LightOutline,
        dividerLine = AcousticNeutralTokens.LightDivider,
        windowDimming = Color.Black.copy(alpha = 0.30f),
        sliderKeyPoint = lerp(AcousticNeutralTokens.LightInk2, t.primary, 0.35f).copy(alpha = 0.42f),
        sliderKeyPointForeground = resolveSliderKeyPointForeground(t.primary, t.onPrimary, isDark = false),
        sliderBackground = Color(0x160F172A),
    )
}

fun curatedDarkColorScheme(preset: CuratedAccentPreset): Colors {
    val t = preset.dark
    val card = AcousticNeutralTokens.DarkCard
    val disabledPrimary = t.primary.copy(alpha = 0.34f).compositeOver(card)
    val disabledOnPrimary = t.onPrimary.copy(alpha = 0.62f).compositeOver(disabledPrimary)
    val primaryContainer = lerp(t.primary, Color.Black, 0.24f)
    return darkColorScheme(
        primary = t.primary,
        onPrimary = t.onPrimary,
        primaryVariant = lerp(t.primary, Color.White, 0.10f),
        onPrimaryVariant = t.onPrimary,
        error = AcousticNeutralTokens.DarkError,
        onError = Color(0xFF2E090B),
        errorContainer = AcousticNeutralTokens.DarkErrorContainer,
        onErrorContainer = Color(0xFFFFD6D6),
        disabledPrimary = disabledPrimary,
        disabledOnPrimary = disabledOnPrimary,
        disabledPrimaryButton = disabledPrimary,
        disabledOnPrimaryButton = disabledOnPrimary,
        disabledPrimarySlider = t.primary.copy(alpha = 0.38f).compositeOver(AcousticNeutralTokens.DarkHigh),
        primaryContainer = primaryContainer,
        onPrimaryContainer = t.onPrimary,
        secondary = AcousticNeutralTokens.DarkSwitchOff,
        onSecondary = AcousticNeutralTokens.DarkSwitchKnobOff,
        secondaryVariant = AcousticNeutralTokens.DarkHigh,
        onSecondaryVariant = AcousticNeutralTokens.DarkInkSecondary,
        disabledSecondary = Color(0xFF2A2D35),
        disabledOnSecondary = Color(0xFF697080),
        disabledSecondaryVariant = Color(0xFF252830),
        disabledOnSecondaryVariant = Color(0xFF6B7280),
        secondaryContainer = AcousticNeutralTokens.DarkHigh,
        onSecondaryContainer = AcousticNeutralTokens.DarkInk2,
        secondaryContainerVariant = AcousticNeutralTokens.DarkHighest,
        onSecondaryContainerVariant = AcousticNeutralTokens.DarkInk2,
        tertiaryContainer = t.tertiaryContainer,
        onTertiaryContainer = t.onTertiaryContainer,
        tertiaryContainerVariant = AcousticNeutralTokens.DarkHighest,
        background = card,
        onBackground = AcousticNeutralTokens.DarkInk1,
        onBackgroundVariant = AcousticNeutralTokens.DarkSmallTitle,
        surface = AcousticNeutralTokens.DarkSurface,
        onSurface = AcousticNeutralTokens.DarkInk1,
        surfaceVariant = card,
        onSurfaceSecondary = AcousticNeutralTokens.DarkInkSecondary,
        onSurfaceVariantSummary = AcousticNeutralTokens.DarkInk2,
        onSurfaceVariantActions = AcousticNeutralTokens.DarkInk3,
        disabledOnSurface = Color(0xFF636A78),
        surfaceContainer = card,
        onSurfaceContainer = AcousticNeutralTokens.DarkInk1,
        onSurfaceContainerVariant = AcousticNeutralTokens.DarkInk3,
        surfaceContainerHigh = AcousticNeutralTokens.DarkHigh,
        onSurfaceContainerHigh = AcousticNeutralTokens.DarkInk2,
        surfaceContainerHighest = AcousticNeutralTokens.DarkHighest,
        onSurfaceContainerHighest = AcousticNeutralTokens.DarkInk1,
        outline = AcousticNeutralTokens.DarkOutline,
        dividerLine = AcousticNeutralTokens.DarkDivider,
        windowDimming = Color.Black.copy(alpha = 0.62f),
        sliderKeyPoint = lerp(AcousticNeutralTokens.DarkInk2, t.primary, 0.35f).copy(alpha = 0.46f),
        sliderKeyPointForeground = resolveSliderKeyPointForeground(t.primary, t.onPrimary, isDark = true),
        sliderBackground = Color(0x29FFFFFF),
    )
}

/**
 * Harmonizes Android 12–17 dynamic Monet schemes with:
 * - True OLED pure-black dark canvas (`#000000`) & layered obsidian/porcelain depth
 * - Primary-family `tertiaryContainer` / `onTertiaryContainer` (eliminates MD3's +120° rotated
 *   off-hue badges/pills that clashed with the selected Monet seed icon!)
 * - Crisp switch off-track/thumb contrast (`secondary` / `onSecondary`)
 * - WCAG-AA text, pill, and `onPrimary` contrast guards (`>= 4.5:1`).
 */
internal fun harmonizeMonetScheme(raw: Colors, isDark: Boolean): Colors {
    val safeOnPrimary = if (wcagContrastRatio(raw.onPrimary, raw.primary) >= 4.5f) {
        raw.onPrimary
    } else {
        val whiteRatio = wcagContrastRatio(Color.White, raw.primary)
        val darkInk = lerp(Color(0xFF0A0D12), raw.primary, 0.08f)
        val darkRatio = wcagContrastRatio(darkInk, raw.primary)
        if (darkRatio >= whiteRatio) darkInk else Color.White
    }

    return if (isDark) {
        val cardTint = lerp(AcousticNeutralTokens.DarkCard, raw.surfaceContainer, 0.42f)
        val highTint = lerp(AcousticNeutralTokens.DarkHigh, raw.surfaceContainerHigh, 0.42f)
        val highestTint = lerp(AcousticNeutralTokens.DarkHighest, raw.surfaceContainerHighest, 0.42f)
        val divTint = lerp(AcousticNeutralTokens.DarkDivider, raw.dividerLine, 0.35f)

        // Primary-family soft tonal pill container (matches chosen seed hue 1:1 instead of MD3 +120° clash!)
        val softPrimaryBg = lerp(cardTint, raw.primary, 0.22f)
        val softPrimaryFg = ensureContrastAgainst(
            candidate = lerp(raw.primary, Color.White, 0.26f),
            background = softPrimaryBg,
            target = Color.White,
            minRatio = 4.6f,
        )

        val summaryColor = if (wcagContrastRatio(raw.onSurfaceVariantSummary, cardTint) >= 4.6f) {
            raw.onSurfaceVariantSummary
        } else {
            lerp(AcousticNeutralTokens.DarkInk2, raw.primary, 0.08f)
        }
        val actionsColor = if (wcagContrastRatio(raw.onSurfaceVariantActions, cardTint) >= 4.5f) {
            raw.onSurfaceVariantActions
        } else {
            AcousticNeutralTokens.DarkInk3
        }
        val smallTitleColor = if (wcagContrastRatio(raw.onBackgroundVariant, Color.Black) >= 4.6f) {
            raw.onBackgroundVariant
        } else {
            lerp(AcousticNeutralTokens.DarkSmallTitle, raw.primary, 0.14f)
        }
        raw.copy(
            onPrimary = safeOnPrimary,
            secondary = AcousticNeutralTokens.DarkSwitchOff,
            onSecondary = AcousticNeutralTokens.DarkSwitchKnobOff,
            tertiaryContainer = softPrimaryBg,
            onTertiaryContainer = softPrimaryFg,
            tertiaryContainerVariant = highTint,
            surface = AcousticNeutralTokens.DarkSurface,
            background = cardTint,
            surfaceVariant = cardTint,
            surfaceContainer = cardTint,
            surfaceContainerHigh = highTint,
            surfaceContainerHighest = highestTint,
            dividerLine = divTint,
            outline = lerp(AcousticNeutralTokens.DarkOutline, raw.outline, 0.35f),
            onSurface = lerp(AcousticNeutralTokens.DarkInk1, raw.onSurface, 0.35f),
            onBackground = lerp(AcousticNeutralTokens.DarkInk1, raw.onBackground, 0.35f),
            onSurfaceVariantSummary = summaryColor,
            onSurfaceVariantActions = actionsColor,
            onBackgroundVariant = smallTitleColor,
            error = AcousticNeutralTokens.DarkError,
            errorContainer = AcousticNeutralTokens.DarkErrorContainer,
            sliderKeyPoint = lerp(AcousticNeutralTokens.DarkInk2, raw.primary, 0.35f).copy(alpha = 0.46f),
            sliderKeyPointForeground = resolveSliderKeyPointForeground(raw.primary, safeOnPrimary, isDark = true),
            sliderBackground = Color(0x29FFFFFF),
        )
    } else {
        val canvasTint = lerp(AcousticNeutralTokens.LightSurface, raw.surface, 0.48f)
        val cardTint = lerp(AcousticNeutralTokens.LightCard, raw.surfaceContainer, 0.22f)

        // Primary-family soft tonal pill container (matches chosen seed hue 1:1!)
        val softPrimaryBg = lerp(Color.White, raw.primary, 0.13f)
        val softPrimaryFg = ensureContrastAgainst(
            candidate = lerp(raw.primary, Color.Black, 0.18f),
            background = softPrimaryBg,
            target = Color(0xFF0A0D12),
            minRatio = 4.6f,
        )

        val summaryColor = if (wcagContrastRatio(raw.onSurfaceVariantSummary, cardTint) >= 4.8f) {
            raw.onSurfaceVariantSummary
        } else {
            AcousticNeutralTokens.LightInk2
        }
        val actionsColor = if (wcagContrastRatio(raw.onSurfaceVariantActions, cardTint) >= 4.5f) {
            raw.onSurfaceVariantActions
        } else {
            AcousticNeutralTokens.LightInk3
        }
        val smallTitleColor = if (wcagContrastRatio(raw.onBackgroundVariant, canvasTint) >= 4.6f) {
            raw.onBackgroundVariant
        } else {
            lerp(AcousticNeutralTokens.LightSmallTitle, raw.primary, 0.14f)
        }
        raw.copy(
            onPrimary = safeOnPrimary,
            secondary = AcousticNeutralTokens.LightSwitchOff,
            onSecondary = AcousticNeutralTokens.LightSwitchKnobOff,
            tertiaryContainer = softPrimaryBg,
            onTertiaryContainer = softPrimaryFg,
            tertiaryContainerVariant = AcousticNeutralTokens.LightHigh,
            surface = canvasTint,
            background = cardTint,
            surfaceContainer = cardTint,
            onSurfaceVariantSummary = summaryColor,
            onSurfaceVariantActions = actionsColor,
            onBackgroundVariant = smallTitleColor,
            error = AcousticNeutralTokens.LightError,
            errorContainer = AcousticNeutralTokens.LightErrorContainer,
            sliderKeyPoint = lerp(AcousticNeutralTokens.LightInk2, raw.primary, 0.35f).copy(alpha = 0.42f),
            sliderKeyPointForeground = resolveSliderKeyPointForeground(raw.primary, safeOnPrimary, isDark = false),
            sliderBackground = Color(0x160F172A),
        )
    }
}

@Immutable
data class SwatchColorPreview(
    val primary: Color,
    val secondaryContainer: Color,
    val onPrimary: Color,
)

/**
 * Single authoritative Monet scheme resolver shared 1:1 between `HyperAcousticTheme` and every
 * seed swatch icon in `SettingsScreen`. Guarantees mathematical RGB identity between swatch & theme!
 */
@Composable
fun resolveMonetColorScheme(
    seedColor: Color?,
    paletteStyleKey: String,
    isDark: Boolean,
    paletteEpoch: Int,
): Colors {
    val mode = if (isDark) ColorSchemeMode.MonetDark else ColorSchemeMode.MonetLight
    val effectiveStyle = remember(seedColor, paletteStyleKey) {
        effectiveMonetPaletteStyle(seedColor, paletteStyleKey)
    }
    val controller = remember(mode, seedColor, effectiveStyle, paletteEpoch, isDark) {
        ThemeController(
            colorSchemeMode = mode,
            keyColor = seedColor,
            colorSpec = ThemeColorSpec.Spec2025,
            paletteStyle = effectiveStyle,
            isDark = isDark,
        )
    }
    val raw = controller.currentColors()
    return remember(
        raw.primary,
        raw.onPrimary,
        raw.primaryContainer,
        raw.surface,
        raw.surfaceContainer,
        raw.surfaceContainerHigh,
        raw.surfaceContainerHighest,
        raw.tertiaryContainer,
        raw.onTertiaryContainer,
        seedColor,
        effectiveStyle,
        isDark,
        paletteEpoch,
    ) {
        harmonizeMonetScheme(raw, isDark)
    }
}

/**
 * Exact 1:1 swatch preview colors derived from the identical pipeline applied when a seed is selected.
 */
@Composable
fun rememberSwatchColorPreview(
    monet: Boolean,
    seedColor: Color?,
    curatedPreset: CuratedAccentPreset?,
    paletteStyleKey: String,
    isDark: Boolean,
    paletteEpoch: Int,
): SwatchColorPreview {
    return if (monet) {
        val scheme = resolveMonetColorScheme(
            seedColor = seedColor,
            paletteStyleKey = paletteStyleKey,
            isDark = isDark,
            paletteEpoch = paletteEpoch,
        )
        remember(scheme.primary, scheme.tertiaryContainer, scheme.onPrimary) {
            SwatchColorPreview(
                primary = scheme.primary,
                secondaryContainer = scheme.tertiaryContainer,
                onPrimary = scheme.onPrimary,
            )
        }
    } else {
        val preset = curatedPreset ?: curatedPresetFromSeedColor(seedColor ?: CuratedAccentPresets.first().seedColor)
        remember(preset, isDark) {
            val tone = preset.tone(isDark)
            SwatchColorPreview(
                primary = tone.primary,
                secondaryContainer = tone.tertiaryContainer,
                onPrimary = tone.onPrimary,
            )
        }
    }
}

@Immutable
data class AcousticSemanticColors(
    val isDark: Boolean,
    val primary: Color,
    val waveHarmonic: Color,
    val waveAura: Color,
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val error: Color,
    val errorContainer: Color,
    val info: Color,
    val infoContainer: Color,
    val nestedWell: Color,
    val chipNeutralBg: Color,
    val glassBase: Color,
    val glassRim: Color,
    val glassRestingPill: Color,
    val glassRestingRimTop: Color,
    val customBgActive: Boolean,
    val customBgLuminance: Float,
    val cardSurface: Color,
    val cardHairline: Color,
)

/**
 * Derives perceptually balanced harmonic/aura colors in standard linear-sRGB OkLCH space.
 * Keeps near-achromatic seeds (e.g. Titanium / Neutral wallpaper, `c < 0.032`) hue-stable without tint drift.
 */
internal fun deriveHarmonicColor(base: Color, hueDeltaDeg: Float, isDark: Boolean): Color {
    val lch = TrueOkLch.fromColor(base)
    if (lch.c < 0.032f) {
        return TrueOkLch(
            l = if (isDark) (lch.l + 0.08f).coerceAtMost(0.88f) else (lch.l + 0.09f).coerceIn(0.35f, 0.72f),
            c = lch.c,
            h = lch.h,
        ).toColor()
    }
    val targetL = if (isDark) lch.l.coerceIn(0.68f, 0.80f) else lch.l.coerceIn(0.52f, 0.66f)
    val targetC = if (isDark) {
        (lch.c * 0.90f).coerceIn(0.09f, 0.18f)
    } else {
        (lch.c * 0.94f).coerceIn(0.10f, 0.20f)
    }
    val wrappedHue = ((lch.h + hueDeltaDeg) % 360f + 360f) % 360f
    return TrueOkLch(l = targetL, c = targetC, h = wrappedHue).toColor()
}

private fun harmonizeStatusColor(base: Color, accent: Color, amount: Float): Color =
    lerp(base, accent, amount)

val LocalAcousticColors = staticCompositionLocalOf {
    val blue = CuratedAccentPresets.first().light
    AcousticSemanticColors(
        isDark = false,
        primary = blue.primary,
        waveHarmonic = blue.waveHarmonic,
        waveAura = blue.waveAura,
        success = AcousticNeutralTokens.LightSuccess,
        successContainer = AcousticNeutralTokens.LightSuccessContainer,
        warning = AcousticNeutralTokens.LightWarning,
        warningContainer = AcousticNeutralTokens.LightWarningContainer,
        error = AcousticNeutralTokens.LightError,
        errorContainer = AcousticNeutralTokens.LightErrorContainer,
        info = AcousticNeutralTokens.LightInfo,
        infoContainer = AcousticNeutralTokens.LightInfoContainer,
        nestedWell = AcousticNeutralTokens.LightWell,
        chipNeutralBg = AcousticNeutralTokens.LightWell,
        glassBase = AcousticNeutralTokens.LightGlassBase,
        glassRim = AcousticNeutralTokens.LightGlassRim,
        glassRestingPill = lerp(Color(0xFF0F172A), blue.primary, 0.22f).copy(alpha = 0.10f),
        glassRestingRimTop = Color.White.copy(alpha = 0.55f),
        customBgActive = false,
        customBgLuminance = AppearancePreferences.DEFAULT_CUSTOM_BG_LUMINANCE,
        cardSurface = AcousticNeutralTokens.LightCard,
        cardHairline = Color(0xFF0F172A).copy(alpha = 0.045f),
    )
}

object AcousticTheme {
    val colors: AcousticSemanticColors
        @Composable @ReadOnlyComposable
        get() = LocalAcousticColors.current
}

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

/**
 * Unconditional invariant theme wrapper (Bug 2 permanent fix):
 * NEVER branches the Compose slot tree around `content`! Toggling Monet, dark mode, seed color,
 * palette style, liquid glass, or custom background updates `MiuixTheme` in-place via
 * `updateColorsFrom(...)`, preserving `MainTabsShell`, `activeTab`, `HorizontalPager`, and scroll offsets.
 */
@Composable
fun HyperAcousticTheme(
    preferences: AppearancePreferences,
    paletteEpoch: Int,
    customBgActive: Boolean = preferences.customBgEnabled,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (preferences.theme) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }

    val customBgSeedColor = remember(preferences.customBgAccentArgb) {
        if (preferences.customBgAccentArgb != 0) Color(preferences.customBgAccentArgb) else null
    }
    val effectiveCuratedPreset = remember(preferences.accentSeedIndex, preferences.usesCustomBgSeed, customBgSeedColor) {
        if (preferences.usesCustomBgSeed && customBgSeedColor != null) {
            curatedPresetFromSeedColor(customBgSeedColor, label = "背景取色")
        } else {
            resolveCuratedPreset(preferences.accentSeedIndex)
        }
    }
    val curatedScheme = remember(effectiveCuratedPreset, useDark) {
        if (useDark) curatedDarkColorScheme(effectiveCuratedPreset) else curatedLightColorScheme(effectiveCuratedPreset)
    }

    val monetSeedColor: Color? = when {
        preferences.usesWallpaperSeed -> null
        preferences.usesCustomBgSeed && customBgSeedColor != null -> customBgSeedColor
        else -> resolveCuratedPreset(preferences.accentSeedIndex).seedColor
    }
    val monetScheme = resolveMonetColorScheme(
        seedColor = monetSeedColor,
        paletteStyleKey = preferences.paletteStyle,
        isDark = useDark,
        paletteEpoch = paletteEpoch,
    )

    val activeScheme = remember(
        preferences.monet,
        curatedScheme,
        monetScheme,
    ) {
        if (preferences.monet) monetScheme else curatedScheme
    }

    val semantic = remember(
        activeScheme.primary,
        activeScheme.surface,
        activeScheme.surfaceContainer,
        activeScheme.surfaceContainerHigh,
        activeScheme.tertiaryContainer,
        preferences.monet,
        effectiveCuratedPreset,
        useDark,
        customBgActive,
        preferences.customBgCardAlpha,
        preferences.customBgLuminance,
    ) {
        val tone = effectiveCuratedPreset.tone(useDark)
        val waveHarmonic = if (preferences.monet) {
            deriveHarmonicColor(activeScheme.primary, -28f, useDark)
        } else {
            tone.waveHarmonic
        }
        val waveAura = if (preferences.monet) {
            deriveHarmonicColor(activeScheme.primary, +26f, useDark)
        } else {
            tone.waveAura
        }
        val baseSuccess = if (useDark) AcousticNeutralTokens.DarkSuccess else AcousticNeutralTokens.LightSuccess
        val baseSuccessBg = if (useDark) AcousticNeutralTokens.DarkSuccessContainer else AcousticNeutralTokens.LightSuccessContainer
        val baseWarn = if (useDark) AcousticNeutralTokens.DarkWarning else AcousticNeutralTokens.LightWarning
        val baseWarnBg = if (useDark) AcousticNeutralTokens.DarkWarningContainer else AcousticNeutralTokens.LightWarningContainer
        val baseErr = if (useDark) AcousticNeutralTokens.DarkError else AcousticNeutralTokens.LightError
        val baseErrBg = if (useDark) AcousticNeutralTokens.DarkErrorContainer else AcousticNeutralTokens.LightErrorContainer
        val baseInfo = if (useDark) AcousticNeutralTokens.DarkInfo else AcousticNeutralTokens.LightInfo
        val baseInfoBg = if (useDark) AcousticNeutralTokens.DarkInfoContainer else AcousticNeutralTokens.LightInfoContainer

        val wellColor = if (preferences.monet) {
            lerp(
                if (useDark) Color(0xFF0C0D10) else AcousticNeutralTokens.LightWell,
                activeScheme.surfaceContainerHigh,
                if (useDark) 0.22f else 0.35f,
            )
        } else {
            if (useDark) AcousticNeutralTokens.DarkWell else AcousticNeutralTokens.LightWell
        }
        val glassBase = if (useDark) {
            lerp(AcousticNeutralTokens.DarkGlassBase, activeScheme.primary, if (preferences.monet) 0.06f else 0.03f)
        } else {
            lerp(AcousticNeutralTokens.LightGlassBase, activeScheme.primary, if (preferences.monet) 0.04f else 0.02f)
        }
        val restingPill = if (useDark) {
            lerp(Color.White, activeScheme.primary, 0.22f).copy(alpha = 0.13f)
        } else {
            lerp(Color(0xFF0F172A), activeScheme.primary, 0.22f).copy(alpha = 0.10f)
        }

        // Translucent frosted card surface when custom background image is active
        val cardSurface = if (customBgActive) {
            activeScheme.surfaceContainer.copy(alpha = preferences.customBgCardAlpha)
        } else {
            activeScheme.surfaceContainer
        }
        val cardHairline = when {
            customBgActive && useDark -> Color.White.copy(alpha = 0.18f)
            customBgActive -> Color.Black.copy(alpha = 0.08f)
            useDark -> Color.White.copy(alpha = 0.09f)
            else -> Color(0xFF0F172A).copy(alpha = 0.045f)
        }

        AcousticSemanticColors(
            isDark = useDark,
            primary = activeScheme.primary,
            waveHarmonic = waveHarmonic,
            waveAura = waveAura,
            success = baseSuccess,
            successContainer = if (preferences.monet) harmonizeStatusColor(baseSuccessBg, activeScheme.surfaceContainer, 0.06f) else baseSuccessBg,
            warning = baseWarn,
            warningContainer = if (preferences.monet) harmonizeStatusColor(baseWarnBg, activeScheme.surfaceContainer, 0.06f) else baseWarnBg,
            error = baseErr,
            errorContainer = if (preferences.monet) harmonizeStatusColor(baseErrBg, activeScheme.surfaceContainer, 0.06f) else baseErrBg,
            info = baseInfo,
            infoContainer = if (preferences.monet) harmonizeStatusColor(baseInfoBg, activeScheme.tertiaryContainer, 0.25f) else baseInfoBg,
            nestedWell = if (customBgActive) wellColor.copy(alpha = (preferences.customBgCardAlpha + 0.06f).coerceIn(0.72f, 0.95f)) else wellColor,
            chipNeutralBg = if (useDark) activeScheme.surfaceContainerHigh else wellColor,
            glassBase = glassBase,
            glassRim = if (useDark) AcousticNeutralTokens.DarkGlassRim else AcousticNeutralTokens.LightGlassRim,
            glassRestingPill = restingPill,
            glassRestingRimTop = if (useDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.55f),
            customBgActive = customBgActive,
            customBgLuminance = preferences.customBgLuminance,
            cardSurface = cardSurface,
            cardHairline = cardHairline,
        )
    }

    // SINGLE invariant MiuixTheme slot wrapper — ZERO tree disposal on Monet/theme/seed changes!
    MiuixTheme(colors = activeScheme) {
        CompositionLocalProvider(
            LocalAcousticColors provides semantic,
            content = content,
        )
    }
}
