package com.example.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.AutoSpotApplication
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BluetoothConnectionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val device = extractDevice(intent) ?: return
        val mac = device.address ?: return
        val isConnectEvent = when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> true
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> true
                    BluetoothProfile.STATE_DISCONNECTED -> false
                    else -> return
                }
            }
            else -> return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? AutoSpotApplication ?: return@launch
                val settings = app.preferencesStore.getSettingsOnce()
                if (!settings.monitoringEnabled) return@launch
                val vehicle = app.repository.getVehicleByMac(mac) ?: return@launch
                if (!vehicle.isEnabled && isConnectEvent) return@launch

                val serviceIntent = Intent(context, VehicleMonitorForegroundService::class.java).apply {
                    this.action = if (isConnectEvent) {
                        VehicleMonitorForegroundService.ACTION_BT_EVENT_CONNECTED
                    } else {
                        VehicleMonitorForegroundService.ACTION_BT_EVENT_DISCONNECTED
                    }
                    putExtra(VehicleMonitorForegroundService.EXTRA_DEVICE_MAC, mac)
                    putExtra(VehicleMonitorForegroundService.EXTRA_DEVICE_NAME, safeDeviceName(context, device))
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent)
                } else {
                    context.startService(serviceIntent)
                }
            } catch (_: Exception) {
                // Gracefully avoid ForegroundServiceStartNotAllowedException if OS restricts wake
            } finally {
                pendingResult.finish()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(context: Context, device: BluetoothDevice): String? {
        return try {
            if (PixelSystemProbes.hasBluetoothConnectPermission(context)) device.name else null
        } catch (_: SecurityException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }
}
