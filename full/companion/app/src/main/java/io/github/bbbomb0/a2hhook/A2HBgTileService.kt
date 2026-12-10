// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import io.github.bbbomb0.a2hhook.data.StateSnapshot
import io.github.bbbomb0.a2hhook.data.SyncStates
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * v3 QS Tile #2:
 * Toggles Background Music Haptics (`routes.background.enabled`) via `a2hctl toggle-bg`.
 * Safely refuses to send v3-only commands during the pre-reboot Lite v2 grace window.
 */
class A2HBgTileService : BaseA2hTileService<Boolean>(false) {
    override val logTag: String = TAG
    override val toggleSubcommand: String = "toggle-bg"
    override val executor: ExecutorService = EXECUTOR

    override fun optimisticNext(current: Boolean): Boolean = !current

    override fun extractState(snapshot: StateSnapshot): Boolean =
        snapshot.config.routes.background.enabled

    override fun legacyLockedState(current: Boolean): Boolean = false

    override fun resolveOverrideSubtitle(snapshot: StateSnapshot): String? = when {
        snapshot.isLegacyLiteDaemon -> "需重启生效"
        snapshot.syncState == SyncStates.UNSUPPORTED -> "HAL 不支持"
        snapshot.syncState == SyncStates.ERROR -> "同步异常"
        snapshot.diagnostics.l2Policy.callBlocked -> "通话保护中"
        snapshot.routes.background.active -> "隔离起振中"
        else -> null
    }

    override fun renderTile(value: Boolean, overrideSubtitle: String?) {
        val tile = qsTile ?: return
        val subtitle = overrideSubtitle ?: if (value) "已开启" else "已关闭"
        tile.label = "后台触感"
        tile.subtitle = subtitle
        tile.contentDescription = "A2H 后台音乐触感，$subtitle"
        tile.stateDescription = subtitle
        tile.state = when {
            legacyLocked -> Tile.STATE_UNAVAILABLE
            value -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.icon = Icon.createWithResource(
            this,
            if (value && !legacyLocked) R.drawable.ic_a2h_bg_tile else R.drawable.ic_a2h_bg_tile_off,
        )
        tile.updateTile()
    }

    companion object {
        private const val TAG = "A2HBgTileService"
        private val EXECUTOR: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "a2h-qs-bg-tile").apply { isDaemon = true }
        }
    }
}
