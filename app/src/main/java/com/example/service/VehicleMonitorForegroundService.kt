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
import com.example.data.local.GuardrailSettings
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

/**
 * Pure TrafficStats delta tracker that safely handles TrafficStats.UNSUPPORTED (-1L),
 * late baseline availability, negative deltas, and counter resets/wraps by clamping to >= 0.
 */
class TrafficStatsDeltaTracker {
    private var lastSampleTotal: Long? = null
    var accumulatedDeltaBytes: Long = 0L
        private set

    fun reset(txBytes: Long = UNSUPPORTED, rxBytes: Long = UNSUPPORTED) {
        accumulatedDeltaBytes = 0L
        lastSampleTotal = combineValidBytes(txBytes, rxBytes)
    }

    fun sample(txBytes: Long, rxBytes: Long): Long {
        val current = combineValidBytes(txBytes, rxBytes) ?: return accumulatedDeltaBytes
        val previous = lastSampleTotal
        if (previous == null) {
            lastSampleTotal = current
            return accumulatedDeltaBytes
        }
        if (current >= previous) {
            val diff = current - previous
            accumulatedDeltaBytes = if (Long.MAX_VALUE - accumulatedDeltaBytes >= diff) {
                accumulatedDeltaBytes + diff
            } else {
                Long.MAX_VALUE
            }
        }
        // If current < previous (counter wrap or modem reset), clamp step delta to 0
        // and re-anchor lastSampleTotal so subsequent traffic continues accumulating >= 0.
        lastSampleTotal = current
        return accumulatedDeltaBytes
    }

    companion object {
        const val UNSUPPORTED = -1L

        fun combineValidBytes(txBytes: Long, rxBytes: Long): Long? {
            if (txBytes < 0L || rxBytes < 0L) return null
            return if (Long.MAX_VALUE - txBytes >= rxBytes) txBytes + rxBytes else Long.MAX_VALUE
        }

        fun clampDelta(startBytes: Long, endBytes: Long): Long {
            if (startBytes < 0L || endBytes < 0L || endBytes < startBytes) return 0L
            return endBytes - startBytes
        }
    }
}

data class EndedSessionInfo(
    val session: DriveSession,
    val wasWaitingForUnlockOn: Boolean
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
    data class CancelledPendingUnlockAndEnded(val ended: EndedSessionInfo?) : DisconnectOutcome
    data class FinishImmediately(val ended: EndedSessionInfo?, val triggerHotspotOff: Boolean) : DisconnectOutcome
    data class StartGraceCountdown(val vehicle: VehicleProfile, val graceSeconds: Int) : DisconnectOutcome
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
 * grace countdowns, lockscreen handoff, battery guardrails, and DriveSession snapshots.
 */
class VehicleMonitorStateEngine {

    var activeVehicle: VehicleProfile? = null
        private set
    var sessionStartEpochMs: Long = 0L
        private set
    var sessionStartElapsedMs: Long = 0L
        private set
    var sessionStartBattery: Int = 100
        private set
    var sessionWasCharging: Boolean = false
        private set
    var sessionHotspotAutoToggled: Boolean = false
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

    private var lastConnectedPhase: AutomationPhase = AutomationPhase.ACTIVE
    private val connectedProfilesByMac = mutableMapOf<String, MutableSet<Int>>()
    val trafficTracker = TrafficStatsDeltaTracker()

    fun connectedProfileCount(mac: String): Int {
        val norm = BluetoothEventClassifier.normalizeMac(mac) ?: return 0
        return connectedProfilesByMac[norm]?.size ?: 0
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
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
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
                    mobileRxBytes = mobileRxBytes
                )
                return ConnectOutcome.DisabledWhileActive(ended)
            }
            if (pendingBlockedVehicleMac == mac) {
                clearBlockedState()
                return ConnectOutcome.ClearedBlocked
            }
            return ConnectOutcome.IgnoredDisabled(normalizedProfile)
        }

        val currentActive = activeVehicle
        val currentActiveMac = BluetoothEventClassifier.normalizeMac(currentActive?.macAddress)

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
                mobileRxBytes = mobileRxBytes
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
                    startSessionInternal(
                        profile = normalizedProfile,
                        nowEpochMs = nowEpochMs,
                        elapsedRealtimeMs = elapsedRealtimeMs,
                        batteryPercent = batteryPercent,
                        isCharging = isCharging,
                        mobileTxBytes = mobileTxBytes,
                        mobileRxBytes = mobileRxBytes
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
                startSessionInternal(
                    profile = normalizedProfile,
                    nowEpochMs = nowEpochMs,
                    elapsedRealtimeMs = elapsedRealtimeMs,
                    batteryPercent = batteryPercent,
                    isCharging = isCharging,
                    mobileTxBytes = mobileTxBytes,
                    mobileRxBytes = mobileRxBytes
                )
                ConnectOutcome.StartNewSession(
                    vehicle = normalizedProfile,
                    evaluation = evaluation
                )
            }
        }
    }

    fun applyHotspotToggleOnResult(
        targetMac: String,
        result: ToggleResult,
        hotspotInterfaceActive: Boolean
    ): ToggleOnOutcome {
        val normTarget = BluetoothEventClassifier.normalizeMac(targetMac) ?: return ToggleOnOutcome.StaleSession
        val activeNorm = BluetoothEventClassifier.normalizeMac(activeVehicle?.macAddress)
        if (activeNorm != normTarget) return ToggleOnOutcome.StaleSession

        return when (result) {
            is ToggleResult.AlreadyInDesiredState -> {
                if (result.isOn || hotspotInterfaceActive) {
                    pendingToggleAfterUnlock = null
                    sessionHotspotAutoToggled = true
                    lastConnectedPhase = AutomationPhase.ACTIVE
                    ToggleOnOutcome.Active
                } else {
                    pendingToggleAfterUnlock = null
                    sessionHotspotAutoToggled = false
                    lastConnectedPhase = AutomationPhase.FALLBACK_REQUIRED
                    ToggleOnOutcome.FallbackRequired("Hotspot remained off")
                }
            }
            is ToggleResult.Toggled -> {
                if (result.nowOn) {
                    pendingToggleAfterUnlock = null
                    sessionHotspotAutoToggled = true
                    lastConnectedPhase = AutomationPhase.ACTIVE
                    ToggleOnOutcome.Active
                } else {
                    pendingToggleAfterUnlock = null
                    sessionHotspotAutoToggled = false
                    lastConnectedPhase = AutomationPhase.FALLBACK_REQUIRED
                    ToggleOnOutcome.FallbackRequired("Hotspot did not turn ON — tap to open Hotspot settings")
                }
            }
            is ToggleResult.WaitingForUnlock -> {
                pendingToggleAfterUnlock = true
                sessionHotspotAutoToggled = false
                lastConnectedPhase = AutomationPhase.WAITING_FOR_UNLOCK
                ToggleOnOutcome.WaitingForUnlock(result.reason)
            }
            is ToggleResult.FallbackRequired -> {
                pendingToggleAfterUnlock = null
                sessionHotspotAutoToggled = false
                lastConnectedPhase = AutomationPhase.FALLBACK_REQUIRED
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
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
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
                mobileRxBytes = mobileRxBytes
            )
            return DisconnectOutcome.CancelledPendingUnlockAndEnded(ended)
        }

        if (!settings.autoDisableOnDisconnect) {
            val ended = snapshotAndClearActiveSession(
                reason = SessionEndReason.DISCONNECTED,
                nowEpochMs = nowEpochMs,
                elapsedRealtimeMs = elapsedRealtimeMs,
                batteryPercent = batteryPercent,
                isCharging = isCharging,
                mobileTxBytes = mobileTxBytes,
                mobileRxBytes = mobileRxBytes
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
                mobileRxBytes = mobileRxBytes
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
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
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
            mobileRxBytes = mobileRxBytes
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
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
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
                    mobileRxBytes = mobileRxBytes
                )
                return UnlockOutcome.CancelledDisabled(ended)
            }

            val normFresh = freshVehicle.copy(
                macAddress = BluetoothEventClassifier.normalizeMac(freshVehicle.macAddress) ?: current.macAddress
            )
            activeVehicle = normFresh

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
                    sessionStartEpochMs = 0L
                    sessionStartElapsedMs = 0L
                    sessionHotspotAutoToggled = false
                    sessionWasCharging = false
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
                return UnlockOutcome.CancelledReconnected
            }
            pendingToggleAfterUnlock = null
            return UnlockOutcome.ProceedDisableHotspot
        }
    }

    fun onPostUnlockToggleResult(targetMac: String, result: ToggleResult): ToggleOnOutcome {
        return applyHotspotToggleOnResult(
            targetMac = targetMac,
            result = result,
            hotspotInterfaceActive = false
        )
    }

    fun onPostDisconnectUnlockOffResult(result: ToggleResult) {
        if (result is ToggleResult.WaitingForUnlock && activeVehicle == null) {
            pendingToggleAfterUnlock = false
        } else {
            pendingToggleAfterUnlock = null
        }
    }

    fun onBatteryUpdate(
        settings: GuardrailSettings,
        batteryPercent: Int,
        isCharging: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
    ): BatteryUpdateOutcome {
        if (activeVehicle != null && isCharging) {
            sessionWasCharging = true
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
        if (!isCharging && settings.pauseHotspotOnMidDriveLowBattery) {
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
                    mobileRxBytes = mobileRxBytes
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
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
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
                mobileRxBytes = mobileRxBytes
            )
            return ConnectOutcome.DisabledWhileActive(ended)
        }
        activeVehicle = updated
        return ConnectOutcome.AlreadyActive(updated)
    }

    fun queueUnlockAutoOff() {
        pendingToggleAfterUnlock = false
    }

    fun clearBlockedState() {
        pendingBlockedVehicleMac = null
        pendingBlockedCode = null
        pendingBlockedReason = null
    }

    fun snapshotAndClearActiveSession(
        reason: SessionEndReason,
        nowEpochMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = nowEpochMs,
        batteryPercent: Int = 100,
        isCharging: Boolean = false,
        mobileTxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED,
        mobileRxBytes: Long = TrafficStatsDeltaTracker.UNSUPPORTED
    ): EndedSessionInfo? {
        val vehicle = activeVehicle
        val startEpoch = sessionStartEpochMs
        val startElapsed = sessionStartElapsedMs
        val startBattery = sessionStartBattery
        val wasCharging = sessionWasCharging || isCharging
        val autoToggled = sessionHotspotAutoToggled
        val wasWaitingForUnlockOn = pendingToggleAfterUnlock == true

        activeVehicle = null
        sessionStartEpochMs = 0L
        sessionStartElapsedMs = 0L
        sessionStartBattery = 100
        sessionWasCharging = false
        sessionHotspotAutoToggled = false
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
        val rawDurationSec = if (startElapsed > 0L && elapsedRealtimeMs >= startElapsed) {
            (elapsedRealtimeMs - startElapsed) / 1000L
        } else {
            (nowEpochMs - startEpoch) / 1000L
        }
        val durationSec = rawDurationSec.coerceAtLeast(1L)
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
            endReason = reason.name
        )
        return EndedSessionInfo(session = session, wasWaitingForUnlockOn = wasWaitingForUnlockOn)
    }

    private fun startSessionInternal(
        profile: VehicleProfile,
        nowEpochMs: Long,
        elapsedRealtimeMs: Long,
        batteryPercent: Int,
        isCharging: Boolean,
        mobileTxBytes: Long,
        mobileRxBytes: Long
    ) {
        activeVehicle = profile
        sessionStartEpochMs = nowEpochMs
        sessionStartElapsedMs = elapsedRealtimeMs
        sessionStartBattery = if (batteryPercent in 0..100) batteryPercent else -1
        sessionWasCharging = isCharging
        sessionHotspotAutoToggled = false
        isGraceCountdownActive = false
        autoOffSuppressedForDisconnect = false
        lastConnectedPhase = AutomationPhase.TOGGLING_ON
        trafficTracker.reset(mobileTxBytes, mobileRxBytes)
    }

    private fun computeRestoredPhase(): AutomationPhase {
        return when {
            pendingToggleAfterUnlock == true -> AutomationPhase.WAITING_FOR_UNLOCK
            sessionHotspotAutoToggled -> AutomationPhase.ACTIVE
            lastConnectedPhase == AutomationPhase.FALLBACK_REQUIRED -> AutomationPhase.FALLBACK_REQUIRED
            else -> AutomationPhase.ACTIVE
        }
    }
}

class VehicleMonitorForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    val device = extractBluetoothDevice(intent) ?: return
                    val mac = BluetoothEventClassifier.normalizeMac(device.address) ?: return
                    val profileCode = BluetoothEventClassifier.profileForAction(intent.action)
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            val name = safeName(device)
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
                    val device = extractBluetoothDevice(intent) ?: return
                    val transport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1)
                    } else {
                        -1
                    }
                    val deviceType = safeDeviceType(device)
                    if (BluetoothEventClassifier.isLikelyBleLink(transport, deviceType)) return
                    scheduleAclProbe()
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val mac = BluetoothEventClassifier.normalizeMac(device.address) ?: return
                    val transport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1)
                    } else {
                        -1
                    }
                    val deviceType = safeDeviceType(device)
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
            repository.vehiclesFlow.collect { vehicles ->
                stateMutex.withLock {
                    val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
                    val outcome = engine.onVehiclesCatalogChanged(
                        vehicles = vehicles,
                        nowEpochMs = System.currentTimeMillis(),
                        elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                        batteryPercent = battery.percent,
                        isCharging = battery.isCharging,
                        mobileTxBytes = TrafficStats.getMobileTxBytes(),
                        mobileRxBytes = TrafficStats.getMobileRxBytes()
                    )
                    when (outcome) {
                        is ConnectOutcome.ClearedBlocked -> {
                            clearActionAlertNotification()
                            resetBusToIdle()
                            updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                            AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                        }
                        is ConnectOutcome.DisabledWhileActive -> {
                            graceJob?.cancel()
                            graceJob = null
                            telemetryJob?.cancel()
                            telemetryJob = null
                            outcome.previousEnded?.let { ended ->
                                persistSessionSafely(ended.session)
                                if (!ended.wasWaitingForUnlockOn) {
                                    handlePostSessionHotspotOff(ended.session.vehicleName, SessionEndReason.MANUAL_OFF)
                                }
                            }
                            clearActionAlertNotification()
                            resetBusToIdle()
                            updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                            AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    stateMutex.withLock {
                        finishActiveSessionLocked(SessionEndReason.SERVICE_STOPPED, triggerHotspotOff = false)
                        engine.clearBlockedState()
                    }
                    runCatching { repository.preferences.setMonitoringEnabled(false) }
                    stopSelfSafely()
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_GRACE -> {
                serviceScope.launch {
                    stateMutex.withLock {
                        cancelGraceCountdownLocked("Auto-off cancelled by driver")
                    }
                }
                return START_STICKY
            }
            ACTION_MANUAL_END_SESSION -> {
                serviceScope.launch {
                    stateMutex.withLock {
                        finishActiveSessionLocked(SessionEndReason.MANUAL_OFF, triggerHotspotOff = true)
                    }
                }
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
                if (LiveAutomationBus.state.value.isMonitorRunning || engine.activeVehicle != null || engine.pendingBlockedVehicleMac != null) {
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
                    lastOutcomeSummary = "Bluetooth permission required for background monitoring"
                )
            }
            LiveAutomationBus.appendTrace(
                "Cannot start connectedDevice service without Bluetooth permission",
                isError = true
            )
            AutoSpotTileService.requestRefresh(this)
            stopSelf()
            return false
        }

        val battery = PixelSystemProbes.readBatteryTelemetry(this)
        val hotspotActive = PixelSystemProbes.isHotspotInterfaceActive()
        val active = engine.activeVehicle
        val currentBus = LiveAutomationBus.state.value
        val (notifTitle, notifBody, showCancelGrace, showEndSession) = when {
            active != null && engine.isGraceCountdownActive -> {
                val rem = currentBus.graceRemainingSeconds ?: active.gracePeriodSeconds
                Quad("${active.displayName} Disconnected", "Turning Hotspot OFF in ${rem}s…", true, false)
            }
            active != null && engine.pendingToggleAfterUnlock == true -> {
                Quad("${active.displayName} Connected", "Unlock Pixel to start hotspot automatically", false, false)
            }
            active != null && currentBus.phase == AutomationPhase.FALLBACK_REQUIRED -> {
                Quad("${active.displayName} Connected", "Tap to open Pixel Hotspot settings", false, false)
            }
            active != null && currentBus.phase == AutomationPhase.TOGGLING_ON -> {
                Quad("Connecting ${active.displayName}…", "Enabling Pixel Wi-Fi Hotspot automatically", false, false)
            }
            active != null -> {
                Quad("${active.displayName} • Hotspot ON", "Live session active • ${formatBatteryLabel(battery.percent)}", false, engine.autoOffSuppressedForDisconnect)
            }
            engine.pendingBlockedVehicleMac != null -> {
                val name = currentBus.connectedVehicleName ?: "Vehicle"
                Quad("$name Connected (Paused)", engine.pendingBlockedReason ?: "Guardrail paused", false, false)
            }
            else -> {
                Quad("AutoSpot Ready", "Waiting for your vehicle to connect", false, false)
            }
        }

        val notification = buildOngoingNotification(
            title = notifTitle,
            body = notifBody,
            includeCancelGrace = showCancelGrace,
            includeEndSession = showEndSession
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
            val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                "OS blocked foreground service start: ${e.message}"
            } else {
                "Foreground service start failed: ${e.message}"
            }
            LiveAutomationBus.update {
                it.copy(
                    isMonitorRunning = false,
                    phase = AutomationPhase.PAUSED,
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
                active != null || engine.pendingBlockedVehicleMac != null -> it.phase
                else -> AutomationPhase.IDLE
            }
            it.copy(
                isMonitorRunning = true,
                isAccessibilityBound = HotspotAccessibilityService.isBound(),
                phase = preservedPhase,
                isHotspotActive = hotspotActive || it.hotspotObservedByTile == true,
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
                    headsetProxy?.let { old -> if (old !== proxy) runCatching { adapter.closeProfileProxy(BluetoothProfile.HEADSET, old) } }
                    headsetProxy = proxy
                } else if (profile == BluetoothProfile.A2DP) {
                    a2dpProxy?.let { old -> if (old !== proxy) runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, old) } }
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
                val name = safeName(device)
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
                mobileRxBytes = TrafficStats.getMobileRxBytes()
            )

            when (outcome) {
                is ConnectOutcome.Ignored, is ConnectOutcome.AlreadyActive -> Unit
                is ConnectOutcome.IgnoredDisabled -> {
                    LiveAutomationBus.appendTrace("Ignored ${outcome.vehicle.displayName} (automation paused)")
                }
                is ConnectOutcome.ClearedBlocked -> {
                    clearActionAlertNotification()
                    resetBusToIdle()
                    updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is ConnectOutcome.DisabledWhileActive -> {
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    outcome.previousEnded?.let { ended ->
                        persistSessionSafely(ended.session)
                        if (!ended.wasWaitingForUnlockOn) {
                            handlePostSessionHotspotOff(ended.session.vehicleName, SessionEndReason.MANUAL_OFF)
                        }
                    }
                    clearActionAlertNotification()
                    resetBusToIdle()
                    updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is ConnectOutcome.ResumedFromGrace -> {
                    graceJob?.cancel()
                    graceJob = null
                    val msg = "Reconnected to ${outcome.vehicle.displayName} during grace period"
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
                        title = "${outcome.vehicle.displayName} • Hotspot ON",
                        body = "Session resumed • ${formatBatteryLabel(battery.percent)}"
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
                        title = "${outcome.vehicle.displayName} • Hotspot ON",
                        body = "Live session active • ${formatBatteryLabel(battery.percent)}"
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
                        persistSessionSafely(ended.session)
                        if (outcome.triggerHotspotOffPrevious && !ended.wasWaitingForUnlockOn) {
                            handlePostSessionHotspotOff(ended.session.vehicleName, SessionEndReason.DISCONNECTED)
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
                        persistSessionSafely(ended.session)
                    }
                    LiveAutomationBus.appendTrace("Switched active session to ${outcome.newVehicle.displayName}")
                    activateAllowedSessionLocked(
                        profile = outcome.newVehicle,
                        evaluation = outcome.evaluation,
                        battery = battery,
                        deviceName = deviceName
                    )
                }
                is ConnectOutcome.StartNewSession -> {
                    activateAllowedSessionLocked(
                        profile = outcome.vehicle,
                        evaluation = outcome.evaluation,
                        battery = battery,
                        deviceName = deviceName
                    )
                }
            }
        }
    }

    private fun applyBlockedState(
        profile: VehicleProfile,
        evaluation: GuardrailEvaluation.Blocked,
        battery: com.example.system.BatteryTelemetry,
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
            LiveAutomationBus.appendTrace("Guardrail blocked ${profile.displayName}: ${evaluation.reason}")
            updateOngoingNotification(
                title = "${profile.displayName} Connected (Paused)",
                body = evaluation.reason
            )
            if (evaluation.code == GuardrailBlockCode.LOW_BATTERY ||
                evaluation.code == GuardrailBlockCode.REQUIRE_CHARGING
            ) {
                postActionAlertNotification(
                    title = "Hotspot Paused for ${profile.displayName}",
                    body = "${evaluation.reason}. Plug into car power to auto-enable or open settings.",
                    includeTetherAction = true
                )
            }
            AutoSpotTileService.requestRefresh(this)
        }
    }

    private suspend fun activateAllowedSessionLocked(
        profile: VehicleProfile,
        evaluation: GuardrailEvaluation.Allowed,
        battery: com.example.system.BatteryTelemetry,
        deviceName: String?
    ) {
        val overrideNote = if (evaluation.chargingOverrideApplied) {
            "Charging override active (${battery.sourceLabel})"
        } else {
            null
        }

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
                graceRemainingSeconds = null,
                graceTotalSeconds = 0,
                autoOffCancelledForSession = false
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
        val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
        val outcome = engine.applyHotspotToggleOnResult(
            targetMac = profile.macAddress,
            result = result,
            hotspotInterfaceActive = ifaceActive
        )
        applyToggleOutcomeToUi(profile, overrideNote, battery.percent, outcome)
    }

    private fun applyToggleOutcomeToUi(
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
                        lastOutcomeSummary = "Hotspot enabled for ${profile.displayName}"
                    )
                }
                updateOngoingNotification(
                    title = "${profile.displayName} • Hotspot ON",
                    body = overrideNote ?: "Live session active • ${formatBatteryLabel(batteryPercent)}"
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
                    title = "${profile.displayName} Connected",
                    body = "Unlock Pixel to start hotspot automatically"
                )
                postActionAlertNotification(
                    title = "${profile.displayName} Connected",
                    body = "Unlock your Pixel — hotspot will turn on automatically.",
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
                    title = "${profile.displayName} Connected",
                    body = "Tap to open Pixel Hotspot settings"
                )
                postActionAlertNotification(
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
        stateMutex.withLock {
            val activeNorm = BluetoothEventClassifier.normalizeMac(engine.activeVehicle?.macAddress)
            if (activeNorm != null) {
                findVehicleByMacCaseInsensitive(activeNorm)?.let { refreshed ->
                    // Pick up any gracePeriodSeconds edits made during the drive
                    if (engine.activeVehicle?.gracePeriodSeconds != refreshed.gracePeriodSeconds) {
                        engine.onVehiclesCatalogChanged(listOf(refreshed))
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
                mobileRxBytes = TrafficStats.getMobileRxBytes()
            )

            when (outcome) {
                is DisconnectOutcome.Ignore, is DisconnectOutcome.IgnoreOtherProfileStillActive -> Unit
                is DisconnectOutcome.ClearedBlockedVehicle -> {
                    clearActionAlertNotification()
                    resetBusToIdle()
                    updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is DisconnectOutcome.CancelledPendingUnlockAndEnded -> {
                    telemetryJob?.cancel()
                    telemetryJob = null
                    clearActionAlertNotification()
                    outcome.ended?.let { persistSessionSafely(it.session) }
                    LiveAutomationBus.appendTrace("Vehicle disconnected before unlock — cancelled pending hotspot activation")
                    resetBusToIdle(summary = "Cancelled pending unlock activation on disconnect")
                    updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is DisconnectOutcome.FinishImmediately -> {
                    graceJob?.cancel()
                    graceJob = null
                    telemetryJob?.cancel()
                    telemetryJob = null
                    outcome.ended?.let { ended ->
                        persistSessionSafely(ended.session)
                        if (outcome.triggerHotspotOff && !ended.wasWaitingForUnlockOn) {
                            handlePostSessionHotspotOff(ended.session.vehicleName, SessionEndReason.AUTO_OFF_GRACE)
                        }
                        resetBusToIdle(summary = "Ended session for ${ended.session.vehicleName}")
                    } ?: resetBusToIdle()
                    updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is DisconnectOutcome.StartGraceCountdown -> {
                    startGraceCountdownLocked(outcome.vehicle, outcome.graceSeconds)
                }
            }
        }
    }

    private fun startGraceCountdownLocked(vehicle: VehicleProfile, graceSeconds: Int) {
        graceJob?.cancel()
        val targetMac = vehicle.macAddress
        graceJob = serviceScope.launch {
            LiveAutomationBus.appendTrace(
                "${vehicle.displayName} disconnected — starting ${graceSeconds}s grace countdown"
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
                updateOngoingNotification(
                    title = "${vehicle.displayName} Disconnected",
                    body = "Turning Hotspot OFF in ${remaining}s…",
                    includeCancelGrace = true
                )
                AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                delay(1000L)
            }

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
                    mobileRxBytes = TrafficStats.getMobileRxBytes()
                ) ?: return@withLock

                telemetryJob?.cancel()
                telemetryJob = null
                persistSessionSafely(ended.session)
                if (!ended.wasWaitingForUnlockOn) {
                    handlePostSessionHotspotOff(ended.session.vehicleName, SessionEndReason.AUTO_OFF_GRACE)
                }
                resetBusToIdle(summary = "Ended session for ${ended.session.vehicleName}")
                updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
            }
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
            title = "${outcome.vehicle.displayName} • Hotspot ON",
            body = reason,
            includeCancelGrace = false,
            includeEndSession = true
        )
        AutoSpotTileService.requestRefresh(this)
    }

    private suspend fun finishActiveSessionLocked(
        reason: SessionEndReason,
        triggerHotspotOff: Boolean
    ) {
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
            mobileRxBytes = TrafficStats.getMobileRxBytes()
        )

        if (ended != null) {
            persistSessionSafely(ended.session)
            if (triggerHotspotOff && !ended.wasWaitingForUnlockOn) {
                handlePostSessionHotspotOff(ended.session.vehicleName, reason)
            }
            resetBusToIdle(summary = "Ended session for ${ended.session.vehicleName}")
        } else {
            resetBusToIdle()
        }

        updateOngoingNotification(
            title = "AutoSpot Ready",
            body = "Waiting for your vehicle to connect"
        )
        AutoSpotTileService.requestRefresh(this)
    }

    private suspend fun handlePostSessionHotspotOff(vehicleName: String, reason: SessionEndReason) {
        LiveAutomationBus.update {
            it.copy(
                phase = AutomationPhase.TOGGLING_OFF,
                graceRemainingSeconds = null,
                graceTotalSeconds = 0
            )
        }
        val result = HotspotAccessibilityService.requestHotspotToggle(
            desiredOn = false,
            reason = "$vehicleName ${reason.label}"
        )
        when (result) {
            is ToggleResult.WaitingForUnlock -> {
                engine.queueUnlockAutoOff()
                postActionAlertNotification(
                    title = "Hotspot Auto-Off Queued",
                    body = "$vehicleName disconnected. Unlock your Pixel and hotspot will turn off automatically.",
                    includeTetherAction = true
                )
            }
            is ToggleResult.FallbackRequired -> {
                if (PixelSystemProbes.isHotspotInterfaceActive()) {
                    postActionAlertNotification(
                        title = "Turn Off Pixel Hotspot",
                        body = "$vehicleName disconnected. Tap to disable hotspot manually.",
                        includeTetherAction = true
                    )
                }
            }
            is ToggleResult.Toggled -> {
                if (result.nowOn && PixelSystemProbes.isHotspotInterfaceActive()) {
                    postActionAlertNotification(
                        title = "Turn Off Pixel Hotspot",
                        body = "$vehicleName disconnected. Tap to disable hotspot manually.",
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
    }

    private fun startTelemetryTicker() {
        telemetryJob?.cancel()
        telemetryJob = serviceScope.launch {
            while (isActive && engine.activeVehicle != null && engine.sessionStartEpochMs > 0L) {
                val elapsed = ((SystemClock.elapsedRealtime() - engine.sessionStartElapsedMs) / 1000L)
                    .coerceAtLeast(0L)
                val bytesDelta = engine.trafficTracker.sample(
                    TrafficStats.getMobileTxBytes(),
                    TrafficStats.getMobileRxBytes()
                )
                val hotspotActive = PixelSystemProbes.isHotspotInterfaceActive()
                val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)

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
        if (engine.pendingToggleAfterUnlock == null) return
        // Give the unlock animation a brief moment to settle before opening Quick Settings
        delay(450L)

        stateMutex.withLock {
            val activeNorm = BluetoothEventClassifier.normalizeMac(engine.activeVehicle?.macAddress)
            val freshVehicle = activeNorm?.let { findVehicleByMacCaseInsensitive(it) }
            val settings = repository.preferences.getSettingsOnce()
            val battery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

            val outcome = engine.onDeviceUnlocked(
                freshVehicle = freshVehicle,
                settings = settings,
                batteryPercent = battery.percent,
                isCharging = battery.isCharging,
                currentHourOfDay = hour,
                nowEpochMs = System.currentTimeMillis(),
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                mobileTxBytes = TrafficStats.getMobileTxBytes(),
                mobileRxBytes = TrafficStats.getMobileRxBytes()
            )

            when (outcome) {
                is UnlockOutcome.NothingPending, is UnlockOutcome.CancelledReconnected -> Unit
                is UnlockOutcome.CancelledDisconnected -> {
                    clearActionAlertNotification()
                    LiveAutomationBus.appendTrace("Skipped unlock hotspot activation — vehicle already disconnected")
                    resetBusToIdle()
                    updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is UnlockOutcome.CancelledDisabled -> {
                    telemetryJob?.cancel()
                    telemetryJob = null
                    clearActionAlertNotification()
                    outcome.ended?.let { persistSessionSafely(it.session) }
                    LiveAutomationBus.appendTrace("Cancelled unlock hotspot activation (monitoring disabled)")
                    resetBusToIdle()
                    updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
                is UnlockOutcome.BlockedByGuardrail -> {
                    telemetryJob?.cancel()
                    telemetryJob = null
                    LiveAutomationBus.appendTrace(
                        "Re-evaluated guardrails at unlock for ${outcome.vehicle.displayName}: ${outcome.evaluation.reason}"
                    )
                    applyBlockedState(outcome.vehicle, outcome.evaluation, battery, silentIfDuplicate = false)
                }
                is UnlockOutcome.ProceedEnableHotspot -> {
                    val overrideNote = if (outcome.evaluation.chargingOverrideApplied) {
                        "Charging override active (${battery.sourceLabel})"
                    } else {
                        null
                    }
                    LiveAutomationBus.appendTrace("Pixel unlocked — auto-enabling hotspot for ${outcome.vehicle.displayName}")
                    LiveAutomationBus.update {
                        it.copy(
                            phase = AutomationPhase.TOGGLING_ON,
                            guardrailStatusNote = overrideNote,
                            chargingOverrideActive = outcome.evaluation.chargingOverrideApplied
                        )
                    }
                    val result = HotspotAccessibilityService.requestHotspotToggle(
                        desiredOn = true,
                        reason = "Unlocked while connected to ${outcome.vehicle.displayName}"
                    )
                    val toggleOutcome = engine.onPostUnlockToggleResult(outcome.vehicle.macAddress, result)
                    val latestBattery = PixelSystemProbes.readBatteryTelemetry(this@VehicleMonitorForegroundService)
                    applyToggleOutcomeToUi(outcome.vehicle, overrideNote, latestBattery.percent, toggleOutcome)
                }
                is UnlockOutcome.ProceedDisableHotspot -> {
                    LiveAutomationBus.appendTrace("Pixel unlocked — turning off hotspot from completed drive")
                    val result = HotspotAccessibilityService.requestHotspotToggle(
                        desiredOn = false,
                        reason = "Unlocked after vehicle disconnect"
                    )
                    engine.onPostDisconnectUnlockOffResult(result)
                    if (result !is ToggleResult.WaitingForUnlock) {
                        clearActionAlertNotification()
                        LiveAutomationBus.update {
                            it.copy(isHotspotActive = PixelSystemProbes.isHotspotInterfaceActive())
                        }
                        updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                    }
                    AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
                }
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
            stateMutex.withLock {
                val settings = repository.preferences.getSettingsOnce()
                val outcome = engine.onBatteryUpdate(
                    settings = settings,
                    batteryPercent = battery.percent,
                    isCharging = battery.isCharging,
                    nowEpochMs = System.currentTimeMillis(),
                    elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                    mobileTxBytes = TrafficStats.getMobileTxBytes(),
                    mobileRxBytes = TrafficStats.getMobileRxBytes()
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
                            "Mid-drive battery guardrail triggered (${battery.percent}% < ${outcome.floorPercent}%)"
                        )
                        outcome.endedSession?.let { ended ->
                            persistSessionSafely(ended.session)
                            if (!ended.wasWaitingForUnlockOn) {
                                handlePostSessionHotspotOff(outcome.vehicle.displayName, SessionEndReason.BATTERY_GUARDRAIL)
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
                                    graceRemainingSeconds = null,
                                    graceTotalSeconds = 0,
                                    guardrailStatusNote = note,
                                    chargingOverrideActive = false,
                                    autoOffCancelledForSession = false,
                                    lastOutcomeSummary = note
                                )
                            }
                            updateOngoingNotification(
                                title = "${outcome.vehicle.displayName} • Paused (Low Battery)",
                                body = "Plug into car power to auto-resume"
                            )
                        } else {
                            resetBusToIdle(summary = "Paused ${outcome.vehicle.displayName} (low battery)")
                            updateOngoingNotification("AutoSpot Ready", "Waiting for your vehicle to connect")
                        }
                        postActionAlertNotification(
                            title = "Hotspot Paused to Save Battery",
                            body = "Pixel reached ${battery.percent}% (floor ${outcome.floorPercent}%). Plug into car power to resume.",
                            includeTetherAction = true
                        )
                        AutoSpotTileService.requestRefresh(this@VehicleMonitorForegroundService)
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
                phase = if (it.isMonitorRunning) AutomationPhase.IDLE else AutomationPhase.PAUSED,
                connectedVehicleMac = null,
                connectedVehicleName = null,
                isHotspotActive = hotspotStillOn,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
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
        includeCancelGrace: Boolean = false,
        includeEndSession: Boolean = false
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

        when {
            includeCancelGrace -> {
                val cancelGraceIntent = PendingIntent.getService(
                    this,
                    103,
                    Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_CANCEL_GRACE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_cancel_grace), cancelGraceIntent)
            }
            includeEndSession -> {
                val endSessionIntent = PendingIntent.getService(
                    this,
                    104,
                    Intent(this, VehicleMonitorForegroundService::class.java).setAction(ACTION_MANUAL_END_SESSION),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, getString(R.string.action_toggle_hotspot_off), endSessionIntent)
            }
            else -> {
                builder.addAction(0, getString(R.string.action_stop_monitor), stopPendingIntent)
            }
        }

        return builder.build()
    }

    private fun updateOngoingNotification(
        title: String,
        body: String,
        includeCancelGrace: Boolean = false,
        includeEndSession: Boolean = false
    ) {
        if (!PixelSystemProbes.hasNotificationPermission(this)) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            NOTIFICATION_ID_ONGOING,
            buildOngoingNotification(title, body, includeCancelGrace, includeEndSession)
        )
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

        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID_ALERT, builder.build())
    }

    private fun stopSelfSafely() {
        LiveAutomationBus.update {
            it.copy(
                isMonitorRunning = false,
                phase = AutomationPhase.PAUSED,
                connectedVehicleMac = null,
                connectedVehicleName = null,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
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
        return if (percent in 0..100) "Battery $percent%" else "Battery telemetry unavailable"
    }

    @SuppressLint("MissingPermission")
    private fun safeName(device: BluetoothDevice): String? {
        return try {
            if (PixelSystemProbes.hasBluetoothConnectPermission(this)) device.name else null
        } catch (_: SecurityException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceType(device: BluetoothDevice): Int {
        return try {
            if (PixelSystemProbes.hasBluetoothConnectPermission(this)) {
                device.type
            } else {
                BluetoothDevice.DEVICE_TYPE_UNKNOWN
            }
        } catch (_: SecurityException) {
            BluetoothDevice.DEVICE_TYPE_UNKNOWN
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
            mobileRxBytes = TrafficStats.getMobileRxBytes()
        )
        engine.clearBlockedState()
        if (remaining != null && ::repository.isInitialized) {
            persistenceScope.launch {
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
                phase = AutomationPhase.PAUSED,
                connectedVehicleMac = null,
                connectedVehicleName = null,
                activeSessionStartMs = null,
                sessionDurationSeconds = 0L,
                sessionMobileBytesDelta = 0L,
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

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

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
                    "Grant Nearby Bluetooth permission before starting monitor",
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
                    "OS restricted foreground service start: ${e.message}"
                } else {
                    "Unable to start monitor service: ${e.message}"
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
    }
}
