package com.example.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar
import java.util.Locale

enum class AutomationPhase(val label: String) {
    IDLE("Ready to Drive"),
    PAUSED("Auto-Start Paused"),
    CONNECTED("Vehicle Detected"),
    TOGGLING_ON("Enabling Hotspot"),
    ACTIVE("Hotspot Active"),
    GRACE_COUNTDOWN("Disconnect Grace"),
    TOGGLING_OFF("Disabling Hotspot"),
    GUARDRAIL_BLOCKED("Paused by Guardrail"),
    WAITING_FOR_UNLOCK("Unlock to Start"),
    FALLBACK_REQUIRED("Action Required")
}

data class TraceEntry(
    val timestamp: String,
    val message: String,
    val isError: Boolean = false
)

data class LiveAutomationState(
    val isMonitorRunning: Boolean = false,
    val isAccessibilityBound: Boolean = false,
    val phase: AutomationPhase = AutomationPhase.PAUSED,
    val connectedVehicleMac: String? = null,
    val connectedVehicleName: String? = null,
    val isHotspotActive: Boolean = false,
    val hotspotObservedByTile: Boolean? = null,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val chargingSource: String = "On Battery",
    val guardrailStatusNote: String? = null,
    val chargingOverrideActive: Boolean = false,
    val activeSessionStartMs: Long? = null,
    val sessionDurationSeconds: Long = 0L,
    val sessionMobileBytesDelta: Long = 0L,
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
