package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.AutoSpotApplication
import com.example.MainActivity
import com.example.R
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.data.model.VehicleProfile
import com.example.data.repository.AutoSpotRepository
import com.example.data.repository.GuardrailBlockCode
import com.example.data.repository.GuardrailEvaluation
import com.example.data.repository.GuardrailEvaluator
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar

class VehicleMonitorForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repository: AutoSpotRepository

    private var graceJob: Job? = null
    private var telemetryJob: Job? = null

    private var activeVehicle: VehicleProfile? = null
    private var sessionStartMs: Long = 0L
    private var sessionStartMobileBytes: Long = 0L
    private var sessionStartBattery: Int = 100
    private var sessionWasCharging: Boolean = false
    private var sessionHotspotAutoToggled: Boolean = false
    private var pendingBlockedVehicleMac: String? = null
    private var pendingToggleAfterUnlock: Boolean? = null

    private var headsetProxy: BluetoothProfile? = null
    private var a2dpProxy: BluetoothProfile? = null

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    val device = extractBluetoothDevice(intent) ?: return
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        serviceScope.launch { onBluetoothDeviceConnected(device.address, safeName(device)) }
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        serviceScope.launch { onBluetoothDeviceDisconnected(device.address) }
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    serviceScope.launch { onBluetoothDeviceConnected(device.address, safeName(device)) }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    serviceScope.launch { onBluetoothDeviceDisconnected(device.address) }
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    handleBatteryUpdate()
                }
                Intent.ACTION_USER_PRESENT -> {
                    serviceScope.launch { handleDeviceUnlocked() }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        repository = (application as AutoSpotApplication).repository
        createNotificationChannels()

        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemReceiver, filter, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(systemReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    finishActiveSession(SessionEndReason.SERVICE_STOPPED, triggerHotspotOff = false)
                    repository.preferences.setMonitoringEnabled(false)
                    stopSelfSafely()
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_GRACE -> {
                cancelGraceCountdown("Auto-off cancelled by driver")
                return START_STICKY
            }
            ACTION_MANUAL_END_SESSION -> {
                serviceScope.launch {
                    finishActiveSession(SessionEndReason.MANUAL_OFF, triggerHotspotOff = true)
                }
                return START_STICKY
            }
            ACTION_BT_EVENT_CONNECTED -> {
                startInForegroundMode()
                val mac = intent.getStringExtra(EXTRA_DEVICE_MAC)
                val name = intent.getStringExtra(EXTRA_DEVICE_NAME)
                if (!mac.isNullOrBlank()) {
                    serviceScope.launch { onBluetoothDeviceConnected(mac, name) }
                }
                return START_STICKY
            }
            ACTION_BT_EVENT_DISCONNECTED -> {
                startInForegroundMode()
                val mac = intent.getStringExtra(EXTRA_DEVICE_MAC)
                if (!mac.isNullOrBlank()) {
                    serviceScope.launch { onBluetoothDeviceDisconnected(mac) }
                }
                return START_STICKY
            }
            else -> {
                startInForegroundMode()
                serviceScope.launch {
                    repository.preferences.setMonitoringEnabled(true)
                }
                probeCurrentlyConnectedVehicles()
                return START_STICKY
            }
        }
    }

    private fun startInForegroundMode() {
        val battery = PixelSystemProbes.readBatteryTelemetry(this)
        val hotspotActive = PixelSystemProbes.isHotspotInterfaceActive()
        LiveAutomationBus.update {
            it.copy(
                isMonitorRunning = true,
                isAccessibilityBound = HotspotAccessibilityService.isBound(),
                phase = if (activeVehicle != null) it.phase else AutomationPhase.IDLE,
                isHotspotActive = hotspotActive,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel
            )
        }
        val notification = buildOngoingNotification(
            title = "AutoSpot Ready",
            body = "Waiting for your vehicle to connect"
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID_ONGOING,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID_ONGOING, notification)
            }
        } catch (e: Exception) {
            LiveAutomationBus.appendTrace("Foreground service start note: ${e.message}", isError = true)
        }
        AutoSpotTileService.requestRefresh(this)
    }

    @SuppressLint("MissingPermission")
    private fun probeCurrentlyConnectedVehicles() {
        if (!PixelSystemProbes.hasBluetoothConnectPermission(this)) return
        val adapter = PixelSystemProbes.getBluetoothAdapter(this) ?: return
        if (!adapter.isEnabled) return

        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == BluetoothProfile.HEADSET) headsetProxy = proxy
                if (profile == BluetoothProfile.A2DP) a2dpProxy = proxy
                try {
                    val connected = proxy.connectedDevices.orEmpty()
                    connected.forEach { device ->
                        serviceScope.launch {
                            onBluetoothDeviceConnected(device.address, safeName(device))
                        }
                    }
                } catch (_: SecurityException) {
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HEADSET) headsetProxy = null
                if (profile == BluetoothProfile.A2DP) a2dpProxy = null
            }
        }
        try {
            adapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET)
            adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP)
        } catch (_: Exception) {
        }
    }

    private suspend fun onBluetoothDeviceConnected(mac: String, deviceName: String?) {
        val profile = repository.getVehicleByMac(mac) ?: return

        // If a disconnect grace timer was running for the same vehicle, cancel it seamlessly!
        if (activeVehicle?.macAddress == mac && graceJob?.isActive == true) {
            cancelGraceCountdown("Reconnected to ${profile.displayName} during grace period")
            return
        }

        // Ignore duplicate connected events for the already active vehicle
        if (activeVehicle?.macAddress == mac && sessionStartMs > 0L) return

        val settings = repository.preferences.getSettingsOnce()
        val battery = PixelSystemProbes.readBatteryTelemetry(this)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

        val evaluation = GuardrailEvaluator.evaluate(
            vehicle = profile,
            settings = settings,
            batteryPercent = battery.percent,
            isCharging = battery.isCharging,
            currentHourOfDay = hour
        )

        when (evaluation) {
            is GuardrailEvaluation.Blocked -> {
                pendingBlockedVehicleMac = mac
                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.GUARDRAIL_BLOCKED,
                        connectedVehicleMac = mac,
                        connectedVehicleName = profile.displayName,
                        batteryPercent = battery.percent,
                        isCharging = battery.isCharging,
                        chargingSource = battery.sourceLabel,
                        guardrailStatusNote = evaluation.reason,
                        chargingOverrideActive = false,
                        lastOutcomeSummary = evaluation.reason
                    )
                }
                LiveAutomationBus.appendTrace("Guardrail blocked ${profile.displayName}: ${evaluation.reason}")
                updateOngoingNotification(
                    title = "${profile.displayName} Connected (Paused)",
                    body = evaluation.reason
                )
                if (evaluation.code == GuardrailBlockCode.LOW_BATTERY || evaluation.code == GuardrailBlockCode.REQUIRE_CHARGING) {
                    postActionAlertNotification(
                        title = "Hotspot Paused for ${profile.displayName}",
                        body = "${evaluation.reason}. Plug into car power to auto-enable or open settings.",
                        includeTetherAction = true
                    )
                }
                AutoSpotTileService.requestRefresh(this)
                return
            }
            is GuardrailEvaluation.Allowed -> {
                pendingBlockedVehicleMac = null
                activeVehicle = profile
                sessionStartMs = System.currentTimeMillis()
                sessionStartMobileBytes = PixelSystemProbes.readCurrentMobileBytes()
                sessionStartBattery = battery.percent
                sessionWasCharging = battery.isCharging

                val overrideNote = if (evaluation.chargingOverrideApplied) {
                    "Charging override active (${battery.sourceLabel})"
                } else null

                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.TOGGLING_ON,
                        connectedVehicleMac = mac,
                        connectedVehicleName = profile.displayName,
                        batteryPercent = battery.percent,
                        isCharging = battery.isCharging,
                        chargingSource = battery.sourceLabel,
                        guardrailStatusNote = overrideNote,
                        chargingOverrideActive = evaluation.chargingOverrideApplied,
                        activeSessionStartMs = sessionStartMs,
                        sessionDurationSeconds = 0L,
                        sessionMobileBytesDelta = 0L,
                        graceRemainingSeconds = null
                    )
                }
                updateOngoingNotification(
                    title = "Connecting ${profile.displayName}…",
                    body = "Enabling Pixel Wi-Fi Hotspot automatically"
                )
                startTelemetryTicker()

                val result = HotspotAccessibilityService.requestHotspotToggle(
                    desiredOn = true,
                    reason = "${deviceName ?: profile.displayName} connected"
                )

                when (result) {
                    is ToggleResult.Toggled, is ToggleResult.AlreadyInDesiredState -> {
                        pendingToggleAfterUnlock = null
                        sessionHotspotAutoToggled = true
                        clearActionAlertNotification()
                        LiveAutomationBus.update {
                            it.copy(
                                phase = AutomationPhase.ACTIVE,
                                isHotspotActive = true,
                                lastOutcomeSummary = "Hotspot enabled for ${profile.displayName}"
                            )
                        }
                        updateOngoingNotification(
                            title = "${profile.displayName} • Hotspot ON",
                            body = overrideNote ?: "Live session active • Battery ${battery.percent}%"
                        )
                    }
                    is ToggleResult.WaitingForUnlock -> {
                        pendingToggleAfterUnlock = true
                        sessionHotspotAutoToggled = false
                        LiveAutomationBus.update {
                            it.copy(
                                phase = AutomationPhase.WAITING_FOR_UNLOCK,
                                lastOutcomeSummary = result.reason
                            )
                        }
                        updateOngoingNotification(
                            title = "${profile.displayName} Connected",
                            body = "Unlock Pixel to start hotspot automatically"
                        )
                        postActionAlertNotification(
                            title = "${profile.displayName} Connected",
                            body = "Unlock your Pixel — hotspot will turn on automatically.",
                            includeTetherAction = true
                        )
                    }
                    is ToggleResult.FallbackRequired -> {
                        pendingToggleAfterUnlock = null
                        sessionHotspotAutoToggled = false
                        LiveAutomationBus.update {
                            it.copy(
                                phase = AutomationPhase.FALLBACK_REQUIRED,
                                lastOutcomeSummary = result.reason
                            )
                        }
                        updateOngoingNotification(
                            title = "${profile.displayName} Connected",
                            body = "Tap to open Pixel Hotspot settings"
                        )
                        postActionAlertNotification(
                            title = "${profile.displayName} Ready for Hotspot",
                            body = result.reason,
                            includeTetherAction = true
                        )
                    }
                }
                AutoSpotTileService.requestRefresh(this)
            }
        }
    }

    private suspend fun onBluetoothDeviceDisconnected(mac: String) {
        if (pendingBlockedVehicleMac == mac) {
            pendingBlockedVehicleMac = null
            LiveAutomationBus.update {
                it.copy(
                    phase = AutomationPhase.IDLE,
                    connectedVehicleMac = null,
                    connectedVehicleName = null,
                    guardrailStatusNote = null
                )
            }
            updateOngoingNotification(
                title = "AutoSpot Ready",
                body = "Waiting for your vehicle to connect"
            )
            AutoSpotTileService.requestRefresh(this)
            return
        }

        val current = activeVehicle ?: return
        if (current.macAddress != mac) return

        val settings = repository.preferences.getSettingsOnce()
        if (!settings.autoDisableOnDisconnect) {
            finishActiveSession(SessionEndReason.DISCONNECTED, triggerHotspotOff = false)
            return
        }

        val graceSeconds = current.gracePeriodSeconds.coerceIn(0, 120)
        if (graceSeconds == 0) {
            finishActiveSession(SessionEndReason.AUTO_OFF_GRACE, triggerHotspotOff = true)
            return
        }

        graceJob?.cancel()
        graceJob = serviceScope.launch {
            LiveAutomationBus.appendTrace(
                "${current.displayName} disconnected — starting ${graceSeconds}s grace countdown"
            )
            for (remaining in graceSeconds downTo 1) {
                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.GRACE_COUNTDOWN,
                        graceRemainingSeconds = remaining,
                        graceTotalSeconds = graceSeconds
                    )
                }
                updateOngoingNotification(
                    title = "${current.displayName} Disconnected",
                    body = "Turning Hotspot OFF in ${remaining}s…",
                    includeCancelGrace = true
                )
                AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                delay(1000L)
            }
            finishActiveSession(SessionEndReason.AUTO_OFF_GRACE, triggerHotspotOff = true)
        }
    }

    private fun cancelGraceCountdown(reason: String) {
        graceJob?.cancel()
        graceJob = null
        val vehicleName = activeVehicle?.displayName ?: "Vehicle"
        LiveAutomationBus.appendTrace(reason)
        LiveAutomationBus.update {
            it.copy(
                phase = if (activeVehicle != null) AutomationPhase.ACTIVE else AutomationPhase.IDLE,
                graceRemainingSeconds = null,
                lastOutcomeSummary = reason
            )
        }
        updateOngoingNotification(
            title = "$vehicleName • Hotspot ON",
            body = reason
        )
        AutoSpotTileService.requestRefresh(this)
    }

    private suspend fun finishActiveSession(
        reason: SessionEndReason,
        triggerHotspotOff: Boolean
    ) {
        graceJob?.cancel()
        graceJob = null
        telemetryJob?.cancel()
        telemetryJob = null

        val vehicle = activeVehicle
        val wasWaitingForUnlockOn = pendingToggleAfterUnlock == true
        if (wasWaitingForUnlockOn) {
            pendingToggleAfterUnlock = null
            clearActionAlertNotification()
        }

        if (vehicle != null && triggerHotspotOff && !wasWaitingForUnlockOn) {
            LiveAutomationBus.update {
                it.copy(
                    phase = AutomationPhase.TOGGLING_OFF,
                    graceRemainingSeconds = null
                )
            }
            val result = HotspotAccessibilityService.requestHotspotToggle(
                desiredOn = false,
                reason = "${vehicle.displayName} ${reason.label}"
            )
            when (result) {
                is ToggleResult.WaitingForUnlock -> {
                    pendingToggleAfterUnlock = false
                    postActionAlertNotification(
                        title = "Hotspot Auto-Off Queued",
                        body = "${vehicle.displayName} disconnected. Unlock your Pixel and hotspot will turn off automatically.",
                        includeTetherAction = true
                    )
                }
                is ToggleResult.FallbackRequired -> {
                    if (PixelSystemProbes.isHotspotInterfaceActive()) {
                        postActionAlertNotification(
                            title = "Turn Off Pixel Hotspot",
                            body = "${vehicle.displayName} disconnected. Tap to disable hotspot manually.",
                            includeTetherAction = true
                        )
                    }
                }
                else -> {
                    pendingToggleAfterUnlock = null
                    clearActionAlertNotification()
                }
            }
        }

        if (vehicle != null && sessionStartMs > 0L) {
            val now = System.currentTimeMillis()
            val durationSec = ((now - sessionStartMs) / 1000L).coerceAtLeast(1L)
            val endBytes = PixelSystemProbes.readCurrentMobileBytes()
            val bytesDelta = (endBytes - sessionStartMobileBytes).coerceAtLeast(0L)
            val battery = PixelSystemProbes.readBatteryTelemetry(this)

            repository.recordSession(
                DriveSession(
                    vehicleMac = vehicle.macAddress,
                    vehicleName = vehicle.displayName,
                    startedAt = sessionStartMs,
                    endedAt = now,
                    durationSeconds = durationSec,
                    mobileBytesDelta = bytesDelta,
                    startBatteryPercent = sessionStartBattery,
                    endBatteryPercent = battery.percent,
                    wasCharging = sessionWasCharging || battery.isCharging,
                    hotspotAutoToggled = sessionHotspotAutoToggled,
                    endReason = reason.name
                )
            )
        }

        activeVehicle = null
        sessionStartMs = 0L
        sessionHotspotAutoToggled = false

        val hotspotStillOn = PixelSystemProbes.isHotspotInterfaceActive()
        LiveAutomationBus.update {
            it.copy(
                phase = if (it.isMonitorRunning) AutomationPhase.IDLE else AutomationPhase.PAUSED,
                connectedVehicleMac = null,
                connectedVehicleName = null,
                isHotspotActive = hotspotStillOn,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
                graceRemainingSeconds = null,
                guardrailStatusNote = null,
                chargingOverrideActive = false,
                lastOutcomeSummary = vehicle?.let { v -> "Ended session for ${v.displayName}" }
            )
        }
        updateOngoingNotification(
            title = "AutoSpot Ready",
            body = "Waiting for your vehicle to connect"
        )
        AutoSpotTileService.requestRefresh(this)
    }

    private fun startTelemetryTicker() {
        telemetryJob?.cancel()
        telemetryJob = serviceScope.launch {
            while (isActive && activeVehicle != null && sessionStartMs > 0L) {
                val elapsed = ((System.currentTimeMillis() - sessionStartMs) / 1000L).coerceAtLeast(0L)
                val bytesDelta = (PixelSystemProbes.readCurrentMobileBytes() - sessionStartMobileBytes)
                    .coerceAtLeast(0L)
                val hotspotActive = PixelSystemProbes.isHotspotInterfaceActive()
                val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
                if (battery.isCharging) sessionWasCharging = true

                LiveAutomationBus.update { current ->
                    current.copy(
                        sessionDurationSeconds = elapsed,
                        sessionMobileBytesDelta = bytesDelta,
                        isHotspotActive = hotspotActive || current.hotspotObservedByTile == true,
                        batteryPercent = battery.percent,
                        isCharging = battery.isCharging,
                        chargingSource = battery.sourceLabel
                    )
                }
                delay(1000L)
            }
        }
    }

    private suspend fun handleDeviceUnlocked() {
        val pendingDesiredOn = pendingToggleAfterUnlock ?: return
        // Give the unlock animation a brief moment to settle before opening Quick Settings
        delay(450L)

        if (pendingDesiredOn) {
            val vehicle = activeVehicle ?: run {
                pendingToggleAfterUnlock = null
                return
            }
            pendingToggleAfterUnlock = null
            LiveAutomationBus.appendTrace("Pixel unlocked — auto-enabling hotspot for ${vehicle.displayName}")
            LiveAutomationBus.update { it.copy(phase = AutomationPhase.TOGGLING_ON) }

            val result = HotspotAccessibilityService.requestHotspotToggle(
                desiredOn = true,
                reason = "Unlocked while connected to ${vehicle.displayName}"
            )
            val battery = PixelSystemProbes.readBatteryTelemetry(this)
            when (result) {
                is ToggleResult.Toggled, is ToggleResult.AlreadyInDesiredState -> {
                    sessionHotspotAutoToggled = true
                    clearActionAlertNotification()
                    LiveAutomationBus.update {
                        it.copy(
                            phase = AutomationPhase.ACTIVE,
                            isHotspotActive = true,
                            lastOutcomeSummary = "Hotspot enabled for ${vehicle.displayName}"
                        )
                    }
                    updateOngoingNotification(
                        title = "${vehicle.displayName} • Hotspot ON",
                        body = "Live session active • Battery ${battery.percent}%"
                    )
                }
                is ToggleResult.WaitingForUnlock -> {
                    pendingToggleAfterUnlock = true
                    LiveAutomationBus.update { it.copy(phase = AutomationPhase.WAITING_FOR_UNLOCK) }
                }
                is ToggleResult.FallbackRequired -> {
                    LiveAutomationBus.update {
                        it.copy(
                            phase = AutomationPhase.FALLBACK_REQUIRED,
                            lastOutcomeSummary = result.reason
                        )
                    }
                }
            }
            AutoSpotTileService.requestRefresh(this)
        } else {
            if (activeVehicle != null) {
                pendingToggleAfterUnlock = null
                return
            }
            pendingToggleAfterUnlock = null
            LiveAutomationBus.appendTrace("Pixel unlocked — turning off hotspot from completed drive")
            val result = HotspotAccessibilityService.requestHotspotToggle(
                desiredOn = false,
                reason = "Unlocked after vehicle disconnect"
            )
            if (result is ToggleResult.WaitingForUnlock) {
                pendingToggleAfterUnlock = false
            } else {
                clearActionAlertNotification()
                updateOngoingNotification(
                    title = "AutoSpot Ready",
                    body = "Waiting for your vehicle to connect"
                )
            }
            AutoSpotTileService.requestRefresh(this)
        }
    }

    private fun clearActionAlertNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION_ID_ALERT)
    }

    private fun handleBatteryUpdate() {
        val battery = PixelSystemProbes.readBatteryTelemetry(this)
        LiveAutomationBus.update {
            it.copy(
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel
            )
        }

        // If a connected vehicle was blocked waiting for charger/battery, re-evaluate immediately when plugged in!
        val blockedMac = pendingBlockedVehicleMac
        if (blockedMac != null && battery.isCharging) {
            serviceScope.launch {
                val profile = repository.getVehicleByMac(blockedMac) ?: return@launch
                onBluetoothDeviceConnected(blockedMac, profile.displayName)
            }
            return
        }

        // Mid-drive battery floor protection (only when NOT charging)
        val active = activeVehicle ?: return
        if (!battery.isCharging) {
            serviceScope.launch {
                val settings = repository.preferences.getSettingsOnce()
                if (!settings.pauseHotspotOnMidDriveLowBattery) return@launch
                val floor = active.customBatteryFloorPercent ?: settings.globalBatteryFloorPercent
                if (battery.percent in 1 until floor) {
                    LiveAutomationBus.appendTrace(
                        "Mid-drive battery guardrail triggered (${battery.percent}% < $floor%)"
                    )
                    finishActiveSession(SessionEndReason.BATTERY_GUARDRAIL, triggerHotspotOff = true)
                    postActionAlertNotification(
                        title = "Hotspot Paused to Save Battery",
                        body = "Pixel reached ${battery.percent}% (floor $floor%). Plug into car power to resume.",
                        includeTetherAction = true
                    )
                }
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val monitorChannel = NotificationChannel(
                CHANNEL_MONITOR,
                getString(R.string.channel_monitor_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_monitor_desc)
                setShowBadge(false)
            }
            val alertChannel = NotificationChannel(
                CHANNEL_ALERTS,
                getString(R.string.channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.channel_alerts_desc)
            }
            manager.createNotificationChannel(monitorChannel)
            manager.createNotificationChannel(alertChannel)
        }
    }

    private fun buildOngoingNotification(
        title: String,
        body: String,
        includeCancelGrace: Boolean = false
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val tetherPendingIntent = PendingIntent.getActivity(
            this,
            101,
            PixelSystemProbes.createHotspotSettingsIntent(),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPendingIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_qs_autospot)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.action_open_hotspot_settings), tetherPendingIntent)

        if (includeCancelGrace) {
            val cancelGraceIntent = PendingIntent.getService(
                this,
                103,
                Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_CANCEL_GRACE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_cancel_grace), cancelGraceIntent)
        } else {
            builder.addAction(0, getString(R.string.action_stop_monitor), stopPendingIntent)
        }

        return builder.build()
    }

    private fun updateOngoingNotification(
        title: String,
        body: String,
        includeCancelGrace: Boolean = false
    ) {
        if (!PixelSystemProbes.hasNotificationPermission(this)) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID_ONGOING, buildOngoingNotification(title, body, includeCancelGrace))
    }

    private fun postActionAlertNotification(
        title: String,
        body: String,
        includeTetherAction: Boolean
    ) {
        if (!PixelSystemProbes.hasNotificationPermission(this)) return
        val openAppIntent = PendingIntent.getActivity(
            this,
            200,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_qs_autospot)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)

        if (includeTetherAction) {
            val tetherIntent = PendingIntent.getActivity(
                this,
                201,
                PixelSystemProbes.createHotspotSettingsIntent(),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherIntent)
        }

        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID_ALERT, builder.build())
    }

    private fun stopSelfSafely() {
        LiveAutomationBus.update {
            it.copy(
                isMonitorRunning = false,
                phase = AutomationPhase.PAUSED,
                graceRemainingSeconds = null
            )
        }
        AutoSpotTileService.requestRefresh(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun safeName(device: BluetoothDevice): String? {
        return try {
            if (PixelSystemProbes.hasBluetoothConnectPermission(this)) device.name else null
        } catch (_: SecurityException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: Exception) {
        }
        val adapter = PixelSystemProbes.getBluetoothAdapter(this)
        headsetProxy?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        a2dpProxy?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        LiveAutomationBus.update {
            it.copy(isMonitorRunning = false, phase = AutomationPhase.PAUSED)
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_MONITOR = "autospot_monitor_channel"
        private const val CHANNEL_ALERTS = "autospot_alerts_channel"
        private const val NOTIFICATION_ID_ONGOING = 4001
        private const val NOTIFICATION_ID_ALERT = 4002

        const val ACTION_START = "com.example.action.START_MONITOR"
        const val ACTION_STOP = "com.example.action.STOP_MONITOR"
        const val ACTION_CANCEL_GRACE = "com.example.action.CANCEL_GRACE"
        const val ACTION_MANUAL_END_SESSION = "com.example.action.MANUAL_END_SESSION"
        const val ACTION_BT_EVENT_CONNECTED = "com.example.action.BT_CONNECTED"
        const val ACTION_BT_EVENT_DISCONNECTED = "com.example.action.BT_DISCONNECTED"

        const val EXTRA_DEVICE_MAC = "extra_device_mac"
        const val EXTRA_DEVICE_NAME = "extra_device_name"

        fun start(context: Context) {
            val intent = Intent(context, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun cancelGrace(context: Context) {
            val intent = Intent(context, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_CANCEL_GRACE)
            context.startService(intent)
        }
    }
}
