// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    val accentSeedIndex: Int = 0, // 0 = system wallpaper, 1..6 = curated HyperAccentSeeds
    val paletteStyle: String = "tonal", // "tonal" | "vibrant" | "neutral"
    val glassIntensity: GlassIntensity = GlassIntensity.STANDARD,
    val reduceMotion: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val predictiveBack: Boolean = true,
) {
    val effectiveGlassEnabled: Boolean
        get() = glassIntensity != GlassIntensity.OFF && !reduceMotion

    companion object {
        const val MAX_ACCENT_SEED_INDEX = 6
        val VALID_THEMES = setOf("system", "light", "dark")
        val VALID_PALETTE_STYLES = setOf("tonal", "vibrant", "neutral")

        fun sanitizeTheme(value: String?): String =
            if (value in VALID_THEMES) value!! else "system"

        fun sanitizeAccentSeedIndex(index: Int): Int =
            index.coerceIn(0, MAX_ACCENT_SEED_INDEX)

        fun sanitizePaletteStyle(value: String?): String =
            if (value in VALID_PALETTE_STYLES) value!! else "tonal"
    }
}

class PreferencesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _preferences = MutableStateFlow(load())
    val preferences: StateFlow<AppearancePreferences> = _preferences.asStateFlow()

    fun update(transform: (AppearancePreferences) -> AppearancePreferences) {
        val raw = transform(_preferences.value)
        val next = raw.copy(
            theme = AppearancePreferences.sanitizeTheme(raw.theme),
            accentSeedIndex = AppearancePreferences.sanitizeAccentSeedIndex(raw.accentSeedIndex),
            paletteStyle = AppearancePreferences.sanitizePaletteStyle(raw.paletteStyle),
        )
        _preferences.value = next
        prefs.edit()
            .putString(KEY_THEME, next.theme)
            .putBoolean(KEY_MONET, next.monet)
            .putInt(KEY_ACCENT_SEED, next.accentSeedIndex)
            .putString(KEY_PALETTE_STYLE, next.paletteStyle)
            .putString(KEY_GLASS, next.glassIntensity.key)
            .putBoolean(KEY_REDUCE_MOTION, next.reduceMotion)
            .putBoolean(KEY_HAPTICS, next.hapticsEnabled)
            .putBoolean(KEY_PREDICTIVE_BACK, next.predictiveBack)
            .apply()
    }

    private fun load(): AppearancePreferences = AppearancePreferences(
        theme = AppearancePreferences.sanitizeTheme(prefs.getString(KEY_THEME, "system")),
        monet = prefs.getBoolean(KEY_MONET, false),
        accentSeedIndex = AppearancePreferences.sanitizeAccentSeedIndex(prefs.getInt(KEY_ACCENT_SEED, 0)),
        paletteStyle = AppearancePreferences.sanitizePaletteStyle(prefs.getString(KEY_PALETTE_STYLE, "tonal")),
        glassIntensity = GlassIntensity.fromKey(prefs.getString(KEY_GLASS, GlassIntensity.STANDARD.key)),
        reduceMotion = prefs.getBoolean(KEY_REDUCE_MOTION, false),
        hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
        predictiveBack = prefs.getBoolean(KEY_PREDICTIVE_BACK, true),
    )

    companion object {
        private const val PREFS_NAME = "a2h_v2_prefs"
        private const val KEY_THEME = "theme"
        private const val KEY_MONET = "monet"
        private const val KEY_ACCENT_SEED = "accent_seed_index"
        private const val KEY_PALETTE_STYLE = "palette_style"
        private const val KEY_GLASS = "glass_intensity"
        private const val KEY_REDUCE_MOTION = "reduce_motion"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_PREDICTIVE_BACK = "predictive_back"
    }
}
