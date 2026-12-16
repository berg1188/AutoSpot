package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.AutoSpotApplication
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pendingResult: PendingResult? = goAsync()
        val appContext = context.applicationContext
        receiverScope.launch {
            try {
                withTimeoutOrNull(8000L) {
                    val app = appContext as? AutoSpotApplication ?: return@withTimeoutOrNull
                    val settings = runCatching { app.preferencesStore.getSettingsOnce() }.getOrNull()
                        ?: return@withTimeoutOrNull
                    val hasEnabledVehicle = runCatching {
                        app.repository.getAllVehiclesOnce().any { it.isEnabled }
                    }.getOrDefault(false)
                    val hasBtPerm = PixelSystemProbes.hasBluetoothConnectPermission(appContext)

                    if (settings.monitoringEnabled && hasEnabledVehicle && hasBtPerm) {
                        val started = VehicleMonitorForegroundService.startSafely(appContext)
                        if (started) {
                            LiveAutomationBus.appendTrace("Boot completed — background vehicle monitor armed")
                        } else {
                            // Android 15+ restricts connectedDevice FGS launch directly from BOOT_COMPLETED;
                            // BluetoothConnectionReceiver & QS Tile remain armed to wake on car connection.
                            LiveAutomationBus.update {
                                it.copy(
                                    isMonitorRunning = false,
                                    phase = AutomationPhase.IDLE,
                                    lastOutcomeSummary = "Bluetooth receiver armed (waiting for car connection)"
                                )
                            }
                            LiveAutomationBus.appendTrace(
                                "Boot completed — Bluetooth receiver armed (OS deferred background service until car connects)"
                            )
                        }
                    } else if (!settings.monitoringEnabled) {
                        LiveAutomationBus.update {
                            it.copy(isMonitorRunning = false, phase = AutomationPhase.PAUSED)
                        }
                    }
                }
            } finally {
                AutoSpotTileService.requestRefresh(appContext)
                pendingResult?.finish()
            }
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
