package com.example.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.data.model.VehicleCategory
import com.example.service.HotspotAccessibilityService
import java.net.NetworkInterface

data class PairedBluetoothDeviceInfo(
    val name: String,
    val macAddress: String,
    val isLikelyVehicleAudio: Boolean,
    val suggestedCategory: VehicleCategory
)

data class BatteryTelemetry(
    val percent: Int,
    val isCharging: Boolean,
    val sourceLabel: String
)

data class PixelDiagnosticsSnapshot(
    val bluetoothPermissionGranted: Boolean,
    val notificationPermissionGranted: Boolean,
    val bluetoothEnabled: Boolean,
    val accessibilitySettingEnabled: Boolean,
    val accessibilityServiceBound: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val cellularAvailable: Boolean,
    val hotspotInterfaceActive: Boolean,
    val activeHotspotInterfaceName: String?,
    val isDeviceLocked: Boolean,
    val androidVersionLabel: String,
    val deviceModelLabel: String
) {
    val coreChecksPassedCount: Int
        get() = listOf(
            bluetoothPermissionGranted,
            notificationPermissionGranted,
            bluetoothEnabled,
            accessibilityServiceBound,
            ignoringBatteryOptimizations
        ).count { it }

    val coreChecksTotalCount: Int = 5

    val readinessScorePercent: Int
        get() = ((coreChecksPassedCount.toFloat() / coreChecksTotalCount.toFloat()) * 100f).toInt()
}

object PixelSystemProbes {

    private val tetheringInterfacePrefixes = listOf(
        "ap0", "ap1", "wlan1", "wlan2", "swlan", "softap", "ap_br", "wlan_ap", "rndis", "tether"
    )

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun getBluetoothAdapter(context: Context): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    fun isBluetoothEnabled(context: Context): Boolean {
        return try {
            getBluetoothAdapter(context)?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun getPairedBluetoothDevices(context: Context): List<PairedBluetoothDeviceInfo> {
        if (!hasBluetoothConnectPermission(context)) return emptyList()
        val adapter = getBluetoothAdapter(context) ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty()
                .map { device ->
                    val safeName = device.name?.takeIf { it.isNotBlank() } ?: "Bluetooth Device"
                    val majorClass = device.bluetoothClass?.majorDeviceClass ?: 0
                    val minorClass = device.bluetoothClass?.deviceClass ?: 0
                    val lower = safeName.lowercase()
                    val nameHintsCar = listOf(
                        "tesla", "rivian", "model 3", "model y", "model s", "model x",
                        "cybertruck", "lucid", "polestar", "mach-e", "lightning", "ioniq",
                        "ev6", "bmw", "audi", "mercedes", "ford", "chevy", "gmc", "cadillac",
                        "toyota", "honda", "subaru", "mazda", "car", "handsfree", "uconnect",
                        "sync", "mychevrolet", "volvo", "porsche", "kia", "hyundai", "nissan",
                        "jeep", "lexus", "acura", "vw", "volkswagen"
                    ).any { lower.contains(it) }
                    val isAudioCar = majorClass == BluetoothClass.Device.Major.AUDIO_VIDEO &&
                        (minorClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO ||
                            minorClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE)
                    val category = when {
                        listOf("tesla", "rivian", "lucid", "polestar", "ioniq", "ev6", "mach-e", "model ").any { lower.contains(it) } -> VehicleCategory.EV
                        listOf("truck", "f-150", "silverado", "cybertruck", "tacoma", "ram", "van").any { lower.contains(it) } -> VehicleCategory.TRUCK
                        listOf("suv", "r1s", "model y", "model x", "rav4", "cr-v", "explorer", "tahoe").any { lower.contains(it) } -> VehicleCategory.SUV
                        else -> VehicleCategory.SEDAN
                    }
                    PairedBluetoothDeviceInfo(
                        name = safeName,
                        macAddress = device.address ?: "00:00:00:00:00:00",
                        isLikelyVehicleAudio = isAudioCar || nameHintsCar,
                        suggestedCategory = category
                    )
                }
                .sortedWith(
                    compareByDescending<PairedBluetoothDeviceInfo> { it.isLikelyVehicleAudio }
                        .thenBy { it.name.lowercase() }
                )
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun readBatteryTelemetry(context: Context): BatteryTelemetry {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
        val sourceLabel = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless Pad"
            BatteryManager.BATTERY_PLUGGED_USB -> "Car USB"
            BatteryManager.BATTERY_PLUGGED_AC -> "Fast Charger"
            BatteryManager.BATTERY_PLUGGED_DOCK -> "Car Dock"
            else -> if (isCharging) "Charging" else "On Battery"
        }
        return BatteryTelemetry(
            percent = percent,
            isCharging = isCharging,
            sourceLabel = sourceLabel
        )
    }

    fun readCurrentMobileBytes(): Long {
        val tx = TrafficStats.getMobileTxBytes()
        val rx = TrafficStats.getMobileRxBytes()
        if (tx == TrafficStats.UNSUPPORTED.toLong() || rx == TrafficStats.UNSUPPORTED.toLong()) {
            return 0L
        }
        return (tx.coerceAtLeast(0L) + rx.coerceAtLeast(0L))
    }

    fun detectActiveHotspotInterface(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name?.lowercase() ?: continue
                if (tetheringInterfacePrefixes.any { name.startsWith(it) }) {
                    val hasAddress = iface.inetAddresses.hasMoreElements()
                    if (hasAddress) return iface.name
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun isHotspotInterfaceActive(): Boolean = detectActiveHotspotInterface() != null

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isAccessibilityEnabledInSettings(context: Context): Boolean {
        return try {
            val expected = ComponentName(context, HotspotAccessibilityService::class.java)
                .flattenToString()
            val shortExpected = ComponentName(context, HotspotAccessibilityService::class.java)
                .flattenToShortString()
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            enabledServices.split(':').any { entry ->
                entry.equals(expected, ignoreCase = true) ||
                    entry.equals(shortExpected, ignoreCase = true)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isCellularConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isDeviceLocked(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return km.isKeyguardLocked
    }

    fun isDeviceSecurelyLocked(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return km.isDeviceLocked
    }

    fun isScreenInteractive(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    fun captureDiagnostics(context: Context): PixelDiagnosticsSnapshot {
        val activeIface = detectActiveHotspotInterface()
        return PixelDiagnosticsSnapshot(
            bluetoothPermissionGranted = hasBluetoothConnectPermission(context),
            notificationPermissionGranted = hasNotificationPermission(context),
            bluetoothEnabled = isBluetoothEnabled(context),
            accessibilitySettingEnabled = isAccessibilityEnabledInSettings(context),
            accessibilityServiceBound = HotspotAccessibilityService.isBound(),
            ignoringBatteryOptimizations = isIgnoringBatteryOptimizations(context),
            cellularAvailable = isCellularConnected(context),
            hotspotInterfaceActive = activeIface != null,
            activeHotspotInterfaceName = activeIface,
            isDeviceLocked = isDeviceLocked(context),
            androidVersionLabel = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            deviceModelLabel = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        )
    }

    fun createHotspotSettingsIntent(): Intent {
        return Intent("android.settings.TETHER_SETTINGS").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun openHotspotSettings(context: Context) {
        val primary = createHotspotSettingsIntent()
        try {
            context.startActivity(primary)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun openBluetoothSettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openAppInfoSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openAccessibilitySettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openBatteryOptimizationSettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            openAppInfoSettings(context)
        }
    }
}
