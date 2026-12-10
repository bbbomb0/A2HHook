// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.bbbomb0.a2hhook.data.A2hRepository
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.AppCatalog
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.CustomBackgroundManager
import io.github.bbbomb0.a2hhook.data.CustomBgImportResult
import io.github.bbbomb0.a2hhook.data.InstalledAppInfo
import io.github.bbbomb0.a2hhook.data.PreferencesStore
import io.github.bbbomb0.a2hhook.data.RepositoryFeedbackEvent
import io.github.bbbomb0.a2hhook.ui.components.CropRectF
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Active interactive cropper request:
 * - [pendingUri] != null: user just picked a photo from gallery (cropping before saving!).
 * - [pendingUri] == null: user tapped「裁剪区域」to re-crop their saved custom background image.
 */
data class CustomBgCropRequest(
    val pendingUri: Uri? = null,
    val requestId: Long = System.currentTimeMillis(),
)

class A2hViewModel(application: Application) : AndroidViewModel(application) {
    private val preferencesStore = PreferencesStore(application)
    val repository = A2hRepository(viewModelScope)

    val uiState: StateFlow<A2hUiState> = repository.uiState
    val feedback: SharedFlow<RepositoryFeedbackEvent> = repository.feedback
    val preferences: StateFlow<AppearancePreferences> = preferencesStore.preferences

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _activeCropRequest = MutableStateFlow<CustomBgCropRequest?>(null)
    val activeCropRequest: StateFlow<CustomBgCropRequest?> = _activeCropRequest.asStateFlow()

    private var refreshAppsJob: Job? = null
    private var lastAppsRefreshUptimeMs: Long = 0L

    init {
        refreshInstalledApps(force = true)
        ensureActiveBackgroundMetrics()
    }

    fun setForeground(active: Boolean) {
        repository.setForeground(active)
        if (active) {
            refreshInstalledApps(force = false)
        }
    }

    fun refreshInstalledApps(force: Boolean = false) {
        if (refreshAppsJob?.isActive == true) return
        val now = SystemClock.uptimeMillis()
        if (!force && _installedApps.value.size > 15 && now - lastAppsRefreshUptimeMs < MIN_APPS_REFRESH_INTERVAL_MS) {
            return
        }
        refreshAppsJob = viewModelScope.launch {
            val loaded = AppCatalog.loadInstalledApps(getApplication())
            _installedApps.value = loaded
            lastAppsRefreshUptimeMs = SystemClock.uptimeMillis()
        }
    }

    /** Live in-memory preview update during 120 Hz slider drags (ZERO SharedPreferences writes!). */
    fun previewPreferences(transform: (AppearancePreferences) -> AppearancePreferences) {
        preferencesStore.preview(transform)
    }

    fun updatePreferences(transform: (AppearancePreferences) -> AppearancePreferences) {
        preferencesStore.update(transform)
    }

    /**
     * Populates dominant accent & mean luminance for an existing user-picked background image,
     * and auto-migrates legacy pre-R6 gamma-less OkLCH caches (`custom_bg_accent_algo_ver < 2`) once.
     */
    private fun ensureActiveBackgroundMetrics() {
        val cur = preferencesStore.preferences.value
        if (!AppearancePreferences.needsCustomBgAccentReextract(cur)) return
        viewModelScope.launch {
            val metrics = CustomBackgroundManager.extractActiveMetrics(getApplication()) ?: return@launch
            preferencesStore.update { latest ->
                if (!AppearancePreferences.needsCustomBgAccentReextract(latest)) latest
                else latest.copy(
                    customBgAccentArgb = metrics.dominantAccentArgb,
                    customBgLuminance = metrics.meanLuminance,
                    customBgAccentAlgoVer = AppearancePreferences.CURRENT_CUSTOM_BG_ACCENT_ALGO_VER,
                )
            }
        }
    }

    /** Opens the full-screen interactive viewport cropper for a freshly picked gallery URI or saved user photo. */
    fun openCustomBgCropper(pendingUri: Uri? = null) {
        if (pendingUri == null && !CustomBackgroundManager.hasUserCustomFile(getApplication())) {
            return
        }
        _activeCropRequest.value = CustomBgCropRequest(pendingUri = pendingUri)
    }

    fun dismissCustomBgCropper() {
        _activeCropRequest.value = null
    }

    /**
     * Applies the user's interactive viewport crop atomically into `custom_bg.webp`
     * (preserving uncropped `custom_bg_source.webp` for future re-crops, ZERO `config.json` writes!).
     */
    suspend fun applyCustomBgCrop(
        pendingUri: Uri?,
        cropRect: CropRectF,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
    ): Result<CustomBgImportResult> {
        val result = CustomBackgroundManager.applyCropAndSave(
            context = getApplication(),
            pendingUri = pendingUri,
            sourceCropRect = cropRect,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
        )
        result.onSuccess { info ->
            _activeCropRequest.value = null
            preferencesStore.update { cur ->
                cur.copy(
                    customBgEnabled = true,
                    customBgRevision = info.revision,
                    customBgAccentArgb = info.dominantAccentArgb,
                    customBgAccentAlgoVer = AppearancePreferences.CURRENT_CUSTOM_BG_ACCENT_ALGO_VER,
                    customBgLuminance = info.meanLuminance,
                )
            }
        }
        return result
    }

    /**
     * Toggles a saved user custom background ON/OFF without losing the cropped image.
     * Turning OFF automatically restores the prior accent/Monet state if「提取主色」was active!
     */
    fun setCustomBackgroundEnabled(enabled: Boolean) {
        if (enabled) {
            if (!CustomBackgroundManager.hasUserCustomFile(getApplication())) return
            preferencesStore.update { it.copy(customBgEnabled = true) }
            ensureActiveBackgroundMetrics()
        } else {
            preferencesStore.update { cur ->
                AppearancePreferences.restoreAccentAfterCustomBgDisabled(cur)
                    .copy(customBgEnabled = false)
            }
        }
    }

    /** Reversible toggle for「提取主色」: click once to extract, click again to restore prior theme! */
    fun toggleCustomBgAccentExtraction() {
        preferencesStore.update { cur ->
            AppearancePreferences.toggleCustomBgAccentExtraction(cur)
        }
    }

    /** Removes user custom background WebP files, disables background cleanly, and restores prior accent. */
    fun clearCustomBackground() {
        viewModelScope.launch {
            CustomBackgroundManager.clearBackground(getApplication())
            preferencesStore.update { cur ->
                AppearancePreferences.restoreAccentAfterCustomBgDisabled(cur).copy(
                    customBgEnabled = false,
                    customBgRevision = System.currentTimeMillis(),
                    customBgAccentArgb = 0,
                    customBgAccentAlgoVer = 0,
                )
            }
        }
    }

    suspend fun exportDiagnostics(): Result<String> = repository.exportDiagnostics()

    override fun onCleared() {
        repository.shutdown()
        super.onCleared()
    }

    companion object {
        private const val MIN_APPS_REFRESH_INTERVAL_MS = 3_000L
    }
}
