package com.example.service

import android.bluetooth.BluetoothProfile
import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.data.model.VehicleProfile
import com.example.data.repository.GuardrailBlockCode
import com.example.data.repository.GuardrailEvaluation
import com.example.data.repository.GuardrailEvaluator

data class EndedSessionInfo(
    val session: DriveSession,
    val wasWaitingForUnlockOn: Boolean,
    val shouldPersist: Boolean = true
)

sealed interface ConnectOutcome {
    data object Ignored : ConnectOutcome
    data class IgnoredDisabled(val vehicle: VehicleProfile) : ConnectOutcome
    data class AlreadyActive(val vehicle: VehicleProfile) : ConnectOutcome
    data class ResumedFromGrace(val vehicle: VehicleProfile, val restoredPhase: AutomationPhase) : ConnectOutcome
    data class ResumedFromManualHold(val vehicle: VehicleProfile, val restoredPhase: AutomationPhase) : ConnectOutcome
    data class Blocked(
        val vehicle: VehicleProfile,
        val evaluation: GuardrailEvaluation.Blocked,
        val isDuplicate: Boolean
    ) : ConnectOutcome
    data class StartNewSession(
        val vehicle: VehicleProfile,
        val evaluation: GuardrailEvaluation.Allowed
    ) : ConnectOutcome
    data class SwitchedToAllowedVehicle(
        val previousEnded: EndedSessionInfo?,
        val triggerHotspotOffPrevious: Boolean,
        val newVehicle: VehicleProfile,
        val evaluation: GuardrailEvaluation.Allowed
    ) : ConnectOutcome
    data class SwitchedToBlockedVehicle(
        val previousEnded: EndedSessionInfo?,
        val triggerHotspotOffPrevious: Boolean,
        val newVehicle: VehicleProfile,
        val evaluation: GuardrailEvaluation.Blocked
    ) : ConnectOutcome
    data class DisabledWhileActive(val previousEnded: EndedSessionInfo?) : ConnectOutcome
    data object ClearedBlocked : ConnectOutcome
    data class PausedForDrive(val vehicle: VehicleProfile) : ConnectOutcome
    data object ClearedPaused : ConnectOutcome
}

sealed interface ToggleOnOutcome {
    data object StaleSession : ToggleOnOutcome
    data object Active : ToggleOnOutcome
    data class WaitingForUnlock(val reason: String) : ToggleOnOutcome
    data class FallbackRequired(val reason: String) : ToggleOnOutcome
}

sealed interface DisconnectOutcome {
    data object Ignore : DisconnectOutcome
    data object IgnoreOtherProfileStillActive : DisconnectOutcome
    data class ClearedBlockedVehicle(val mac: String) : DisconnectOutcome
    data class ClearedPausedDrive(val mac: String) : DisconnectOutcome
    data class CancelledPendingUnlockAndEnded(val ended: EndedSessionInfo?) : DisconnectOutcome
    data class FinishImmediately(val ended: EndedSessionInfo?, val triggerHotspotOff: Boolean) : DisconnectOutcome
    data class StartGraceCountdown(val vehicle: VehicleProfile, val graceSeconds: Int) : DisconnectOutcome
}

sealed interface PauseDriveOutcome {
    data object NotActive : PauseDriveOutcome
    data class PausedForDrive(
        val endedSession: EndedSessionInfo?,
        val vehicle: VehicleProfile,
        val triggerHotspotOff: Boolean
    ) : PauseDriveOutcome
    data class EndedDisconnectedSession(
        val endedSession: EndedSessionInfo?,
        val vehicle: VehicleProfile,
        val triggerHotspotOff: Boolean
    ) : PauseDriveOutcome
}

sealed interface ResumeDriveOutcome {
    data object NotPaused : ResumeDriveOutcome
    data class ResumeExistingSession(val vehicle: VehicleProfile) : ResumeDriveOutcome
    data class StartResumedSession(val vehicle: VehicleProfile) : ResumeDriveOutcome
}

enum class HotspotObservationChange {
    UNCHANGED,
    PAUSED_MANUALLY_OFF,
    RESUMED_MANUALLY_ON
}

sealed interface CancelGraceOutcome {
    data object NotInGrace : CancelGraceOutcome
    data class Cancelled(val vehicle: VehicleProfile, val restoredPhase: AutomationPhase) : CancelGraceOutcome
}

sealed interface UnlockOutcome {
    data object NothingPending : UnlockOutcome
    data object CancelledDisconnected : UnlockOutcome
    data class CancelledDisabled(val ended: EndedSessionInfo?) : UnlockOutcome
    data class BlockedByGuardrail(
        val vehicle: VehicleProfile,
        val evaluation: GuardrailEvaluation.Blocked
    ) : UnlockOutcome
    data class ProceedEnableHotspot(
        val vehicle: VehicleProfile,
        val evaluation: GuardrailEvaluation.Allowed
    ) : UnlockOutcome
    data object CancelledReconnected : UnlockOutcome
    data object AlreadyOffNoAction : UnlockOutcome
    data object ProceedDisableHotspot : UnlockOutcome
}

sealed interface BatteryUpdateOutcome {
    data object TelemetryOnly : BatteryUpdateOutcome
    data class ReevaluateBlockedVehicle(val mac: String) : BatteryUpdateOutcome
    data class MidDriveLowBatteryShutoff(
        val endedSession: EndedSessionInfo?,
        val vehicle: VehicleProfile,
        val floorPercent: Int,
        val waitForChargerToResume: Boolean
    ) : BatteryUpdateOutcome
}

/**
 * Pure, deterministic state machine for vehicle monitoring, multi-profile BT handling,
 * grace countdowns, lockscreen handoff, battery guardrails, one-drive overrides, and DriveSession snapshots.
 */
class VehicleMonitorStateEngine {

    var activeVehicle: VehicleProfile? = null
        private set
    var sessionGeneration: Long = 0L
        private set
    var sessionStartEpochMs: Long = 0L
        private set
    var sessionStartElapsedMs: Long = 0L
        private set
    var sessionStartBattery: Int = 100
        private set
    var sessionWasCharging: Boolean = false
        private set
    var sessionChargingSource: String = ""
        private set
    var sessionHotspotAutoToggled: Boolean = false
        private set
    var manualGuardrailOverrideForSession: Boolean = false
        private set
    var pausedForDriveMac: String? = null
        private set
    var pausedForDriveVehicleName: String? = null
        private set
    var isHotspotManuallyOffInSession: Boolean = false
        private set
    var pendingBlockedVehicleMac: String? = null
        private set
    var pendingBlockedCode: GuardrailBlockCode? = null
        private set
    var pendingBlockedReason: String? = null
        private set
    var pendingToggleAfterUnlock: Boolean? = null
        private set
    var isGraceCountdownActive: Boolean = false
        private set
    var autoOffSuppressedForDisconnect: Boolean = false
        private set

    private var hotspotObservedActiveInCurrentSession: Boolean = false
    private var consecutiveSoftApOffTicks: Int = 0
    private var hotspotActiveStartElapsedMs: Long? = null
    private var accumulatedHotspotActiveMs: Long = 0L
    private var pendingUnlockOffQueuedElapsedMs: Long = 0L
    private var lastConnectedPhase: AutomationPhase = AutomationPhase.ACTIVE
    private val connectedProfilesByMac = mutableMapOf<String, MutableSet<Int>>()
    val trafficTracker = TrafficStatsDeltaTracker()

    fun connectedProfileCount(mac: String): Int {
        val norm = BluetoothEventClassifier.normalizeMac(mac) ?: return 0
        return connectedProfilesByMac[norm]?.size ?: 0
    }

    fun updateActiveVehicleProfile(updated: VehicleProfile) {
        val activeNorm = BluetoothEventClassifier.normalizeMac(activeVehicle?.macAddress) ?: return
        val updatedNorm = BluetoothEventClassifier.normalizeMac(updated.macAddress) ?: return
        if (activeNorm == updatedNorm && updated.isEnabled) {
            activeVehicle = updated.copy(macAddress = updatedNorm)
        }
    }

    fun onBluetoothProfileConnected(
        profile: VehicleProfile,
        settings: GuardrailSettings,
        batteryPercent: Int,
        isCharging: Boolean,
        currentHourOfDay: Int,
        profileType: Int = BluetoothEventClassifier.PROFILE_NONE,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = ""
    ): ConnectOutcome {
        val mac = BluetoothEventClassifier.normalizeMac(profile.macAddress) ?: return ConnectOutcome.Ignored
        val normalizedProfile = profile.copy(macAddress = mac)

        if (profileType == BluetoothProfile.HEADSET || profileType == BluetoothProfile.A2DP) {
            connectedProfilesByMac.getOrPut(mac) { mutableSetOf() }.add(profileType)
        }

        if (!normalizedProfile.isEnabled) {
            val activeNorm = BluetoothEventClassifier.normalizeMac(activeVehicle?.macAddress)
            if (activeNorm == mac) {
                val ended = snapshotAndClearActiveSession(
                    reason = SessionEndReason.MANUAL_OFF,
                    nowEpochMs = nowEpochMs,
                    elapsedRealtimeMs = elapsedRealtimeMs,
                    batteryPercent = batteryPercent,
                    isCharging = isCharging,
                    mobileTxBytes = mobileTxBytes,
                    mobileRxBytes = mobileRxBytes,
                    chargingSource = chargingSource
                )
                return ConnectOutcome.DisabledWhileActive(ended)
            }
            if (pendingBlockedVehicleMac == mac) {
                clearBlockedState()
                return ConnectOutcome.ClearedBlocked
            }
            if (pausedForDriveMac == mac) {
                clearPausedDriveState()
                return ConnectOutcome.ClearedPaused
            }
            return ConnectOutcome.IgnoredDisabled(normalizedProfile)
        }

        val currentActive = activeVehicle
        val currentActiveMac = BluetoothEventClassifier.normalizeMac(currentActive?.macAddress)

        if (pausedForDriveMac == mac) {
            pausedForDriveVehicleName = normalizedProfile.displayName
            return ConnectOutcome.PausedForDrive(normalizedProfile)
        }
        if (pausedForDriveMac != null && pausedForDriveMac != mac) {
            clearPausedDriveState()
        }

        if (currentActiveMac == mac) {
            activeVehicle = normalizedProfile
            if (isGraceCountdownActive) {
                isGraceCountdownActive = false
                autoOffSuppressedForDisconnect = false
                return ConnectOutcome.ResumedFromGrace(
                    vehicle = normalizedProfile,
                    restoredPhase = computeRestoredPhase()
                )
            }
            if (autoOffSuppressedForDisconnect) {
                autoOffSuppressedForDisconnect = false
                return ConnectOutcome.ResumedFromManualHold(
                    vehicle = normalizedProfile,
                    restoredPhase = computeRestoredPhase()
                )
            }
            return ConnectOutcome.AlreadyActive(normalizedProfile)
        }

        val evaluation = GuardrailEvaluator.evaluate(
            vehicle = normalizedProfile,
            settings = settings,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            currentHourOfDay = currentHourOfDay
        )

        if (currentActive != null) {
            val ended = snapshotAndClearActiveSession(
                reason = SessionEndReason.DISCONNECTED,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes,
                chargingSource = chargingSource
            )
            val hadHotspotActiveOrFallback = ended != null && !ended.wasWaitingForUnlockOn
            return when (evaluation) {
                is GuardrailEvaluation.Blocked -> {
                    pendingBlockedVehicleMac = mac
                    pendingBlockedCode = evaluation.code
                    pendingBlockedReason = evaluation.reason
                    ConnectOutcome.SwitchedToBlockedVehicle(
                        previousEnded = ended,
                        triggerHotspotOffPrevious = hadHotspotActiveOrFallback,
                        newVehicle = normalizedProfile,
                        evaluation = evaluation
                    )
                }
                is GuardrailEvaluation.Allowed -> {
                    clearBlockedState()
                    pendingToggleAfterUnlock = null
                    pendingUnlockOffQueuedElapsedMs = 0L
                    startSessionInternal(
                        profile = normalizedProfile,
                        nowEpochMs = nowEpochMs,
                        elapsedRealtimeMs = elapsedRealtimeMs,
                        batteryPercent = batteryPercent,
                        isCharging = isCharging,
                        chargingSource = chargingSource,
                        mobileTxBytes = mobileTxBytes,
                        mobileRxBytes = mobileRxBytes,
                        manualOverride = false
                    )
                    ConnectOutcome.SwitchedToAllowedVehicle(
                        previousEnded = ended,
                        triggerHotspotOffPrevious = false,
                        newVehicle = normalizedProfile,
                        evaluation = evaluation
                    )
                }
            }
        }

        return when (evaluation) {
            is GuardrailEvaluation.Blocked -> {
                val isDuplicate = pendingBlockedVehicleMac == mac &&
                    pendingBlockedCode == evaluation.code &&
                    pendingBlockedReason == evaluation.reason
                pendingBlockedVehicleMac = mac
                pendingBlockedCode = evaluation.code
                pendingBlockedReason = evaluation.reason
                ConnectOutcome.Blocked(
                    vehicle = normalizedProfile,
                    evaluation = evaluation,
                    isDuplicate = isDuplicate
                )
            }
            is GuardrailEvaluation.Allowed -> {
                clearBlockedState()
                pendingToggleAfterUnlock = null
                pendingUnlockOffQueuedElapsedMs = 0L
                startSessionInternal(
                    profile = normalizedProfile,
                    nowEpochMs = nowEpochMs,
                    elapsedRealtimeMs = elapsedRealtimeMs,
                    batteryPercent = batteryPercent,
                    isCharging = isCharging,
                    chargingSource = chargingSource,
                    mobileTxBytes = mobileTxBytes,
                    mobileRxBytes = mobileRxBytes,
                    manualOverride = false
                )
                ConnectOutcome.StartNewSession(
                    vehicle = normalizedProfile,
                    evaluation = evaluation
                )
            }
        }
    }

    fun onManualOverrideBlockedVehicle(
        profile: VehicleProfile,
        batteryPercent: Int,
        isCharging: Boolean,
        chargingSource: String = "",
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
    ): ConnectOutcome {
        val mac = BluetoothEventClassifier.normalizeMac(profile.macAddress) ?: return ConnectOutcome.Ignored
        val normalizedProfile = profile.copy(macAddress = mac)
        clearPausedDriveState()
        clearBlockedState()
        pendingToggleAfterUnlock = null
        pendingUnlockOffQueuedElapsedMs = 0L
        startSessionInternal(
            profile = normalizedProfile,
            nowEpochMs = nowEpochMs,
            elapsedRealtimeMs = elapsedRealtimeMs,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            chargingSource = chargingSource,
            mobileTxBytes = mobileTxBytes,
            mobileRxBytes = mobileRxBytes,
            manualOverride = true
        )
        return ConnectOutcome.StartNewSession(
            vehicle = normalizedProfile,
            evaluation = GuardrailEvaluation.Allowed(chargingOverrideApplied = false)
        )
    }

    fun applyHotspotToggleOnResult(
        targetMac: String,
        result: ToggleResult,
        hotspotInterfaceActive: Boolean,
        elapsedRealtimeMs: Long = System.currentTimeMillis(),
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
    ): ToggleOnOutcome {
        val normTarget = BluetoothEventClassifier.normalizeMac(targetMac) ?: return ToggleOnOutcome.StaleSession
        val activeNorm = BluetoothEventClassifier.normalizeMac(activeVehicle?.macAddress)
        if (activeNorm != normTarget) return ToggleOnOutcome.StaleSession

        return when (result) {
            is ToggleResult.AlreadyInDesiredState -> {
                if (result.isOn || hotspotInterfaceActive) {
                    pendingToggleAfterUnlock = null
                    sessionHotspotAutoToggled = true
                    isHotspotManuallyOffInSession = false
                    consecutiveSoftApOffTicks = 0
                    if (hotspotInterfaceActive) {
                        hotspotObservedActiveInCurrentSession = true
                    }
                    lastConnectedPhase = AutomationPhase.ACTIVE
                    if (hotspotActiveStartElapsedMs == null) {
                        hotspotActiveStartElapsedMs = elapsedRealtimeMs
                    }
                    trafficTracker.setAccumulating(true, mobileTxBytes, mobileRxBytes)
                    ToggleOnOutcome.Active
                } else {
                    pendingToggleAfterUnlock = null
                    lastConnectedPhase = AutomationPhase.FALLBACK_REQUIRED
                    trafficTracker.setAccumulating(false, resetIfPausing = !sessionHotspotAutoToggled)
                    sessionHotspotAutoToggled = false
                    ToggleOnOutcome.FallbackRequired("Hotspot stayed off")
                }
            }
            is ToggleResult.Toggled -> {
                if (result.nowOn) {
                    pendingToggleAfterUnlock = null
                    sessionHotspotAutoToggled = true
                    isHotspotManuallyOffInSession = false
                    consecutiveSoftApOffTicks = 0
                    if (hotspotInterfaceActive) {
                        hotspotObservedActiveInCurrentSession = true
                    }
                    lastConnectedPhase = AutomationPhase.ACTIVE
                    if (hotspotActiveStartElapsedMs == null) {
                        hotspotActiveStartElapsedMs = elapsedRealtimeMs
                    }
                    trafficTracker.setAccumulating(true, mobileTxBytes, mobileRxBytes)
                    ToggleOnOutcome.Active
                } else {
                    pendingToggleAfterUnlock = null
                    lastConnectedPhase = AutomationPhase.FALLBACK_REQUIRED
                    trafficTracker.setAccumulating(false, resetIfPausing = !sessionHotspotAutoToggled)
                    sessionHotspotAutoToggled = false
                    ToggleOnOutcome.FallbackRequired("Hotspot did not turn on — tap Settings to check")
                }
            }
            is ToggleResult.WaitingForUnlock -> {
                pendingToggleAfterUnlock = true
                lastConnectedPhase = AutomationPhase.WAITING_FOR_UNLOCK
                trafficTracker.setAccumulating(false, resetIfPausing = !sessionHotspotAutoToggled)
                ToggleOnOutcome.WaitingForUnlock(result.reason)
            }
            is ToggleResult.FallbackRequired -> {
                pendingToggleAfterUnlock = null
                lastConnectedPhase = AutomationPhase.FALLBACK_REQUIRED
                trafficTracker.setAccumulating(false, resetIfPausing = !sessionHotspotAutoToggled)
                ToggleOnOutcome.FallbackRequired(result.reason)
            }
        }
    }

    fun onBluetoothProfileDisconnected(
        mac: String,
        profileType: Int = BluetoothEventClassifier.PROFILE_NONE,
        settings: GuardrailSettings,
        stillHasAudioProfileActiveFromProxy: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        batteryPercent: Int = 100,
        isCharging: Boolean = false,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = ""
    ): DisconnectOutcome {
        val normMac = BluetoothEventClassifier.normalizeMac(mac) ?: return DisconnectOutcome.Ignore

        if (profileType == BluetoothProfile.HEADSET || profileType == BluetoothProfile.A2DP) {
            val profiles = connectedProfilesByMac[normMac]
            if (profiles != null) {
                profiles.remove(profileType)
                if (profiles.isNotEmpty()) {
                    return DisconnectOutcome.IgnoreOtherProfileStillActive
                }
                connectedProfilesByMac.remove(normMac)
            }
        } else if (profileType == BluetoothEventClassifier.PROFILE_ACL) {
            if (stillHasAudioProfileActiveFromProxy) {
                return DisconnectOutcome.IgnoreOtherProfileStillActive
            }
            connectedProfilesByMac.remove(normMac)
        } else {
            connectedProfilesByMac.remove(normMac)
        }

        if (pendingBlockedVehicleMac == normMac) {
            clearBlockedState()
            return DisconnectOutcome.ClearedBlockedVehicle(normMac)
        }

        if (pausedForDriveMac == normMac) {
            clearPausedDriveState()
            return DisconnectOutcome.ClearedPausedDrive(normMac)
        }

        val current = activeVehicle ?: return DisconnectOutcome.Ignore
        if (BluetoothEventClassifier.normalizeMac(current.macAddress) != normMac) {
            return DisconnectOutcome.Ignore
        }

        if (isGraceCountdownActive || autoOffSuppressedForDisconnect) {
            return DisconnectOutcome.Ignore
        }

        if (pendingToggleAfterUnlock == true) {
            pendingToggleAfterUnlock = null
            val ended = snapshotAndClearActiveSession(
                reason = SessionEndReason.DISCONNECTED,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes,
                chargingSource = chargingSource
            )
            return DisconnectOutcome.CancelledPendingUnlockAndEnded(ended?.copy(shouldPersist = false))
        }

        if (isHotspotManuallyOffInSession) {
            val ended = snapshotAndClearActiveSession(
                reason = SessionEndReason.MANUAL_OFF,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes,
                chargingSource = chargingSource
            )
            return DisconnectOutcome.FinishImmediately(ended = ended, triggerHotspotOff = false)
        }

        if (!settings.autoDisableOnDisconnect) {
            val ended = snapshotAndClearActiveSession(
                reason = SessionEndReason.DISCONNECTED,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes,
                chargingSource = chargingSource
            )
            return DisconnectOutcome.FinishImmediately(ended = ended, triggerHotspotOff = false)
        }

        val graceSeconds = current.gracePeriodSeconds.coerceIn(0, 120)
        if (graceSeconds == 0) {
            val ended = snapshotAndClearActiveSession(
                reason = SessionEndReason.AUTO_OFF_GRACE,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes,
                chargingSource = chargingSource
            )
            return DisconnectOutcome.FinishImmediately(ended = ended, triggerHotspotOff = true)
        }

        isGraceCountdownActive = true
        return DisconnectOutcome.StartGraceCountdown(current, graceSeconds)
    }

    fun onGraceCountdownExpired(
        targetMac: String,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        batteryPercent: Int = 100,
        isCharging: Boolean = false,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = ""
    ): EndedSessionInfo? {
        val normTarget = BluetoothEventClassifier.normalizeMac(targetMac) ?: return null
        if (!isGraceCountdownActive) return null
        if (BluetoothEventClassifier.normalizeMac(activeVehicle?.macAddress) != normTarget) return null
        return snapshotAndClearActiveSession(
            reason = SessionEndReason.AUTO_OFF_GRACE,
            nowEpochMs = nowEpochMs,
            elapsedRealtimeMs = elapsedRealtimeMs,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            mobileTxBytes = mobileTxBytes,
            mobileRxBytes = mobileRxBytes,
            chargingSource = chargingSource
        )
    }

    fun onCancelGraceByUser(): CancelGraceOutcome {
        val current = activeVehicle ?: return CancelGraceOutcome.NotInGrace
        if (!isGraceCountdownActive) return CancelGraceOutcome.NotInGrace
        isGraceCountdownActive = false
        autoOffSuppressedForDisconnect = true
        return CancelGraceOutcome.Cancelled(
            vehicle = current,
            restoredPhase = computeRestoredPhase()
        )
    }

    fun onDeviceUnlocked(
        freshVehicle: VehicleProfile?,
        settings: GuardrailSettings,
        batteryPercent: Int,
        isCharging: Boolean,
        currentHourOfDay: Int,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = "",
        hotspotInterfaceActive: Boolean = false,
        hasObservedSoftApInterface: Boolean = false
    ): UnlockOutcome {
        val pendingDesiredOn = pendingToggleAfterUnlock ?: return UnlockOutcome.NothingPending
        if (pendingDesiredOn) {
            val current = activeVehicle
            if (current == null || isGraceCountdownActive) {
                pendingToggleAfterUnlock = null
                return UnlockOutcome.CancelledDisconnected
            }
            pendingToggleAfterUnlock = null

            if (!settings.monitoringEnabled || freshVehicle == null || !freshVehicle.isEnabled) {
                val ended = snapshotAndClearActiveSession(
                    reason = SessionEndReason.SERVICE_STOPPED,
                    nowEpochMs = nowEpochMs,
                    elapsedRealtimeMs = elapsedRealtimeMs,
                    batteryPercent = batteryPercent,
                    isCharging = isCharging,
                    mobileTxBytes = mobileTxBytes,
                    mobileRxBytes = mobileRxBytes,
                    chargingSource = chargingSource
                )
                return UnlockOutcome.CancelledDisabled(ended)
            }

            val normFresh = freshVehicle.copy(
                macAddress = BluetoothEventClassifier.normalizeMac(freshVehicle.macAddress) ?: current.macAddress
            )
            activeVehicle = normFresh

            if (manualGuardrailOverrideForSession) {
                return UnlockOutcome.ProceedEnableHotspot(
                    normFresh,
                    GuardrailEvaluation.Allowed(chargingOverrideApplied = false)
                )
            }

            val evaluation = GuardrailEvaluator.evaluate(
                vehicle = normFresh,
                settings = settings,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                currentHourOfDay = currentHourOfDay
            )
            return when (evaluation) {
                is GuardrailEvaluation.Blocked -> {
                    activeVehicle = null
                    sessionGeneration++
                    sessionStartEpochMs = 0L
                    sessionStartElapsedMs = 0L
                    sessionHotspotAutoToggled = false
                    sessionWasCharging = false
                    sessionChargingSource = ""
                    manualGuardrailOverrideForSession = false
                    hotspotActiveStartElapsedMs = null
                    accumulatedHotspotActiveMs = 0L
                    pendingBlockedVehicleMac = normFresh.macAddress
                    pendingBlockedCode = evaluation.code
                    pendingBlockedReason = evaluation.reason
                    UnlockOutcome.BlockedByGuardrail(normFresh, evaluation)
                }
                is GuardrailEvaluation.Allowed -> {
                    UnlockOutcome.ProceedEnableHotspot(normFresh, evaluation)
                }
            }
        } else {
            if (activeVehicle != null) {
                pendingToggleAfterUnlock = null
                pendingUnlockOffQueuedElapsedMs = 0L
                return UnlockOutcome.CancelledReconnected
            }
            pendingToggleAfterUnlock = null
            val expired = pendingUnlockOffQueuedElapsedMs > 0L &&
                elapsedRealtimeMs >= pendingUnlockOffQueuedElapsedMs &&
                (elapsedRealtimeMs - pendingUnlockOffQueuedElapsedMs) >= STALE_UNLOCK_OFF_TIMEOUT_MS
            pendingUnlockOffQueuedElapsedMs = 0L
            if (!hotspotInterfaceActive && (hasObservedSoftApInterface || expired)) {
                return UnlockOutcome.AlreadyOffNoAction
            }
            return UnlockOutcome.ProceedDisableHotspot
        }
    }

    fun onPostUnlockToggleResult(
        targetMac: String,
        result: ToggleResult,
        hotspotInterfaceActive: Boolean = false,
        elapsedRealtimeMs: Long = System.currentTimeMillis(),
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
    ): ToggleOnOutcome {
        return applyHotspotToggleOnResult(
            targetMac = targetMac,
            result = result,
            hotspotInterfaceActive = hotspotInterfaceActive,
            elapsedRealtimeMs = elapsedRealtimeMs,
            mobileTxBytes = mobileTxBytes,
            mobileRxBytes = mobileRxBytes
        )
    }

    fun onPostDisconnectUnlockOffResult(
        result: ToggleResult,
        elapsedRealtimeMs: Long = System.currentTimeMillis()
    ) {
        if (result is ToggleResult.WaitingForUnlock && activeVehicle == null) {
            pendingToggleAfterUnlock = false
            pendingUnlockOffQueuedElapsedMs = elapsedRealtimeMs
        } else {
            pendingToggleAfterUnlock = null
            pendingUnlockOffQueuedElapsedMs = 0L
        }
    }

    fun onBatteryUpdate(
        settings: GuardrailSettings,
        batteryPercent: Int,
        isCharging: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = ""
    ): BatteryUpdateOutcome {
        if (activeVehicle != null && isCharging) {
            sessionWasCharging = true
            if (chargingSource.isNotBlank()) {
                sessionChargingSource = chargingSource
            }
        }

        val blockedMac = pendingBlockedVehicleMac
        if (blockedMac != null && activeVehicle == null) {
            val shouldReevaluate = when (pendingBlockedCode) {
                GuardrailBlockCode.REQUIRE_CHARGING -> isCharging
                GuardrailBlockCode.LOW_BATTERY -> isCharging || batteryPercent >= 0
                GuardrailBlockCode.QUIET_HOURS -> true
                GuardrailBlockCode.VEHICLE_DISABLED, null -> false
            }
            if (shouldReevaluate) {
                return BatteryUpdateOutcome.ReevaluateBlockedVehicle(blockedMac)
            }
            return BatteryUpdateOutcome.TelemetryOnly
        }

        val active = activeVehicle ?: return BatteryUpdateOutcome.TelemetryOnly
        if (!manualGuardrailOverrideForSession &&
            !isHotspotManuallyOffInSession &&
            !isCharging &&
            settings.pauseHotspotOnMidDriveLowBattery
        ) {
            val effectiveFloor = active.customBatteryFloorPercent?.coerceIn(10, 50)
                ?: settings.globalBatteryFloorPercent.coerceIn(10, 50)
            if (batteryPercent in 0 until effectiveFloor) {
                val wasInGrace = isGraceCountdownActive
                val wasManualHold = autoOffSuppressedForDisconnect
                val ended = snapshotAndClearActiveSession(
                    reason = SessionEndReason.BATTERY_GUARDRAIL,
                    nowEpochMs = nowEpochMs,
                    elapsedRealtimeMs = elapsedRealtimeMs,
                    batteryPercent = batteryPercent,
                    isCharging = isCharging,
                    mobileTxBytes = mobileTxBytes,
                    mobileRxBytes = mobileRxBytes,
                    chargingSource = chargingSource
                )
                val waitForCharger = !wasInGrace && !wasManualHold
                if (waitForCharger) {
                    val activeMac = BluetoothEventClassifier.normalizeMac(active.macAddress)
                    pendingBlockedVehicleMac = activeMac
                    pendingBlockedCode = GuardrailBlockCode.LOW_BATTERY
                    pendingBlockedReason = "Battery at $batteryPercent% (below $effectiveFloor% floor)"
                }
                return BatteryUpdateOutcome.MidDriveLowBatteryShutoff(
                    endedSession = ended,
                    vehicle = active,
                    floorPercent = effectiveFloor,
                    waitForChargerToResume = waitForCharger
                )
            }
        }
        return BatteryUpdateOutcome.TelemetryOnly
    }

    fun onVehiclesCatalogChanged(
        vehicles: List<VehicleProfile>,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        batteryPercent: Int = 100,
        isCharging: Boolean = false,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = ""
    ): ConnectOutcome {
        val byMac = vehicles.mapNotNull { profile ->
            val norm = BluetoothEventClassifier.normalizeMac(profile.macAddress) ?: return@mapNotNull null
            norm to profile.copy(macAddress = norm)
        }.toMap()

        val blockedMac = pendingBlockedVehicleMac
        if (blockedMac != null) {
            val match = byMac[blockedMac]
            if (match == null || !match.isEnabled) {
                clearBlockedState()
                return ConnectOutcome.ClearedBlocked
            }
        }

        val pausedMac = pausedForDriveMac
        if (pausedMac != null) {
            val match = byMac[pausedMac]
            if (match == null || !match.isEnabled) {
                clearPausedDriveState()
                return ConnectOutcome.ClearedPaused
            }
        }

        val active = activeVehicle ?: return ConnectOutcome.Ignored
        val activeNorm = BluetoothEventClassifier.normalizeMac(active.macAddress) ?: return ConnectOutcome.Ignored
        val updated = byMac[activeNorm]
        if (updated == null || !updated.isEnabled) {
            val ended = snapshotAndClearActiveSession(
                reason = if (updated == null) SessionEndReason.DISCONNECTED else SessionEndReason.MANUAL_OFF,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes,
                chargingSource = chargingSource
            )
            return ConnectOutcome.DisabledWhileActive(ended)
        }
        activeVehicle = updated
        return ConnectOutcome.AlreadyActive(updated)
    }

    fun queueUnlockAutoOff(elapsedRealtimeMs: Long = System.currentTimeMillis()) {
        pendingToggleAfterUnlock = false
        pendingUnlockOffQueuedElapsedMs = elapsedRealtimeMs
    }

    fun clearBlockedState() {
        pendingBlockedVehicleMac = null
        pendingBlockedCode = null
        pendingBlockedReason = null
    }

    fun clearPausedDriveState() {
        pausedForDriveMac = null
        pausedForDriveVehicleName = null
    }

    fun onPauseForCurrentDrive(
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        batteryPercent: Int = 100,
        isCharging: Boolean = false,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = ""
    ): PauseDriveOutcome {
        val vehicle = activeVehicle ?: return PauseDriveOutcome.NotActive
        val normMac = BluetoothEventClassifier.normalizeMac(vehicle.macAddress) ?: vehicle.macAddress
        val alreadyDisconnected = autoOffSuppressedForDisconnect || isGraceCountdownActive
        val wasManuallyOff = isHotspotManuallyOffInSession
        val rawEnded = snapshotAndClearActiveSession(
            reason = SessionEndReason.MANUAL_OFF,
            nowEpochMs = nowEpochMs,
            elapsedRealtimeMs = elapsedRealtimeMs,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            mobileTxBytes = mobileTxBytes,
            mobileRxBytes = mobileRxBytes,
            chargingSource = chargingSource
        )
        val ended = rawEnded?.let {
            if (it.wasWaitingForUnlockOn) it.copy(shouldPersist = false) else it
        }
        val triggerOff = ended != null && !ended.wasWaitingForUnlockOn && !wasManuallyOff
        return if (alreadyDisconnected) {
            PauseDriveOutcome.EndedDisconnectedSession(
                endedSession = ended,
                vehicle = vehicle,
                triggerHotspotOff = triggerOff
            )
        } else {
            pausedForDriveMac = normMac
            pausedForDriveVehicleName = vehicle.displayName
            PauseDriveOutcome.PausedForDrive(
                endedSession = ended,
                vehicle = vehicle,
                triggerHotspotOff = triggerOff
            )
        }
    }

    fun onResumePausedDrive(
        profile: VehicleProfile?,
        batteryPercent: Int,
        isCharging: Boolean,
        chargingSource: String = "",
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
    ): ResumeDriveOutcome {
        val active = activeVehicle
        if (active != null && isHotspotManuallyOffInSession) {
            isHotspotManuallyOffInSession = false
            consecutiveSoftApOffTicks = 0
            lastConnectedPhase = AutomationPhase.TOGGLING_ON
            return ResumeDriveOutcome.ResumeExistingSession(active)
        }

        val pausedMac = pausedForDriveMac
        if (active == null && pausedMac != null && profile != null) {
            val mac = BluetoothEventClassifier.normalizeMac(profile.macAddress) ?: return ResumeDriveOutcome.NotPaused
            if (mac != pausedMac || !profile.isEnabled) return ResumeDriveOutcome.NotPaused
            val normalized = profile.copy(macAddress = mac)
            clearPausedDriveState()
            clearBlockedState()
            pendingToggleAfterUnlock = null
            pendingUnlockOffQueuedElapsedMs = 0L
            startSessionInternal(
                profile = normalized,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                chargingSource = chargingSource,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes,
                manualOverride = true
            )
            return ResumeDriveOutcome.StartResumedSession(normalized)
        }

        return ResumeDriveOutcome.NotPaused
    }

    fun onHotspotInterfaceObserved(
        interfaceActive: Boolean,
        elapsedRealtimeMs: Long,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
    ): HotspotObservationChange {
        if (activeVehicle == null ||
            pendingToggleAfterUnlock == true ||
            lastConnectedPhase != AutomationPhase.ACTIVE
        ) {
            return HotspotObservationChange.UNCHANGED
        }

        if (interfaceActive) {
            hotspotObservedActiveInCurrentSession = true
            consecutiveSoftApOffTicks = 0
            if (isHotspotManuallyOffInSession) {
                isHotspotManuallyOffInSession = false
                hotspotActiveStartElapsedMs = elapsedRealtimeMs
                trafficTracker.setAccumulating(true, mobileTxBytes, mobileRxBytes)
                return HotspotObservationChange.RESUMED_MANUALLY_ON
            }
            if (hotspotActiveStartElapsedMs == null) {
                hotspotActiveStartElapsedMs = elapsedRealtimeMs
            }
            return HotspotObservationChange.UNCHANGED
        }

        if (!hotspotObservedActiveInCurrentSession) {
            return HotspotObservationChange.UNCHANGED
        }

        consecutiveSoftApOffTicks++
        if (!isHotspotManuallyOffInSession && consecutiveSoftApOffTicks >= MANUAL_OFF_DEBOUNCE_TICKS) {
            val spanStart = hotspotActiveStartElapsedMs
            if (spanStart != null && elapsedRealtimeMs >= spanStart) {
                accumulatedHotspotActiveMs += (elapsedRealtimeMs - spanStart)
            }
            hotspotActiveStartElapsedMs = null
            trafficTracker.setAccumulating(false, resetIfPausing = false)
            isHotspotManuallyOffInSession = true
            return HotspotObservationChange.PAUSED_MANUALLY_OFF
        }
        return HotspotObservationChange.UNCHANGED
    }

    fun currentHotspotActiveSeconds(elapsedRealtimeMs: Long): Long {
        val spanMs = hotspotActiveStartElapsedMs?.let { (elapsedRealtimeMs - it).coerceAtLeast(0L) } ?: 0L
        return ((accumulatedHotspotActiveMs + spanMs) / 1000L).coerceAtLeast(0L)
    }

    fun snapshotAndClearActiveSession(
        reason: SessionEndReason,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        batteryPercent: Int = 100,
        isCharging: Boolean = false,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        chargingSource: String = ""
    ): EndedSessionInfo? {
        val vehicle = activeVehicle
        val startEpoch = sessionStartEpochMs
        val startElapsed = sessionStartElapsedMs
        val startBattery = sessionStartBattery
        val wasCharging = sessionWasCharging || isCharging
        val resolvedChargingSource = when {
            sessionChargingSource.isNotBlank() -> sessionChargingSource
            isCharging && chargingSource.isNotBlank() -> chargingSource
            wasCharging -> "Charging"
            else -> "On Battery"
        }
        val autoToggled = sessionHotspotAutoToggled
        val wasWaitingForUnlockOn = pendingToggleAfterUnlock == true
        val activeSpanStart = hotspotActiveStartElapsedMs
        val accumulatedActiveMs = if (activeSpanStart != null && elapsedRealtimeMs >= activeSpanStart) {
            accumulatedHotspotActiveMs + (elapsedRealtimeMs - activeSpanStart)
        } else {
            accumulatedHotspotActiveMs
        }

        activeVehicle = null
        sessionGeneration++
        sessionStartEpochMs = 0L
        sessionStartElapsedMs = 0L
        sessionStartBattery = 100
        sessionWasCharging = false
        sessionChargingSource = ""
        sessionHotspotAutoToggled = false
        manualGuardrailOverrideForSession = false
        isHotspotManuallyOffInSession = false
        hotspotObservedActiveInCurrentSession = false
        consecutiveSoftApOffTicks = 0
        hotspotActiveStartElapsedMs = null
        accumulatedHotspotActiveMs = 0L
        isGraceCountdownActive = false
        autoOffSuppressedForDisconnect = false
        lastConnectedPhase = AutomationPhase.ACTIVE
        if (wasWaitingForUnlockOn) {
            pendingToggleAfterUnlock = null
        }

        if (vehicle == null || startEpoch <= 0L) {
            return null
        }

        val bytesDelta = trafficTracker.sample(mobileTxBytes, mobileRxBytes).coerceAtLeast(0L)
        val rxDelta = trafficTracker.accumulatedRxBytes.coerceAtLeast(0L)
        val txDelta = trafficTracker.accumulatedTxBytes.coerceAtLeast(0L)

        val rawDurationSec = if (startElapsed > 0L && elapsedRealtimeMs >= startElapsed) {
            (elapsedRealtimeMs - startElapsed) / 1000L
        } else {
            (nowEpochMs - startEpoch) / 1000L
        }
        val durationSec = rawDurationSec.coerceAtLeast(1L)
        val hotspotActiveSec = if (autoToggled || accumulatedActiveMs > 0L) {
            (accumulatedActiveMs / 1000L).coerceIn(1L, durationSec)
        } else {
            0L
        }
        val safeEndedAt = maxOf(nowEpochMs, startEpoch)
        val safeStartBattery = when {
            startBattery in 0..100 -> startBattery
            batteryPercent in 0..100 -> batteryPercent
            else -> -1
        }
        val safeEndBattery = if (batteryPercent in 0..100) batteryPercent else safeStartBattery

        val session = DriveSession(
            vehicleMac = vehicle.macAddress,
            vehicleName = vehicle.displayName,
            startedAt = startEpoch,
            endedAt = safeEndedAt,
            durationSeconds = durationSec,
            mobileBytesDelta = bytesDelta,
            startBatteryPercent = safeStartBattery,
            endBatteryPercent = safeEndBattery,
            wasCharging = wasCharging,
            hotspotAutoToggled = autoToggled,
            endReason = reason.name,
            mobileRxBytesDelta = rxDelta,
            mobileTxBytesDelta = txDelta,
            hotspotActiveSeconds = hotspotActiveSec,
            chargingSource = resolvedChargingSource
        )
        return EndedSessionInfo(session = session, wasWaitingForUnlockOn = wasWaitingForUnlockOn)
    }

    private fun startSessionInternal(
        profile: VehicleProfile,
        nowEpochMs: Long,
        elapsedRealtimeMs: Long,
        batteryPercent: Int,
        isCharging: Boolean,
        chargingSource: String,
        mobileTxBytes: Long,
        mobileRxBytes: Long,
        manualOverride: Boolean
    ) {
        activeVehicle = profile
        sessionGeneration++
        sessionStartEpochMs = nowEpochMs
        sessionStartElapsedMs = elapsedRealtimeMs
        sessionStartBattery = if (batteryPercent in 0..100) batteryPercent else -1
        sessionWasCharging = isCharging
        sessionChargingSource = if (isCharging) chargingSource else ""
        sessionHotspotAutoToggled = false
        manualGuardrailOverrideForSession = manualOverride
        isHotspotManuallyOffInSession = false
        hotspotObservedActiveInCurrentSession = false
        consecutiveSoftApOffTicks = 0
        hotspotActiveStartElapsedMs = null
        accumulatedHotspotActiveMs = 0L
        isGraceCountdownActive = false
        autoOffSuppressedForDisconnect = false
        lastConnectedPhase = AutomationPhase.TOGGLING_ON
        trafficTracker.reset(mobileTxBytes, mobileRxBytes, accumulating = true)
    }

    private fun computeRestoredPhase(): AutomationPhase {
        return when {
            pendingToggleAfterUnlock == true -> AutomationPhase.WAITING_FOR_UNLOCK
            sessionHotspotAutoToggled -> AutomationPhase.ACTIVE
            lastConnectedPhase == AutomationPhase.FALLBACK_REQUIRED -> AutomationPhase.FALLBACK_REQUIRED
            else -> AutomationPhase.ACTIVE
        }
    }

    companion object {
        const val STALE_UNLOCK_OFF_TIMEOUT_MS = 15L * 60L * 1000L
        const val MANUAL_OFF_DEBOUNCE_TICKS = 3
    }
}
