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

enum class AutoSpotTab(val route: String) {
    DASHBOARD("dashboard"),
    VEHICLES("vehicles"),
    DIAGNOSTICS("diagnostics"),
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
    val historySummary: HistorySummary = HistorySummary()
) {
    val enabledVehicleCount: Int
        get() = vehicles.count { it.isEnabled }

    val setupCompletedSteps: Int
        get() {
            val diag = diagnostics ?: return 0
            return listOf(
                diag.bluetoothPermissionGranted && diag.notificationPermissionGranted,
                vehicles.isNotEmpty(),
                settings.carWifiSavedConfirmed && settings.qsTilePositionedConfirmed,
                diag.accessibilityServiceBound,
                diag.ignoringBatteryOptimizations
            ).count { it }
        }

    val setupTotalSteps: Int = 5

    val isFullyReady: Boolean
        get() = setupCompletedSteps == setupTotalSteps
}

interface AutoSpotPlatformBridge {
    fun captureDiagnostics(context: Context): PixelDiagnosticsSnapshot
    fun readBatteryTelemetry(context: Context): BatteryTelemetry
    fun getPairedBluetoothDevices(context: Context): List<PairedBluetoothDeviceInfo>
    fun hasBluetoothConnectPermission(context: Context): Boolean
    fun startMonitorService(context: Context)
    fun stopMonitorService(context: Context)
    fun cancelGraceCountdown(context: Context)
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

    override suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult =
        HotspotAccessibilityService.requestHotspotToggle(desiredOn = desiredOn, reason = reason)
}

class AutoSpotViewModel(
    application: Application,
    private val repository: AutoSpotRepository,
    private val bridge: AutoSpotPlatformBridge
) : AndroidViewModel(application) {

    constructor(application: Application, repository: AutoSpotRepository) : this(
        application = application,
        repository = repository,
        bridge = DefaultAutoSpotPlatformBridge
    )

    private val appContext get() = getApplication<Application>().applicationContext

    private val diagnosticsFlow = MutableStateFlow(captureDiagnosticsSafely())
    private val pairedDevicesFlow = MutableStateFlow(readPairedDevicesSafely())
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
            historySummary = AutoSpotRepository.computeHistorySummary(sessions)
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = AutoSpotUiState(
            diagnostics = diagnosticsFlow.value,
            pairedDevices = pairedDevicesFlow.value
        )
    )

    init {
        syncBusFromInitialSnapshot()
        ensureMonitoringArmedIfDesired()
    }

    fun refreshSystemState() {
        refreshSystemStateInternal(preserveTileObservation = false)
    }

    private fun refreshSystemStateInternal(preserveTileObservation: Boolean) {
        val diag = captureDiagnosticsSafely()
        val battery = readBatterySafely()
        if (diag != null) {
            diagnosticsFlow.value = diag
        }
        pairedDevicesFlow.value = readPairedDevicesSafely()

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

    private fun syncBusFromInitialSnapshot() {
        val diag = diagnosticsFlow.value
        val battery = readBatterySafely()
        LiveAutomationBus.update { current ->
            val ifaceActive = diag?.hotspotInterfaceActive ?: current.isHotspotActive
            val tileIndicatesActive = current.hotspotObservedByTile == true &&
                (current.phase == AutomationPhase.ACTIVE || current.phase == AutomationPhase.TOGGLING_ON)
            current.copy(
                isAccessibilityBound = diag?.accessibilityServiceBound ?: current.isAccessibilityBound,
                isHotspotActive = ifaceActive || tileIndicatesActive,
                batteryPercent = battery?.percent ?: current.batteryPercent,
                isCharging = battery?.isCharging ?: current.isCharging,
                chargingSource = battery?.sourceLabel ?: current.chargingSource
            )
        }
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

    private fun ensureMonitoringArmedIfDesired() {
        launchSafe {
            if (LiveAutomationBus.state.value.isMonitorRunning) return@launchSafe
            if (!bridge.hasBluetoothConnectPermission(appContext)) return@launchSafe
            val settings = repository.preferences.getSettingsOnce()
            if (!settings.monitoringEnabled) return@launchSafe
            val hasEnabledVehicle = repository.getAllVehiclesOnce().any { it.isEnabled }
            if (hasEnabledVehicle) {
                runCatching { bridge.startMonitorService(appContext) }
            }
        }
    }

    fun setMonitoringEnabled(enabled: Boolean) {
        launchSafe(errorMessage = "Unable to update auto-start state") {
            if (enabled) {
                val diag = captureDiagnosticsSafely()
                if (diag != null) {
                    diagnosticsFlow.value = diag
                }
                val hasBtPermission = diag?.bluetoothPermissionGranted
                    ?: runCatching { bridge.hasBluetoothConnectPermission(appContext) }.getOrDefault(false)
                if (!hasBtPermission) {
                    emitMessage("Grant Nearby Bluetooth permission first to monitor vehicles")
                    return@launchSafe
                }
                repository.preferences.setMonitoringEnabled(true)
                val started = runCatching { bridge.startMonitorService(appContext) }
                val failure = started.exceptionOrNull()
                when {
                    failure == null -> emitMessage("Auto-start enabled")
                    failure is SecurityException -> {
                        repository.preferences.setMonitoringEnabled(false)
                        emitMessage("Bluetooth permission required to start background monitor")
                    }
                    else -> emitMessage("Auto-start armed — background monitor will start when vehicle connects")
                }
            } else {
                repository.preferences.setMonitoringEnabled(false)
                runCatching { bridge.stopMonitorService(appContext) }
                emitMessage("Auto-start paused")
            }
        }
    }

    fun cancelActiveGraceCountdown() {
        launchSafe(errorMessage = "Could not cancel auto-off countdown") {
            bridge.cancelGraceCountdown(appContext)
            emitMessage("Auto-off countdown cancelled")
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
                refreshSystemStateInternal(
                    preserveTileObservation = when (result) {
                        is ToggleResult.Toggled -> result.nowOn
                        is ToggleResult.AlreadyInDesiredState -> result.isOn
                        else -> false
                    }
                )
                when (result) {
                    is ToggleResult.Toggled -> {
                        val label = if (result.nowOn) "ON" else "OFF"
                        emitMessage("Success: Hotspot switched $label via Quick Settings")
                    }
                    is ToggleResult.AlreadyInDesiredState -> {
                        val label = if (result.isOn) "ON" else "OFF"
                        emitMessage("Verified: Hotspot is already $label (no tap needed)")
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
                emitMessage("Hotspot toggle check failed: ${e.message ?: "unexpected error"}")
            } finally {
                selfTestRunningFlow.value = false
            }
        }
    }

    fun addVehicleFromPairedDevice(device: PairedBluetoothDeviceInfo) {
        val normalizedMac = AutoSpotRepository.normalizeMac(device.macAddress)
        if (normalizedMac.isBlank()) {
            emitMessage("Unable to add Bluetooth device without a MAC address")
            return
        }
        val safeName = AutoSpotRepository.sanitizeDisplayName(device.name, fallback = "Bluetooth Vehicle")
        launchSafe(errorMessage = "Could not save vehicle profile") {
            val existing = repository.getVehicleByMac(normalizedMac)
            if (existing != null) {
                if (!existing.isEnabled) {
                    repository.updateVehicle(existing.copy(isEnabled = true))
                }
                emitMessage("${existing.displayName} is already configured")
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
                emitMessage("Added $safeName to AutoSpot")
            }
            ensureMonitoringArmedIfDesired()
        }
    }

    fun addCustomVehicle(name: String, macAddress: String, category: VehicleCategory) {
        val trimmedName = name.trim()
        val normalizedMac = AutoSpotRepository.normalizeMac(macAddress)
        if (trimmedName.isBlank()) {
            emitMessage("Enter a vehicle name")
            return
        }
        if (normalizedMac.isBlank() || !AutoSpotRepository.isValidMacAddress(normalizedMac)) {
            emitMessage("Enter a valid Bluetooth MAC (e.g., AA:BB:CC:DD:EE:FF)")
            return
        }
        val safeName = AutoSpotRepository.sanitizeDisplayName(trimmedName, fallback = "Vehicle")
        launchSafe(errorMessage = "Could not save vehicle profile") {
            val existing = repository.getVehicleByMac(normalizedMac)
            if (existing != null) {
                repository.updateVehicle(
                    existing.copy(
                        displayName = safeName,
                        vehicleCategory = category.name,
                        isEnabled = true
                    )
                )
                emitMessage("Updated existing vehicle: $safeName")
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
                emitMessage("Saved vehicle profile: $safeName")
            }
            ensureMonitoringArmedIfDesired()
        }
    }

    fun updateVehicle(profile: VehicleProfile) {
        if (profile.displayName.trim().isBlank()) {
            emitMessage("Vehicle name cannot be empty")
            return
        }
        val normalized = AutoSpotRepository.normalizeVehicleProfile(profile)
        if (normalized.macAddress.isBlank()) {
            emitMessage("Invalid vehicle MAC address")
            return
        }
        launchSafe(errorMessage = "Could not update vehicle rules") {
            repository.updateVehicle(normalized)
            emitMessage("Updated rules for ${normalized.displayName}")
            if (normalized.isEnabled) {
                ensureMonitoringArmedIfDesired()
            }
        }
    }

    fun toggleVehicleEnabled(profile: VehicleProfile, enabled: Boolean) {
        launchSafe(errorMessage = "Could not update vehicle status") {
            val normalized = AutoSpotRepository.normalizeVehicleProfile(profile.copy(isEnabled = enabled))
            repository.updateVehicle(normalized)
            if (enabled) ensureMonitoringArmedIfDesired()
        }
    }

    fun removeVehicle(macAddress: String, displayName: String) {
        val normalizedMac = AutoSpotRepository.normalizeMac(macAddress)
        val safeName = displayName.trim().ifBlank { "vehicle" }
        if (normalizedMac.isBlank()) return
        launchSafe(errorMessage = "Could not remove $safeName") {
            repository.deleteVehicle(normalizedMac)
            LiveAutomationBus.update { current ->
                if (current.phase == AutomationPhase.GUARDRAIL_BLOCKED &&
                    current.connectedVehicleMac?.equals(normalizedMac, ignoreCase = true) == true
                ) {
                    current.copy(
                        phase = if (current.isMonitorRunning) AutomationPhase.IDLE else AutomationPhase.PAUSED,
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
        launchSafe(errorMessage = "Could not update battery floor") {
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

    fun deleteSession(sessionId: Long) {
        launchSafe(errorMessage = "Could not delete drive session") {
            repository.deleteSession(sessionId)
            emitMessage("Drive session deleted")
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
