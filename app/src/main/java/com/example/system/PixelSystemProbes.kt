package com.example.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.KeyguardManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.data.model.VehicleCategory
import com.example.service.HotspotAccessibilityService
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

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

data class NetworkInterfaceSnapshot(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val hasAddress: Boolean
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

    private val softApInterfacePrefixes = listOf(
        "ap0",
        "ap1",
        "ap2",
        "wlan1",
        "wlan2",
        "swlan",
        "softap",
        "ap_br_wlan",
        "ap_br",
        "wlan_ap"
    )

    private val carNameHints = listOf(
        "tesla", "rivian", "model 3", "model y", "model s", "model x",
        "cybertruck", "lucid", "polestar", "mach-e", "lightning", "ioniq",
        "ev6", "bmw", "audi", "mercedes", "ford", "chevy", "gmc", "cadillac",
        "toyota", "honda", "subaru", "mazda", "car", "handsfree", "uconnect",
        "sync", "mychevrolet", "volvo", "porsche", "kia", "hyundai", "nissan",
        "jeep", "lexus", "acura", "vw", "volkswagen"
    )

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getBluetoothAdapter(context: Context): BluetoothAdapter? {
        return try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter
        } catch (_: Exception) {
            null
        }
    }

    fun isBluetoothEnabled(context: Context): Boolean {
        return try {
            getBluetoothAdapter(context)?.isEnabled == true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    fun safeDeviceName(context: Context, device: BluetoothDevice): String? {
        return try {
            if (hasBluetoothConnectPermission(context)) device.name else null
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    fun safeDeviceType(context: Context, device: BluetoothDevice): Int {
        return try {
            if (hasBluetoothConnectPermission(context)) {
                device.type
            } else {
                BluetoothDevice.DEVICE_TYPE_UNKNOWN
            }
        } catch (_: SecurityException) {
            BluetoothDevice.DEVICE_TYPE_UNKNOWN
        } catch (_: Exception) {
            BluetoothDevice.DEVICE_TYPE_UNKNOWN
        }
    }

    internal fun buildPairedDeviceInfo(
        name: String?,
        macAddress: String?,
        majorDeviceClass: Int,
        deviceClass: Int
    ): PairedBluetoothDeviceInfo? {
        val normalizedMac = macAddress?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
        val safeName = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Bluetooth Device"
        val lower = safeName.lowercase()
        val nameHintsCar = carNameHints.any { lower.contains(it) }
        val isAudioCar = majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO &&
            (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO ||
                deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE)
        val category = when {
            listOf("tesla", "rivian", "lucid", "polestar", "ioniq", "ev6", "mach-e", "model ").any { lower.contains(it) } ->
                VehicleCategory.EV
            listOf("truck", "f-150", "silverado", "cybertruck", "tacoma", "ram", "van").any { lower.contains(it) } ->
                VehicleCategory.TRUCK
            listOf("suv", "r1s", "model y", "model x", "rav4", "cr-v", "explorer", "tahoe").any { lower.contains(it) } ->
                VehicleCategory.SUV
            else -> VehicleCategory.SEDAN
        }
        return PairedBluetoothDeviceInfo(
            name = safeName,
            macAddress = normalizedMac,
            isLikelyVehicleAudio = isAudioCar || nameHintsCar,
            suggestedCategory = category
        )
    }

    @SuppressLint("MissingPermission")
    fun getPairedBluetoothDevices(context: Context): List<PairedBluetoothDeviceInfo> {
        if (!hasBluetoothConnectPermission(context)) return emptyList()
        val adapter = getBluetoothAdapter(context) ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty()
                .mapNotNull { device ->
                    try {
                        val btClass = device.bluetoothClass
                        buildPairedDeviceInfo(
                            name = device.name,
                            macAddress = device.address,
                            majorDeviceClass = btClass?.majorDeviceClass ?: 0,
                            deviceClass = btClass?.deviceClass ?: 0
                        )
                    } catch (_: SecurityException) {
                        null
                    } catch (_: Exception) {
                        null
                    }
                }
                .distinctBy { it.macAddress }
                .sortedWith(
                    compareByDescending<PairedBluetoothDeviceInfo> { it.isLikelyVehicleAudio }
                        .thenBy { it.name.lowercase() }
                )
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Queries active Bluetooth HFP (Headset) and A2DP audio connections safely on API 24–37.
     * Always closes BluetoothProfile proxies (even on timeout or coroutine cancellation) so
     * ServiceConnection binders never leak.
     */
    @SuppressLint("MissingPermission")
    suspend fun queryConnectedBluetoothAudioDevices(
        context: Context,
        timeoutMs: Long = 1500L
    ): List<PairedBluetoothDeviceInfo> {
        val appContext = context.applicationContext ?: context
        if (!hasBluetoothConnectPermission(appContext)) return emptyList()
        val adapter = getBluetoothAdapter(appContext) ?: return emptyList()
        val enabled = try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
        if (!enabled) return emptyList()

        return coroutineScope {
            val hfpDeferred = async {
                querySingleProfileDevices(appContext, adapter, BluetoothProfile.HEADSET, timeoutMs)
            }
            val a2dpDeferred = async {
                querySingleProfileDevices(appContext, adapter, BluetoothProfile.A2DP, timeoutMs)
            }
            val combined = hfpDeferred.await() + a2dpDeferred.await()
            combined
                .mapNotNull { device ->
                    try {
                        val btClass = device.bluetoothClass
                        buildPairedDeviceInfo(
                            name = device.name,
                            macAddress = device.address,
                            majorDeviceClass = btClass?.majorDeviceClass ?: 0,
                            deviceClass = btClass?.deviceClass ?: 0
                        )
                    } catch (_: SecurityException) {
                        null
                    } catch (_: Exception) {
                        null
                    }
                }
                .distinctBy { it.macAddress }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun querySingleProfileDevices(
        appContext: Context,
        adapter: BluetoothAdapter,
        profile: Int,
        timeoutMs: Long
    ): List<BluetoothDevice> {
        if (!hasBluetoothConnectPermission(appContext)) return emptyList()
        return awaitProfileProxySafely<BluetoothProfile, BluetoothDevice>(
            timeoutMs = timeoutMs,
            connect = { onConnected, onDisconnected ->
                val listener = object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(connectedProfile: Int, proxy: BluetoothProfile) {
                        if (connectedProfile == profile) {
                            onConnected(proxy)
                        } else {
                            runCatching { adapter.closeProfileProxy(connectedProfile, proxy) }
                        }
                    }

                    override fun onServiceDisconnected(disconnectedProfile: Int) {
                        if (disconnectedProfile == profile) {
                            onDisconnected()
                        }
                    }
                }
                adapter.getProfileProxy(appContext, listener, profile)
            },
            readDevices = { proxy ->
                if (!hasBluetoothConnectPermission(appContext)) {
                    emptyList()
                } else {
                    proxy.connectedDevices.orEmpty()
                }
            },
            closeProxy = { proxy ->
                adapter.closeProfileProxy(profile, proxy)
            }
        )
    }

    internal suspend fun <P, D> awaitProfileProxySafely(
        timeoutMs: Long,
        connect: (onConnected: (P) -> Unit, onDisconnected: () -> Unit) -> Boolean,
        readDevices: (P) -> List<D>,
        closeProxy: (P) -> Unit
    ): List<D> {
        val finished = AtomicBoolean(false)
        val proxyRef = AtomicReference<P?>(null)

        val result = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            suspendCancellableCoroutine<List<D>> { cont ->
                cont.invokeOnCancellation {
                    finished.set(true)
                    proxyRef.getAndSet(null)?.let { proxy ->
                        runCatching { closeProxy(proxy) }
                    }
                }

                val onConnected: (P) -> Unit = { proxy ->
                    if (!finished.compareAndSet(false, true)) {
                        runCatching { closeProxy(proxy) }
                    } else {
                        proxyRef.set(proxy)
                        val devices = try {
                            readDevices(proxy)
                        } catch (_: SecurityException) {
                            emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        } finally {
                            proxyRef.getAndSet(null)?.let { held ->
                                runCatching { closeProxy(held) }
                            }
                        }
                        if (cont.isActive) {
                            cont.resume(devices)
                        }
                    }
                }

                val onDisconnected: () -> Unit = {
                    proxyRef.getAndSet(null)
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(emptyList())
                    }
                }

                val initiated = try {
                    connect(onConnected, onDisconnected)
                } catch (_: SecurityException) {
                    false
                } catch (_: Exception) {
                    false
                }

                if (!initiated && finished.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(emptyList())
                }
            }
        }

        if (result == null) {
            finished.set(true)
            proxyRef.getAndSet(null)?.let { proxy ->
                runCatching { closeProxy(proxy) }
            }
        }
        return result ?: emptyList()
    }

    fun parseBatteryTelemetry(
        level: Int,
        scale: Int,
        status: Int,
        plugged: Int,
        fallbackCapacity: Int? = null,
        fallbackIsCharging: Boolean? = null
    ): BatteryTelemetry {
        val percent = when {
            level >= 0 && scale > 0 -> ((level.toLong() * 100L) / scale.toLong()).toInt().coerceIn(0, 100)
            fallbackCapacity != null && fallbackCapacity in 0..100 -> fallbackCapacity
            else -> -1
        }
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0 ||
            fallbackIsCharging == true

        val sourceLabel = when {
            (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> "Wireless Pad"
            (plugged and BatteryManager.BATTERY_PLUGGED_DOCK) != 0 -> "Car Dock"
            (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> "Car USB"
            (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> "Fast Charger"
            isCharging -> "Charging"
            else -> "On Battery"
        }

        return BatteryTelemetry(
            percent = percent,
            isCharging = isCharging,
            sourceLabel = sourceLabel
        )
    }

    fun readBatteryTelemetry(context: Context): BatteryTelemetry {
        val intent = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0

        val needCapacityFallback = intent == null || level < 0 || scale <= 0
        val needChargingFallback = intent == null || status < 0 || status == BatteryManager.BATTERY_STATUS_UNKNOWN

        var fallbackCapacity: Int? = null
        var fallbackIsCharging: Boolean? = null

        if (needCapacityFallback || needChargingFallback) {
            try {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                if (bm != null) {
                    val bmStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)
                    } else {
                        0
                    }
                    if (needCapacityFallback) {
                        val rawCapacity = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                        if (rawCapacity in 1..100 || (rawCapacity == 0 && (intent != null || bmStatus > 0))) {
                            fallbackCapacity = rawCapacity
                        }
                    }
                    if (needChargingFallback) {
                        fallbackIsCharging = bm.isCharging ||
                            bmStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
                            bmStatus == BatteryManager.BATTERY_STATUS_FULL
                    }
                }
            } catch (_: Exception) {
            }
        }

        return parseBatteryTelemetry(
            level = level,
            scale = scale,
            status = status,
            plugged = plugged,
            fallbackCapacity = fallbackCapacity,
            fallbackIsCharging = fallbackIsCharging
        )
    }

    fun isSoftApInterfaceName(name: String?): Boolean {
        val normalized = name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        return softApInterfacePrefixes.any { normalized.startsWith(it) }
    }

    fun findActiveSoftApInterfaceName(interfaces: Iterable<NetworkInterfaceSnapshot>): String? {
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback || !iface.hasAddress) continue
            if (isSoftApInterfaceName(iface.name)) return iface.name
        }
        return null
    }

    fun detectActiveHotspotInterface(): String? {
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces() ?: return null
        } catch (_: Exception) {
            return null
        }
        while (interfaces.hasMoreElements()) {
            val iface = try {
                interfaces.nextElement()
            } catch (_: Exception) {
                continue
            } ?: continue

            val activeMatch = try {
                if (!iface.isUp || iface.isLoopback) {
                    null
                } else {
                    val rawName = iface.name
                    if (isSoftApInterfaceName(rawName)) {
                        val hasAddress = try {
                            iface.inetAddresses.hasMoreElements() || iface.interfaceAddresses.isNotEmpty()
                        } catch (_: Exception) {
                            false
                        }
                        if (hasAddress) rawName else null
                    } else {
                        null
                    }
                }
            } catch (_: Throwable) {
                null
            }
            if (activeMatch != null) return activeMatch
        }
        return null
    }

    fun isHotspotInterfaceActive(): Boolean = detectActiveHotspotInterface() != null

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
            if (!pm.isIgnoringBatteryOptimizations(context.packageName)) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am?.isBackgroundRestricted == true) return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun matchesAccessibilityServiceComponent(
        enabledServicesValue: String?,
        expectedPackage: String,
        expectedClass: String,
        accessibilityGloballyEnabled: Boolean = true
    ): Boolean {
        if (!accessibilityGloballyEnabled) return false
        val raw = enabledServicesValue?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return raw.split(':').any { entry ->
            val trimmed = entry.trim()
            val slashIdx = trimmed.indexOf('/')
            if (slashIdx <= 0 || slashIdx >= trimmed.length - 1) return@any false
            if (trimmed.indexOf('/', slashIdx + 1) != -1) return@any false
            val pkg = trimmed.substring(0, slashIdx)
            val rawCls = trimmed.substring(slashIdx + 1)
            val resolvedCls = if (rawCls.startsWith(".")) pkg + rawCls else rawCls
            pkg == expectedPackage && resolvedCls == expectedClass
        }
    }

    fun isAccessibilityEnabledInSettings(context: Context): Boolean {
        return try {
            val cr = context.contentResolver ?: return false
            val globallyEnabled = Settings.Secure.getInt(
                cr,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                1
            ) != 0
            val enabledServices = Settings.Secure.getString(
                cr,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val expected = ComponentName(context, HotspotAccessibilityService::class.java)
            matchesAccessibilityServiceComponent(
                enabledServicesValue = enabledServices,
                expectedPackage = expected.packageName,
                expectedClass = expected.className,
                accessibilityGloballyEnabled = globallyEnabled
            )
        } catch (_: Exception) {
            false
        }
    }

    fun isCellularConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) {
                return true
            }
            @Suppress("DEPRECATION")
            cm.allNetworks.any { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@any false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isDeviceLocked(context: Context): Boolean {
        return try {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
            km.isKeyguardLocked
        } catch (_: Exception) {
            false
        }
    }

    fun isDeviceSecurelyLocked(context: Context): Boolean {
        return try {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
            km.isDeviceLocked
        } catch (_: Exception) {
            false
        }
    }

    fun isScreenInteractive(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
            pm.isInteractive
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Briefly wakes the screen when the device is NOT securely locked (e.g. Extend Unlock /
     * Trusted Device with the car) so Quick Settings can be expanded hands-free from a pocket/purse.
     */
    @Suppress("DEPRECATION")
    fun wakeScreenBriefly(context: Context, timeoutMs: Long = 4500L): PowerManager.WakeLock? {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            val wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "AutoSpot:QuickSettingsWake"
            )
            wakeLock.setReferenceCounted(false)
            wakeLock.acquire(timeoutMs.coerceAtLeast(1000L))
            wakeLock
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun captureDiagnostics(context: Context): PixelDiagnosticsSnapshot {
        val activeIface = detectActiveHotspotInterface()
        val manufacturer = Build.MANUFACTURER.orEmpty()
            .trim()
            .replaceFirstChar { it.uppercase() }
        val model = Build.MODEL.orEmpty().trim()
        val deviceLabel = listOf(manufacturer, model)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .ifBlank { "Android Phone" }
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
            androidVersionLabel = "Android ${Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT} (API ${Build.VERSION.SDK_INT})",
            deviceModelLabel = deviceLabel
        )
    }

    @JvmOverloads
    fun createHotspotSettingsIntent(@Suppress("UNUSED_PARAMETER") context: Context? = null): Intent {
        return Intent("android.settings.TETHER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun startActivitySafely(context: Context, vararg intents: Intent): Boolean {
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            } catch (_: RuntimeException) {
            }
        }
        return false
    }

    fun openHotspotSettings(context: Context) {
        startActivitySafely(
            context,
            Intent("android.settings.TETHER_SETTINGS"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_WIFI_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    fun openBluetoothSettings(context: Context) {
        startActivitySafely(
            context,
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    fun openAppInfoSettings(context: Context) {
        startActivitySafely(
            context,
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    fun openAccessibilitySettings(context: Context) {
        startActivitySafely(
            context,
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    fun openExtendUnlockSettings(context: Context) {
        startActivitySafely(
            context,
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
    }

    @SuppressLint("BatteryLife")
    fun openBatteryOptimizationSettings(context: Context) {
        startActivitySafely(
            context,
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            ),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ),
            Intent(Settings.ACTION_SETTINGS)
        )
    }
}
