// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

enum class GlassIntensity(val key: String, val label: String) {
    STANDARD("standard", "标准液态玻璃"),
    SUBTLE("subtle", "轻度磨砂"),
    OFF("off", "纯净实底"),
    ;

    companion object {
        fun fromKey(key: String?): GlassIntensity =
            entries.firstOrNull { it.key == key } ?: STANDARD
    }
}

@Immutable
data class AppearancePreferences(
    val theme: String = "system", // "system" | "dark" | "light"
    val monet: Boolean = false,
    // Clean non-overloaded seed selector:
    //   -2 (ACCENT_SEED_CUSTOM_BG) = extracted custom background color
    //   -1 (ACCENT_SEED_WALLPAPER) = Android system wallpaper Monet
    //   0..5 = CuratedAccentPresets[0..5] (0=澎湃蓝, 1=苍山青, 2=琥珀金, 3=霞光绯, 4=暮云紫, 5=钛空灰)
    val accentSeedIndex: Int = 0,
    val paletteStyle: String = "tonal", // "tonal" | "vibrant" | "neutral" | "expressive"
    val glassIntensity: GlassIntensity = GlassIntensity.STANDARD,
    val rippleEnabled: Boolean = true, // UI-only toggle: false = 0 Hz static harmonic acoustic field
    val rippleFps: Int = DEFAULT_RIPPLE_FPS, // {30, 45, 60, 90, 120, 144}
    val reduceMotion: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val predictiveBack: Boolean = true,
    val showDiagnostics: Boolean = false, // UI-only toggle: default false = crisp 3-tab bottom bar
    // Strictly UI-only offline user-picked custom background preferences (NEVER writes config.json!)
    val customBgEnabled: Boolean = DEFAULT_CUSTOM_BG_ENABLED,
    val customBgRevision: Long = 0L,
    val customBgBlurDp: Int = DEFAULT_CUSTOM_BG_BLUR_DP, // 0..24 dp (detents: 0, 6, 14, 24)
    val customBgScrimAlpha: Float = DEFAULT_CUSTOM_BG_SCRIM_ALPHA, // 0.0f..0.85f
    val customBgCardAlpha: Float = DEFAULT_CUSTOM_BG_CARD_ALPHA, // 0.45f..0.96f
    val customBgAccentArgb: Int = 0, // 0 = unset, otherwise opaque 0xFFRRGGBB
    val customBgAccentAlgoVer: Int = 0, // < CURRENT_CUSTOM_BG_ACCENT_ALGO_VER triggers one-shot TrueOkLch re-extract
    val customBgLuminance: Float = DEFAULT_CUSTOM_BG_LUMINANCE, // 0f..1f mean wallpaper luminance
    // Backup of prior accent/monet state before tapping「提取主色」so tapping again restores cleanly!
    val customBgPrevAccentSeedIndex: Int = 0,
    val customBgPrevMonet: Boolean = false,
    // UI-only layout persistence (ZERO config.json writes!)
    val playbackCardExpanded: Boolean = false,
    val appsFastScrollerSide: String = FAST_SCROLLER_RIGHT, // "right" | "left"
) {
    val effectiveGlassEnabled: Boolean
        get() = glassIntensity != GlassIntensity.OFF && !reduceMotion

    /** Effective target FPS for both ambient acoustic waves and tap ripples (`0` = 0 Hz static). */
    val effectiveRippleFps: Int
        get() = if (!rippleEnabled || reduceMotion) 0 else sanitizeRippleFps(rippleFps)

    /** True when custom background is active AND has an extracted dominant accent color. */
    val hasCustomBgAccent: Boolean
        get() = customBgEnabled && customBgAccentArgb != 0

    /** True when user explicitly selected the custom background's extracted dominant accent. */
    val usesCustomBgSeed: Boolean
        get() = accentSeedIndex == ACCENT_SEED_CUSTOM_BG && hasCustomBgAccent

    /** True when user explicitly selected system wallpaper Monet (`ACCENT_SEED_WALLPAPER`). */
    val usesWallpaperSeed: Boolean
        get() = monet && accentSeedIndex == ACCENT_SEED_WALLPAPER

    /** Effective curated index in `0..5` (never overloaded with wallpaper!). */
    val effectiveCuratedPresetIndex: Int
        get() = if (accentSeedIndex in 0..MAX_ACCENT_SEED_INDEX) accentSeedIndex else 0

    val appsFastScrollerDockedRight: Boolean
        get() = appsFastScrollerSide != FAST_SCROLLER_LEFT

    companion object {
        const val ACCENT_SEED_CUSTOM_BG = -2
        const val ACCENT_SEED_WALLPAPER = -1
        const val MIN_ACCENT_SEED_INDEX = ACCENT_SEED_CUSTOM_BG
        const val MAX_ACCENT_SEED_INDEX = 5
        const val DEFAULT_RIPPLE_FPS = 60
        const val DEFAULT_CUSTOM_BG_ENABLED = false
        const val DEFAULT_CUSTOM_BG_BLUR_DP = 0
        const val MIN_CUSTOM_BG_BLUR_DP = 0
        const val MAX_CUSTOM_BG_BLUR_DP = 24
        const val DEFAULT_CUSTOM_BG_SCRIM_ALPHA = 0.36f
        const val DEFAULT_CUSTOM_BG_CARD_ALPHA = 0.78f
        const val DEFAULT_CUSTOM_BG_LUMINANCE = 0.50f
        const val MIN_CUSTOM_BG_SCRIM_ALPHA = 0.0f
        const val MAX_CUSTOM_BG_SCRIM_ALPHA = 0.85f
        const val MIN_CUSTOM_BG_CARD_ALPHA = 0.45f
        const val MAX_CUSTOM_BG_CARD_ALPHA = 0.96f
        const val CURRENT_CUSTOM_BG_ACCENT_ALGO_VER = 2
        const val FAST_SCROLLER_RIGHT = "right"
        const val FAST_SCROLLER_LEFT = "left"

        val RIPPLE_FPS_TIERS: List<Int> = listOf(30, 45, 60, 90, 120, 144)
        val CUSTOM_BG_BLUR_TIERS: List<Int> = listOf(0, 6, 14, 24)
        val CUSTOM_BG_BLUR_LABELS: List<String> = listOf("关闭", "轻柔", "标准", "朦胧")
        val VALID_THEMES = setOf("system", "light", "dark")
        val VALID_PALETTE_STYLES = setOf("tonal", "vibrant", "neutral", "expressive")

        fun sanitizeTheme(value: String?): String =
            if (value != null && value in VALID_THEMES) value else "system"

        fun sanitizeAccentSeedIndex(index: Int): Int =
            index.coerceIn(MIN_ACCENT_SEED_INDEX, MAX_ACCENT_SEED_INDEX)

        fun sanitizePrevAccentSeedIndex(index: Int): Int {
            val clamped = sanitizeAccentSeedIndex(index)
            return if (clamped == ACCENT_SEED_CUSTOM_BG) 0 else clamped
        }

        fun sanitizePaletteStyle(value: String?): String =
            if (value != null && value in VALID_PALETTE_STYLES) value else "tonal"

        fun sanitizeRippleFps(value: Int): Int {
            if (value in RIPPLE_FPS_TIERS) return value
            if (value <= 0) return DEFAULT_RIPPLE_FPS
            return RIPPLE_FPS_TIERS.minByOrNull { kotlin.math.abs(it - value) } ?: DEFAULT_RIPPLE_FPS
        }

        fun sanitizeCustomBgBlurDp(value: Int): Int =
            value.coerceIn(MIN_CUSTOM_BG_BLUR_DP, MAX_CUSTOM_BG_BLUR_DP)

        /**
         * Piecewise-linear mapping from evenly-spaced 4-detent slider position (`0f..3f`)
         * to blur radius in dp (`0 -> 0, 1 -> 6, 2 -> 14, 3 -> 24`), supporting smooth scrubbing
         * between detents AND exact magnetic detent alignment!
         */
        fun blurSliderPositionToDp(position: Float): Int {
            val p = if (position.isFinite()) position.coerceIn(0f, 3f) else 0f
            val dpFloat = when {
                p <= 1f -> p * 6f
                p <= 2f -> 6f + (p - 1f) * 8f
                else -> 14f + (p - 2f) * 10f
            }
            return dpFloat.roundToInt().coerceIn(MIN_CUSTOM_BG_BLUR_DP, MAX_CUSTOM_BG_BLUR_DP)
        }

        /** Inverse mapping from blur radius (`0..24 dp`) to slider position (`0f..3f`). */
        fun blurDpToSliderPosition(blurDp: Int): Float {
            val dp = sanitizeCustomBgBlurDp(blurDp)
            return when {
                dp <= 6 -> dp / 6f
                dp <= 14 -> 1f + (dp - 6f) / 8f
                else -> 2f + (dp - 14f) / 10f
            }.coerceIn(0f, 3f)
        }

        fun blurDpDisplayLabel(blurDp: Int): String = when (val dp = sanitizeCustomBgBlurDp(blurDp)) {
            0 -> "关闭 · 原图"
            6 -> "轻柔 · 6 dp"
            14 -> "标准 · 14 dp"
            24 -> "朦胧 · 24 dp"
            else -> "$dp dp"
        }

        fun sanitizeCustomBgScrimAlpha(value: Float): Float =
            if (value.isFinite()) value.coerceIn(MIN_CUSTOM_BG_SCRIM_ALPHA, MAX_CUSTOM_BG_SCRIM_ALPHA)
            else DEFAULT_CUSTOM_BG_SCRIM_ALPHA

        fun sanitizeCustomBgCardAlpha(value: Float): Float =
            if (value.isFinite()) value.coerceIn(MIN_CUSTOM_BG_CARD_ALPHA, MAX_CUSTOM_BG_CARD_ALPHA)
            else DEFAULT_CUSTOM_BG_CARD_ALPHA

        fun sanitizeCustomBgLuminance(value: Float): Float =
            if (value.isFinite()) value.coerceIn(0f, 1f)
            else DEFAULT_CUSTOM_BG_LUMINANCE

        fun sanitizeFastScrollerSide(value: String?): String =
            if (value == FAST_SCROLLER_LEFT) FAST_SCROLLER_LEFT else FAST_SCROLLER_RIGHT

        /**
         * Returns true when the active custom background needs a dominant-accent extraction
         * (either never extracted yet, or cached under legacy pre-R6 Miuix gamma-less OkLCH `< 2`).
         */
        fun needsCustomBgAccentReextract(prefs: AppearancePreferences): Boolean =
            prefs.customBgEnabled &&
                (prefs.customBgAccentArgb == 0 || prefs.customBgAccentAlgoVer < CURRENT_CUSTOM_BG_ACCENT_ALGO_VER)

        /**
         * Reversible toggle for「提取主色」:
         * - Turning ON snapshots current `accentSeedIndex` before switching to `ACCENT_SEED_CUSTOM_BG`.
         * - Tapping again while ON restores `accentSeedIndex` WITHOUT clobbering the user's current `monet` toggle!
         */
        fun toggleCustomBgAccentExtraction(prefs: AppearancePreferences): AppearancePreferences {
            if (!prefs.hasCustomBgAccent) return prefs
            return if (prefs.usesCustomBgSeed) {
                restoreAccentAfterCustomBgDisabled(prefs)
            } else {
                val backupSeed = if (prefs.accentSeedIndex != ACCENT_SEED_CUSTOM_BG) {
                    sanitizePrevAccentSeedIndex(prefs.accentSeedIndex)
                } else {
                    sanitizePrevAccentSeedIndex(prefs.customBgPrevAccentSeedIndex)
                }
                prefs.copy(
                    customBgPrevAccentSeedIndex = backupSeed,
                    customBgPrevMonet = prefs.monet,
                    accentSeedIndex = ACCENT_SEED_CUSTOM_BG,
                )
            }
        }

        /**
         * Restores the saved prior accent seed whenever custom-BG color extraction is cancelled or disabled.
         * Deliberately preserves the user's current `monet` toggle (never clobbering Monet toggled mid-session!),
         * and normalizes a backed-up wallpaper seed (`-1`) back to `0` (`澎湃蓝`) when `monet == false`.
         */
        fun restoreAccentAfterCustomBgDisabled(prefs: AppearancePreferences): AppearancePreferences {
            if (prefs.accentSeedIndex != ACCENT_SEED_CUSTOM_BG) return prefs
            val prevSeed = sanitizePrevAccentSeedIndex(prefs.customBgPrevAccentSeedIndex)
            val resolvedSeed = if (!prefs.monet && prevSeed == ACCENT_SEED_WALLPAPER) 0 else prevSeed
            return prefs.copy(accentSeedIndex = resolvedSeed)
        }

        /**
         * Clean upgrade migration from R4–R6 (which previously bundled a built-in default wallpaper):
         * - When NO real user-picked `filesDir/custom_bg.webp` exists on disk, auto-resets
         *   `customBgEnabled = false`, clears stale accent cache, and normalizes orphaned
         *   `ACCENT_SEED_CUSTOM_BG` back to `0` (`澎湃蓝`) or `ACCENT_SEED_WALLPAPER (-1)` (when Monet ON)
         *   while preserving any saved non-zero curated preset (`1..5`).
         * - When a genuine user-picked `filesDir/custom_bg.webp` IS present on disk, preserves it 100%!
         */
        fun reconcileCustomBgStorage(
            prefs: AppearancePreferences,
            hasUserBgFileOnDisk: Boolean,
        ): AppearancePreferences {
            if (hasUserBgFileOnDisk) {
                return if (prefs.accentSeedIndex == ACCENT_SEED_CUSTOM_BG &&
                    (!prefs.customBgEnabled || prefs.customBgAccentArgb == 0)
                ) {
                    restoreAccentAfterCustomBgDisabled(prefs)
                } else {
                    prefs
                }
            }
            val normalizedSeed = if (prefs.accentSeedIndex == ACCENT_SEED_CUSTOM_BG) {
                val prev = sanitizePrevAccentSeedIndex(prefs.customBgPrevAccentSeedIndex)
                when {
                    prev in 1..MAX_ACCENT_SEED_INDEX -> prev
                    prev == ACCENT_SEED_WALLPAPER -> if (prefs.monet) ACCENT_SEED_WALLPAPER else 0
                    prefs.monet -> ACCENT_SEED_WALLPAPER
                    else -> 0
                }
            } else {
                sanitizeAccentSeedIndex(prefs.accentSeedIndex)
            }
            return prefs.copy(
                customBgEnabled = false,
                customBgAccentArgb = 0,
                customBgAccentAlgoVer = 0,
                accentSeedIndex = normalizedSeed,
            )
        }

        /**
         * Losslessly migrates pre-R3 `accent_seed_index` (`0` = overloaded wallpaper/blue, `1..6` = curated)
         * onto the clean non-overloaded index space (`-1` = wallpaper, `0..5` = curated).
         */
        internal fun migrateLegacyAccentSeedIndex(
            rawIndex: Int,
            monet: Boolean,
            alreadyMigrated: Boolean,
        ): Int {
            if (alreadyMigrated) return sanitizeAccentSeedIndex(rawIndex)
            return when {
                rawIndex < 0 -> sanitizeAccentSeedIndex(rawIndex)
                rawIndex == 0 -> if (monet) ACCENT_SEED_WALLPAPER else 0
                rawIndex in 1..6 -> rawIndex - 1
                else -> 0
            }
        }
    }
}

/**
 * Preserves the exact `a2h_v2_prefs` SharedPreferences file & keys for lossless in-place upgrade
 * from A2HHook v2 to v3.
 * Modifying any UI preference NEVER writes `config.json` or interrupts audio/haptics.
 */
class PreferencesStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _preferences = MutableStateFlow(load())
    val preferences: StateFlow<AppearancePreferences> = _preferences.asStateFlow()

    /**
     * Live in-memory preview update for high-frequency slider drags (120/144 Hz).
     * Updates the UI instantaneously with ZERO `SharedPreferences.apply()` disk writes;
     * callers commit once via [update] on `onValueChangeFinished`.
     */
    fun preview(transform: (AppearancePreferences) -> AppearancePreferences) {
        _preferences.value = sanitize(transform(_preferences.value))
    }

    fun update(transform: (AppearancePreferences) -> AppearancePreferences) {
        val next = sanitize(transform(_preferences.value))
        _preferences.value = next
        prefs.edit()
            .putString(KEY_THEME, next.theme)
            .putBoolean(KEY_MONET, next.monet)
            .putInt(KEY_ACCENT_SEED, next.accentSeedIndex)
            .putBoolean(KEY_ACCENT_V3_MIGRATED, true)
            .putString(KEY_PALETTE_STYLE, next.paletteStyle)
            .putString(KEY_GLASS, next.glassIntensity.key)
            .putBoolean(KEY_RIPPLE_ENABLED, next.rippleEnabled)
            .putInt(KEY_RIPPLE_FPS, next.rippleFps)
            .putBoolean(KEY_REDUCE_MOTION, next.reduceMotion)
            .putBoolean(KEY_HAPTICS, next.hapticsEnabled)
            .putBoolean(KEY_PREDICTIVE_BACK, next.predictiveBack)
            .putBoolean(KEY_SHOW_DIAGNOSTICS, next.showDiagnostics)
            .putBoolean(KEY_CUSTOM_BG_ENABLED, next.customBgEnabled)
            .putLong(KEY_CUSTOM_BG_REVISION, next.customBgRevision)
            .putInt(KEY_CUSTOM_BG_BLUR_DP, next.customBgBlurDp)
            .putFloat(KEY_CUSTOM_BG_SCRIM_ALPHA, next.customBgScrimAlpha)
            .putFloat(KEY_CUSTOM_BG_CARD_ALPHA, next.customBgCardAlpha)
            .putInt(KEY_CUSTOM_BG_ACCENT_ARGB, next.customBgAccentArgb)
            .putInt(KEY_CUSTOM_BG_ACCENT_ALGO_VER, next.customBgAccentAlgoVer)
            .putFloat(KEY_CUSTOM_BG_LUMINANCE, next.customBgLuminance)
            .putInt(KEY_CUSTOM_BG_PREV_ACCENT_SEED, next.customBgPrevAccentSeedIndex)
            .putBoolean(KEY_CUSTOM_BG_PREV_MONET, next.customBgPrevMonet)
            .putBoolean(KEY_PLAYBACK_CARD_EXPANDED, next.playbackCardExpanded)
            .putString(KEY_APPS_FAST_SCROLLER_SIDE, next.appsFastScrollerSide)
            .apply()
    }

    private fun sanitize(raw: AppearancePreferences): AppearancePreferences {
        val sanitizedPrevSeed = AppearancePreferences.sanitizePrevAccentSeedIndex(raw.customBgPrevAccentSeedIndex)
        val rawWithSafePrev = raw.copy(customBgPrevAccentSeedIndex = sanitizedPrevSeed)
        val resolved = if (rawWithSafePrev.accentSeedIndex == AppearancePreferences.ACCENT_SEED_CUSTOM_BG &&
            (!rawWithSafePrev.customBgEnabled || rawWithSafePrev.customBgAccentArgb == 0)
        ) {
            AppearancePreferences.restoreAccentAfterCustomBgDisabled(rawWithSafePrev)
        } else {
            rawWithSafePrev.copy(
                accentSeedIndex = AppearancePreferences.sanitizeAccentSeedIndex(rawWithSafePrev.accentSeedIndex),
            )
        }
        return resolved.copy(
            theme = AppearancePreferences.sanitizeTheme(resolved.theme),
            paletteStyle = AppearancePreferences.sanitizePaletteStyle(resolved.paletteStyle),
            rippleFps = AppearancePreferences.sanitizeRippleFps(resolved.rippleFps),
            customBgBlurDp = AppearancePreferences.sanitizeCustomBgBlurDp(resolved.customBgBlurDp),
            customBgScrimAlpha = AppearancePreferences.sanitizeCustomBgScrimAlpha(resolved.customBgScrimAlpha),
            customBgCardAlpha = AppearancePreferences.sanitizeCustomBgCardAlpha(resolved.customBgCardAlpha),
            customBgLuminance = AppearancePreferences.sanitizeCustomBgLuminance(resolved.customBgLuminance),
            appsFastScrollerSide = AppearancePreferences.sanitizeFastScrollerSide(resolved.appsFastScrollerSide),
        )
    }

    private fun load(): AppearancePreferences {
        val monet = prefs.getBoolean(KEY_MONET, false)
        val alreadyMigrated = prefs.getBoolean(KEY_ACCENT_V3_MIGRATED, false)
        val storedSeed = prefs.getInt(KEY_ACCENT_SEED, 0)
        val migratedSeed = if (prefs.contains(KEY_ACCENT_SEED)) {
            AppearancePreferences.migrateLegacyAccentSeedIndex(storedSeed, monet, alreadyMigrated)
        } else {
            0
        }
        if (!alreadyMigrated) {
            prefs.edit()
                .putInt(KEY_ACCENT_SEED, migratedSeed)
                .putBoolean(KEY_ACCENT_V3_MIGRATED, true)
                .apply()
        }

        val hasUserBgFile = CustomBackgroundManager.hasUserCustomFile(appContext)
        val bgEnabledStored = if (prefs.contains(KEY_CUSTOM_BG_ENABLED)) {
            prefs.getBoolean(KEY_CUSTOM_BG_ENABLED, AppearancePreferences.DEFAULT_CUSTOM_BG_ENABLED)
        } else {
            AppearancePreferences.DEFAULT_CUSTOM_BG_ENABLED
        }
        val storedCustomBgAccent = prefs.getInt(KEY_CUSTOM_BG_ACCENT_ARGB, 0)
        val storedCustomBgAlgoVer = prefs.getInt(KEY_CUSTOM_BG_ACCENT_ALGO_VER, 0).coerceAtLeast(0)
        val prevSeed = AppearancePreferences.sanitizePrevAccentSeedIndex(prefs.getInt(KEY_CUSTOM_BG_PREV_ACCENT_SEED, 0))
        val prevMonet = prefs.getBoolean(KEY_CUSTOM_BG_PREV_MONET, false)

        val rawLoaded = AppearancePreferences(
            theme = AppearancePreferences.sanitizeTheme(prefs.getString(KEY_THEME, "system")),
            monet = monet,
            accentSeedIndex = migratedSeed,
            paletteStyle = AppearancePreferences.sanitizePaletteStyle(prefs.getString(KEY_PALETTE_STYLE, "tonal")),
            glassIntensity = GlassIntensity.fromKey(prefs.getString(KEY_GLASS, GlassIntensity.STANDARD.key)),
            rippleEnabled = prefs.getBoolean(KEY_RIPPLE_ENABLED, true),
            rippleFps = AppearancePreferences.sanitizeRippleFps(prefs.getInt(KEY_RIPPLE_FPS, AppearancePreferences.DEFAULT_RIPPLE_FPS)),
            reduceMotion = prefs.getBoolean(KEY_REDUCE_MOTION, false),
            hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
            predictiveBack = prefs.getBoolean(KEY_PREDICTIVE_BACK, true),
            showDiagnostics = prefs.getBoolean(KEY_SHOW_DIAGNOSTICS, false),
            customBgEnabled = bgEnabledStored,
            customBgRevision = prefs.getLong(KEY_CUSTOM_BG_REVISION, 0L),
            customBgBlurDp = AppearancePreferences.sanitizeCustomBgBlurDp(
                prefs.getInt(KEY_CUSTOM_BG_BLUR_DP, AppearancePreferences.DEFAULT_CUSTOM_BG_BLUR_DP),
            ),
            customBgScrimAlpha = AppearancePreferences.sanitizeCustomBgScrimAlpha(
                prefs.getFloat(KEY_CUSTOM_BG_SCRIM_ALPHA, AppearancePreferences.DEFAULT_CUSTOM_BG_SCRIM_ALPHA),
            ),
            customBgCardAlpha = AppearancePreferences.sanitizeCustomBgCardAlpha(
                prefs.getFloat(KEY_CUSTOM_BG_CARD_ALPHA, AppearancePreferences.DEFAULT_CUSTOM_BG_CARD_ALPHA),
            ),
            customBgAccentArgb = storedCustomBgAccent,
            customBgAccentAlgoVer = storedCustomBgAlgoVer,
            customBgLuminance = AppearancePreferences.sanitizeCustomBgLuminance(
                prefs.getFloat(KEY_CUSTOM_BG_LUMINANCE, AppearancePreferences.DEFAULT_CUSTOM_BG_LUMINANCE),
            ),
            customBgPrevAccentSeedIndex = prevSeed,
            customBgPrevMonet = prevMonet,
            playbackCardExpanded = prefs.getBoolean(KEY_PLAYBACK_CARD_EXPANDED, false),
            appsFastScrollerSide = AppearancePreferences.sanitizeFastScrollerSide(
                prefs.getString(KEY_APPS_FAST_SCROLLER_SIDE, AppearancePreferences.FAST_SCROLLER_RIGHT),
            ),
        )
        val reconciled = AppearancePreferences.reconcileCustomBgStorage(rawLoaded, hasUserBgFileOnDisk = hasUserBgFile)
        val hasLegacyUserPhotoKey = prefs.contains(KEY_LEGACY_CUSTOM_BG_USING_USER_PHOTO)
        if (reconciled != rawLoaded || hasLegacyUserPhotoKey) {
            prefs.edit()
                .putBoolean(KEY_CUSTOM_BG_ENABLED, reconciled.customBgEnabled)
                .putInt(KEY_ACCENT_SEED, reconciled.accentSeedIndex)
                .putInt(KEY_CUSTOM_BG_ACCENT_ARGB, reconciled.customBgAccentArgb)
                .putInt(KEY_CUSTOM_BG_ACCENT_ALGO_VER, reconciled.customBgAccentAlgoVer)
                .remove(KEY_LEGACY_CUSTOM_BG_USING_USER_PHOTO)
                .apply()
        }
        return reconciled
    }

    companion object {
        private const val PREFS_NAME = "a2h_v2_prefs"
        private const val KEY_THEME = "theme"
        private const val KEY_MONET = "monet"
        private const val KEY_ACCENT_SEED = "accent_seed_index"
        private const val KEY_ACCENT_V3_MIGRATED = "accent_seed_v3_migrated"
        private const val KEY_PALETTE_STYLE = "palette_style"
        private const val KEY_GLASS = "glass_intensity"
        private const val KEY_RIPPLE_ENABLED = "ripple_enabled"
        private const val KEY_RIPPLE_FPS = "ripple_fps"
        private const val KEY_REDUCE_MOTION = "reduce_motion"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_PREDICTIVE_BACK = "predictive_back"
        private const val KEY_SHOW_DIAGNOSTICS = "show_diagnostics"
        private const val KEY_CUSTOM_BG_ENABLED = "custom_bg_enabled"
        private const val KEY_LEGACY_CUSTOM_BG_USING_USER_PHOTO = "custom_bg_using_user_photo"
        private const val KEY_CUSTOM_BG_REVISION = "custom_bg_revision"
        private const val KEY_CUSTOM_BG_BLUR_DP = "custom_bg_blur_dp"
        private const val KEY_CUSTOM_BG_SCRIM_ALPHA = "custom_bg_scrim_alpha"
        private const val KEY_CUSTOM_BG_CARD_ALPHA = "custom_bg_card_alpha"
        private const val KEY_CUSTOM_BG_ACCENT_ARGB = "custom_bg_accent_argb"
        private const val KEY_CUSTOM_BG_ACCENT_ALGO_VER = "custom_bg_accent_algo_ver"
        private const val KEY_CUSTOM_BG_LUMINANCE = "custom_bg_luminance"
        private const val KEY_CUSTOM_BG_PREV_ACCENT_SEED = "custom_bg_prev_accent_seed"
        private const val KEY_CUSTOM_BG_PREV_MONET = "custom_bg_prev_monet"
        private const val KEY_PLAYBACK_CARD_EXPANDED = "playback_card_expanded"
        private const val KEY_APPS_FAST_SCROLLER_SIDE = "apps_fast_scroller_side"
    }
}
