package com.example.ui

import android.app.Application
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
import com.example.service.AutomationPhase
import com.example.service.HotspotAccessibilityService
import com.example.service.LiveAutomationBus
import com.example.service.LiveAutomationState
import com.example.service.ToggleResult
import com.example.service.VehicleMonitorForegroundService
import com.example.system.PairedBluetoothDeviceInfo
import com.example.system.PixelDiagnosticsSnapshot
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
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
    val isSelfTestRunning: Boolean = false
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

class AutoSpotViewModel(
    application: Application,
    private val repository: AutoSpotRepository
) : AndroidViewModel(application) {

    private val appContext get() = getApplication<Application>().applicationContext

    private val diagnosticsFlow = MutableStateFlow(PixelSystemProbes.captureDiagnostics(appContext))
    private val pairedDevicesFlow = MutableStateFlow(PixelSystemProbes.getPairedBluetoothDevices(appContext))
    private val selfTestRunningFlow = MutableStateFlow(false)

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarMessages = _snackbarMessages.asSharedFlow()

    val uiState: StateFlow<AutoSpotUiState> = combine(
        combine(
            repository.vehiclesFlow,
            repository.sessionsFlow,
            repository.settingsFlow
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
            isSelfTestRunning = testing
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
        refreshSystemState()
    }

    fun refreshSystemState() {
        val diag = PixelSystemProbes.captureDiagnostics(appContext)
        val battery = PixelSystemProbes.readBatteryTelemetry(appContext)
        diagnosticsFlow.value = diag
        pairedDevicesFlow.value = PixelSystemProbes.getPairedBluetoothDevices(appContext)

        LiveAutomationBus.update { current ->
            current.copy(
                isAccessibilityBound = diag.accessibilityServiceBound,
                isHotspotActive = diag.hotspotInterfaceActive || current.hotspotObservedByTile == true,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                chargingSource = battery.sourceLabel
            )
        }
        ensureMonitoringArmedIfDesired()
    }

    private fun ensureMonitoringArmedIfDesired() {
        viewModelScope.launch {
            if (LiveAutomationBus.state.value.isMonitorRunning) return@launch
            if (!PixelSystemProbes.hasBluetoothConnectPermission(appContext)) return@launch
            val settings = repository.preferences.getSettingsOnce()
            if (!settings.monitoringEnabled) return@launch
            val hasEnabledVehicle = repository.getAllVehiclesOnce().any { it.isEnabled }
            if (hasEnabledVehicle) {
                VehicleMonitorForegroundService.start(appContext)
            }
        }
    }

    fun setMonitoringEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                val diag = PixelSystemProbes.captureDiagnostics(appContext)
                diagnosticsFlow.value = diag
                if (!diag.bluetoothPermissionGranted) {
                    _snackbarMessages.tryEmit("Grant Nearby Bluetooth permission first to monitor vehicles")
                    return@launch
                }
                repository.preferences.setMonitoringEnabled(true)
                VehicleMonitorForegroundService.start(appContext)
                _snackbarMessages.tryEmit("Auto-start enabled")
            } else {
                repository.preferences.setMonitoringEnabled(false)
                VehicleMonitorForegroundService.stop(appContext)
                _snackbarMessages.tryEmit("Auto-start paused")
            }
        }
    }

    fun cancelActiveGraceCountdown() {
        VehicleMonitorForegroundService.cancelGrace(appContext)
        _snackbarMessages.tryEmit("Auto-off countdown cancelled")
    }

    fun runHotspotToggleTest(desiredOn: Boolean) {
        if (selfTestRunningFlow.value) return
        viewModelScope.launch {
            selfTestRunningFlow.value = true
            try {
                val result = HotspotAccessibilityService.requestHotspotToggle(
                    desiredOn = desiredOn,
                    reason = "Manual Live Self-Test"
                )
                refreshSystemState()
                when (result) {
                    is ToggleResult.Toggled -> {
                        val label = if (result.nowOn) "ON" else "OFF"
                        _snackbarMessages.tryEmit("Success: Hotspot switched $label via Quick Settings")
                    }
                    is ToggleResult.AlreadyInDesiredState -> {
                        val label = if (result.isOn) "ON" else "OFF"
                        _snackbarMessages.tryEmit("Verified: Hotspot is already $label (no tap needed)")
                    }
                    is ToggleResult.WaitingForUnlock -> {
                        _snackbarMessages.tryEmit(result.reason)
                    }
                    is ToggleResult.FallbackRequired -> {
                        _snackbarMessages.tryEmit(result.reason)
                    }
                }
            } finally {
                selfTestRunningFlow.value = false
            }
        }
    }

    fun addVehicleFromPairedDevice(device: PairedBluetoothDeviceInfo) {
        viewModelScope.launch {
            repository.upsertVehicle(
                VehicleProfile(
                    macAddress = device.macAddress,
                    displayName = device.name,
                    vehicleCategory = device.suggestedCategory.name,
                    isEnabled = true,
                    gracePeriodSeconds = 10
                )
            )
            _snackbarMessages.tryEmit("Added ${device.name} to AutoSpot")
            ensureMonitoringArmedIfDesired()
        }
    }

    fun addCustomVehicle(name: String, macAddress: String, category: VehicleCategory) {
        val trimmedName = name.trim()
        val trimmedMac = macAddress.trim().uppercase()
        if (trimmedName.isBlank() || trimmedMac.isBlank()) return
        viewModelScope.launch {
            repository.upsertVehicle(
                VehicleProfile(
                    macAddress = trimmedMac,
                    displayName = trimmedName,
                    vehicleCategory = category.name,
                    isEnabled = true,
                    gracePeriodSeconds = 10
                )
            )
            _snackbarMessages.tryEmit("Saved vehicle profile: $trimmedName")
            ensureMonitoringArmedIfDesired()
        }
    }

    fun updateVehicle(profile: VehicleProfile) {
        viewModelScope.launch {
            repository.updateVehicle(profile)
            _snackbarMessages.tryEmit("Updated rules for ${profile.displayName}")
        }
    }

    fun toggleVehicleEnabled(profile: VehicleProfile, enabled: Boolean) {
        viewModelScope.launch {
            repository.updateVehicle(profile.copy(isEnabled = enabled))
            if (enabled) ensureMonitoringArmedIfDesired()
        }
    }

    fun removeVehicle(macAddress: String, displayName: String) {
        viewModelScope.launch {
            repository.deleteVehicle(macAddress)
            _snackbarMessages.tryEmit("Removed $displayName")
        }
    }

    fun updateGlobalBatteryFloor(percent: Int) {
        viewModelScope.launch {
            repository.preferences.setGlobalBatteryFloor(percent)
        }
    }

    fun updateOverrideWhenCharging(override: Boolean) {
        viewModelScope.launch {
            repository.preferences.setOverrideWhenCharging(override)
        }
    }

    fun updateAutoDisableOnDisconnect(enabled: Boolean) {
        viewModelScope.launch {
            repository.preferences.setAutoDisableOnDisconnect(enabled)
        }
    }

    fun updatePauseMidDriveLowBattery(enabled: Boolean) {
        viewModelScope.launch {
            repository.preferences.setPauseMidDriveLowBattery(enabled)
        }
    }

    fun setCarWifiSavedConfirmed(confirmed: Boolean) {
        viewModelScope.launch {
            repository.preferences.setCarWifiSavedConfirmed(confirmed)
        }
    }

    fun setQsTilePositionedConfirmed(confirmed: Boolean) {
        viewModelScope.launch {
            repository.preferences.setQsTilePositionedConfirmed(confirmed)
        }
    }

    fun dismissSetupBanner() {
        viewModelScope.launch {
            repository.preferences.setSetupBannerDismissed(true)
        }
    }

    fun updateUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            repository.preferences.setUseDynamicColor(enabled)
        }
    }

    fun deleteSession(sessionId: Long) {
        viewModelScope.launch {
            repository.deleteSession(sessionId)
            _snackbarMessages.tryEmit("Drive session deleted")
        }
    }

    fun clearAllSessions() {
        viewModelScope.launch {
            repository.clearAllSessions()
            _snackbarMessages.tryEmit("Cleared all drive history")
        }
    }

    fun clearTraceLog() {
        LiveAutomationBus.clearTrace()
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    class Factory(private val application: AutoSpotApplication) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return AutoSpotViewModel(application, application.repository) as T
        }
    }
}
