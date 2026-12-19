package com.example.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar
import java.util.Locale

enum class AutomationPhase(val label: String) {
    IDLE("Ready for Your Car"),
    PAUSED("Auto-Start Paused"),
    CONNECTED("Car Connected"),
    TOGGLING_ON("Starting Hotspot…"),
    ACTIVE("Hotspot On"),
    GRACE_COUNTDOWN("Car Disconnected"),
    TOGGLING_OFF("Turning Hotspot Off…"),
    GUARDRAIL_BLOCKED("Paused by Battery Rules"),
    WAITING_FOR_UNLOCK("Unlock Phone to Start"),
    FALLBACK_REQUIRED("Tap to Turn On Hotspot"),
    PAUSED_FOR_DRIVE("Hotspot Paused for Drive")
}

data class TraceEntry(
    val timestamp: String,
    val message: String,
    val isError: Boolean = false
)

data class LiveAutomationState(
    val isMonitorRunning: Boolean = false,
    val isMonitoringEnabled: Boolean = true,
    val isAccessibilityBound: Boolean = false,
    val phase: AutomationPhase = AutomationPhase.IDLE,
    val connectedVehicleMac: String? = null,
    val connectedVehicleName: String? = null,
    val isHotspotActive: Boolean = false,
    val hotspotObservedByTile: Boolean? = null,
    val qsTileVerified: Boolean = false,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val chargingSource: String = "On Battery",
    val guardrailStatusNote: String? = null,
    val chargingOverrideActive: Boolean = false,
    val activeSessionStartMs: Long? = null,
    val sessionDurationSeconds: Long = 0L,
    val sessionMobileBytesDelta: Long = 0L,
    val sessionMobileRxBytesDelta: Long = 0L,
    val sessionMobileTxBytesDelta: Long = 0L,
    val graceRemainingSeconds: Int? = null,
    val graceTotalSeconds: Int = 0,
    val lastOutcomeSummary: String? = null,
    val traceLog: List<TraceEntry> = emptyList(),
    val autoOffCancelledForSession: Boolean = false
)

object LiveAutomationBus {
    private const val MAX_TRACE_ENTRIES = 25

    private val _state = MutableStateFlow(LiveAutomationState())
    val state: StateFlow<LiveAutomationState> = _state.asStateFlow()

    fun update(transform: (LiveAutomationState) -> LiveAutomationState) {
        _state.update(transform)
    }

    fun appendTrace(message: String, isError: Boolean = false) {
        val cleaned = message.trim()
        if (cleaned.isEmpty()) return
        val stamp = formatTimestamp(System.currentTimeMillis())
        _state.update { current ->
            val updated = (listOf(TraceEntry(stamp, cleaned, isError)) + current.traceLog)
                .take(MAX_TRACE_ENTRIES)
            current.copy(traceLog = updated)
        }
    }

    fun clearTrace() {
        _state.update { it.copy(traceLog = emptyList()) }
    }

    internal fun resetForTesting(initial: LiveAutomationState = LiveAutomationState()) {
        _state.value = initial
    }

    fun formatTimestamp(epochMs: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
        return String.format(
            Locale.getDefault(),
            "%02d:%02d:%02d",
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND)
        )
    }
}
