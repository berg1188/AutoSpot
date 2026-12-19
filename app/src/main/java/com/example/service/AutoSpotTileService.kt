package com.example.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.AutoSpotApplication
import com.example.MainActivity
import com.example.R
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

data class TilePresentation(
    val tileState: Int,
    val subtitle: String,
    val stateDescription: String
)

object TilePresentationResolver {
    fun resolve(
        hasBtPermission: Boolean,
        hasBluetoothAdapter: Boolean,
        isBluetoothEnabled: Boolean,
        live: LiveAutomationState,
        monitoringEnabled: Boolean = live.isMonitoringEnabled
    ): TilePresentation {
        if (!hasBluetoothAdapter) {
            return TilePresentation(
                tileState = Tile.STATE_UNAVAILABLE,
                subtitle = "No Bluetooth",
                stateDescription = "Bluetooth hardware unavailable"
            )
        }
        if (!hasBtPermission) {
            return TilePresentation(
                tileState = Tile.STATE_INACTIVE,
                subtitle = "Setup needed",
                stateDescription = "Bluetooth permission required"
            )
        }
        if (!monitoringEnabled && !live.isMonitorRunning) {
            return TilePresentation(
                tileState = Tile.STATE_INACTIVE,
                subtitle = "Paused",
                stateDescription = "Auto-start paused"
            )
        }
        if (!isBluetoothEnabled && !live.isMonitorRunning) {
            return TilePresentation(
                tileState = Tile.STATE_UNAVAILABLE,
                subtitle = "Bluetooth OFF",
                stateDescription = "Turn on Bluetooth to detect your car"
            )
        }

        if (live.phase == AutomationPhase.PAUSED_FOR_DRIVE) {
            return TilePresentation(
                tileState = Tile.STATE_INACTIVE,
                subtitle = "Paused (Drive)",
                stateDescription = "Paused for this drive — tap to resume"
            )
        }

        val (subtitle, stateDesc) = when {
            live.graceRemainingSeconds != null ->
                "Off in ${live.graceRemainingSeconds}s" to "Auto-off timer — tap to keep hotspot on"
            live.phase == AutomationPhase.ACTIVE -> {
                val label = live.connectedVehicleName ?: "Hotspot On"
                val desc = if (live.autoOffCancelledForSession) {
                    "Hotspot kept on manually"
                } else {
                    "Active"
                }
                label to desc
            }
            live.phase == AutomationPhase.TOGGLING_ON ->
                "Starting hotspot…" to "Starting hotspot"
            live.phase == AutomationPhase.TOGGLING_OFF ->
                "Turning off…" to "Turning hotspot off"
            live.phase == AutomationPhase.WAITING_FOR_UNLOCK ->
                "Unlock to start" to "Waiting for phone unlock"
            live.phase == AutomationPhase.FALLBACK_REQUIRED ->
                "Tap for Hotspot" to "Action required"
            live.phase == AutomationPhase.GUARDRAIL_BLOCKED ->
                "Paused (Tap)" to "Paused by battery rules — tap to turn on"
            else -> "Ready" to "Watching for your car"
        }

        return TilePresentation(
            tileState = Tile.STATE_ACTIVE,
            subtitle = subtitle,
            stateDescription = stateDesc
        )
    }
}

class AutoSpotTileService : TileService() {

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listeningJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        refreshTileVisuals()
        listeningJob?.cancel()
        listeningJob = tileScope.launch {
            LiveAutomationBus.state.collect {
                refreshTileVisuals()
            }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { handleTileClick() }
        } else {
            handleTileClick()
        }
    }

    private fun handleTileClick() {
        val adapter = PixelSystemProbes.getBluetoothAdapter(this)
        if (adapter == null) {
            refreshTileVisuals()
            return
        }

        val hasBtPerm = PixelSystemProbes.hasBluetoothConnectPermission(this)
        if (!hasBtPerm) {
            launchActivityFromTile(Intent(this, MainActivity::class.java), requestCode = 301)
            return
        }

        val state = LiveAutomationBus.state.value
        val btEnabled = PixelSystemProbes.isBluetoothEnabled(this)
        if (!btEnabled && !state.isMonitorRunning) {
            launchActivityFromTile(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), requestCode = 303)
            return
        }

        when {
            state.graceRemainingSeconds != null || state.phase == AutomationPhase.GRACE_COUNTDOWN -> {
                VehicleMonitorForegroundService.cancelGrace(this)
            }
            state.phase == AutomationPhase.ACTIVE && state.connectedVehicleMac != null -> {
                VehicleMonitorForegroundService.pauseDrive(this)
            }
            state.phase == AutomationPhase.PAUSED_FOR_DRIVE -> {
                VehicleMonitorForegroundService.resumeDrive(this)
            }
            state.phase == AutomationPhase.GUARDRAIL_BLOCKED -> {
                VehicleMonitorForegroundService.overrideGuardrail(this)
            }
            state.phase == AutomationPhase.FALLBACK_REQUIRED -> {
                launchActivityFromTile(PixelSystemProbes.createHotspotSettingsIntent(), requestCode = 302)
                return
            }
            !state.isMonitoringEnabled -> {
                LiveAutomationBus.update {
                    it.copy(isMonitoringEnabled = true, phase = AutomationPhase.IDLE)
                }
                tileScope.launch {
                    runCatching {
                        (application as? AutoSpotApplication)?.preferencesStore?.setMonitoringEnabled(true)
                    }
                }
                val started = VehicleMonitorForegroundService.startSafely(this)
                if (!started) {
                    launchActivityFromTile(Intent(this, MainActivity::class.java), requestCode = 301)
                    return
                }
            }
            else -> {
                launchActivityFromTile(Intent(this, MainActivity::class.java), requestCode = 301)
                return
            }
        }
        refreshTileVisuals()
    }

    private fun refreshTileVisuals() {
        val tile = qsTile ?: return
        val live = LiveAutomationBus.state.value
        val hasBtPerm = PixelSystemProbes.hasBluetoothConnectPermission(this)
        val adapter = PixelSystemProbes.getBluetoothAdapter(this)
        val btEnabled = PixelSystemProbes.isBluetoothEnabled(this)

        val presentation = TilePresentationResolver.resolve(
            hasBtPermission = hasBtPerm,
            hasBluetoothAdapter = adapter != null,
            isBluetoothEnabled = btEnabled,
            live = live,
            monitoringEnabled = live.isMonitoringEnabled
        )

        tile.state = presentation.tileState
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = presentation.subtitle
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.stateDescription = presentation.stateDescription
        }
        tile.contentDescription = "${getString(R.string.qs_tile_label)}: ${presentation.subtitle}"
        try {
            tile.updateTile()
        } catch (_: Exception) {
        }
    }

    private fun launchActivityFromTile(intent: Intent, requestCode: Int) {
        val primary = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStartActivityAndCollapse(primary, requestCode)) return

        val settingsFallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStartActivityAndCollapse(settingsFallback, 304)) return

        val appFallback = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        tryStartActivityAndCollapse(appFallback, 301)
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun tryStartActivityAndCollapse(intent: Intent, requestCode: Int): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    override fun onDestroy() {
        listeningJob?.cancel()
        listeningJob = null
        tileScope.cancel()
        super.onDestroy()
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
