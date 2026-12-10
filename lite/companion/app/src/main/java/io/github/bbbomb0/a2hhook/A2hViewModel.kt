// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.bbbomb0.a2hhook.data.A2hRepository
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.AppCatalog
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.InstalledAppInfo
import io.github.bbbomb0.a2hhook.data.PreferencesStore
import io.github.bbbomb0.a2hhook.data.RepositoryFeedbackEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class A2hViewModel(application: Application) : AndroidViewModel(application) {
    private val preferencesStore = PreferencesStore(application)
    val repository = A2hRepository(viewModelScope)

    val uiState: StateFlow<A2hUiState> = repository.uiState
    val feedback: SharedFlow<RepositoryFeedbackEvent> = repository.feedback
    val preferences: StateFlow<AppearancePreferences> = preferencesStore.preferences

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private var refreshAppsJob: Job? = null
    private var lastAppsRefreshUptimeMs: Long = 0L

    init {
        refreshInstalledApps(force = true)
    }

    fun setForeground(active: Boolean) {
        repository.setForeground(active)
        if (active) {
            refreshInstalledApps(force = false)
        }
    }

    /**
     * Coalesced background `PackageManager` scan on `Dispatchers.IO`.
     * Prevents triple cold-start scans from `init` + `onStart` + `onResume` while still
     * immediately re-scanning when HyperOS grants installed-app query permission.
     */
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

    fun updatePreferences(transform: (AppearancePreferences) -> AppearancePreferences) {
        preferencesStore.update(transform)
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
