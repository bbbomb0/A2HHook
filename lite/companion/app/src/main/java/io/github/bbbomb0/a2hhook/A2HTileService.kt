// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.A2hStateEvents
import io.github.bbbomb0.a2hhook.data.PersistentRootShell
import io.github.bbbomb0.a2hhook.data.RootAccessStatus
import io.github.bbbomb0.a2hhook.data.RootClient
import io.github.bbbomb0.a2hhook.data.RootCommandResult
import io.github.bbbomb0.a2hhook.data.StateJsonParser
import io.github.bbbomb0.a2hhook.data.StateSnapshot
import io.github.bbbomb0.a2hhook.data.SyncStates
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Quick Settings tile for instant Global <-> Whitelist speaker haptic toggle via `a2hctl toggle-mode`.
 *
 * Keeps a warm [PersistentRootShell] strictly while the QS shade is open (`onStartListening`),
 * making tile tap response sub-15 ms, and tears it down cleanly on `onStopListening` / `onDestroy`
 * so zero background `su` processes ever remain.
 */
class A2HTileService : TileService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val shell = PersistentRootShell()
    private val busy = AtomicBoolean(false)
    private val refreshing = AtomicBoolean(false)
    private val epoch = AtomicLong(0L)

    @Volatile
    private var knownMode: String = A2hModes.WHITELIST

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var listening: Boolean = false

    override fun onStartListening() {
        super.onStartListening()
        listening = true
        epoch.incrementAndGet()
        refresh()
    }

    override fun onStopListening() {
        listening = false
        epoch.incrementAndGet()
        EXECUTOR.execute { shell.closeWhenIdle() }
        super.onStopListening()
    }

    override fun onDestroy() {
        listening = false
        epoch.incrementAndGet()
        mainHandler.removeCallbacksAndMessages(null)
        shell.forceClose()
        super.onDestroy()
    }

    override fun onClick() {
        if (!loaded) {
            renderTile(knownMode, "读取中")
            refresh()
            return
        }
        if (!busy.compareAndSet(false, true)) return
        val clickEpoch = epoch.incrementAndGet()
        val previous = knownMode
        val optimistic = if (previous == A2hModes.GLOBAL) A2hModes.WHITELIST else A2hModes.GLOBAL
        knownMode = optimistic
        renderTile(optimistic, "切换中")

        EXECUTOR.execute {
            val result = shell.execute(
                command = "${RootClient.A2HCTL_PATH} toggle-mode",
                stdinPayload = null,
                timeoutMs = 10_000L,
                retryOnStalePipe = false,
            )
            val parsed = if (result.exitCode == 0) StateJsonParser.parseStateSnapshot(result.stdout) else null
            A2hStateEvents.notifyChanged(this)
            if (parsed == null) {
                Log.w(TAG, "toggle-mode failed rc=${result.exitCode} err=${result.stderr.take(120)}")
            }
            if (!listening) {
                shell.closeWhenIdle()
            }
            mainHandler.post {
                busy.set(false)
                if (!listening || clickEpoch != epoch.get()) return@post
                if (parsed != null) {
                    applySnapshot(parsed)
                } else {
                    knownMode = previous
                    renderTile(previous, failureSubtitle(result))
                }
            }
        }
    }

    private fun refresh() {
        if (busy.get() || !refreshing.compareAndSet(false, true)) return
        val readEpoch = epoch.get()
        EXECUTOR.execute {
            val result = shell.execute(
                command = "${RootClient.A2HCTL_PATH} status --json",
                stdinPayload = null,
                timeoutMs = 8_000L,
                retryOnStalePipe = true,
            )
            val parsed = if (result.exitCode == 0) StateJsonParser.parseStateSnapshot(result.stdout) else null
            if (!listening) {
                shell.closeWhenIdle()
            }
            mainHandler.post {
                refreshing.set(false)
                if (!listening || busy.get() || readEpoch != epoch.get()) return@post
                if (parsed != null) {
                    loaded = true
                    applySnapshot(parsed)
                } else {
                    loaded = false
                    renderTile(knownMode, failureSubtitle(result))
                }
            }
        }
    }

    private fun applySnapshot(snapshot: StateSnapshot) {
        knownMode = snapshot.config.mode
        val overrideSubtitle = when (snapshot.syncState) {
            SyncStates.UNSUPPORTED -> "HAL 不支持"
            SyncStates.ERROR -> "同步异常"
            SyncStates.APPLYING, SyncStates.RESYNCING -> "同步中"
            SyncStates.READY_IDLE -> "已暂停"
            else -> null
        }
        renderTile(snapshot.config.mode, overrideSubtitle)
    }

    private fun renderTile(mode: String, overrideSubtitle: String?) {
        val tile = qsTile ?: return
        val isGlobal = mode == A2hModes.GLOBAL
        val subtitle = overrideSubtitle ?: when (mode) {
            A2hModes.GLOBAL -> "全局"
            A2hModes.WHITELIST -> "白名单"
            else -> "暂停"
        }
        tile.label = "音乐触感"
        tile.subtitle = subtitle
        tile.contentDescription = "A2H 音乐触感，$subtitle"
        tile.stateDescription = subtitle
        tile.state = if (isGlobal) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(
            this,
            if (isGlobal) R.drawable.ic_a2h_tile else R.drawable.ic_a2h_tile_off,
        )
        tile.updateTile()
    }

    private fun failureSubtitle(result: RootCommandResult): String = when (result.status) {
        RootAccessStatus.NOT_AUTHORIZED -> "等待 Root 授权"
        RootAccessStatus.DENIED -> "Root 已拒绝"
        RootAccessStatus.UNAVAILABLE -> "Root 不可用"
        RootAccessStatus.MODULE_MISSING -> "未安装模块"
        RootAccessStatus.DAEMON_UNAVAILABLE -> "守护进程未就绪"
        RootAccessStatus.TIMEOUT -> "Root 超时"
        else -> "未读取"
    }

    companion object {
        private const val TAG = "A2HTileService"
        private val EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "a2h-qs-tile").apply { isDaemon = true }
        }
    }
}
