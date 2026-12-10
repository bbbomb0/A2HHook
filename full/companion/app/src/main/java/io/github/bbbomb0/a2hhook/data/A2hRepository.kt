// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ConnectionStatus {
    CONNECTING,
    CONNECTED,
    ROOT_NOT_AUTHORIZED,
    ROOT_DENIED,
    ROOT_UNAVAILABLE,
    MODULE_MISSING,
    DAEMON_UNAVAILABLE,
    ERROR,
}

enum class BannerTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
}

@Immutable
data class BannerNotice(
    val id: Long = System.nanoTime(),
    val tone: BannerTone,
    val title: String,
    val detail: String = "",
    /** When non-null, restricts transient action feedback banners to that specific tab. */
    val scope: MainTab? = null,
) {
    fun isVisibleOn(tab: MainTab): Boolean = scope == null || scope == tab
}

enum class RepositoryFeedbackEvent {
    VERIFIED_LOCK_IN,
    CAPACITY_REJECT,
    ERROR_REJECT,
}

@Immutable
data class A2hUiState(
    val connection: ConnectionStatus = ConnectionStatus.CONNECTING,
    val connectionDetail: String = "",
    val watchStreamLive: Boolean = false,
    val sync: OptimisticSyncState = OptimisticSyncState(),
    val stagedUpgrade: StagedUpgradeState = StagedUpgradeState(),
    val recentlyVerifiedPackages: Set<String> = emptySet(),
    val banner: BannerNotice? = null,
    val busyAction: String? = null,
    val lastDspTest: DspTestResult? = null,
    val logs: List<String> = emptyList(),
    val logsLoading: Boolean = false,
) {
    val snapshot: StateSnapshot? get() = sync.snapshot
    val isPreRebootLocked: Boolean get() = stagedUpgrade.isPreRebootStaged
}

/**
 * Single source of truth for A2HHook Full (`v3.0.0-full`) Companion App state.
 *
 * - Owns lifecycle-bound `a2hctl watch` streaming subscription (auto-destroyed on `onStop()`).
 * - Detects pre-reboot Lite v2 grace window and locks all v3 mutations so live Lite `config.json`
 *   is never corrupted before reboot/hot-takeover.
 * - Handles CAS (`rc=73`), pool capacity (`rc=79`), unsupported HAL (`rc=78`), and DSP self-tests.
 */
class A2hRepository(
    private val scope: CoroutineScope,
    private val client: RootCommandExecutor = RootClient(),
) {
    private val _uiState = MutableStateFlow(A2hUiState())
    val uiState: StateFlow<A2hUiState> = _uiState.asStateFlow()

    private val _feedback = MutableSharedFlow<RepositoryFeedbackEvent>(extraBufferCapacity = 8)
    val feedback: SharedFlow<RepositoryFeedbackEvent> = _feedback.asSharedFlow()

    private var watchJob: Job? = null
    private var debounceCommitJob: Job? = null
    private var debounceTuningJob: Job? = null
    private var verifiedBadgeClearJob: Job? = null
    private var foregrounded = false
    private var lastVerifiedRevision: Long = 0L
    private var latestMarkers = StagedMarkersCheck()

    fun setForeground(active: Boolean) {
        if (foregrounded == active) return
        foregrounded = active
        if (active) {
            startStreaming()
        } else {
            stopStreaming()
            client.closeCommandShell()
        }
    }

    fun shutdown() {
        foregrounded = false
        debounceCommitJob?.cancel()
        debounceCommitJob = null
        debounceTuningJob?.cancel()
        debounceTuningJob = null
        verifiedBadgeClearJob?.cancel()
        verifiedBadgeClearJob = null
        stopStreaming()
        client.forceCloseCommandShell()
    }

    fun reconnectNow() {
        stopStreaming()
        _uiState.update {
            it.copy(
                connection = ConnectionStatus.CONNECTING,
                connectionDetail = "",
                banner = null,
            )
        }
        if (foregrounded) {
            startStreaming()
        } else {
            scope.launch { fetchStatusOnce() }
        }
    }

    fun onExternalStateChanged() {
        scope.launch { fetchStatusOnce() }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(banner = null) }
    }

    private fun startStreaming() {
        watchJob?.cancel()
        watchJob = scope.launch {
            launch {
                refreshStagedMarkers()
                fetchStatusOnce()
            }

            var backoffMs = 600L
            while (isActive && foregrounded) {
                val reason = client.watch(
                    onConnected = {
                        backoffMs = 600L
                        _uiState.update {
                            it.copy(
                                connection = ConnectionStatus.CONNECTED,
                                connectionDetail = "",
                                watchStreamLive = true,
                            )
                        }
                    },
                    onSnapshot = { snapshot ->
                        applyIncomingSnapshot(snapshot)
                    },
                )
                _uiState.update { it.copy(watchStreamLive = false) }
                if (!isActive || !foregrounded) break

                when (reason) {
                    WatchEndReason.CANCELLED -> break
                    WatchEndReason.ROOT_DENIED -> {
                        _uiState.update {
                            it.copy(
                                connection = ConnectionStatus.ROOT_DENIED,
                                connectionDetail = "请在 KernelSU / 管理器中授予 A2HHook Root 权限",
                            )
                        }
                        break
                    }
                    WatchEndReason.ROOT_UNAVAILABLE -> {
                        _uiState.update {
                            it.copy(
                                connection = ConnectionStatus.ROOT_UNAVAILABLE,
                                connectionDetail = "未检测到可用的 su 二进制文件",
                            )
                        }
                        break
                    }
                    WatchEndReason.MODULE_MISSING -> {
                        _uiState.update {
                            it.copy(
                                connection = ConnectionStatus.MODULE_MISSING,
                                connectionDetail = "未检测到 A2HHook 模块 (/data/adb/modules/a2h_hook/bin/a2hctl)",
                            )
                        }
                        break
                    }
                    WatchEndReason.ROOT_NOT_AUTHORIZED -> {
                        val rootProbe = client.probeRoot()
                        val mapped = mapRootFailure(rootProbe)
                        if (mapped == ConnectionStatus.ROOT_DENIED ||
                            mapped == ConnectionStatus.ROOT_NOT_AUTHORIZED ||
                            mapped == ConnectionStatus.ROOT_UNAVAILABLE
                        ) {
                            _uiState.update {
                                it.copy(
                                    connection = mapped,
                                    connectionDetail = defaultDetailFor(mapped),
                                )
                            }
                            break
                        }
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                    }
                    WatchEndReason.DAEMON_UNAVAILABLE -> {
                        _uiState.update {
                            it.copy(
                                connection = ConnectionStatus.DAEMON_UNAVAILABLE,
                                connectionDetail = "a2hd 正在启动或打盹，自动重连中…",
                            )
                        }
                        fetchStatusOnce()
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                    }
                    WatchEndReason.STREAM_EOF, WatchEndReason.ERROR -> {
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                    }
                }
            }
        }
    }

    private fun stopStreaming() {
        watchJob?.cancel()
        watchJob = null
        _uiState.update { it.copy(watchStreamLive = false) }
    }

    private suspend fun refreshStagedMarkers() {
        latestMarkers = client.checkStagedUpgradeMarkers()
        _uiState.update { current ->
            current.copy(
                stagedUpgrade = StagedUpgradeState.evaluate(
                    updateMarkerExists = latestMarkers.updateMarkerExists,
                    modulesUpdatePropExists = latestMarkers.modulesUpdatePropExists,
                    snapshot = current.snapshot,
                ),
            )
        }
    }

    suspend fun fetchStatusOnce() {
        val result = client.status()
        if (result.exitCode == 0) {
            val parsed = StateJsonParser.parseStateSnapshot(result.stdout)
            if (parsed != null) {
                applyIncomingSnapshot(parsed)
                _uiState.update {
                    it.copy(
                        connection = ConnectionStatus.CONNECTED,
                        connectionDetail = "",
                    )
                }
                return
            }
        }
        val mapped = mapRootFailure(result)
        _uiState.update { current ->
            if (current.snapshot != null && mapped == ConnectionStatus.DAEMON_UNAVAILABLE) {
                current.copy(
                    connection = mapped,
                    connectionDetail = defaultDetailFor(mapped),
                )
            } else if (current.snapshot == null) {
                current.copy(
                    connection = mapped,
                    connectionDetail = defaultDetailFor(mapped),
                )
            } else {
                current
            }
        }
    }

    private fun guardPreRebootReadOnly(): Boolean {
        if (!_uiState.value.isPreRebootLocked) return false
        _feedback.tryEmit(RepositoryFeedbackEvent.ERROR_REJECT)
        _uiState.update {
            it.copy(
                banner = BannerNotice(
                    tone = BannerTone.WARNING,
                    title = "更新已暂存，当前只读保护",
                    detail = "新版本待重启生效，已锁定修改防止误伤旧版配置。",
                ),
            )
        }
        return true
    }

    fun setMode(mode: String) {
        if (guardPreRebootReadOnly()) return
        if (mode !in setOf(A2hModes.GLOBAL, A2hModes.WHITELIST, A2hModes.OFF)) return
        val previous = _uiState.value.sync
        if (previous.effectiveMode == mode && previous.pendingMode == null) return

        _uiState.update { it.copy(sync = it.sync.withOptimisticMode(mode), banner = null) }
        scope.launch {
            val result = client.setMode(mode)
            handleMutationResult(
                result = result,
                clearPendingMode = true,
                clearPendingWhitelist = false,
                clearPendingRoutes = false,
                clearPendingDsp = false,
                touchedPackages = emptySet(),
            )
        }
    }

    fun togglePackage(packageName: String, enabled: Boolean) {
        if (guardPreRebootReadOnly()) return
        val trimmed = packageName.trim()
        if (!PoolBudget.isValidPackageName(trimmed)) return

        val currentSync = _uiState.value.sync
        val currentList = currentSync.effectiveWhitelist
        val exists = currentList.any { it.packageName == trimmed }
        val updated = if (exists) {
            currentList.map { if (it.packageName == trimmed) it.copy(enabled = enabled) else it }
        } else {
            currentList + WhitelistEntry(packageName = trimmed, enabled = enabled)
        }
        stageWhitelistEdit(updated, touchedPackage = trimmed)
    }

    fun addPackage(packageName: String): String? {
        if (guardPreRebootReadOnly()) {
            return "更新待重启，当前只读保护"
        }
        val trimmed = packageName.trim()
        if (!PoolBudget.isValidPackageName(trimmed)) {
            return "包名不太对（如 com.spotify.music）"
        }
        val currentSync = _uiState.value.sync
        val currentList = currentSync.effectiveWhitelist
        val updated = if (currentList.any { it.packageName == trimmed }) {
            currentList.map { if (it.packageName == trimmed) it.copy(enabled = true) else it }
        } else {
            currentList + WhitelistEntry(packageName = trimmed, enabled = true)
        }
        val bytesMax = currentSync.effectiveBytesMax
        if (!PoolBudget.canFit(updated, bytesMax)) {
            _feedback.tryEmit(RepositoryFeedbackEvent.CAPACITY_REJECT)
            return "名单装满啦（上限 ${bytesMax} B），先取消几个不常用的应用吧"
        }
        stageWhitelistEdit(updated, touchedPackage = trimmed)
        return null
    }

    fun removePackage(packageName: String) {
        if (guardPreRebootReadOnly()) return
        val currentList = _uiState.value.sync.effectiveWhitelist
        val updated = currentList.filterNot { it.packageName == packageName }
        stageWhitelistEdit(updated, touchedPackage = packageName)
    }

    fun restoreOfficialDefaults() {
        if (guardPreRebootReadOnly()) return
        val defaults = PoolBudget.defaultOfficialWhitelist()
        stageWhitelistEdit(defaults, touchedPackage = null)
        _uiState.update {
            it.copy(
                banner = BannerNotice(
                    tone = BannerTone.INFO,
                    title = "正在恢复官方 6 款…",
                    scope = MainTab.APPS,
                ),
            )
        }
    }

    fun setLoggingEnabled(enabled: Boolean) {
        if (guardPreRebootReadOnly()) return
        val currentSnapshot = _uiState.value.snapshot ?: return
        val syncNow = _uiState.value.sync
        val cfg = currentSnapshot.config.copy(
            mode = syncNow.effectiveMode,
            logging = enabled,
            whitelist = syncNow.effectiveWhitelist,
            routes = syncNow.effectiveRoutes,
            dsp = syncNow.effectiveDsp,
        )
        scope.launch {
            commitConfig(cfg, expectedRevision = currentSnapshot.desiredRevision, touchedPackages = emptySet())
        }
    }

    fun setRouteEnabled(routeKey: String, enabled: Boolean) {
        updateRoutes(debounced = false) { routes ->
            when (routeKey) {
                "speaker" -> routes.copy(speaker = routes.speaker.copy(enabled = enabled))
                "background" -> routes.copy(background = routes.background.copy(enabled = enabled))
                "bluetooth" -> routes.copy(bluetooth = routes.bluetooth.copy(enabled = enabled))
                "usb" -> routes.copy(usb = routes.usb.copy(enabled = enabled))
                else -> routes
            }
        }
    }

    fun updateRoutes(
        debounced: Boolean = false,
        transform: (RoutesConfig) -> RoutesConfig,
    ) {
        if (guardPreRebootReadOnly()) return
        val currentSync = _uiState.value.sync
        val rawNext = transform(currentSync.effectiveRoutes)
        val sanitized = rawNext.copy(
            bluetooth = rawNext.bluetooth.copy(
                latencyOffsetMs = rawNext.bluetooth.latencyOffsetMs.coerceIn(
                    TapSyncMath.MIN_BT_OFFSET_MS,
                    TapSyncMath.MAX_BT_OFFSET_MS,
                ),
            ),
            usb = rawNext.usb.copy(
                latencyOffsetMs = rawNext.usb.latencyOffsetMs.coerceIn(
                    TapSyncMath.MIN_USB_OFFSET_MS,
                    TapSyncMath.MAX_USB_OFFSET_MS,
                ),
            ),
        )
        _uiState.update {
            it.copy(
                sync = it.sync.withOptimisticRoutes(sanitized),
                banner = null,
            )
        }
        scheduleConfigCommit(debounced = debounced)
    }

    fun updateDsp(
        debounced: Boolean = false,
        transform: (DspConfig) -> DspConfig,
    ) {
        if (guardPreRebootReadOnly()) return
        val currentSync = _uiState.value.sync
        val rawNext = transform(currentSync.effectiveDsp)
        val sanitized = rawNext.copy(
            sinkPolicy = DspSinkPolicies.sanitize(rawNext.sinkPolicy),
            gainScale = rawNext.gainScale.coerceIn(0.25f, 2.00f),
        )
        _uiState.update {
            it.copy(
                sync = it.sync.withOptimisticDsp(sanitized),
                banner = null,
            )
        }
        scheduleConfigCommit(debounced = debounced)
    }

    fun applyBluetoothTapSyncOffset(offsetMs: Int, deviceKey: String? = null) {
        val clamped = offsetMs.coerceIn(TapSyncMath.MIN_BT_OFFSET_MS, TapSyncMath.MAX_BT_OFFSET_MS)
        val cleanKey = deviceKey?.trim().orEmpty().take(63)
        updateRoutes(debounced = false) { routes ->
            val nextOffsets = if (cleanKey.isNotEmpty() && routes.bluetooth.deviceOffsets.size < 16) {
                routes.bluetooth.deviceOffsets + (cleanKey to clamped)
            } else {
                routes.bluetooth.deviceOffsets
            }
            routes.copy(
                bluetooth = routes.bluetooth.copy(
                    latencyOffsetMs = clamped,
                    autoCodecCompensation = false,
                    deviceOffsets = nextOffsets,
                ),
            )
        }
        _uiState.update {
            it.copy(
                banner = BannerNotice(
                    tone = BannerTone.SUCCESS,
                    title = "蓝牙对拍已设为 $clamped ms",
                    detail = if (cleanKey.isNotEmpty()) "已记住设备 $cleanKey" else "已存为默认蓝牙补偿",
                    scope = MainTab.SETTINGS,
                ),
            )
        }
    }

    fun runDspTest(sink: String = DspSinkPolicies.AUTO, durationMs: Int = 300) {
        if (guardPreRebootReadOnly()) return
        if (_uiState.value.busyAction != null) return
        _uiState.update { it.copy(busyAction = "dsp_test", banner = null) }
        scope.launch {
            try {
                // Allow any transient OS touch-feedback pulse on CS40L26 (`vibe_state=1`) to settle
                // before acquiring the TDM self-test lease (avoids `-ECANCELED` / `write_errno=125`).
                delay(DSP_TEST_SETTLE_MS)
                var result = client.dspTest(sink = sink, durationMs = durationMs)
                var parsed = StateJsonParser.parseDspTestResult(result.stdout)
                if ((result.exitCode != 0 || parsed?.ok == false) && parsed?.writeErrno == 125) {
                    delay(DSP_TEST_ECANCELED_RETRY_MS)
                    result = client.dspTest(sink = sink, durationMs = durationMs)
                    parsed = StateJsonParser.parseDspTestResult(result.stdout)
                }
                if (result.exitCode == 0 && parsed != null) {
                    _uiState.update {
                        it.copy(
                            lastDspTest = parsed,
                            banner = BannerNotice(
                                tone = if (parsed.ok && !parsed.fallbackActive) BannerTone.SUCCESS else BannerTone.WARNING,
                                title = if (parsed.ok) "TDM 自测通过 (${parsed.activeSink})" else "DSP 自测未通过",
                                detail = buildString {
                                    append("appl=${parsed.applPtr} hw=${parsed.hwPtr} vibe=${parsed.vibeStatePeak}")
                                    if (parsed.fallbackActive && parsed.fallbackReason.isNotBlank()) {
                                        append(" · 回退: ${parsed.fallbackReason}")
                                    }
                                    append(if (parsed.alsaRestored) " · ALSA 已还原" else " · 请检查 ALSA")
                                },
                                scope = MainTab.DIAGNOSTICS,
                            ),
                        )
                    }
                    if (parsed.ok) {
                        _feedback.tryEmit(RepositoryFeedbackEvent.VERIFIED_LOCK_IN)
                    } else {
                        _feedback.tryEmit(RepositoryFeedbackEvent.ERROR_REJECT)
                    }
                } else {
                    _feedback.tryEmit(RepositoryFeedbackEvent.ERROR_REJECT)
                    val apiErr = StateJsonParser.parseErrorMessage(result.stdout)
                        ?: StateJsonParser.parseErrorMessage(result.stderr)
                    val detail = TelemetryHonesty.formatDspTestFailureReason(
                        parsed = parsed,
                        apiMessage = apiErr?.message,
                        stderr = result.stderr,
                        exitCode = result.exitCode,
                    )
                    _uiState.update {
                        it.copy(
                            lastDspTest = parsed,
                            banner = BannerNotice(
                                tone = BannerTone.ERROR,
                                title = "TDM 硬件链路自测失败",
                                detail = detail,
                                scope = MainTab.DIAGNOSTICS,
                            ),
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(busyAction = null) }
            }
        }
    }

    fun reprobe() {
        if (guardPreRebootReadOnly()) return
        if (_uiState.value.busyAction != null) return
        _uiState.update { it.copy(busyAction = "reprobe", banner = null) }
        scope.launch {
            try {
                val result = client.reprobe()
                handleMutationResult(
                    result = result,
                    clearPendingMode = true,
                    clearPendingWhitelist = true,
                    clearPendingRoutes = true,
                    clearPendingDsp = true,
                    touchedPackages = emptySet(),
                    successBanner = BannerNotice(
                        tone = BannerTone.SUCCESS,
                        title = "重新探测并同步完成",
                    ),
                )
            } finally {
                _uiState.update { it.copy(busyAction = null) }
            }
        }
    }

    fun rollback() {
        if (guardPreRebootReadOnly()) return
        if (_uiState.value.busyAction != null) return
        _uiState.update { it.copy(busyAction = "rollback", banner = null) }
        scope.launch {
            try {
                val result = client.rollback()
                handleMutationResult(
                    result = result,
                    clearPendingMode = true,
                    clearPendingWhitelist = true,
                    clearPendingRoutes = true,
                    clearPendingDsp = true,
                    touchedPackages = emptySet(),
                    successBanner = BannerNotice(
                        tone = BannerTone.INFO,
                        title = "已安全回滚至原厂",
                        detail = "共享池已清零、租约已释放，音频不断流",
                        scope = MainTab.DIAGNOSTICS,
                    ),
                )
            } finally {
                _uiState.update { it.copy(busyAction = null) }
            }
        }
    }

    fun refreshLogs(lines: Int = 160) {
        _uiState.update { it.copy(logsLoading = true) }
        scope.launch {
            try {
                val result = client.logs(lines)
                if (result.exitCode == 0) {
                    val parsed = StateJsonParser.parseLogs(result.stdout)
                    _uiState.update { it.copy(logs = parsed, logsLoading = false) }
                } else {
                    _uiState.update { it.copy(logsLoading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(logsLoading = false) }
            }
        }
    }

    suspend fun exportDiagnostics(): Result<String> {
        val result = client.diag()
        return if (result.exitCode == 0 && result.stdout.isNotBlank()) {
            Result.success(result.stdout)
        } else {
            val detail = result.stderr.trim().ifBlank { "a2hctl diag 返回错误码 ${result.exitCode}" }
            Result.failure(IllegalStateException(detail))
        }
    }

    private fun scheduleConfigCommit(debounced: Boolean) {
        debounceTuningJob?.cancel()
        debounceTuningJob = scope.launch {
            if (debounced) delay(TUNING_DEBOUNCE_MS)
            val stateNow = _uiState.value
            val baseConfig = stateNow.snapshot?.config ?: A2hConfig()
            val commitConfig = baseConfig.copy(
                schema = 3,
                mode = stateNow.sync.effectiveMode,
                whitelist = stateNow.sync.effectiveWhitelist,
                routes = stateNow.sync.effectiveRoutes,
                dsp = stateNow.sync.effectiveDsp,
            )
            commitConfig(
                config = commitConfig,
                expectedRevision = stateNow.snapshot?.desiredRevision,
                touchedPackages = emptySet(),
                clearRoutes = true,
                clearDsp = true,
            )
        }
    }

    private fun stageWhitelistEdit(updated: List<WhitelistEntry>, touchedPackage: String?) {
        val currentSync = _uiState.value.sync
        val bytesMax = currentSync.effectiveBytesMax
        if (!PoolBudget.canFit(updated, bytesMax)) {
            _feedback.tryEmit(RepositoryFeedbackEvent.CAPACITY_REJECT)
            _uiState.update {
                it.copy(
                    banner = BannerNotice(
                        tone = BannerTone.WARNING,
                        title = "名单空间已满（上限 ${bytesMax} B）",
                        detail = "最多可容纳约 ${bytesMax - 1} B 包名，原有配置已安全保留",
                        scope = MainTab.APPS,
                    ),
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                sync = it.sync.withOptimisticWhitelist(updated, touchedPackage),
                banner = null,
            )
        }

        debounceCommitJob?.cancel()
        debounceCommitJob = scope.launch {
            delay(WHITELIST_DEBOUNCE_MS)
            val stateNow = _uiState.value
            val pendingList = stateNow.sync.pendingWhitelist ?: return@launch
            val touched = stateNow.sync.pendingPackages
            val baseConfig = stateNow.snapshot?.config ?: A2hConfig()
            val commitConfig = baseConfig.copy(
                schema = 3,
                mode = stateNow.sync.effectiveMode,
                whitelist = pendingList,
                routes = stateNow.sync.effectiveRoutes,
                dsp = stateNow.sync.effectiveDsp,
            )
            commitConfig(
                config = commitConfig,
                expectedRevision = stateNow.snapshot?.desiredRevision,
                touchedPackages = touched,
                clearWhitelist = true,
            )
        }
    }

    private suspend fun commitConfig(
        config: A2hConfig,
        expectedRevision: Long?,
        touchedPackages: Set<String>,
        clearWhitelist: Boolean = false,
        clearRoutes: Boolean = false,
        clearDsp: Boolean = false,
    ) {
        val payload = CommitPayload(
            expectedRevision = expectedRevision?.takeIf { it > 0L },
            mode = config.mode,
            logging = config.logging,
            whitelist = config.whitelist,
            routes = config.routes,
            dsp = config.dsp,
        )
        val jsonText = ContractJson.encodeToString(CommitPayload.serializer(), payload)
        val result = client.commit(jsonText)
        handleMutationResult(
            result = result,
            clearPendingMode = false,
            clearPendingWhitelist = clearWhitelist,
            clearPendingRoutes = clearRoutes,
            clearPendingDsp = clearDsp,
            touchedPackages = touchedPackages,
        )
    }

    private suspend fun handleMutationResult(
        result: RootCommandResult,
        clearPendingMode: Boolean,
        clearPendingWhitelist: Boolean,
        clearPendingRoutes: Boolean,
        clearPendingDsp: Boolean,
        touchedPackages: Set<String>,
        successBanner: BannerNotice? = null,
    ) {
        if (result.exitCode == 0) {
            val parsed = StateJsonParser.parseStateSnapshot(result.stdout)
            if (parsed != null) {
                applyIncomingSnapshot(
                    snapshot = parsed,
                    clearPendingMode = clearPendingMode,
                    clearPendingWhitelist = clearPendingWhitelist,
                    clearPendingRoutes = clearPendingRoutes,
                    clearPendingDsp = clearPendingDsp,
                    verifiedPackages = touchedPackages,
                )
            } else {
                _uiState.update {
                    it.copy(
                        sync = it.sync.copy(
                            pendingMode = if (clearPendingMode) null else it.sync.pendingMode,
                            pendingWhitelist = if (clearPendingWhitelist) null else it.sync.pendingWhitelist,
                            pendingRoutes = if (clearPendingRoutes) null else it.sync.pendingRoutes,
                            pendingDsp = if (clearPendingDsp) null else it.sync.pendingDsp,
                            pendingPackages = if (clearPendingWhitelist) emptySet() else it.sync.pendingPackages,
                        ),
                    )
                }
                fetchStatusOnce()
            }
            if (successBanner != null) {
                _uiState.update { it.copy(banner = successBanner) }
            }
            return
        }

        _uiState.update { it.copy(sync = it.sync.revertPending()) }
        val apiError = StateJsonParser.parseErrorMessage(result.stdout)
            ?: StateJsonParser.parseErrorMessage(result.stderr)

        when (result.status) {
            RootAccessStatus.CONFLICT -> {
                _uiState.update {
                    it.copy(
                        banner = BannerNotice(
                            tone = BannerTone.INFO,
                            title = "配置版本已更新（CAS 冲突）",
                            detail = "已在其他入口修改配置，已自动同步最新状态",
                        ),
                    )
                }
                fetchStatusOnce()
            }
            RootAccessStatus.CAPACITY_EXCEEDED -> {
                _feedback.tryEmit(RepositoryFeedbackEvent.CAPACITY_REJECT)
                _uiState.update {
                    it.copy(
                        banner = BannerNotice(
                            tone = BannerTone.WARNING,
                            title = "白名单超出共享内存池容量",
                            detail = apiError?.message?.ifBlank { "原有白名单配置已完整保留" }
                                ?: "原有白名单配置已完整保留",
                        ),
                    )
                }
                fetchStatusOnce()
            }
            RootAccessStatus.UNSUPPORTED -> {
                _feedback.tryEmit(RepositoryFeedbackEvent.ERROR_REJECT)
                _uiState.update {
                    it.copy(
                        banner = BannerNotice(
                            tone = BannerTone.ERROR,
                            title = "当前音频 HAL 不符合结构安全校验",
                            detail = apiError?.message?.ifBlank { "已自动安全熔断，未修改任何内存字节" }
                                ?: "已自动安全熔断，未修改任何内存字节",
                        ),
                    )
                }
                fetchStatusOnce()
            }
            RootAccessStatus.DENIED,
            RootAccessStatus.NOT_AUTHORIZED,
            RootAccessStatus.UNAVAILABLE,
            RootAccessStatus.MODULE_MISSING,
            RootAccessStatus.DAEMON_UNAVAILABLE -> {
                _feedback.tryEmit(RepositoryFeedbackEvent.ERROR_REJECT)
                val mapped = mapRootFailure(result)
                _uiState.update {
                    it.copy(
                        connection = mapped,
                        connectionDetail = defaultDetailFor(mapped),
                        banner = BannerNotice(
                            tone = BannerTone.ERROR,
                            title = defaultDetailFor(mapped),
                        ),
                    )
                }
            }
            else -> {
                _feedback.tryEmit(RepositoryFeedbackEvent.ERROR_REJECT)
                val detail = apiError?.message?.ifBlank { null }
                    ?: result.stderr.trim().take(120).ifBlank { "命令返回错误码 ${result.exitCode}" }
                _uiState.update {
                    it.copy(
                        banner = BannerNotice(
                            tone = BannerTone.ERROR,
                            title = "操作未能完成",
                            detail = detail,
                        ),
                    )
                }
            }
        }
    }

    private fun applyIncomingSnapshot(
        snapshot: StateSnapshot,
        clearPendingMode: Boolean = false,
        clearPendingWhitelist: Boolean = false,
        clearPendingRoutes: Boolean = false,
        clearPendingDsp: Boolean = false,
        verifiedPackages: Set<String> = emptySet(),
    ) {
        val becameNewlyVerified =
            (snapshot.syncState == SyncStates.VERIFIED_ACTIVE || snapshot.syncState == SyncStates.READY_IDLE) &&
                snapshot.verifiedRevision >= snapshot.desiredRevision &&
                snapshot.verifiedRevision > lastVerifiedRevision &&
                lastVerifiedRevision > 0L

        if (snapshot.verifiedRevision > lastVerifiedRevision) {
            lastVerifiedRevision = snapshot.verifiedRevision
        }

        val staged = StagedUpgradeState.evaluate(
            updateMarkerExists = latestMarkers.updateMarkerExists,
            modulesUpdatePropExists = latestMarkers.modulesUpdatePropExists,
            snapshot = snapshot,
        )

        _uiState.update { current ->
            val nextSync = current.sync.onSnapshotReceived(
                incoming = snapshot,
                clearPendingMode = clearPendingMode,
                clearPendingWhitelist = clearPendingWhitelist,
                clearPendingRoutes = clearPendingRoutes,
                clearPendingDsp = clearPendingDsp,
            )
            val nextRecent = if (verifiedPackages.isNotEmpty()) {
                current.recentlyVerifiedPackages + verifiedPackages
            } else {
                current.recentlyVerifiedPackages
            }
            current.copy(
                connection = ConnectionStatus.CONNECTED,
                connectionDetail = "",
                sync = nextSync,
                stagedUpgrade = staged,
                recentlyVerifiedPackages = nextRecent,
            )
        }

        if (becameNewlyVerified) {
            _feedback.tryEmit(RepositoryFeedbackEvent.VERIFIED_LOCK_IN)
        }

        if (verifiedPackages.isNotEmpty()) {
            verifiedBadgeClearJob?.cancel()
            verifiedBadgeClearJob = scope.launch {
                delay(2_200L)
                _uiState.update { it.copy(recentlyVerifiedPackages = emptySet()) }
            }
        }
    }

    private fun mapRootFailure(result: RootCommandResult): ConnectionStatus = when (result.status) {
        RootAccessStatus.DENIED -> ConnectionStatus.ROOT_DENIED
        RootAccessStatus.NOT_AUTHORIZED -> ConnectionStatus.ROOT_NOT_AUTHORIZED
        RootAccessStatus.UNAVAILABLE -> ConnectionStatus.ROOT_UNAVAILABLE
        RootAccessStatus.MODULE_MISSING -> ConnectionStatus.MODULE_MISSING
        RootAccessStatus.DAEMON_UNAVAILABLE, RootAccessStatus.TIMEOUT -> ConnectionStatus.DAEMON_UNAVAILABLE
        else -> ConnectionStatus.ERROR
    }

    private fun defaultDetailFor(status: ConnectionStatus): String = when (status) {
        ConnectionStatus.CONNECTING -> "正在呼叫引擎…"
        ConnectionStatus.CONNECTED -> "已连接"
        ConnectionStatus.ROOT_NOT_AUTHORIZED -> "请在 KernelSU 授予 A2HHook Root 权限"
        ConnectionStatus.ROOT_DENIED -> "Root 被拒了，请在管理器重新放行"
        ConnectionStatus.ROOT_UNAVAILABLE -> "未检测到 Root（su 不可用）"
        ConnectionStatus.MODULE_MISSING -> "还没刷入 A2HHook 模块"
        ConnectionStatus.DAEMON_UNAVAILABLE -> "a2hd 引擎还没醒，稍等或重启试试"
        ConnectionStatus.ERROR -> "引擎通信异常"
    }

    companion object {
        private const val WHITELIST_DEBOUNCE_MS = 200L
        private const val TUNING_DEBOUNCE_MS = 220L
        private const val MAX_BACKOFF_MS = 6_000L
        private const val DSP_TEST_SETTLE_MS = 120L
        private const val DSP_TEST_ECANCELED_RETRY_MS = 220L
    }
}
