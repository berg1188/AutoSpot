package com.example.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AutoSpotApplication
import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.VehicleCategory
import com.example.data.model.VehicleProfile
import com.example.data.repository.AutoSpotRepository
import com.example.data.repository.DailyDriveBucket
import com.example.data.repository.DriveHistoryAnalytics
import com.example.data.repository.HistorySummary
import com.example.service.AutomationPhase
import com.example.service.HotspotAccessibilityService
import com.example.service.LiveAutomationBus
import com.example.service.LiveAutomationState
import com.example.service.ToggleResult
import com.example.service.VehicleMonitorForegroundService
import com.example.system.BatteryTelemetry
import com.example.system.PairedBluetoothDeviceInfo
import com.example.system.PixelDiagnosticsSnapshot
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AutoSpotTab(val route: String) {
    HOME("home"),
    CARS("cars"),
    HISTORY("history")
}

data class AutoSpotUiState(
    val vehicles: List<VehicleProfile> = emptyList(),
    val sessions: List<DriveSession> = emptyList(),
    val settings: GuardrailSettings = GuardrailSettings(),
    val live: LiveAutomationState = LiveAutomationState(),
    val diagnostics: PixelDiagnosticsSnapshot? = null,
    val pairedDevices: List<PairedBluetoothDeviceInfo> = emptyList(),
    val isSelfTestRunning: Boolean = false,
    val historySummary: HistorySummary = HistorySummary(),
    val todayStats: DailyDriveBucket? = null
) {
    val enabledVehicleCount: Int
        get() = vehicles.count { it.isEnabled }

    val setupCompletedSteps: Int
        get() {
            val diag = diagnostics ?: return 0
            return listOf(
                diag.bluetoothPermissionGranted && diag.notificationPermissionGranted,
                vehicles.isNotEmpty(),
                diag.accessibilityServiceBound,
                diag.ignoringBatteryOptimizations
            ).count { it }
        }

    val setupTotalSteps: Int = 4

    val isFullyReady: Boolean
        get() = setupCompletedSteps == setupTotalSteps

    val hasTeslaVehicle: Boolean
        get() = vehicles.any {
            it.displayName.contains("tesla", ignoreCase = true) ||
                it.displayName.contains("model ", ignoreCase = true)
        }

    val hasHealthIssue: Boolean
        get() = diagnostics?.let {
            !it.bluetoothPermissionGranted ||
                !it.accessibilityServiceBound ||
                !it.ignoringBatteryOptimizations ||
                !it.bluetoothEnabled
        } ?: false
}

interface AutoSpotPlatformBridge {
    fun captureDiagnostics(context: Context): PixelDiagnosticsSnapshot
    fun readBatteryTelemetry(context: Context): BatteryTelemetry
    fun getPairedBluetoothDevices(context: Context): List<PairedBluetoothDeviceInfo>
    fun hasBluetoothConnectPermission(context: Context): Boolean
    fun startMonitorService(context: Context)
    fun stopMonitorService(context: Context)
    fun cancelGraceCountdown(context: Context)
    fun overrideGuardrail(context: Context)
    fun pauseDrive(context: Context)
    fun resumeDrive(context: Context)
    suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult
}

private object DefaultAutoSpotPlatformBridge : AutoSpotPlatformBridge {
    override fun captureDiagnostics(context: Context): PixelDiagnosticsSnapshot =
        PixelSystemProbes.captureDiagnostics(context)

    override fun readBatteryTelemetry(context: Context): BatteryTelemetry =
        PixelSystemProbes.readBatteryTelemetry(context)

    override fun getPairedBluetoothDevices(context: Context): List<PairedBluetoothDeviceInfo> =
        PixelSystemProbes.getPairedBluetoothDevices(context)

    override fun hasBluetoothConnectPermission(context: Context): Boolean =
        PixelSystemProbes.hasBluetoothConnectPermission(context)

    override fun startMonitorService(context: Context) =
        VehicleMonitorForegroundService.start(context)

    override fun stopMonitorService(context: Context) =
        VehicleMonitorForegroundService.stop(context)

    override fun cancelGraceCountdown(context: Context) =
        VehicleMonitorForegroundService.cancelGrace(context)

    override fun overrideGuardrail(context: Context) =
        VehicleMonitorForegroundService.overrideGuardrail(context)

    override fun pauseDrive(context: Context) =
        VehicleMonitorForegroundService.pauseDrive(context)

    override fun resumeDrive(context: Context) =
        VehicleMonitorForegroundService.resumeDrive(context)

    override suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult =
        HotspotAccessibilityService.requestHotspotToggle(desiredOn = desiredOn, reason = reason)
}

class AutoSpotViewModel(
    application: Application,
    private val repository: AutoSpotRepository,
    private val bridge: AutoSpotPlatformBridge,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AndroidViewModel(application) {

    constructor(application: Application, repository: AutoSpotRepository) : this(
        application = application,
        repository = repository,
        bridge = DefaultAutoSpotPlatformBridge
    )

    private val appContext get() = getApplication<Application>().applicationContext

    private val diagnosticsFlow = MutableStateFlow<PixelDiagnosticsSnapshot?>(null)
    private val pairedDevicesFlow = MutableStateFlow<List<PairedBluetoothDeviceInfo>>(emptyList())
    private val selfTestRunningFlow = MutableStateFlow(false)

    // Buffered Channel guarantees one-shot snackbar delivery across configuration changes without replay.
    private val _snackbarChannel = Channel<String>(capacity = Channel.BUFFERED)
    val snackbarMessages: Flow<String> = _snackbarChannel.receiveAsFlow()

    val uiState: StateFlow<AutoSpotUiState> = combine(
        combine(
            repository.vehiclesFlow.catch { emit(emptyList()) },
            repository.sessionsFlow.catch { emit(emptyList()) },
            repository.settingsFlow.catch { emit(GuardrailSettings()) }
        ) { vehicles, sessions, settings -> Triple(vehicles, sessions, settings) },
        combine(
            LiveAutomationBus.state,
            diagnosticsFlow,
            pairedDevicesFlow,
            selfTestRunningFlow
        ) { live, diagnostics, paired, testing -> Quad(live, diagnostics, paired, testing) }
    ) { (vehicles, sessions, settings), (live, diagnostics, paired, testing) ->
        AutoSpotUiState(
            vehicles = vehicles,
            sessions = sessions,
            settings = settings,
            live = live,
            diagnostics = diagnostics,
            pairedDevices = paired,
            isSelfTestRunning = testing,
            historySummary = AutoSpotRepository.computeHistorySummary(sessions),
            todayStats = DriveHistoryAnalytics.computeTodayStats(sessions)
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = AutoSpotUiState()
    )

    init {
        observeSettingsToBus()
        refreshSystemState()
    }

    private fun observeSettingsToBus() {
        viewModelScope.launch {
            repository.settingsFlow
                .catch { emit(GuardrailSettings()) }
                .collect { settings ->
                    LiveAutomationBus.update { current ->
                        val nextPhase = when {
                            !settings.monitoringEnabled && current.connectedVehicleMac == null -> AutomationPhase.PAUSED
                            settings.monitoringEnabled && current.phase == AutomationPhase.PAUSED -> AutomationPhase.IDLE
                            else -> current.phase
                        }
                        current.copy(
                            isMonitoringEnabled = settings.monitoringEnabled,
                            qsTileVerified = current.qsTileVerified || settings.qsSelfTestVerified,
                            phase = nextPhase
                        )
                    }
                }
        }
    }

    fun refreshSystemState() {
        launchSafe {
            refreshSystemStateInternal(preserveTileObservation = false)
        }
    }

    private suspend fun refreshSystemStateInternal(preserveTileObservation: Boolean) {
        val (diag, battery, paired) = withContext(ioDispatcher) {
            Triple(
                captureDiagnosticsSafely(),
                readBatterySafely(),
                readPairedDevicesSafely()
            )
        }
        if (diag != null) {
            diagnosticsFlow.value = diag
        }
        pairedDevicesFlow.value = paired

        LiveAutomationBus.update { current ->
            val ifaceActive = diag?.hotspotInterfaceActive ?: current.isHotspotActive
            val tileIndicatesActive = current.hotspotObservedByTile == true &&
                (preserveTileObservation ||
                    current.phase == AutomationPhase.ACTIVE ||
                    current.phase == AutomationPhase.TOGGLING_ON)
            val clearStaleTile = !ifaceActive &&
                !preserveTileObservation &&
                current.activeSessionStartMs == null
            current.copy(
                isAccessibilityBound = diag?.accessibilityServiceBound ?: current.isAccessibilityBound,
                isHotspotActive = ifaceActive || tileIndicatesActive,
                hotspotObservedByTile = if (clearStaleTile) null else current.hotspotObservedByTile,
                batteryPercent = battery?.percent ?: current.batteryPercent,
                isCharging = battery?.isCharging ?: current.isCharging,
                chargingSource = battery?.sourceLabel ?: current.chargingSource
            )
        }
        ensureMonitoringArmedIfDesired()
    }

    private fun captureDiagnosticsSafely(): PixelDiagnosticsSnapshot? =
        runCatching { bridge.captureDiagnostics(appContext) }.getOrNull()

    private fun readBatterySafely(): BatteryTelemetry? =
        runCatching { bridge.readBatteryTelemetry(appContext) }.getOrNull()

    private fun readPairedDevicesSafely(): List<PairedBluetoothDeviceInfo> =
        runCatching { bridge.getPairedBluetoothDevices(appContext) }.getOrDefault(emptyList())

    private fun emitMessage(message: String) {
        val trimmed = message.trim()
        if (trimmed.isNotEmpty()) {
            _snackbarChannel.trySend(trimmed)
        }
    }

    fun showMessage(message: String) {
        emitMessage(message)
    }

    private fun launchSafe(
        errorMessage: String? = null,
        block: suspend () -> Unit
    ) {
        viewModelScope.launch {
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                errorMessage?.let { emitMessage(it) }
            }
        }
    }

    private suspend fun ensureMonitoringArmedIfDesired() {
        if (LiveAutomationBus.state.value.isMonitorRunning) return
        val hasBt = withContext(ioDispatcher) {
            runCatching { bridge.hasBluetoothConnectPermission(appContext) }.getOrDefault(false)
        }
        if (!hasBt) return
        val settings = repository.preferences.getSettingsOnce()
        if (!settings.monitoringEnabled) return
        val hasEnabledVehicle = repository.getAllVehiclesOnce().any { it.isEnabled }
        if (hasEnabledVehicle) {
            runCatching { bridge.startMonitorService(appContext) }
        }
    }

    fun setMonitoringEnabled(enabled: Boolean) {
        launchSafe(errorMessage = "Unable to update auto-start setting") {
            if (enabled) {
                val diag = withContext(ioDispatcher) { captureDiagnosticsSafely() }
                if (diag != null) {
                    diagnosticsFlow.value = diag
                }
                val hasBtPermission = diag?.bluetoothPermissionGranted
                    ?: withContext(ioDispatcher) {
                        runCatching { bridge.hasBluetoothConnectPermission(appContext) }.getOrDefault(false)
                    }
                if (!hasBtPermission) {
                    emitMessage("Allow Bluetooth permission first to detect your car")
                    return@launchSafe
                }
                repository.preferences.setMonitoringEnabled(true)
                LiveAutomationBus.update { current ->
                    current.copy(
                        isMonitoringEnabled = true,
                        phase = if (current.phase == AutomationPhase.PAUSED) AutomationPhase.IDLE else current.phase
                    )
                }
                val started = runCatching { bridge.startMonitorService(appContext) }
                val failure = started.exceptionOrNull()
                when {
                    failure == null -> emitMessage("Auto-start enabled")
                    failure is SecurityException -> {
                        repository.preferences.setMonitoringEnabled(false)
                        LiveAutomationBus.update { it.copy(isMonitoringEnabled = false, phase = AutomationPhase.PAUSED) }
                        emitMessage("Bluetooth permission required to detect your car")
                    }
                    else -> emitMessage("Auto-start ready — hotspot will start when you get in your car")
                }
            } else {
                repository.preferences.setMonitoringEnabled(false)
                LiveAutomationBus.update {
                    it.copy(
                        isMonitoringEnabled = false,
                        phase = if (it.connectedVehicleMac == null) AutomationPhase.PAUSED else it.phase
                    )
                }
                runCatching { bridge.stopMonitorService(appContext) }
                emitMessage("Auto-start paused")
            }
        }
    }

    fun cancelActiveGraceCountdown() {
        launchSafe(errorMessage = "Could not cancel auto-off timer") {
            bridge.cancelGraceCountdown(appContext)
            emitMessage("Keeping hotspot on")
        }
    }

    fun overrideGuardrailNow() {
        launchSafe(errorMessage = "Could not turn on hotspot") {
            bridge.overrideGuardrail(appContext)
            emitMessage("Turning hotspot on for this drive")
        }
    }

    fun pauseHotspotForThisDrive() {
        launchSafe(errorMessage = "Could not pause hotspot for this drive") {
            bridge.pauseDrive(appContext)
            emitMessage("Hotspot paused for this drive")
        }
    }

    fun resumePausedDrive() {
        launchSafe(errorMessage = "Could not resume hotspot") {
            bridge.resumeDrive(appContext)
            emitMessage("Resuming hotspot for this drive")
        }
    }

    fun runHotspotToggleTest(desiredOn: Boolean) {
        if (selfTestRunningFlow.value) return
        viewModelScope.launch {
            selfTestRunningFlow.value = true
            try {
                val result = bridge.requestHotspotToggle(
                    desiredOn = desiredOn,
                    reason = "Manual Live Self-Test"
                )
                val verified = result is ToggleResult.Toggled || result is ToggleResult.AlreadyInDesiredState
                if (verified) {
                    repository.preferences.setQsSelfTestVerified(true)
                    LiveAutomationBus.update { it.copy(qsTileVerified = true) }
                }
                refreshSystemStateInternal(
                    preserveTileObservation = when (result) {
                        is ToggleResult.Toggled -> result.nowOn
                        is ToggleResult.AlreadyInDesiredState -> result.isOn
                        else -> false
                    }
                )
                selfTestRunningFlow.value = false
                when (result) {
                    is ToggleResult.Toggled -> {
                        val label = if (result.nowOn) "ON" else "OFF"
                        emitMessage("Success: Hotspot switched $label via Quick Settings")
                    }
                    is ToggleResult.AlreadyInDesiredState -> {
                        val label = if (result.isOn) "ON" else "OFF"
                        emitMessage("Verified: Hotspot is already $label")
                    }
                    is ToggleResult.WaitingForUnlock -> {
                        emitMessage(result.reason)
                    }
                    is ToggleResult.FallbackRequired -> {
                        emitMessage(result.reason)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                selfTestRunningFlow.value = false
                emitMessage("Hotspot toggle check failed: ${e.message ?: "unexpected error"}")
            } finally {
                selfTestRunningFlow.value = false
            }
        }
    }

    fun addVehicleFromPairedDevice(device: PairedBluetoothDeviceInfo) {
        val normalizedMac = AutoSpotRepository.normalizeMac(device.macAddress)
        if (normalizedMac.isBlank()) {
            emitMessage("Unable to add Bluetooth device without an address")
            return
        }
        val safeName = AutoSpotRepository.sanitizeDisplayName(device.name, fallback = "Car Bluetooth")
        launchSafe(errorMessage = "Could not save car") {
            val existing = repository.getVehicleByMac(normalizedMac)
            val message = if (existing != null) {
                if (!existing.isEnabled) {
                    repository.updateVehicle(existing.copy(isEnabled = true))
                }
                "${existing.displayName} is already saved"
            } else {
                repository.upsertVehicle(
                    VehicleProfile(
                        macAddress = normalizedMac,
                        displayName = safeName,
                        vehicleCategory = device.suggestedCategory.name,
                        isEnabled = true,
                        gracePeriodSeconds = 10
                    )
                )
                "Added $safeName to AutoSpot"
            }
            ensureMonitoringArmedIfDesired()
            emitMessage(message)
        }
    }

    fun addCustomVehicle(name: String, macAddress: String, category: VehicleCategory) {
        val trimmedName = name.trim()
        val normalizedMac = AutoSpotRepository.normalizeMac(macAddress)
        if (trimmedName.isBlank()) {
            emitMessage("Enter a car name")
            return
        }
        if (normalizedMac.isBlank() || !AutoSpotRepository.isValidMacAddress(normalizedMac)) {
            emitMessage("Enter a valid Bluetooth address (e.g., AA:BB:CC:DD:EE:FF)")
            return
        }
        val safeName = AutoSpotRepository.sanitizeDisplayName(trimmedName, fallback = "Car")
        launchSafe(errorMessage = "Could not save car") {
            val existing = repository.getVehicleByMac(normalizedMac)
            val message = if (existing != null) {
                repository.updateVehicle(
                    existing.copy(
                        displayName = safeName,
                        vehicleCategory = category.name,
                        isEnabled = true
                    )
                )
                "Updated $safeName"
            } else {
                repository.upsertVehicle(
                    VehicleProfile(
                        macAddress = normalizedMac,
                        displayName = safeName,
                        vehicleCategory = category.name,
                        isEnabled = true,
                        gracePeriodSeconds = 10
                    )
                )
                "Saved $safeName"
            }
            ensureMonitoringArmedIfDesired()
            emitMessage(message)
        }
    }

    fun updateVehicle(profile: VehicleProfile) {
        if (profile.displayName.trim().isBlank()) {
            emitMessage("Car name cannot be empty")
            return
        }
        val normalized = AutoSpotRepository.normalizeVehicleProfile(profile)
        if (normalized.macAddress.isBlank()) {
            emitMessage("Invalid Bluetooth address")
            return
        }
        launchSafe(errorMessage = "Could not update car settings") {
            repository.updateVehicle(normalized)
            if (normalized.isEnabled) {
                ensureMonitoringArmedIfDesired()
            }
            emitMessage("Saved settings for ${normalized.displayName}")
        }
    }

    fun toggleVehicleEnabled(profile: VehicleProfile, enabled: Boolean) {
        launchSafe(errorMessage = "Could not update car status") {
            val normalized = AutoSpotRepository.normalizeVehicleProfile(profile.copy(isEnabled = enabled))
            repository.updateVehicle(normalized)
            if (enabled) ensureMonitoringArmedIfDesired()
        }
    }

    fun removeVehicle(macAddress: String, displayName: String) {
        val normalizedMac = AutoSpotRepository.normalizeMac(macAddress)
        val safeName = displayName.trim().ifBlank { "car" }
        if (normalizedMac.isBlank()) return
        launchSafe(errorMessage = "Could not remove $safeName") {
            repository.deleteVehicle(normalizedMac)
            LiveAutomationBus.update { current ->
                if ((current.phase == AutomationPhase.GUARDRAIL_BLOCKED ||
                        current.phase == AutomationPhase.PAUSED_FOR_DRIVE) &&
                    current.connectedVehicleMac?.equals(normalizedMac, ignoreCase = true) == true
                ) {
                    current.copy(
                        phase = if (current.isMonitoringEnabled) AutomationPhase.IDLE else AutomationPhase.PAUSED,
                        connectedVehicleMac = null,
                        connectedVehicleName = null,
                        guardrailStatusNote = null
                    )
                } else {
                    current
                }
            }
            emitMessage("Removed $safeName")
        }
    }

    fun updateGlobalBatteryFloor(percent: Int) {
        val clamped = percent.coerceIn(
            GuardrailSettings.MIN_BATTERY_FLOOR,
            GuardrailSettings.MAX_BATTERY_FLOOR
        )
        launchSafe(errorMessage = "Could not update battery limit") {
            repository.preferences.setGlobalBatteryFloor(clamped)
        }
    }

    fun updateOverrideWhenCharging(override: Boolean) {
        launchSafe { repository.preferences.setOverrideWhenCharging(override) }
    }

    fun updateAutoDisableOnDisconnect(enabled: Boolean) {
        launchSafe { repository.preferences.setAutoDisableOnDisconnect(enabled) }
    }

    fun updatePauseMidDriveLowBattery(enabled: Boolean) {
        launchSafe { repository.preferences.setPauseMidDriveLowBattery(enabled) }
    }

    fun setCarWifiSavedConfirmed(confirmed: Boolean) {
        launchSafe { repository.preferences.setCarWifiSavedConfirmed(confirmed) }
    }

    fun setQsTilePositionedConfirmed(confirmed: Boolean) {
        launchSafe { repository.preferences.setQsTilePositionedConfirmed(confirmed) }
    }

    fun dismissSetupBanner() {
        launchSafe { repository.preferences.setSetupBannerDismissed(true) }
    }

    fun setSetupBannerDismissed(dismissed: Boolean) {
        launchSafe { repository.preferences.setSetupBannerDismissed(dismissed) }
    }

    fun updateUseDynamicColor(enabled: Boolean) {
        launchSafe { repository.preferences.setUseDynamicColor(enabled) }
    }

    fun updateMonthlyTrackerConfig(cycleStartDay: Int, budgetGb: Int) {
        launchSafe(errorMessage = "Could not update monthly tracker") {
            repository.preferences.setMonthlyTrackerConfig(cycleStartDay, budgetGb)
            emitMessage("Updated monthly tracker")
        }
    }

    fun deleteSession(sessionId: Long) {
        launchSafe(errorMessage = "Could not delete drive") {
            repository.deleteSession(sessionId)
            emitMessage("Drive deleted")
        }
    }

    fun clearAllSessions() {
        launchSafe(errorMessage = "Could not clear drive history") {
            repository.clearAllSessions()
            emitMessage("Cleared all drive history")
        }
    }

    fun clearTraceLog() {
        LiveAutomationBus.clearTrace()
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    class Factory(private val application: AutoSpotApplication) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(AutoSpotViewModel::class.java)) {
                return AutoSpotViewModel(application, application.repository) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
