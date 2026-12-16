package com.example.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.MainActivity
import com.example.system.PixelSystemProbes

class AutoSpotTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileVisuals()
    }

    override fun onClick() {
        super.onClick()
        val state = LiveAutomationBus.state.value
        val hasBtPerm = PixelSystemProbes.hasBluetoothConnectPermission(this)

        if (!hasBtPerm) {
            launchActivityFromTile(Intent(this, MainActivity::class.java))
            return
        }

        if (state.phase == AutomationPhase.FALLBACK_REQUIRED) {
            launchActivityFromTile(PixelSystemProbes.createHotspotSettingsIntent())
            return
        }

        if (state.isMonitorRunning) {
            VehicleMonitorForegroundService.stop(this)
        } else {
            VehicleMonitorForegroundService.start(this)
        }
        refreshTileVisuals()
    }

    private fun refreshTileVisuals() {
        val tile = qsTile ?: return
        val live = LiveAutomationBus.state.value
        val hasBtPerm = PixelSystemProbes.hasBluetoothConnectPermission(this)

        tile.state = when {
            !hasBtPerm -> Tile.STATE_INACTIVE
            live.isMonitorRunning -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !hasBtPerm -> "Setup needed"
                live.graceRemainingSeconds != null -> "Off in ${live.graceRemainingSeconds}s"
                live.phase == AutomationPhase.ACTIVE -> live.connectedVehicleName ?: "Hotspot ON"
                live.phase == AutomationPhase.WAITING_FOR_UNLOCK -> "Unlock to start"
                live.phase == AutomationPhase.FALLBACK_REQUIRED -> "Tap for Hotspot"
                live.phase == AutomationPhase.GUARDRAIL_BLOCKED -> "Battery Guard"
                live.isMonitorRunning -> "Ready"
                else -> "Paused"
            }
        }
        tile.updateTile()
    }

    private fun launchActivityFromTile(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                301,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        fun requestRefresh(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, AutoSpotTileService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }
}
