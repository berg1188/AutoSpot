package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.AutoSpotApplication
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? AutoSpotApplication ?: return@launch
                val settings = app.preferencesStore.getSettingsOnce()
                val hasEnabledVehicle = app.repository.getAllVehiclesOnce().any { it.isEnabled }
                if (settings.monitoringEnabled && hasEnabledVehicle && PixelSystemProbes.hasBluetoothConnectPermission(context)) {
                    VehicleMonitorForegroundService.start(context.applicationContext)
                }
            } catch (_: Exception) {
                // Android 15+ may restrict boot FGS start in some states; BT receiver & QS Tile stay ready
            } finally {
                pendingResult.finish()
            }
        }
    }
}
