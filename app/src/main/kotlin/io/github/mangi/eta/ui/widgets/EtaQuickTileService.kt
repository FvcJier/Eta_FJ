package io.github.mangi.eta.ui.widgets

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.mangi.eta.R

/**
 * 快捷设置磁贴：一键新对话。
 *
 * 点击后在锁屏/后台状态下直接拉起主界面（[EtaEntryPoints.mainIntent] 带 NEW_TASK），
 * 未配置服务商时磁贴显示「未配置」并仍然打开主界面，让用户去设置页补 Key，而不是静默失败。
 */
internal class EtaQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshLabel()
    }

    override fun onTileRemoved() {
        super.onTileRemoved()
    }

    override fun onClick() {
        super.onClick()
        val configured = EtaEntryPoints.hasConfiguredProvider()
        val action = if (configured) {
            EtaEntryPoints.ACTION_VOICE_NOTE
        } else {
            EtaEntryPoints.ACTION_NEW_CONVERSATION
        }
        val intent = shortcutForwardIntent(this, action)
        runCatching {
            val pending = android.app.PendingIntent.getActivity(
                this,
                0,
                intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            if (isLocked) {
                unlockAndRun { startActivityAndCollapse(pending) }
            } else {
                startActivityAndCollapse(pending)
            }
        }.onFailure {
            runCatching { startActivity(intent) }
        }
    }

    private fun refreshLabel() {
        val tile = qsTile ?: return
        val configured = EtaEntryPoints.hasConfiguredProvider()
        tile.state = if (configured) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.label = getString(
            if (configured) R.string.v41_security_entry_tile_title else R.string.v41_security_entry_no_provider,
        )
        runCatching { tile.updateTile() }
    }
}
