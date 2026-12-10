// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.StateSnapshot
import io.github.bbbomb0.a2hhook.data.SyncStates
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Preserved QS Tile #1 (`ComponentName` 100% identical to Lite v2):
 * Instant Global <-> Whitelist toggle via `a2hctl toggle-mode`.
 */
class A2HTileService : BaseA2hTileService<String>(A2hModes.WHITELIST) {
    override val logTag: String = TAG
    override val toggleSubcommand: String = "toggle-mode"
    override val executor: ExecutorService = EXECUTOR

    override fun optimisticNext(current: String): String =
        if (current == A2hModes.GLOBAL) A2hModes.WHITELIST else A2hModes.GLOBAL

    override fun extractState(snapshot: StateSnapshot): String = snapshot.config.mode

    override fun resolveOverrideSubtitle(snapshot: StateSnapshot): String? = when {
        snapshot.isLegacyLiteDaemon -> "需重启生效"
        snapshot.syncState == SyncStates.UNSUPPORTED -> "HAL 不支持"
        snapshot.syncState == SyncStates.ERROR -> "同步异常"
        snapshot.syncState == SyncStates.APPLYING || snapshot.syncState == SyncStates.RESYNCING -> "同步中"
        snapshot.syncState == SyncStates.READY_IDLE -> "已暂停"
        else -> null
    }

    override fun renderTile(value: String, overrideSubtitle: String?) {
        val tile = qsTile ?: return
        val isGlobal = value == A2hModes.GLOBAL
        val subtitle = overrideSubtitle ?: when (value) {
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

    companion object {
        private const val TAG = "A2HTileService"
        private val EXECUTOR: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "a2h-qs-tile").apply { isDaemon = true }
        }
    }
}
