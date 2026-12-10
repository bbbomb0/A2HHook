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
)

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
    val recentlyVerifiedPackages: Set<String> = emptySet(),
    val banner: BannerNotice? = null,
    val busyAction: String? = null,
    val logs: List<String> = emptyList(),
    val logsLoading: Boolean = false,
) {
    val snapshot: StateSnapshot? get() = sync.snapshot
}

/**
 * Single source of truth for A2HHook Lite v2.0 Companion App state.
 *
 * - Owns the lifecycle-bound `a2hctl watch` streaming subscription (auto-destroyed on `onStop()`).
 * - Implements optimistic `Applying -> Verified` transitions with 200 ms debounced whitelist commits.
 * - Handles CAS (`rc=73`), pool capacity (`rc=79`), unsupported HAL (`rc=78`), and daemon restarts cleanly.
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
    private var verifiedBadgeClearJob: Job? = null
    private var foregrounded = false
    private var lastVerifiedRevision: Long = 0L

    fun setForeground(active: Boolean) {
        if (foregrounded == active) return
        foregrounded = active
        if (active) {
            startStreaming()
        } else {
            stopStreaming()
            // Close idle pooled root command shell on backgrounding to ensure zero lingering su processes.
            client.closeCommandShell()
        }
    }

    fun shutdown() {
        foregrounded = false
        debounceCommitJob?.cancel()
        debounceCommitJob = null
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
            // Paint immediately with a fast one-shot status while the watch stream attaches.
            launch { fetchStatusOnce() }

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
                                connectionDetail = "请在 KernelSU / 管理器中授予 A2HHook Lite Root 权限",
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
                                connectionDetail = "未检测到 A2HHook Lite v2.0 模块 (/data/adb/modules/a2h_hook/bin/a2hctl)",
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
                                connectionDetail = "a2hd 守护进程正在启动或已暂停，正在自动重连…",
                            )
                        }
                        fetchStatusOnce()
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                    }
                    WatchEndReason.STREAM_EOF, WatchEndReason.ERROR -> {
                        // Bounded reconnect if a2hd restarts cleanly.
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

    fun setMode(mode: String) {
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
                touchedPackages = emptySet(),
            )
        }
    }

    fun togglePackage(packageName: String, enabled: Boolean) {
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
        val trimmed = packageName.trim()
        if (!PoolBudget.isValidPackageName(trimmed)) {
            return "包名格式无效（示例：com.spotify.music）"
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
        val currentList = _uiState.value.sync.effectiveWhitelist
        val updated = currentList.filterNot { it.packageName == packageName }
        stageWhitelistEdit(updated, touchedPackage = packageName)
    }

    fun restoreOfficialDefaults() {
        val defaults = PoolBudget.defaultOfficialWhitelist()
        stageWhitelistEdit(defaults, touchedPackage = null)
        _uiState.update {
            it.copy(
                banner = BannerNotice(
                    tone = BannerTone.INFO,
                    title = "正在恢复默认 6 款官方音乐应用…",
                ),
            )
        }
    }

    fun setLoggingEnabled(enabled: Boolean) {
        val currentSnapshot = _uiState.value.snapshot ?: return
        val cfg = currentSnapshot.config.copy(
            mode = _uiState.value.sync.effectiveMode,
            logging = enabled,
            whitelist = _uiState.value.sync.effectiveWhitelist,
        )
        scope.launch {
            commitConfig(cfg, expectedRevision = currentSnapshot.desiredRevision, touchedPackages = emptySet())
        }
    }

    fun setRouteEnabled(routeKey: String, enabled: Boolean) {
        val currentSnapshot = _uiState.value.snapshot ?: return
        val routes = currentSnapshot.config.routes
        val nextRoutes = when (routeKey) {
            "speaker" -> routes.copy(speaker = routes.speaker.copy(enabled = enabled))
            "background" -> routes.copy(background = routes.background.copy(enabled = enabled))
            "bluetooth" -> routes.copy(bluetooth = routes.bluetooth.copy(enabled = enabled))
            "usb" -> routes.copy(usb = routes.usb.copy(enabled = enabled))
            else -> return
        }
        val cfg = currentSnapshot.config.copy(
            mode = _uiState.value.sync.effectiveMode,
            whitelist = _uiState.value.sync.effectiveWhitelist,
            routes = nextRoutes,
        )
        scope.launch {
            commitConfig(cfg, expectedRevision = currentSnapshot.desiredRevision, touchedPackages = emptySet())
        }
    }

    fun reprobe() {
        if (_uiState.value.busyAction != null) return
        _uiState.update { it.copy(busyAction = "reprobe", banner = null) }
        scope.launch {
            try {
                val result = client.reprobe()
                handleMutationResult(
                    result = result,
                    clearPendingMode = true,
                    clearPendingWhitelist = true,
                    touchedPackages = emptySet(),
                    successBanner = BannerNotice(
                        tone = BannerTone.SUCCESS,
                        title = "HAL 重新探测并应用完成",
                    ),
                )
            } finally {
                _uiState.update { it.copy(busyAction = null) }
            }
        }
    }

    fun rollback() {
        if (_uiState.value.busyAction != null) return
        _uiState.update { it.copy(busyAction = "rollback", banner = null) }
        scope.launch {
            try {
                val result = client.rollback()
                handleMutationResult(
                    result = result,
                    clearPendingMode = true,
                    clearPendingWhitelist = true,
                    touchedPackages = emptySet(),
                    successBanner = BannerNotice(
                        tone = BannerTone.INFO,
                        title = "已安全回滚至原厂 HAL 指令",
                        detail = "共享内存池已清零，音频服务无需重启",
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
                mode = stateNow.sync.effectiveMode,
                whitelist = pendingList,
            )
            commitConfig(
                config = commitConfig,
                expectedRevision = stateNow.snapshot?.desiredRevision,
                touchedPackages = touched,
            )
        }
    }

    private suspend fun commitConfig(
        config: A2hConfig,
        expectedRevision: Long?,
        touchedPackages: Set<String>,
    ) {
        val payload = CommitPayload(
            expectedRevision = expectedRevision?.takeIf { it > 0L },
            mode = config.mode,
            logging = config.logging,
            whitelist = config.whitelist,
            routes = config.routes,
        )
        val jsonText = ContractJson.encodeToString(CommitPayload.serializer(), payload)
        val result = client.commit(jsonText)
        handleMutationResult(
            result = result,
            clearPendingMode = false,
            clearPendingWhitelist = true,
            touchedPackages = touchedPackages,
        )
    }

    private suspend fun handleMutationResult(
        result: RootCommandResult,
        clearPendingMode: Boolean,
        clearPendingWhitelist: Boolean,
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
                    verifiedPackages = touchedPackages,
                )
            } else {
                _uiState.update {
                    it.copy(
                        sync = it.sync.copy(
                            pendingMode = if (clearPendingMode) null else it.sync.pendingMode,
                            pendingWhitelist = if (clearPendingWhitelist) null else it.sync.pendingWhitelist,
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

        // Failure paths: revert optimistic edits & surface clear Chinese diagnostics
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

        _uiState.update { current ->
            val nextSync = current.sync.onSnapshotReceived(
                incoming = snapshot,
                clearPendingMode = clearPendingMode,
                clearPendingWhitelist = clearPendingWhitelist,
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
        ConnectionStatus.CONNECTING -> "正在连接 A2H 原生引擎…"
        ConnectionStatus.CONNECTED -> "实时流已连接"
        ConnectionStatus.ROOT_NOT_AUTHORIZED -> "等待 Root 授权，请打开 KernelSU 允许 A2HHook Lite 获取超级用户权限"
        ConnectionStatus.ROOT_DENIED -> "Root 权限已被拒绝，请在管理器中重新授予权限"
        ConnectionStatus.ROOT_UNAVAILABLE -> "未检测到 Root 环境（su 不可用）"
        ConnectionStatus.MODULE_MISSING -> "未检测到已刷入的 A2HHook Lite v2.0 模块"
        ConnectionStatus.DAEMON_UNAVAILABLE -> "原生守护进程 a2hd 暂未就绪，请稍候或重启设备"
        ConnectionStatus.ERROR -> "与原生引擎通信异常"
    }

    companion object {
        private const val WHITELIST_DEBOUNCE_MS = 200L
        private const val MAX_BACKOFF_MS = 6_000L
    }
}
