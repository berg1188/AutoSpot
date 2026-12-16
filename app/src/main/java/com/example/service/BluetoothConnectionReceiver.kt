package com.example.service

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

enum class BtEventDecision {
    AUDIO_CONNECT,
    AUDIO_DISCONNECT,
    ACL_PROBE,
    ACL_DISCONNECT,
    IGNORE
}

/**
 * Pure classifier that separates real HFP/A2DP vehicle audio events and BR/EDR ACL events
 * from BLE Phone Key pings and transient non-audio states.
 */
object BluetoothEventClassifier {

    const val PROFILE_NONE = -1
    const val PROFILE_ACL = 0

    fun normalizeMac(mac: String?): String? {
        return mac?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
    }

    fun profileForAction(action: String?): Int = when (action) {
        BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> BluetoothProfile.HEADSET
        BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> BluetoothProfile.A2DP
        BluetoothDevice.ACTION_ACL_CONNECTED,
        BluetoothDevice.ACTION_ACL_DISCONNECTED -> PROFILE_ACL
        else -> PROFILE_NONE
    }

    fun classify(
        action: String?,
        profileState: Int = -1,
        transport: Int = -1,
        deviceType: Int = BluetoothDevice.DEVICE_TYPE_UNKNOWN
    ): BtEventDecision {
        return when (action) {
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> when (profileState) {
                BluetoothProfile.STATE_CONNECTED -> BtEventDecision.AUDIO_CONNECT
                BluetoothProfile.STATE_DISCONNECTED -> BtEventDecision.AUDIO_DISCONNECT
                else -> BtEventDecision.IGNORE
            }

            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                if (isLikelyBleLink(transport, deviceType)) {
                    BtEventDecision.IGNORE
                } else {
                    BtEventDecision.ACL_PROBE
                }
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                if (isLikelyBleLink(transport, deviceType)) {
                    BtEventDecision.IGNORE
                } else {
                    BtEventDecision.ACL_DISCONNECT
                }
            }

            else -> BtEventDecision.IGNORE
        }
    }

    fun isLikelyBleLink(transport: Int, deviceType: Int): Boolean {
        if (transport == BluetoothDevice.TRANSPORT_LE) return true
        if (deviceType == BluetoothDevice.DEVICE_TYPE_LE) return true
        // Dual-mode vehicles (e.g., Tesla/Rivian Phone Key + Classic Audio) frequently ping over BLE
        // without reporting TRANSPORT_BREDR on legacy broadcasts.
        if (deviceType == BluetoothDevice.DEVICE_TYPE_DUAL &&
            transport != BluetoothDevice.TRANSPORT_BREDR
        ) {
            return true
        }
        return false
    }
}

class BluetoothConnectionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (!PixelSystemProbes.hasBluetoothConnectPermission(context)) return

        val device = extractDevice(intent) ?: return
        val mac = BluetoothEventClassifier.normalizeMac(device.address) ?: return
        val profileState = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
        val transport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1)
        } else {
            -1
        }
        val deviceType = safeDeviceType(context, device)

        val decision = BluetoothEventClassifier.classify(
            action = action,
            profileState = profileState,
            transport = transport,
            deviceType = deviceType
        )
        if (decision == BtEventDecision.IGNORE) return

        val isConnectOrProbe = decision == BtEventDecision.AUDIO_CONNECT ||
            decision == BtEventDecision.ACL_PROBE
        val profileCode = BluetoothEventClassifier.profileForAction(action)
        val deviceName = safeDeviceName(context, device)

        val pendingResult: PendingResult? = goAsync()
        receiverScope.launch {
            try {
                withTimeoutOrNull(8000L) {
                    val appContext = context.applicationContext
                    val app = appContext as? AutoSpotApplication ?: return@withTimeoutOrNull
                    val settings = runCatching { app.preferencesStore.getSettingsOnce() }.getOrNull()
                        ?: return@withTimeoutOrNull
                    if (!settings.monitoringEnabled) return@withTimeoutOrNull

                    val vehicle = app.repository.getVehicleByMac(mac)
                        ?: app.repository.getAllVehiclesOnce().firstOrNull {
                            BluetoothEventClassifier.normalizeMac(it.macAddress) == mac
                        }
                        ?: return@withTimeoutOrNull

                    if (!vehicle.isEnabled && isConnectOrProbe) return@withTimeoutOrNull

                    val monitorRunning = LiveAutomationBus.state.value.isMonitorRunning
                    if (!isConnectOrProbe && !monitorRunning) {
                        // Do not cold-start a foreground service solely to process a disconnect
                        // when no monitor/session is currently running.
                        return@withTimeoutOrNull
                    }

                    val serviceAction = when (decision) {
                        BtEventDecision.AUDIO_CONNECT -> VehicleMonitorForegroundService.ACTION_BT_EVENT_CONNECTED
                        BtEventDecision.ACL_PROBE -> VehicleMonitorForegroundService.ACTION_BT_ACL_PROBE
                        BtEventDecision.AUDIO_DISCONNECT,
                        BtEventDecision.ACL_DISCONNECT -> VehicleMonitorForegroundService.ACTION_BT_EVENT_DISCONNECTED
                        BtEventDecision.IGNORE -> return@withTimeoutOrNull
                    }

                    val serviceIntent = Intent(appContext, VehicleMonitorForegroundService::class.java).apply {
                        this.action = serviceAction
                        putExtra(VehicleMonitorForegroundService.EXTRA_DEVICE_MAC, mac)
                        putExtra(VehicleMonitorForegroundService.EXTRA_DEVICE_NAME, deviceName)
                        putExtra(VehicleMonitorForegroundService.EXTRA_BT_PROFILE, profileCode)
                    }

                    dispatchToServiceSafely(
                        context = appContext,
                        serviceIntent = serviceIntent,
                        preferForegroundStart = isConnectOrProbe,
                        vehicleName = vehicle.displayName
                    )
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun dispatchToServiceSafely(
        context: Context,
        serviceIntent: Intent,
        preferForegroundStart: Boolean,
        vehicleName: String
    ) {
        try {
            if (preferForegroundStart && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                LiveAutomationBus.appendTrace(
                    "OS restricted background service start for $vehicleName (${e.message})",
                    isError = true
                )
            } else if (e is SecurityException || e is IllegalStateException) {
                LiveAutomationBus.appendTrace(
                    "Could not wake monitor for $vehicleName: ${e.message}",
                    isError = true
                )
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

    @SuppressLint("MissingPermission")
    private fun safeDeviceType(context: Context, device: BluetoothDevice): Int {
        return try {
            if (PixelSystemProbes.hasBluetoothConnectPermission(context)) {
                device.type
            } else {
                BluetoothDevice.DEVICE_TYPE_UNKNOWN
            }
        } catch (_: SecurityException) {
            BluetoothDevice.DEVICE_TYPE_UNKNOWN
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

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
