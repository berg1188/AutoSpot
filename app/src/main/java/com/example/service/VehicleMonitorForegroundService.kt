package com.example.service

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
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
import com.example.system.BatteryTelemetry
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar

class VehicleMonitorForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stateMutex = Mutex()
    private val engine = VehicleMonitorStateEngine()

    private lateinit var repository: AutoSpotRepository

    private var graceJob: Job? = null
    private var telemetryJob: Job? = null
    private var aclProbeJob: Job? = null

    private var headsetProxy: BluetoothProfile? = null
    private var a2dpProxy: BluetoothProfile? = null

    @Volatile
    private var isReceiverRegistered = false

    @Volatile
    private var isServiceDestroyed = false

    private data class PendingHotspotOnRequest(
        val profile: VehicleProfile,
        val expectedGeneration: Long,
        val overrideNote: String?,
        val batteryPercent: Int,
        val reason: String
    )

    private data class PendingHotspotOffRequest(
        val vehicleName: String,
        val reason: SessionEndReason
    )

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    val device = PixelSystemProbes.extractBluetoothDevice(intent) ?: return
                    val mac = BluetoothEventClassifier.normalizeMac(device.address) ?: return
                    val profileCode = BluetoothEventClassifier.profileForAction(intent.action)
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            val name = PixelSystemProbes.safeDeviceName(this@VehicleMonitorForegroundService, device)
                            serviceScope.launch {
                                onBluetoothDeviceConnected(mac, name, profileCode)
                            }
                        }
                        BluetoothProfile.STATE_DISCONNECTED -> {
                            serviceScope.launch {
                                onBluetoothDeviceDisconnected(mac, profileCode)
                            }
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = PixelSystemProbes.extractBluetoothDevice(intent) ?: return
                    val transport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1)
                    } else {
                        -1
                    }
                    val deviceType = PixelSystemProbes.safeDeviceType(this@VehicleMonitorForegroundService, device)
                    if (BluetoothEventClassifier.isLikelyBleLink(transport, deviceType)) return
                    scheduleAclProbe()
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = PixelSystemProbes.extractBluetoothDevice(intent) ?: return
                    val mac = BluetoothEventClassifier.normalizeMac(device.address) ?: return
                    val transport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1)
                    } else {
                        -1
                    }
                    val deviceType = PixelSystemProbes.safeDeviceType(this@VehicleMonitorForegroundService, device)
                    if (BluetoothEventClassifier.isLikelyBleLink(transport, deviceType)) return
                    serviceScope.launch {
                        onBluetoothDeviceDisconnected(mac, BluetoothEventClassifier.PROFILE_ACL)
                    }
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
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(systemReceiver, filter, RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(systemReceiver, filter)
            }
            isReceiverRegistered = true
        } catch (e: Exception) {
            isReceiverRegistered = false
            LiveAutomationBus.appendTrace("Receiver registration note: ${e.message}", isError = true)
        }

        serviceScope.launch {
            repository.settingsFlow.collect { settings ->
                LiveAutomationBus.update { current ->
                    current.copy(
                        isMonitoringEnabled = settings.monitoringEnabled,
                        qsTileVerified = current.qsTileVerified || settings.qsSelfTestVerified
                    )
                }
            }
        }

        serviceScope.launch {
            repository.vehiclesFlow.collect { vehicles ->
                var pendingOff: PendingHotspotOffRequest? = null
                stateMutex.withLock {
                    val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
                    val outcome = engine.onVehiclesCatalogChanged(
                        vehicles = vehicles,
                        nowEpochMs = System.currentTimeMillis(),
                        elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                        batteryPercent = battery.percent,
                        isCharging = battery.isCharging,
                        mobileTxBytes = TrafficStats.getMobileTxBytes(),
                        mobileRxBytes = TrafficStats.getMobileRxBytes(),
                        chargingSource = battery.sourceLabel
                    )
                    when (outcome) {
                        is ConnectOutcome.ClearedBlocked -> {
                            clearActionAlertNotification()
                            resetBusToIdle()
                            updateIdleOngoingNotification()
                            AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                        }
                        is ConnectOutcome.ClearedPaused -> {
                            clearActionAlertNotification()
                            resetBusToIdle()
                            updateIdleOngoingNotification()
                            AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                        }
                        is ConnectOutcome.DisabledWhileActive -> {
                            graceJob?.cancel()
                            graceJob = null
                            telemetryJob?.cancel()
                            telemetryJob = null
                            outcome.previousEnded?.let { ended ->
                                if (ended.shouldPersist) {
                                    persistSessionSafely(ended.session)
                                }
                                if (!ended.wasWaitingForUnlockOn) {
                                    pendingOff = preparePostSessionHotspotOffLocked(
                                        ended.session.vehicleName,
                                        SessionEndReason.MANUAL_OFF
                                    )
                                }
                            }
                            clearActionAlertNotification()
                            if (pendingOff == null) {
                                resetBusToIdle()
                                updateIdleOngoingNotification()
                                AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                            }
                        }
                        else -> Unit
                    }
                }
                pendingOff?.let { req ->
                    executePostSessionHotspotOff(req)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    stateMutex.withLock {
                        finishActiveSessionLocked(SessionEndReason.SERVICE_STOPPED)
                        engine.clearBlockedState()
                        engine.clearPausedDriveState()
                    }
                    runCatching { repository.preferences.setMonitoringEnabled(false) }
                    stopSelfSafely()
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_GRACE -> {
                serviceScope.launch {
                    stateMutex.withLock {
                        cancelGraceCountdownLocked("Keeping hotspot on")
                    }
                }
                return START_STICKY
            }
            ACTION_OVERRIDE_GUARDRAIL -> {
                if (!startInForegroundMode()) return START_NOT_STICKY
                serviceScope.launch { handleOverrideGuardrail() }
                return START_STICKY
            }
            ACTION_PAUSE_DRIVE, ACTION_MANUAL_END_SESSION -> {
                serviceScope.launch { handlePauseForDrive() }
                return START_STICKY
            }
            ACTION_RESUME_DRIVE -> {
                if (!startInForegroundMode()) return START_NOT_STICKY
                serviceScope.launch { handleResumeDrive() }
                return START_STICKY
            }
            ACTION_BT_EVENT_CONNECTED -> {
                if (!startInForegroundMode()) return START_NOT_STICKY
                ensureBluetoothProfileProxies()
                val mac = BluetoothEventClassifier.normalizeMac(intent.getStringExtra(EXTRA_DEVICE_MAC))
                val name = intent.getStringExtra(EXTRA_DEVICE_NAME)
                val profile = intent.getIntExtra(EXTRA_BT_PROFILE, BluetoothEventClassifier.PROFILE_NONE)
                if (mac != null) {
                    serviceScope.launch { onBluetoothDeviceConnected(mac, name, profile) }
                }
                return START_STICKY
            }
            ACTION_BT_ACL_PROBE -> {
                if (!startInForegroundMode()) return START_NOT_STICKY
                scheduleAclProbe()
                return START_STICKY
            }
            ACTION_BT_EVENT_DISCONNECTED -> {
                if (LiveAutomationBus.state.value.isMonitorRunning ||
                    engine.activeVehicle != null ||
                    engine.pendingBlockedVehicleMac != null ||
                    engine.pausedForDriveMac != null
                ) {
                    if (!startInForegroundMode()) return START_NOT_STICKY
                    val mac = BluetoothEventClassifier.normalizeMac(intent.getStringExtra(EXTRA_DEVICE_MAC))
                    val profile = intent.getIntExtra(EXTRA_BT_PROFILE, BluetoothEventClassifier.PROFILE_NONE)
                    if (mac != null) {
                        serviceScope.launch { onBluetoothDeviceDisconnected(mac, profile) }
                    }
                } else {
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
            else -> {
                if (!startInForegroundMode()) return START_NOT_STICKY
                serviceScope.launch {
                    runCatching { repository.preferences.setMonitoringEnabled(true) }
                }
                probeCurrentlyConnectedVehicles()
                return START_STICKY
            }
        }
    }

    private fun startInForegroundMode(): Boolean {
        if (!PixelSystemProbes.hasBluetoothConnectPermission(this)) {
            LiveAutomationBus.update {
                it.copy(
                    isMonitorRunning = false,
                    phase = AutomationPhase.PAUSED,
                    lastOutcomeSummary = "Bluetooth permission required for hands-free detection"
                )
            }
            LiveAutomationBus.appendTrace(
                "Cannot start car monitor without Bluetooth permission",
                isError = true
            )
            AutoSpotTileService.requestRefresh(this)
            stopSelf()
            return false
        }

        val battery = PixelSystemProbes.readBatteryTelemetry(this)
        val hotspotActive = PixelSystemProbes.isHotspotInterfaceActive()
        if (hotspotActive) {
            HotspotAccessibilityService.hasObservedSoftApInterface = true
        }
        val active = engine.activeVehicle
        val currentBus = LiveAutomationBus.state.value
        val isIdle = active == null &&
            engine.pendingBlockedVehicleMac == null &&
            engine.pausedForDriveMac == null

        val notification = when {
            active != null && engine.isGraceCountdownActive -> {
                val rem = currentBus.graceRemainingSeconds ?: active.gracePeriodSeconds
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "${active.displayName} Disconnected",
                    body = "Turning Hotspot off in ${rem}s…",
                    includeCancelGrace = true
                )
            }
            active != null && engine.pendingToggleAfterUnlock == true -> {
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "${active.displayName} Connected",
                    body = "Unlock phone to start hotspot automatically"
                )
            }
            active != null && currentBus.phase == AutomationPhase.FALLBACK_REQUIRED -> {
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "${active.displayName} Connected",
                    body = "Tap Hotspot Settings to turn on manually"
                )
            }
            active != null && currentBus.phase == AutomationPhase.TOGGLING_ON -> {
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "Connecting ${active.displayName}…",
                    body = "Starting phone Wi-Fi Hotspot"
                )
            }
            active != null && engine.isHotspotManuallyOffInSession -> {
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "${active.displayName} • Hotspot Paused",
                    body = "Paused for this drive — tap Resume to turn back on",
                    includeResumeDrive = true
                )
            }
            active != null -> {
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "Connected to ${active.displayName}",
                    body = "Hotspot active • ${formatBatteryLabel(battery.percent)}",
                    includeEndSession = engine.autoOffSuppressedForDisconnect,
                    includePauseDrive = !engine.autoOffSuppressedForDisconnect
                )
            }
            engine.pausedForDriveMac != null -> {
                val name = engine.pausedForDriveVehicleName ?: currentBus.connectedVehicleName ?: "Car"
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "$name • Hotspot Paused",
                    body = "Paused for this drive — tap Resume to turn back on",
                    includeResumeDrive = true
                )
            }
            engine.pendingBlockedVehicleMac != null -> {
                val name = currentBus.connectedVehicleName ?: "Car"
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "$name Connected (Paused)",
                    body = engine.pendingBlockedReason ?: "Paused by battery rules",
                    includeOverrideGuardrail = true
                )
            }
            else -> {
                buildOngoingNotification(
                    channelId = CHANNEL_MONITOR_IDLE,
                    title = "AutoSpot Ready",
                    body = "Waiting for your car"
                )
            }
        }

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
            val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                "Background start deferred until car connects"
            } else {
                "Background start error: ${e.message}"
            }
            LiveAutomationBus.update {
                it.copy(
                    isMonitorRunning = false,
                    phase = if (it.isMonitoringEnabled) AutomationPhase.IDLE else AutomationPhase.PAUSED,
                    lastOutcomeSummary = reason
                )
            }
            LiveAutomationBus.appendTrace(reason, isError = true)
            AutoSpotTileService.requestRefresh(this)
            stopSelf()
            return false
        }

        LiveAutomationBus.update {
            val preservedPhase = when {
                !isIdle -> it.phase
                else -> AutomationPhase.IDLE
            }
            it.copy(
                isMonitorRunning = true,
                isAccessibilityBound = HotspotAccessibilityService.isBound(),
                phase = preservedPhase,
                isHotspotActive = if (engine.pausedForDriveMac != null || engine.isHotspotManuallyOffInSession) {
                    hotspotActive
                } else {
                    hotspotActive || it.hotspotObservedByTile == true
                },
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel
            )
        }
        AutoSpotTileService.requestRefresh(this)
        return true
    }

    private fun scheduleAclProbe() {
        aclProbeJob?.cancel()
        aclProbeJob = serviceScope.launch {
            delay(350L)
            if (engine.activeVehicle == null) {
                probeCurrentlyConnectedVehicles()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun ensureBluetoothProfileProxies() {
        if (!PixelSystemProbes.hasBluetoothConnectPermission(this)) return
        val adapter = PixelSystemProbes.getBluetoothAdapter(this) ?: return
        if (!adapter.isEnabled) return
        if (headsetProxy == null) {
            try {
                adapter.getProfileProxy(this, createProfileListener(adapter, probeOnConnect = false), BluetoothProfile.HEADSET)
            } catch (_: Exception) {
            }
        }
        if (a2dpProxy == null) {
            try {
                adapter.getProfileProxy(this, createProfileListener(adapter, probeOnConnect = false), BluetoothProfile.A2DP)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun probeCurrentlyConnectedVehicles() {
        if (!PixelSystemProbes.hasBluetoothConnectPermission(this)) return
        val adapter = PixelSystemProbes.getBluetoothAdapter(this) ?: return
        if (!adapter.isEnabled) return

        val existingHeadset = headsetProxy
        if (existingHeadset != null) {
            inspectConnectedProxyDevices(existingHeadset, BluetoothProfile.HEADSET)
        } else {
            try {
                adapter.getProfileProxy(this, createProfileListener(adapter, probeOnConnect = true), BluetoothProfile.HEADSET)
            } catch (_: Exception) {
            }
        }

        val existingA2dp = a2dpProxy
        if (existingA2dp != null) {
            inspectConnectedProxyDevices(existingA2dp, BluetoothProfile.A2DP)
        } else {
            try {
                adapter.getProfileProxy(this, createProfileListener(adapter, probeOnConnect = true), BluetoothProfile.A2DP)
            } catch (_: Exception) {
            }
        }
    }

    private fun createProfileListener(
        adapter: android.bluetooth.BluetoothAdapter,
        probeOnConnect: Boolean
    ): BluetoothProfile.ServiceListener {
        return object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (isServiceDestroyed) {
                    try {
                        adapter.closeProfileProxy(profile, proxy)
                    } catch (_: Exception) {
                    }
                    return
                }
                if (profile == BluetoothProfile.HEADSET) {
                    headsetProxy?.let { old ->
                        if (old !== proxy) runCatching { adapter.closeProfileProxy(BluetoothProfile.HEADSET, old) }
                    }
                    headsetProxy = proxy
                } else if (profile == BluetoothProfile.A2DP) {
                    a2dpProxy?.let { old ->
                        if (old !== proxy) runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, old) }
                    }
                    a2dpProxy = proxy
                }
                if (probeOnConnect) {
                    inspectConnectedProxyDevices(proxy, profile)
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HEADSET) headsetProxy = null
                if (profile == BluetoothProfile.A2DP) a2dpProxy = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun inspectConnectedProxyDevices(proxy: BluetoothProfile, profile: Int) {
        try {
            val connected = proxy.connectedDevices.orEmpty()
            connected.forEach { device ->
                val mac = BluetoothEventClassifier.normalizeMac(device.address) ?: return@forEach
                val name = PixelSystemProbes.safeDeviceName(this, device)
                serviceScope.launch {
                    onBluetoothDeviceConnected(mac, name, profile)
                }
            }
        } catch (_: SecurityException) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun isAudioProfileConnectedOnProxy(mac: String): Boolean {
        if (!PixelSystemProbes.hasBluetoothConnectPermission(this)) return false
        val norm = BluetoothEventClassifier.normalizeMac(mac) ?: return false
        val inHeadset = try {
            headsetProxy?.connectedDevices?.any {
                BluetoothEventClassifier.normalizeMac(it.address) == norm
            } == true
        } catch (_: SecurityException) {
            false
        }
        if (inHeadset) return true
        val inA2dp = try {
            a2dpProxy?.connectedDevices?.any {
                BluetoothEventClassifier.normalizeMac(it.address) == norm
            } == true
        } catch (_: SecurityException) {
            false
        }
        return inA2dp
    }

    private suspend fun findVehicleByMacCaseInsensitive(mac: String): VehicleProfile? {
        val norm = BluetoothEventClassifier.normalizeMac(mac) ?: return null
        return repository.getVehicleByMac(norm)
            ?: repository.getAllVehiclesOnce().firstOrNull {
                BluetoothEventClassifier.normalizeMac(it.macAddress) == norm
            }
    }

    private suspend fun onBluetoothDeviceConnected(
        mac: String,
        deviceName: String?,
        profileType: Int = BluetoothEventClassifier.PROFILE_NONE
    ) {
        var pendingOn: PendingHotspotOnRequest? = null
        var pendingOff: PendingHotspotOffRequest? = null

        stateMutex.withLock {
            val profile = findVehicleByMacCaseInsensitive(mac) ?: return@withLock
            val settings = repository.preferences.getSettingsOnce()
            if (!settings.monitoringEnabled) return@withLock

            val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val outcome = engine.onBluetoothProfileConnected(
                profile = profile,
                settings = settings,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                currentHourOfDay = hour,
                profileType = profileType,
                nowEpochMs = System.currentTimeMillis(),
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes(),
                chargingSource = battery.sourceLabel
            )

            when (outcome) {
                is ConnectOutcome.Ignored,
                is ConnectOutcome.AlreadyActive,
                is ConnectOutcome.PausedForDrive -> Unit
                is ConnectOutcome.IgnoredDisabled -> {
                    LiveAutomationBus.appendTrace("Ignored ${outcome.vehicle.displayName} (paused)")
                }
                is ConnectOutcome.ClearedBlocked -> {
                    clearActionAlertNotification()
                    resetBusToIdle()
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is ConnectOutcome.ClearedPaused -> {
                    clearActionAlertNotification()
                    resetBusToIdle()
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is ConnectOutcome.DisabledWhileActive -> {
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    outcome.previousEnded?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                        if (!ended.wasWaitingForUnlockOn) {
                            pendingOff = preparePostSessionHotspotOffLocked(
                                ended.session.vehicleName,
                                SessionEndReason.MANUAL_OFF
                            )
                        }
                    }
                    clearActionAlertNotification()
                    if (pendingOff == null) {
                        resetBusToIdle()
                        updateIdleOngoingNotification()
                        AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                    }
                }
                is ConnectOutcome.ResumedFromGrace -> {
                    graceJob?.cancel()
                    graceJob = null
                    val msg = "Reconnected to ${outcome.vehicle.displayName} during grace timer"
                    LiveAutomationBus.appendTrace(msg)
                    LiveAutomationBus.update {
                        it.copy(
                            phase = outcome.restoredPhase,
                            graceRemainingSeconds = null,
                            graceTotalSeconds = 0,
                            autoOffCancelledForSession = false,
                            lastOutcomeSummary = msg
                        )
                    }
                    updateOngoingNotification(
                        channelId = CHANNEL_MONITOR,
                        title = "Connected to ${outcome.vehicle.displayName}",
                        body = "Session resumed • ${formatBatteryLabel(battery.percent)}",
                        includePauseDrive = true
                    )
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is ConnectOutcome.ResumedFromManualHold -> {
                    val msg = "Reconnected to ${outcome.vehicle.displayName}"
                    LiveAutomationBus.appendTrace(msg)
                    LiveAutomationBus.update {
                        it.copy(
                            phase = outcome.restoredPhase,
                            autoOffCancelledForSession = false,
                            lastOutcomeSummary = msg
                        )
                    }
                    updateOngoingNotification(
                        channelId = CHANNEL_MONITOR,
                        title = "Connected to ${outcome.vehicle.displayName}",
                        body = "Hotspot active • ${formatBatteryLabel(battery.percent)}",
                        includePauseDrive = true
                    )
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is ConnectOutcome.Blocked -> {
                    applyBlockedState(outcome.vehicle, outcome.evaluation, battery, silentIfDuplicate = outcome.isDuplicate)
                }
                is ConnectOutcome.SwitchedToBlockedVehicle -> {
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    outcome.previousEnded?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                        if (outcome.triggerHotspotOffPrevious && !ended.wasWaitingForUnlockOn) {
                            pendingOff = PendingHotspotOffRequest(
                                ended.session.vehicleName,
                                SessionEndReason.DISCONNECTED
                            )
                        }
                    }
                    LiveAutomationBus.appendTrace("Switched to ${outcome.newVehicle.displayName}")
                    applyBlockedState(outcome.newVehicle, outcome.evaluation, battery, silentIfDuplicate = false)
                }
                is ConnectOutcome.SwitchedToAllowedVehicle -> {
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    outcome.previousEnded?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                    }
                    LiveAutomationBus.appendTrace("Switched active session to ${outcome.newVehicle.displayName}")
                    pendingOn = prepareAllowedSessionLocked(
                        profile = outcome.newVehicle,
                        evaluation = outcome.evaluation,
                        battery = battery,
                        deviceName = deviceName
                    )
                }
                is ConnectOutcome.StartNewSession -> {
                    pendingOn = prepareAllowedSessionLocked(
                        profile = outcome.vehicle,
                        evaluation = outcome.evaluation,
                        battery = battery,
                        deviceName = deviceName
                    )
                }
            }
        }

        // Execute Accessibility UI toggles strictly OUTSIDE stateMutex so incoming disconnects/cancels never block
        pendingOff?.let { req ->
            val result = HotspotAccessibilityService.requestHotspotToggle(
                desiredOn = false,
                reason = "${req.vehicleName} ${req.reason.label}"
            )
            stateMutex.withLock {
                if (engine.activeVehicle == null && engine.pendingBlockedVehicleMac == null) {
                    applyPostSessionHotspotOffResultLocked(req, result, resetIdleUi = false)
                }
            }
        }

        pendingOn?.let { req ->
            executePendingHotspotOnRequest(req)
        }
    }

    private suspend fun handleOverrideGuardrail() {
        var pendingOn: PendingHotspotOnRequest? = null
        stateMutex.withLock {
            val blockedMac = engine.pendingBlockedVehicleMac ?: return@withLock
            val profile = findVehicleByMacCaseInsensitive(blockedMac) ?: return@withLock
            val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
            val outcome = engine.onManualOverrideBlockedVehicle(
                profile = profile,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel,
                nowEpochMs = System.currentTimeMillis(),
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes()
            )
            if (outcome is ConnectOutcome.StartNewSession) {
                LiveAutomationBus.appendTrace("Turning on anyway for ${profile.displayName}")
                pendingOn = prepareAllowedSessionLocked(
                    profile = outcome.vehicle,
                    evaluation = outcome.evaluation,
                    battery = battery,
                    deviceName = profile.displayName,
                    overrideStatusNote = "Manual override active for this drive"
                )
            }
        }
        pendingOn?.let { executePendingHotspotOnRequest(it) }
    }

    private suspend fun handlePauseForDrive() {
        var pendingOff: PendingHotspotOffRequest? = null
        var pausedVehicle: VehicleProfile? = null
        var endedDisconnected = false

        stateMutex.withLock {
            val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
            val outcome = engine.onPauseForCurrentDrive(
                nowEpochMs = System.currentTimeMillis(),
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes(),
                chargingSource = battery.sourceLabel
            )
            when (outcome) {
                PauseDriveOutcome.NotActive -> return@withLock
                is PauseDriveOutcome.EndedDisconnectedSession -> {
                    endedDisconnected = true
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    clearActionAlertNotification()
                    outcome.endedSession?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                    }
                    if (outcome.triggerHotspotOff) {
                        pendingOff = preparePostSessionHotspotOffLocked(
                            outcome.vehicle.displayName,
                            SessionEndReason.MANUAL_OFF
                        )
                    } else {
                        resetBusToIdle(summary = "Drive ended for ${outcome.vehicle.displayName}")
                        updateIdleOngoingNotification()
                        AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                    }
                }
                is PauseDriveOutcome.PausedForDrive -> {
                    pausedVehicle = outcome.vehicle
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    clearActionAlertNotification()
                    outcome.endedSession?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                    }
                    if (outcome.triggerHotspotOff) {
                        pendingOff = preparePostSessionHotspotOffLocked(
                            outcome.vehicle.displayName,
                            SessionEndReason.MANUAL_OFF
                        )
                    } else {
                        applyPausedForDriveUiLocked(outcome.vehicle)
                    }
                }
            }
        }

        pendingOff?.let { req ->
            val result = HotspotAccessibilityService.requestHotspotToggle(
                desiredOn = false,
                reason = "${req.vehicleName} paused for drive"
            )
            stateMutex.withLock {
                val targetPaused = pausedVehicle
                if (!endedDisconnected &&
                    targetPaused != null &&
                    engine.pausedForDriveMac == targetPaused.macAddress
                ) {
                    applyPostSessionHotspotOffResultLocked(req, result, resetIdleUi = false)
                    applyPausedForDriveUiLocked(targetPaused)
                } else {
                    applyPostSessionHotspotOffResultLocked(req, result, resetIdleUi = true)
                }
            }
        }
    }

    private fun applyPausedForDriveUiLocked(vehicle: VehicleProfile) {
        val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
        LiveAutomationBus.appendTrace("Paused hotspot for ${vehicle.displayName} (resets next drive)")
        LiveAutomationBus.update {
            it.copy(
                phase = AutomationPhase.PAUSED_FOR_DRIVE,
                connectedVehicleMac = vehicle.macAddress,
                connectedVehicleName = vehicle.displayName,
                isHotspotActive = ifaceActive,
                hotspotObservedByTile = false,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
                sessionMobileRxBytesDelta = 0L,
                sessionMobileTxBytesDelta = 0L,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                guardrailStatusNote = null,
                chargingOverrideActive = false,
                autoOffCancelledForSession = false,
                lastOutcomeSummary = "Hotspot paused for this drive — resets next trip"
            )
        }
        updateOngoingNotification(
            channelId = CHANNEL_MONITOR,
            title = "${vehicle.displayName} • Hotspot Paused",
            body = "Paused for this drive — tap Resume to turn back on",
            includeResumeDrive = true
        )
        AutoSpotTileService.requestRefresh(this)
    }

    private suspend fun handleResumeDrive() {
        var pendingOn: PendingHotspotOnRequest? = null
        stateMutex.withLock {
            val profile = engine.pausedForDriveMac?.let { findVehicleByMacCaseInsensitive(it) }
            val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
            val outcome = engine.onResumePausedDrive(
                profile = profile,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel,
                nowEpochMs = System.currentTimeMillis(),
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes()
            )
            when (outcome) {
                ResumeDriveOutcome.NotPaused -> return@withLock
                is ResumeDriveOutcome.ResumeExistingSession -> {
                    LiveAutomationBus.appendTrace("Resuming hotspot for ${outcome.vehicle.displayName}")
                    LiveAutomationBus.update {
                        it.copy(
                            phase = AutomationPhase.TOGGLING_ON,
                            lastOutcomeSummary = "Resuming hotspot for ${outcome.vehicle.displayName}"
                        )
                    }
                    updateOngoingNotification(
                        channelId = CHANNEL_MONITOR,
                        title = "Connecting ${outcome.vehicle.displayName}…",
                        body = "Resuming phone Wi-Fi Hotspot"
                    )
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                    pendingOn = PendingHotspotOnRequest(
                        profile = outcome.vehicle,
                        expectedGeneration = engine.sessionGeneration,
                        overrideNote = null,
                        batteryPercent = battery.percent,
                        reason = "${outcome.vehicle.displayName} resumed"
                    )
                }
                is ResumeDriveOutcome.StartResumedSession -> {
                    LiveAutomationBus.appendTrace("Resuming hotspot for ${outcome.vehicle.displayName}")
                    pendingOn = prepareAllowedSessionLocked(
                        profile = outcome.vehicle,
                        evaluation = GuardrailEvaluation.Allowed(chargingOverrideApplied = false),
                        battery = battery,
                        deviceName = outcome.vehicle.displayName
                    )
                }
            }
        }
        pendingOn?.let { executePendingHotspotOnRequest(it) }
    }

    private fun applyBlockedState(
        profile: VehicleProfile,
        evaluation: GuardrailEvaluation.Blocked,
        battery: BatteryTelemetry,
        silentIfDuplicate: Boolean
    ) {
        LiveAutomationBus.update {
            it.copy(
                phase = AutomationPhase.GUARDRAIL_BLOCKED,
                connectedVehicleMac = profile.macAddress,
                connectedVehicleName = profile.displayName,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel,
                guardrailStatusNote = evaluation.reason,
                chargingOverrideActive = false,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                autoOffCancelledForSession = false,
                lastOutcomeSummary = evaluation.reason
            )
        }
        if (!silentIfDuplicate) {
            LiveAutomationBus.appendTrace("Paused for ${profile.displayName}: ${evaluation.reason}")
            updateOngoingNotification(
                channelId = CHANNEL_MONITOR,
                title = "${profile.displayName} Connected (Paused)",
                body = evaluation.reason,
                includeOverrideGuardrail = true
            )
            if (evaluation.code == GuardrailBlockCode.LOW_BATTERY ||
                evaluation.code == GuardrailBlockCode.REQUIRE_CHARGING
            ) {
                postQuietAlertNotification(
                    title = "Hotspot Paused for ${profile.displayName}",
                    body = "${evaluation.reason}. Plug in to auto-enable, or tap Turn On Anyway.",
                    includeTetherAction = true,
                    includeOverrideAction = true
                )
            }
            AutoSpotTileService.requestRefresh(this)
        }
    }

    private fun prepareAllowedSessionLocked(
        profile: VehicleProfile,
        evaluation: GuardrailEvaluation.Allowed,
        battery: BatteryTelemetry,
        deviceName: String?,
        overrideStatusNote: String? = null
    ): PendingHotspotOnRequest {
        val overrideNote = overrideStatusNote ?: if (evaluation.chargingOverrideApplied) {
            "Charging override active (${battery.sourceLabel})"
        } else {
            null
        }

        clearActionAlertNotification()
        LiveAutomationBus.update {
            it.copy(
                phase = AutomationPhase.TOGGLING_ON,
                connectedVehicleMac = profile.macAddress,
                connectedVehicleName = profile.displayName,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel,
                guardrailStatusNote = overrideNote,
                chargingOverrideActive = evaluation.chargingOverrideApplied,
                activeSessionStartMs = engine.sessionStartEpochMs,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
                sessionMobileRxBytesDelta = 0L,
                sessionMobileTxBytesDelta = 0L,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                autoOffCancelledForSession = false
            )
        }
        updateOngoingNotification(
            channelId = CHANNEL_MONITOR,
            title = "Connecting ${profile.displayName}…",
            body = "Starting phone Wi-Fi Hotspot"
        )
        startTelemetryTicker()

        return PendingHotspotOnRequest(
            profile = profile,
            expectedGeneration = engine.sessionGeneration,
            overrideNote = overrideNote,
            batteryPercent = battery.percent,
            reason = "${deviceName ?: profile.displayName} connected"
        )
    }

    private suspend fun executePendingHotspotOnRequest(req: PendingHotspotOnRequest) {
        val result = HotspotAccessibilityService.requestHotspotToggle(
            desiredOn = true,
            reason = req.reason
        )
        val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
        if (ifaceActive) {
            HotspotAccessibilityService.hasObservedSoftApInterface = true
        }
        val latestBattery = PixelSystemProbes.readBatteryTelemetry(this)

        stateMutex.withLock {
            if (engine.sessionGeneration != req.expectedGeneration) return@withLock
            val outcome = engine.applyHotspotToggleOnResult(
                targetMac = req.profile.macAddress,
                result = result,
                hotspotInterfaceActive = ifaceActive,
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes()
            )
            applyToggleOutcomeToUiLocked(req.profile, req.overrideNote, latestBattery.percent, outcome)
        }

        if (result is ToggleResult.Toggled && result.nowOn || result is ToggleResult.AlreadyInDesiredState && result.isOn) {
            runCatching { repository.preferences.setQsSelfTestVerified(true) }
        }
    }

    private fun applyToggleOutcomeToUiLocked(
        profile: VehicleProfile,
        overrideNote: String?,
        batteryPercent: Int,
        outcome: ToggleOnOutcome
    ) {
        when (outcome) {
            is ToggleOnOutcome.StaleSession -> Unit
            is ToggleOnOutcome.Active -> {
                clearActionAlertNotification()
                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.ACTIVE,
                        isHotspotActive = true,
                        qsTileVerified = true,
                        lastOutcomeSummary = "Hotspot enabled for ${profile.displayName}"
                    )
                }
                updateOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "Connected to ${profile.displayName}",
                    body = overrideNote ?: "Hotspot active • ${formatBatteryLabel(batteryPercent)}",
                    includePauseDrive = true
                )
            }
            is ToggleOnOutcome.WaitingForUnlock -> {
                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.WAITING_FOR_UNLOCK,
                        lastOutcomeSummary = outcome.reason
                    )
                }
                updateOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "${profile.displayName} Connected",
                    body = "Unlock phone to start hotspot automatically"
                )
                postQuietAlertNotification(
                    title = "${profile.displayName} Connected",
                    body = "Unlock your phone — hotspot will start automatically.",
                    includeTetherAction = true
                )
            }
            is ToggleOnOutcome.FallbackRequired -> {
                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.FALLBACK_REQUIRED,
                        isHotspotActive = PixelSystemProbes.isHotspotInterfaceActive(),
                        lastOutcomeSummary = outcome.reason
                    )
                }
                updateOngoingNotification(
                    channelId = CHANNEL_MONITOR,
                    title = "${profile.displayName} Connected",
                    body = "Tap Hotspot Settings to turn on"
                )
                postQuietAlertNotification(
                    title = "${profile.displayName} Ready for Hotspot",
                    body = outcome.reason,
                    includeTetherAction = true
                )
            }
        }
        AutoSpotTileService.requestRefresh(this)
    }

    private suspend fun onBluetoothDeviceDisconnected(
        mac: String,
        profileType: Int = BluetoothEventClassifier.PROFILE_NONE
    ) {
        var pendingOff: PendingHotspotOffRequest? = null

        stateMutex.withLock {
            val activeNorm = BluetoothEventClassifier.normalizeMac(engine.activeVehicle?.macAddress)
            if (activeNorm != null) {
                findVehicleByMacCaseInsensitive(activeNorm)?.let { refreshed ->
                    if (engine.activeVehicle?.gracePeriodSeconds != refreshed.gracePeriodSeconds) {
                        engine.updateActiveVehicleProfile(refreshed)
                    }
                }
            }

            val settings = repository.preferences.getSettingsOnce()
            val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
            val stillAudioOnProxy = if (profileType == BluetoothEventClassifier.PROFILE_ACL) {
                isAudioProfileConnectedOnProxy(mac)
            } else {
                false
            }

            val outcome = engine.onBluetoothProfileDisconnected(
                mac = mac,
                profileType = profileType,
                settings = settings,
                stillHasAudioProfileActiveFromProxy = stillAudioOnProxy,
                nowEpochMs = System.currentTimeMillis(),
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes(),
                chargingSource = battery.sourceLabel
            )

            when (outcome) {
                is DisconnectOutcome.Ignore, is DisconnectOutcome.IgnoreOtherProfileStillActive -> Unit
                is DisconnectOutcome.ClearedBlockedVehicle -> {
                    clearActionAlertNotification()
                    resetBusToIdle()
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is DisconnectOutcome.ClearedPausedDrive -> {
                    clearActionAlertNotification()
                    LiveAutomationBus.appendTrace("Car disconnected — ready for next drive")
                    resetBusToIdle(summary = "Drive ended — ready for next trip")
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is DisconnectOutcome.CancelledPendingUnlockAndEnded -> {
                    telemetryJob?.cancel()
                    telemetryJob = null
                    clearActionAlertNotification()
                    outcome.ended?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                    }
                    LiveAutomationBus.appendTrace("Car disconnected before unlock — cancelled pending hotspot")
                    resetBusToIdle(summary = "Cancelled pending hotspot on disconnect")
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is DisconnectOutcome.FinishImmediately -> {
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    outcome.ended?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                        if (outcome.triggerHotspotOff && !ended.wasWaitingForUnlockOn) {
                            pendingOff = preparePostSessionHotspotOffLocked(
                                ended.session.vehicleName,
                                SessionEndReason.AUTO_OFF_GRACE
                            )
                        } else {
                            resetBusToIdle(summary = "Drive ended for ${ended.session.vehicleName}")
                        }
                    } ?: resetBusToIdle()
                    if (pendingOff == null) {
                        updateIdleOngoingNotification()
                        AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                    }
                }
                is DisconnectOutcome.StartGraceCountdown -> {
                    startGraceCountdownLocked(outcome.vehicle, outcome.graceSeconds)
                }
            }
        }

        pendingOff?.let { executePostSessionHotspotOff(it) }
    }

    private fun startGraceCountdownLocked(vehicle: VehicleProfile, graceSeconds: Int) {
        graceJob?.cancel()
        val targetMac = vehicle.macAddress
        graceJob = serviceScope.launch {
            LiveAutomationBus.appendTrace(
                "${vehicle.displayName} disconnected — ${graceSeconds}s grace timer"
            )
            for (remaining in graceSeconds downTo 1) {
                if (!isActive) return@launch
                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.GRACE_COUNTDOWN,
                        graceRemainingSeconds = remaining,
                        graceTotalSeconds = graceSeconds
                    )
                }
                if (remaining == graceSeconds || remaining <= 5 || remaining % 5 == 0) {
                    updateOngoingNotification(
                        channelId = CHANNEL_MONITOR,
                        title = "${vehicle.displayName} Disconnected",
                        body = "Turning Hotspot off in ${remaining}s…",
                        includeCancelGrace = true
                    )
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                delay(1000L)
            }

            var pendingOff: PendingHotspotOffRequest? = null
            stateMutex.withLock {
                if (!isActive) return@withLock
                val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
                val ended = engine.onGraceCountdownExpired(
                    targetMac = targetMac,
                    nowEpochMs = System.currentTimeMillis(),
                    elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                    batteryPercent = battery.percent,
                    isCharging = battery.isCharging,
                    mobileTxBytes = TrafficStats.getMobileTxBytes(),
                    mobileRxBytes = TrafficStats.getMobileRxBytes(),
                    chargingSource = battery.sourceLabel
                ) ?: return@withLock

                telemetryJob?.cancel()
                telemetryJob = null
                if (ended.shouldPersist) {
                    persistSessionSafely(ended.session)
                }
                if (!ended.wasWaitingForUnlockOn) {
                    pendingOff = preparePostSessionHotspotOffLocked(
                        ended.session.vehicleName,
                        SessionEndReason.AUTO_OFF_GRACE
                    )
                } else {
                    resetBusToIdle(summary = "Drive ended for ${ended.session.vehicleName}")
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
            }
            pendingOff?.let { executePostSessionHotspotOff(it) }
        }
    }

    private fun cancelGraceCountdownLocked(reason: String) {
        graceJob?.cancel()
        graceJob = null
        val outcome = engine.onCancelGraceByUser()
        if (outcome !is CancelGraceOutcome.Cancelled) return

        LiveAutomationBus.appendTrace(reason)
        LiveAutomationBus.update {
            it.copy(
                phase = outcome.restoredPhase,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                autoOffCancelledForSession = true,
                lastOutcomeSummary = reason
            )
        }
        updateOngoingNotification(
            channelId = CHANNEL_MONITOR,
            title = "Connected to ${outcome.vehicle.displayName}",
            body = reason,
            includeCancelGrace = false,
            includeEndSession = true
        )
        AutoSpotTileService.requestRefresh(this)
    }

    private suspend fun finishActiveSessionLocked(reason: SessionEndReason): EndedSessionInfo? {
        graceJob?.cancel()
        graceJob = null
        telemetryJob?.cancel()
        telemetryJob = null
        clearActionAlertNotification()

        val battery = PixelSystemProbes.readBatteryTelemetry(this)
        val ended = engine.snapshotAndClearActiveSession(
            reason = reason,
            nowEpochMs = System.currentTimeMillis(),
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            batteryPercent = battery.percent,
            isCharging = battery.isCharging,
            mobileTxBytes = TrafficStats.getMobileTxBytes(),
            mobileRxBytes = TrafficStats.getMobileRxBytes(),
            chargingSource = battery.sourceLabel
        )

        if (ended != null) {
            if (ended.shouldPersist) {
                persistSessionSafely(ended.session)
            }
            resetBusToIdle(summary = "Drive ended for ${ended.session.vehicleName}")
        } else {
            resetBusToIdle()
        }

        updateIdleOngoingNotification()
        AutoSpotTileService.requestRefresh(this)
        return ended
    }

    private fun preparePostSessionHotspotOffLocked(
        vehicleName: String,
        reason: SessionEndReason
    ): PendingHotspotOffRequest {
        LiveAutomationBus.update {
            it.copy(
                phase = AutomationPhase.TOGGLING_OFF,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0
            )
        }
        AutoSpotTileService.requestRefresh(this)
        return PendingHotspotOffRequest(vehicleName = vehicleName, reason = reason)
    }

    private suspend fun executePostSessionHotspotOff(req: PendingHotspotOffRequest) {
        val result = HotspotAccessibilityService.requestHotspotToggle(
            desiredOn = false,
            reason = "${req.vehicleName} ${req.reason.label}"
        )
        stateMutex.withLock {
            applyPostSessionHotspotOffResultLocked(req, result, resetIdleUi = true)
        }
    }

    private fun applyPostSessionHotspotOffResultLocked(
        req: PendingHotspotOffRequest,
        result: ToggleResult,
        resetIdleUi: Boolean
    ) {
        when (result) {
            is ToggleResult.WaitingForUnlock -> {
                engine.queueUnlockAutoOff(SystemClock.elapsedRealtime())
                postQuietAlertNotification(
                    title = "Hotspot Auto-Off Queued",
                    body = "${req.vehicleName} disconnected. Hotspot will turn off next time you unlock.",
                    includeTetherAction = true
                )
            }
            is ToggleResult.FallbackRequired -> {
                if (PixelSystemProbes.isHotspotInterfaceActive()) {
                    postQuietAlertNotification(
                        title = "Turn Off Hotspot",
                        body = "${req.vehicleName} disconnected. Tap Hotspot Settings to turn off.",
                        includeTetherAction = true
                    )
                }
            }
            is ToggleResult.Toggled -> {
                if (result.nowOn && PixelSystemProbes.isHotspotInterfaceActive()) {
                    postQuietAlertNotification(
                        title = "Turn Off Hotspot",
                        body = "${req.vehicleName} disconnected. Tap Hotspot Settings to turn off.",
                        includeTetherAction = true
                    )
                } else {
                    clearActionAlertNotification()
                }
            }
            is ToggleResult.AlreadyInDesiredState -> {
                clearActionAlertNotification()
            }
        }
        if (resetIdleUi &&
            engine.activeVehicle == null &&
            engine.pendingBlockedVehicleMac == null &&
            engine.pausedForDriveMac == null
        ) {
            resetBusToIdle(summary = "Drive ended for ${req.vehicleName}")
            updateIdleOngoingNotification()
            AutoSpotTileService.requestRefresh(this)
        }
    }

    private fun startTelemetryTicker() {
        telemetryJob?.cancel()
        telemetryJob = serviceScope.launch {
            while (isActive) {
                val tx = TrafficStats.getMobileTxBytes()
                val rx = TrafficStats.getMobileRxBytes()
                val hotspotActive = PixelSystemProbes.isHotspotInterfaceActive()
                if (hotspotActive) {
                    HotspotAccessibilityService.hasObservedSoftApInterface = true
                }
                val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
                val nowElapsed = SystemClock.elapsedRealtime()

                var keepGoing = true
                stateMutex.withLock {
                    val active = engine.activeVehicle
                    if (active == null || engine.sessionStartEpochMs <= 0L) {
                        keepGoing = false
                        return@withLock
                    }
                    val obsChange = engine.onHotspotInterfaceObserved(
                        interfaceActive = hotspotActive,
                        elapsedRealtimeMs = nowElapsed,
                        mobileTxBytes = tx,
                        mobileRxBytes = rx
                    )
                    val bytesDelta = engine.trafficTracker.sample(tx, rx)
                    val rxDelta = engine.trafficTracker.accumulatedRxBytes
                    val txDelta = engine.trafficTracker.accumulatedTxBytes
                    val displayDuration = if (engine.sessionHotspotAutoToggled || engine.isHotspotManuallyOffInSession) {
                        engine.currentHotspotActiveSeconds(nowElapsed)
                    } else {
                        ((nowElapsed - engine.sessionStartElapsedMs) / 1000L).coerceAtLeast(0L)
                    }

                    when (obsChange) {
                        HotspotObservationChange.PAUSED_MANUALLY_OFF -> {
                            LiveAutomationBus.appendTrace(
                                "Hotspot turned off manually — paused tracking for this drive"
                            )
                            LiveAutomationBus.update { current ->
                                current.copy(
                                    phase = AutomationPhase.PAUSED_FOR_DRIVE,
                                    isHotspotActive = false,
                                    hotspotObservedByTile = false,
                                    sessionDurationSeconds = displayDuration,
                                    sessionMobileBytesDelta = bytesDelta,
                                    sessionMobileRxBytesDelta = rxDelta,
                                    sessionMobileTxBytesDelta = txDelta,
                                    batteryPercent = battery.percent,
                                    isCharging = battery.isCharging,
                                    chargingSource = battery.sourceLabel,
                                    lastOutcomeSummary = "Hotspot paused for this drive — resets next trip"
                                )
                            }
                            updateOngoingNotification(
                                channelId = CHANNEL_MONITOR,
                                title = "${active.displayName} • Hotspot Paused",
                                body = "Paused for this drive — tap Resume to turn back on",
                                includeResumeDrive = true
                            )
                            AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                        }
                        HotspotObservationChange.RESUMED_MANUALLY_ON -> {
                            LiveAutomationBus.appendTrace(
                                "Hotspot turned back on — resumed tracking for this drive"
                            )
                            LiveAutomationBus.update { current ->
                                current.copy(
                                    phase = AutomationPhase.ACTIVE,
                                    isHotspotActive = true,
                                    hotspotObservedByTile = true,
                                    sessionDurationSeconds = displayDuration,
                                    sessionMobileBytesDelta = bytesDelta,
                                    sessionMobileRxBytesDelta = rxDelta,
                                    sessionMobileTxBytesDelta = txDelta,
                                    batteryPercent = battery.percent,
                                    isCharging = battery.isCharging,
                                    chargingSource = battery.sourceLabel,
                                    lastOutcomeSummary = "Hotspot resumed for ${active.displayName}"
                                )
                            }
                            updateOngoingNotification(
                                channelId = CHANNEL_MONITOR,
                                title = "Connected to ${active.displayName}",
                                body = "Hotspot active • ${formatBatteryLabel(battery.percent)}",
                                includePauseDrive = true
                            )
                            AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                        }
                        HotspotObservationChange.UNCHANGED -> {
                            LiveAutomationBus.update { current ->
                                current.copy(
                                    sessionDurationSeconds = displayDuration,
                                    sessionMobileBytesDelta = bytesDelta,
                                    sessionMobileRxBytesDelta = rxDelta,
                                    sessionMobileTxBytesDelta = txDelta,
                                    isHotspotActive = if (engine.isHotspotManuallyOffInSession) {
                                        false
                                    } else {
                                        hotspotActive || current.hotspotObservedByTile == true
                                    },
                                    batteryPercent = battery.percent,
                                    isCharging = battery.isCharging,
                                    chargingSource = battery.sourceLabel
                                )
                            }
                        }
                    }
                }
                if (!keepGoing) break
                delay(1000L)
            }
        }
    }

    private suspend fun handleDeviceUnlocked() {
        if (engine.pendingToggleAfterUnlock == null) return
        delay(450L)

        var pendingEnable: PendingHotspotOnRequest? = null
        var shouldDisableHotspot = false

        stateMutex.withLock {
            val activeNorm = BluetoothEventClassifier.normalizeMac(engine.activeVehicle?.macAddress)
            val freshVehicle = activeNorm?.let { findVehicleByMacCaseInsensitive(it) }
            val settings = repository.preferences.getSettingsOnce()
            val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
            if (ifaceActive) {
                HotspotAccessibilityService.hasObservedSoftApInterface = true
            }

            val outcome = engine.onDeviceUnlocked(
                freshVehicle = freshVehicle,
                settings = settings,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                currentHourOfDay = hour,
                nowEpochMs = System.currentTimeMillis(),
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes(),
                chargingSource = battery.sourceLabel,
                hotspotInterfaceActive = ifaceActive,
                hasObservedSoftApInterface = HotspotAccessibilityService.hasObservedSoftApInterface
            )

            when (outcome) {
                is UnlockOutcome.NothingPending, is UnlockOutcome.CancelledReconnected -> Unit
                is UnlockOutcome.CancelledDisconnected -> {
                    clearActionAlertNotification()
                    LiveAutomationBus.appendTrace("Skipped unlock hotspot — car already disconnected")
                    resetBusToIdle()
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is UnlockOutcome.CancelledDisabled -> {
                    telemetryJob?.cancel()
                    telemetryJob = null
                    clearActionAlertNotification()
                    outcome.ended?.let { ended ->
                        if (ended.shouldPersist) {
                            persistSessionSafely(ended.session)
                        }
                    }
                    LiveAutomationBus.appendTrace("Cancelled unlock hotspot (auto-start paused)")
                    resetBusToIdle()
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is UnlockOutcome.BlockedByGuardrail -> {
                    telemetryJob?.cancel()
                    telemetryJob = null
                    LiveAutomationBus.appendTrace(
                        "Paused at unlock for ${outcome.vehicle.displayName}: ${outcome.evaluation.reason}"
                    )
                    applyBlockedState(outcome.vehicle, outcome.evaluation, battery, silentIfDuplicate = false)
                }
                is UnlockOutcome.ProceedEnableHotspot -> {
                    val overrideNote = if (outcome.evaluation.chargingOverrideApplied) {
                        "Charging override active (${battery.sourceLabel})"
                    } else if (engine.manualGuardrailOverrideForSession) {
                        "Manual override active for this drive"
                    } else {
                        null
                    }
                    LiveAutomationBus.appendTrace("Phone unlocked — starting hotspot for ${outcome.vehicle.displayName}")
                    LiveAutomationBus.update {
                        it.copy(
                            phase = AutomationPhase.TOGGLING_ON,
                            guardrailStatusNote = overrideNote,
                            chargingOverrideActive = outcome.evaluation.chargingOverrideApplied
                        )
                    }
                    pendingEnable = PendingHotspotOnRequest(
                        profile = outcome.vehicle,
                        expectedGeneration = engine.sessionGeneration,
                        overrideNote = overrideNote,
                        batteryPercent = battery.percent,
                        reason = "Unlocked while connected to ${outcome.vehicle.displayName}"
                    )
                }
                is UnlockOutcome.AlreadyOffNoAction -> {
                    clearActionAlertNotification()
                    LiveAutomationBus.appendTrace("Hotspot already off at unlock — no action needed")
                    LiveAutomationBus.update { it.copy(isHotspotActive = false) }
                    updateIdleOngoingNotification()
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is UnlockOutcome.ProceedDisableHotspot -> {
                    LiveAutomationBus.appendTrace("Phone unlocked — turning off hotspot from completed drive")
                    shouldDisableHotspot = true
                }
            }
        }

        pendingEnable?.let { req ->
            val result = HotspotAccessibilityService.requestHotspotToggle(
                desiredOn = true,
                reason = req.reason
            )
            val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
            if (ifaceActive) HotspotAccessibilityService.hasObservedSoftApInterface = true
            val latestBattery = PixelSystemProbes.readBatteryTelemetry(this)

            stateMutex.withLock {
                if (engine.sessionGeneration != req.expectedGeneration) return@withLock
                val toggleOutcome = engine.onPostUnlockToggleResult(
                    targetMac = req.profile.macAddress,
                    result = result,
                    hotspotInterfaceActive = ifaceActive,
                    elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                    mobileTxBytes = TrafficStats.getMobileTxBytes(),
                    mobileRxBytes = TrafficStats.getMobileRxBytes()
                )
                applyToggleOutcomeToUiLocked(req.profile, req.overrideNote, latestBattery.percent, toggleOutcome)
            }
            if ((result is ToggleResult.Toggled && result.nowOn) ||
                (result is ToggleResult.AlreadyInDesiredState && result.isOn)
            ) {
                runCatching { repository.preferences.setQsSelfTestVerified(true) }
            }
        }

        if (shouldDisableHotspot) {
            val result = HotspotAccessibilityService.requestHotspotToggle(
                desiredOn = false,
                reason = "Unlocked after car disconnect"
            )
            stateMutex.withLock {
                engine.onPostDisconnectUnlockOffResult(result, SystemClock.elapsedRealtime())
                if (result !is ToggleResult.WaitingForUnlock) {
                    clearActionAlertNotification()
                    val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
                    LiveAutomationBus.update {
                        it.copy(
                            isHotspotActive = ifaceActive,
                            hotspotObservedByTile = if (ifaceActive) it.hotspotObservedByTile else false
                        )
                    }
                    if (engine.activeVehicle == null && engine.pausedForDriveMac == null) {
                        updateIdleOngoingNotification()
                    }
                }
                AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
            }
        }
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

        serviceScope.launch {
            var blockedMacToReevaluate: String? = null
            var pendingOff: PendingHotspotOffRequest? = null

            stateMutex.withLock {
                val settings = repository.preferences.getSettingsOnce()
                val outcome = engine.onBatteryUpdate(
                    settings = settings,
                    batteryPercent = battery.percent,
                    isCharging = battery.isCharging,
                    nowEpochMs = System.currentTimeMillis(),
                    elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                    mobileTxBytes = TrafficStats.getMobileTxBytes(),
                    mobileRxBytes = TrafficStats.getMobileRxBytes(),
                    chargingSource = battery.sourceLabel
                )
                when (outcome) {
                    is BatteryUpdateOutcome.TelemetryOnly -> Unit
                    is BatteryUpdateOutcome.ReevaluateBlockedVehicle -> {
                        blockedMacToReevaluate = outcome.mac
                    }
                    is BatteryUpdateOutcome.MidDriveLowBatteryShutoff -> {
                        graceJob?.cancel()
                        graceJob = null
                        telemetryJob?.cancel()
                        telemetryJob = null
                        LiveAutomationBus.appendTrace(
                            "Battery protection paused hotspot (${battery.percent}% < ${outcome.floorPercent}%)"
                        )
                        outcome.endedSession?.let { ended ->
                            if (ended.shouldPersist) {
                                persistSessionSafely(ended.session)
                            }
                            if (!ended.wasWaitingForUnlockOn) {
                                pendingOff = PendingHotspotOffRequest(
                                    outcome.vehicle.displayName,
                                    SessionEndReason.BATTERY_GUARDRAIL
                                )
                            }
                        }
                        if (outcome.waitForChargerToResume) {
                            val note = "Battery at ${battery.percent}% (below ${outcome.floorPercent}% floor) — plug in to resume"
                            LiveAutomationBus.update {
                                it.copy(
                                    phase = AutomationPhase.GUARDRAIL_BLOCKED,
                                    connectedVehicleMac = outcome.vehicle.macAddress,
                                    connectedVehicleName = outcome.vehicle.displayName,
                                    isHotspotActive = PixelSystemProbes.isHotspotInterfaceActive(),
                                    activeSessionStartMs = null,
                                    sessionDurationSeconds = 0L,
                                    sessionMobileBytesDelta = 0L,
                                    sessionMobileRxBytesDelta = 0L,
                                    sessionMobileTxBytesDelta = 0L,
                                    graceRemainingSeconds = null,
                                    graceTotalSeconds = 0,
                                    guardrailStatusNote = note,
                                    chargingOverrideActive = false,
                                    autoOffCancelledForSession = false,
                                    lastOutcomeSummary = note
                                )
                            }
                            updateOngoingNotification(
                                channelId = CHANNEL_MONITOR,
                                title = "${outcome.vehicle.displayName} • Paused (Low Battery)",
                                body = "Plug into car power or tap Turn On Anyway",
                                includeOverrideGuardrail = true
                            )
                        } else {
                            resetBusToIdle(summary = "Paused ${outcome.vehicle.displayName} (low battery)")
                            updateIdleOngoingNotification()
                        }
                        postQuietAlertNotification(
                            title = "Hotspot Paused to Save Battery",
                            body = "Phone reached ${battery.percent}% (floor ${outcome.floorPercent}%). Plug in to resume or tap Turn On Anyway.",
                            includeTetherAction = true,
                            includeOverrideAction = outcome.waitForChargerToResume
                        )
                        AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                    }
                }
            }

            pendingOff?.let { req ->
                val result = HotspotAccessibilityService.requestHotspotToggle(
                    desiredOn = false,
                    reason = "${req.vehicleName} ${req.reason.label}"
                )
                stateMutex.withLock {
                    if (engine.activeVehicle == null) {
                        engine.onPostDisconnectUnlockOffResult(result, SystemClock.elapsedRealtime())
                    }
                }
            }

            val mac = blockedMacToReevaluate ?: return@launch
            val profile = findVehicleByMacCaseInsensitive(mac) ?: return@launch
            onBluetoothDeviceConnected(mac, profile.displayName)
        }
    }

    private suspend fun persistSessionSafely(session: DriveSession) {
        try {
            withContext(NonCancellable) {
                repository.recordSession(session)
            }
        } catch (e: Exception) {
            LiveAutomationBus.appendTrace("Could not save drive log: ${e.message}", isError = true)
        }
    }

    private fun resetBusToIdle(summary: String? = null) {
        val hotspotStillOn = PixelSystemProbes.isHotspotInterfaceActive()
        LiveAutomationBus.update {
            it.copy(
                phase = if (it.isMonitoringEnabled) AutomationPhase.IDLE else AutomationPhase.PAUSED,
                connectedVehicleMac = null,
                connectedVehicleName = null,
                isHotspotActive = hotspotStillOn,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
                sessionMobileRxBytesDelta = 0L,
                sessionMobileTxBytesDelta = 0L,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                guardrailStatusNote = null,
                chargingOverrideActive = false,
                autoOffCancelledForSession = false,
                lastOutcomeSummary = summary ?: it.lastOutcomeSummary
            )
        }
    }

    private fun clearActionAlertNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.cancel(NOTIFICATION_ID_ALERT)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val idleChannel = NotificationChannel(
                CHANNEL_MONITOR_IDLE,
                getString(R.string.channel_idle_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = getString(R.string.channel_idle_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val monitorChannel = NotificationChannel(
                CHANNEL_MONITOR,
                getString(R.string.channel_monitor_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_monitor_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val alertChannel = NotificationChannel(
                CHANNEL_ALERTS,
                getString(R.string.channel_alerts_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_alerts_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(idleChannel)
            manager.createNotificationChannel(monitorChannel)
            manager.createNotificationChannel(alertChannel)
        }
    }

    private fun buildOngoingNotification(
        channelId: String,
        title: String,
        body: String,
        includeCancelGrace: Boolean = false,
        includeEndSession: Boolean = false,
        includeOverrideGuardrail: Boolean = false,
        includePauseDrive: Boolean = false,
        includeResumeDrive: Boolean = false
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

        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_qs_autospot)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)

        when {
            includeCancelGrace -> {
                val cancelGraceIntent = PendingIntent.getService(
                    this,
                    103,
                    Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_CANCEL_GRACE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_keep_hotspot_on), cancelGraceIntent)
                builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherPendingIntent)
            }
            includeEndSession -> {
                val endSessionIntent = PendingIntent.getService(
                    this,
                    104,
                    Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_MANUAL_END_SESSION),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_toggle_hotspot_off), endSessionIntent)
                builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherPendingIntent)
            }
            includePauseDrive -> {
                val pauseDriveIntent = PendingIntent.getService(
                    this,
                    106,
                    Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_PAUSE_DRIVE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_pause_drive_short), pauseDriveIntent)
                builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherPendingIntent)
            }
            includeResumeDrive -> {
                val resumeDriveIntent = PendingIntent.getService(
                    this,
                    107,
                    Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_RESUME_DRIVE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_resume_hotspot), resumeDriveIntent)
                builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherPendingIntent)
            }
            includeOverrideGuardrail -> {
                val overrideIntent = PendingIntent.getService(
                    this,
                    105,
                    Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_OVERRIDE_GUARDRAIL),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_turn_on_anyway), overrideIntent)
                builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherPendingIntent)
            }
            channelId == CHANNEL_MONITOR -> {
                builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherPendingIntent)
            }
        }

        return builder.build()
    }

    private fun updateIdleOngoingNotification() {
        updateOngoingNotification(
            channelId = CHANNEL_MONITOR_IDLE,
            title = "AutoSpot Ready",
            body = "Waiting for your car"
        )
    }

    private fun updateOngoingNotification(
        channelId: String,
        title: String,
        body: String,
        includeCancelGrace: Boolean = false,
        includeEndSession: Boolean = false,
        includeOverrideGuardrail: Boolean = false,
        includePauseDrive: Boolean = false,
        includeResumeDrive: Boolean = false
    ) {
        if (!PixelSystemProbes.hasNotificationPermission(this)) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            NOTIFICATION_ID_ONGOING,
            buildOngoingNotification(
                channelId = channelId,
                title = title,
                body = body,
                includeCancelGrace = includeCancelGrace,
                includeEndSession = includeEndSession,
                includeOverrideGuardrail = includeOverrideGuardrail,
                includePauseDrive = includePauseDrive,
                includeResumeDrive = includeResumeDrive
            )
        )
    }

    private fun postQuietAlertNotification(
        title: String,
        body: String,
        includeTetherAction: Boolean,
        includeOverrideAction: Boolean = false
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
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)

        if (includeOverrideAction) {
            val overrideIntent = PendingIntent.getService(
                this,
                202,
                Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_OVERRIDE_GUARDRAIL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_turn_on_anyway), overrideIntent)
        }

        if (includeTetherAction) {
            val tetherIntent = PendingIntent.getActivity(
                this,
                201,
                PixelSystemProbes.createHotspotSettingsIntent(),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_open_hotspot_settings), tetherIntent)
        }

        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID_ALERT, builder.build())
    }

    private fun stopSelfSafely() {
        LiveAutomationBus.update {
            it.copy(
                isMonitorRunning = false,
                isMonitoringEnabled = false,
                phase = AutomationPhase.PAUSED,
                connectedVehicleMac = null,
                connectedVehicleName = null,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
                sessionMobileRxBytesDelta = 0L,
                sessionMobileTxBytesDelta = 0L,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                guardrailStatusNote = null,
                chargingOverrideActive = false,
                autoOffCancelledForSession = false
            )
        }
        AutoSpotTileService.requestRefresh(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun formatBatteryLabel(percent: Int): String {
        return if (percent in 0..100) "Battery $percent%" else "Battery unavailable"
    }

    override fun onDestroy() {
        isServiceDestroyed = true
        graceJob?.cancel()
        graceJob = null
        telemetryJob?.cancel()
        telemetryJob = null
        aclProbeJob?.cancel()
        aclProbeJob = null

        if (isReceiverRegistered) {
            try {
                unregisterReceiver(systemReceiver)
            } catch (_: IllegalArgumentException) {
            } finally {
                isReceiverRegistered = false
            }
        }

        val battery = PixelSystemProbes.readBatteryTelemetry(this)
        val remaining = engine.snapshotAndClearActiveSession(
            reason = SessionEndReason.SERVICE_STOPPED,
            nowEpochMs = System.currentTimeMillis(),
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            batteryPercent = battery.percent,
            isCharging = battery.isCharging,
            mobileTxBytes = TrafficStats.getMobileTxBytes(),
            mobileRxBytes = TrafficStats.getMobileRxBytes(),
            chargingSource = battery.sourceLabel
        )
        engine.clearBlockedState()
        engine.clearPausedDriveState()
        if (remaining != null && remaining.shouldPersist && ::repository.isInitialized) {
            val appScope = (application as AutoSpotApplication).applicationScope
            appScope.launch {
                runCatching { repository.recordSession(remaining.session) }
            }
        }

        val adapter = PixelSystemProbes.getBluetoothAdapter(this)
        headsetProxy?.let {
            runCatching { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
            headsetProxy = null
        }
        a2dpProxy?.let {
            runCatching { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
            a2dpProxy = null
        }

        LiveAutomationBus.update {
            it.copy(
                isMonitorRunning = false,
                phase = if (it.isMonitoringEnabled) AutomationPhase.IDLE else AutomationPhase.PAUSED,
                connectedVehicleMac = null,
                connectedVehicleName = null,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
                sessionMobileRxBytesDelta = 0L,
                sessionMobileTxBytesDelta = 0L,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                guardrailStatusNote = null,
                chargingOverrideActive = false,
                autoOffCancelledForSession = false
            )
        }
        AutoSpotTileService.requestRefresh(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_MONITOR_IDLE = "autospot_idle_channel"
        private const val CHANNEL_MONITOR = "autospot_monitor_channel"
        private const val CHANNEL_ALERTS = "autospot_alerts_channel"
        private const val NOTIFICATION_ID_ONGOING = 4001
        private const val NOTIFICATION_ID_ALERT = 4002

        const val ACTION_START = "com.example.action.START_MONITOR"
        const val ACTION_STOP = "com.example.action.STOP_MONITOR"
        const val ACTION_CANCEL_GRACE = "com.example.action.CANCEL_GRACE"
        const val ACTION_OVERRIDE_GUARDRAIL = "com.example.action.OVERRIDE_GUARDRAIL"
        const val ACTION_PAUSE_DRIVE = "com.example.action.PAUSE_DRIVE"
        const val ACTION_RESUME_DRIVE = "com.example.action.RESUME_DRIVE"
        const val ACTION_MANUAL_END_SESSION = "com.example.action.MANUAL_END_SESSION"
        const val ACTION_BT_EVENT_CONNECTED = "com.example.action.BT_CONNECTED"
        const val ACTION_BT_EVENT_DISCONNECTED = "com.example.action.BT_DISCONNECTED"
        const val ACTION_BT_ACL_PROBE = "com.example.action.BT_ACL_PROBE"

        const val EXTRA_DEVICE_MAC = "extra_device_mac"
        const val EXTRA_DEVICE_NAME = "extra_device_name"
        const val EXTRA_BT_PROFILE = "extra_bt_profile"

        fun start(context: Context) {
            startSafely(context)
        }

        fun startSafely(context: Context): Boolean {
            val appContext = context.applicationContext
            if (!PixelSystemProbes.hasBluetoothConnectPermission(appContext)) {
                LiveAutomationBus.appendTrace(
                    "Grant Nearby Bluetooth permission before starting car detection",
                    isError = true
                )
                return false
            }
            val intent = Intent(appContext, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_START)
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
                true
            } catch (e: Exception) {
                val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    "Background start deferred until car connects"
                } else {
                    "Unable to start car monitor: ${e.message}"
                }
                LiveAutomationBus.appendTrace(msg, isError = true)
                false
            }
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_STOP)
            try {
                appContext.startService(intent)
            } catch (_: Exception) {
                LiveAutomationBus.update {
                    it.copy(
                        isMonitorRunning = false,
                        isMonitoringEnabled = false,
                        phase = AutomationPhase.PAUSED,
                        graceRemainingSeconds = null,
                        graceTotalSeconds = 0
                    )
                }
                AutoSpotTileService.requestRefresh(appContext)
            }
        }

        fun cancelGrace(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_CANCEL_GRACE)
            try {
                appContext.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun pauseDrive(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_PAUSE_DRIVE)
            try {
                appContext.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun resumeDrive(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_RESUME_DRIVE)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        fun overrideGuardrail(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, VehicleMonitorForegroundService::class.java)
                .setAction(ACTION_OVERRIDE_GUARDRAIL)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
            } catch (_: Exception) {
            }
        }
    }
}
