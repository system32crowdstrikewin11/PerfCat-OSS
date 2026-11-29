package com.perfcat.app.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.BypassController
import com.perfcat.app.root.DeviceCaps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BypassTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            if (!DeviceCaps.canUseDuchampFeatures()) {
                refreshTile()
                return@launch
            }
            val prefs = PerfCatApp.instance.prefs
            if (BypassController.isBypassActive() || prefs.bypassDesired) {
                prefs.bypassDesired = false
                BypassController.disableBypass()
            } else {
                val ok = BypassController.enableBypass(prefs)
                if (ok) {
                    prefs.bypassDesired = true
                    prefs.daemonEnabled = true
                }
            }
            PerfCatDaemonService.sync(this@BypassTileService)
            PerfCatDaemonService.triggerCheck(this@BypassTileService)
            refreshTile()
        }
    }

    private fun refreshTile() {
        scope.launch {
            val unlocked = DeviceCaps.canUseDuchampFeatures()
            val prefs = PerfCatApp.instance.prefs
            val active = if (unlocked) BypassController.isBypassActive() else false
            val spoof = if (unlocked) BypassController.isStatusSpoofMountedFast() else false
            withContext(Dispatchers.Main) {
                val tile = qsTile ?: return@withContext
                tile.label = "Bypass Charging"
                if (!unlocked) {
                    tile.subtitle = "Root + duchamp only"
                    tile.state = Tile.STATE_UNAVAILABLE
                } else {
                    tile.subtitle = when {
                        active && spoof -> "Active · guarded"
                        active -> "Active · direct"
                        prefs.bypassDesired -> "Armed · plug charger"
                        else -> "Off"
                    }
                    tile.state = if (active || prefs.bypassDesired) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                }
                tile.updateTile()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
