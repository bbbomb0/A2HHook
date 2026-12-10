// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.util.Log
import io.github.bbbomb0.a2hhook.data.A2hStateEvents
import io.github.bbbomb0.a2hhook.data.PersistentRootShell
import io.github.bbbomb0.a2hhook.data.RootAccessStatus
import io.github.bbbomb0.a2hhook.data.RootClient
import io.github.bbbomb0.a2hhook.data.RootCommandResult
import io.github.bbbomb0.a2hhook.data.StateJsonParser
import io.github.bbbomb0.a2hhook.data.StateSnapshot
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Shared Quick Settings [TileService] lifecycle, persistent root-shell execution,
 * epoch-guarded optimistic updates, and failure subtitle mapping for A2H tiles.
 */
abstract class BaseA2hTileService<T : Any>(initialState: T) : TileService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val shell = PersistentRootShell()
    private val busy = AtomicBoolean(false)
    private val refreshing = AtomicBoolean(false)
    private val epoch = AtomicLong(0L)

    @Volatile
    protected var state: T = initialState
        private set

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var listening: Boolean = false

    @Volatile
    protected var legacyLocked: Boolean = false
        private set

    protected abstract val logTag: String
    protected abstract val toggleSubcommand: String
    protected abstract val executor: ExecutorService

    protected abstract fun optimisticNext(current: T): T
    protected abstract fun extractState(snapshot: StateSnapshot): T
    protected abstract fun resolveOverrideSubtitle(snapshot: StateSnapshot): String?
    protected abstract fun renderTile(value: T, overrideSubtitle: String?)

    protected open fun legacyLockedState(current: T): T = current

    override fun onStartListening() {
        super.onStartListening()
        listening = true
        epoch.incrementAndGet()
        refresh()
    }

    override fun onStopListening() {
        listening = false
        epoch.incrementAndGet()
        executor.execute { shell.closeWhenIdle() }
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
            renderTile(state, "读取中")
            refresh()
            return
        }
        if (legacyLocked) {
            renderTile(legacyLockedState(state), "需重启生效")
            return
        }
        if (!busy.compareAndSet(false, true)) return
        val clickEpoch = epoch.incrementAndGet()
        val previous = state
        val optimistic = optimisticNext(previous)
        state = optimistic
        renderTile(optimistic, "切换中")

        executor.execute {
            val result = shell.execute(
                command = "${RootClient.A2HCTL_PATH} $toggleSubcommand",
                stdinPayload = null,
                timeoutMs = 10_000L,
                retryOnStalePipe = false,
            )
            val parsed = if (result.exitCode == 0) StateJsonParser.parseStateSnapshot(result.stdout) else null
            A2hStateEvents.notifyChanged(this)
            if (parsed == null) {
                Log.w(logTag, "$toggleSubcommand failed rc=${result.exitCode} err=${result.stderr.take(120)}")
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
                    state = previous
                    renderTile(previous, failureSubtitle(result))
                }
            }
        }
    }

    private fun refresh() {
        if (busy.get() || !refreshing.compareAndSet(false, true)) return
        val readEpoch = epoch.get()
        executor.execute {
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
                    renderTile(state, failureSubtitle(result))
                }
            }
        }
    }

    private fun applySnapshot(snapshot: StateSnapshot) {
        legacyLocked = snapshot.isLegacyLiteDaemon
        state = extractState(snapshot)
        renderTile(state, resolveOverrideSubtitle(snapshot))
    }

    private fun failureSubtitle(result: RootCommandResult): String = when (result.status) {
        RootAccessStatus.NOT_AUTHORIZED -> "待授权 Root"
        RootAccessStatus.DENIED -> "Root 被拒"
        RootAccessStatus.UNAVAILABLE -> "无 Root"
        RootAccessStatus.MODULE_MISSING -> "未装模块"
        RootAccessStatus.DAEMON_UNAVAILABLE -> "引擎未就绪"
        RootAccessStatus.TIMEOUT -> "Root 超时"
        else -> "未读取"
    }
}
