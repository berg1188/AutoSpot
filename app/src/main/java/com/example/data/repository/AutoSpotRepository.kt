package com.example.data.repository

import com.example.data.local.AutoSpotDao
import com.example.data.local.GuardrailPreferencesStore
import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.data.model.VehicleCategory
import com.example.data.model.VehicleProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

sealed interface GuardrailEvaluation {
    data class Allowed(val chargingOverrideApplied: Boolean = false) : GuardrailEvaluation
    data class Blocked(val reason: String, val code: GuardrailBlockCode) : GuardrailEvaluation
}

enum class GuardrailBlockCode {
    VEHICLE_DISABLED,
    REQUIRE_CHARGING,
    LOW_BATTERY,
    QUIET_HOURS
}

data class HistorySummary(
    val totalDrives: Int = 0,
    val totalDurationSeconds: Long = 0L,
    val totalMobileBytes: Long = 0L,
    val averageBatteryDeltaPercent: Int = 0,
    val averageDurationSeconds: Long = 0L,
    val handsFreeCount: Int = 0,
    val chargingSessionCount: Int = 0,
    val totalRxBytes: Long = 0L,
    val totalTxBytes: Long = 0L,
    val totalHotspotSeconds: Long = 0L
)

object GuardrailEvaluator {
    const val MIN_BATTERY_FLOOR = GuardrailSettings.MIN_BATTERY_FLOOR
    const val MAX_BATTERY_FLOOR = GuardrailSettings.MAX_BATTERY_FLOOR

    fun effectiveBatteryFloor(
        vehicle: VehicleProfile,
        settings: GuardrailSettings
    ): Int {
        val raw = vehicle.customBatteryFloorPercent?.coerceIn(MIN_BATTERY_FLOOR, MAX_BATTERY_FLOOR)
            ?: settings.globalBatteryFloorPercent.coerceIn(MIN_BATTERY_FLOOR, MAX_BATTERY_FLOOR)
        return raw.coerceIn(MIN_BATTERY_FLOOR, MAX_BATTERY_FLOOR)
    }

    fun evaluate(
        vehicle: VehicleProfile,
        settings: GuardrailSettings,
        batteryPercent: Int,
        isCharging: Boolean,
        currentHourOfDay: Int
    ): GuardrailEvaluation {
        if (!vehicle.isEnabled) {
            val name = vehicle.displayName.trim().ifBlank { "Vehicle" }
            return GuardrailEvaluation.Blocked(
                reason = "$name automation is paused",
                code = GuardrailBlockCode.VEHICLE_DISABLED
            )
        }

        val startHour = vehicle.quietStartHour.coerceIn(VehicleProfile.MIN_HOUR, VehicleProfile.MAX_HOUR)
        val endHour = vehicle.quietEndHour.coerceIn(VehicleProfile.MIN_HOUR, VehicleProfile.MAX_HOUR)
        if (vehicle.quietHoursEnabled && isWithinQuietHours(currentHourOfDay, startHour, endHour)) {
            return GuardrailEvaluation.Blocked(
                reason = "Quiet hours active (${formatHour(startHour)}–${formatHour(endHour)})",
                code = GuardrailBlockCode.QUIET_HOURS
            )
        }

        if (vehicle.requireCharging && !isCharging) {
            return GuardrailEvaluation.Blocked(
                reason = "Waiting for car charger (Require Charging is ON)",
                code = GuardrailBlockCode.REQUIRE_CHARGING
            )
        }

        val effectiveFloor = effectiveBatteryFloor(vehicle, settings)
        // Unknown battery (< 0) fails open so missing battery telemetry never blocks hotspot automation.
        if (batteryPercent in 0 until effectiveFloor) {
            return if (isCharging && settings.overrideFloorWhenCharging) {
                GuardrailEvaluation.Allowed(chargingOverrideApplied = true)
            } else {
                GuardrailEvaluation.Blocked(
                    reason = "Battery at $batteryPercent% (below $effectiveFloor% floor)",
                    code = GuardrailBlockCode.LOW_BATTERY
                )
            }
        }

        return GuardrailEvaluation.Allowed(chargingOverrideApplied = false)
    }

    fun isWithinQuietHours(hour: Int, startHour: Int, endHour: Int): Boolean {
        val h = hour.coerceIn(VehicleProfile.MIN_HOUR, VehicleProfile.MAX_HOUR)
        val s = startHour.coerceIn(VehicleProfile.MIN_HOUR, VehicleProfile.MAX_HOUR)
        val e = endHour.coerceIn(VehicleProfile.MIN_HOUR, VehicleProfile.MAX_HOUR)
        if (s == e) return false
        return if (s < e) {
            h in s until e
        } else {
            h >= s || h < e
        }
    }

    fun formatHour(hour: Int): String {
        val normalized = hour.coerceIn(VehicleProfile.MIN_HOUR, VehicleProfile.MAX_HOUR)
        val suffix = if (normalized < 12) "AM" else "PM"
        val display = when {
            normalized == 0 -> 12
            normalized > 12 -> normalized - 12
            else -> normalized
        }
        return "$display $suffix"
    }
}

class AutoSpotRepository(
    private val dao: AutoSpotDao,
    val preferences: GuardrailPreferencesStore
) {
    val vehiclesFlow: Flow<List<VehicleProfile>> = dao.observeVehicles()
    val sessionsFlow: Flow<List<DriveSession>> = dao.observeSessions()
    val settingsFlow: Flow<GuardrailSettings> = preferences.settingsFlow
    val historySummaryFlow: Flow<HistorySummary> = sessionsFlow.map { computeHistorySummary(it) }

    fun observeSessionsForVehicle(mac: String): Flow<List<DriveSession>> {
        val normalized = normalizeMac(mac)
        return if (normalized.isBlank()) {
            flowOf(emptyList())
        } else {
            dao.observeSessionsForVehicle(normalized)
        }
    }

    suspend fun getAllVehiclesOnce(): List<VehicleProfile> = dao.getAllVehiclesOnce()

    suspend fun getSessionsOnce(): List<DriveSession> = dao.getSessionsOnce()

    suspend fun getVehicleByMac(mac: String): VehicleProfile? {
        val normalized = normalizeMac(mac)
        if (normalized.isBlank()) return null
        return dao.getVehicleByMac(normalized)
    }

    suspend fun upsertVehicle(profile: VehicleProfile) {
        val normalized = normalizeVehicleProfile(profile)
        if (normalized.macAddress.isBlank()) return
        dao.upsertNormalizedVehicle(normalized)
    }

    suspend fun updateVehicle(profile: VehicleProfile) {
        val normalized = normalizeVehicleProfile(profile)
        if (normalized.macAddress.isBlank()) return
        val updatedRows = dao.updateVehicleRows(normalized)
        if (updatedRows == 0) {
            val existing = dao.getVehicleByMac(normalized.macAddress)
            if (existing != null) {
                dao.upsertNormalizedVehicle(normalized)
            }
        }
    }

    suspend fun deleteVehicle(mac: String) {
        val normalized = normalizeMac(mac)
        if (normalized.isBlank()) return
        dao.deleteVehicle(normalized)
    }

    suspend fun recordSession(session: DriveSession): Long {
        val normalizedMac = normalizeMac(session.vehicleMac)
        val normalizedName = sanitizeDisplayName(session.vehicleName, fallback = "Vehicle")
        val safeStart = session.startedAt.coerceAtLeast(0L)
        val safeEnd = session.endedAt.coerceAtLeast(safeStart)
        val safeDuration = session.durationSeconds.coerceAtLeast(0L)
        val safeRx = session.mobileRxBytesDelta.coerceAtLeast(0L)
        val safeTx = session.mobileTxBytesDelta.coerceAtLeast(0L)
        val safeSplitSum = if (Long.MAX_VALUE - safeRx >= safeTx) safeRx + safeTx else Long.MAX_VALUE
        val safeBytes = maxOf(session.mobileBytesDelta.coerceAtLeast(0L), safeSplitSum)
        val safeHotspotSeconds = session.hotspotActiveSeconds.coerceAtLeast(0L)
        val safeChargingSource = session.chargingSource
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .trim()
            .take(32)
        val safeStartBattery = if (session.startBatteryPercent >= 0) {
            session.startBatteryPercent.coerceIn(0, 100)
        } else {
            -1
        }
        val safeEndBattery = if (session.endBatteryPercent >= 0) {
            session.endBatteryPercent.coerceIn(0, 100)
        } else {
            -1
        }
        val normalizedSession = session.copy(
            vehicleMac = normalizedMac,
            vehicleName = normalizedName,
            startedAt = safeStart,
            endedAt = safeEnd,
            durationSeconds = safeDuration,
            mobileBytesDelta = safeBytes,
            startBatteryPercent = safeStartBattery,
            endBatteryPercent = safeEndBattery,
            endReason = SessionEndReason.fromName(session.endReason).name,
            mobileRxBytesDelta = safeRx,
            mobileTxBytesDelta = safeTx,
            hotspotActiveSeconds = safeHotspotSeconds,
            chargingSource = safeChargingSource
        )
        return dao.insertSessionAndUpdateVehicle(normalizedSession)
    }

    suspend fun deleteSession(sessionId: Long) = dao.deleteSession(sessionId)

    suspend fun clearAllSessions() = dao.clearAllSessions()

    companion object {
        private val COLON_MAC_REGEX = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
        private val DASH_MAC_REGEX = Regex("^([0-9A-F]{2}-){5}[0-9A-F]{2}$")

        fun normalizeMac(mac: String): String {
            val trimmed = mac.trim().uppercase()
            return if (DASH_MAC_REGEX.matches(trimmed)) {
                trimmed.replace('-', ':')
            } else {
                trimmed
            }
        }

        fun isValidMacAddress(mac: String): Boolean {
            return COLON_MAC_REGEX.matches(normalizeMac(mac))
        }

        fun sanitizeDisplayName(name: String, fallback: String = "Vehicle"): String {
            val collapsed = name
                .replace('\n', ' ')
                .replace('\r', ' ')
                .replace('\t', ' ')
                .trim()
            return if (collapsed.isBlank()) {
                fallback
            } else {
                collapsed.take(VehicleProfile.MAX_DISPLAY_NAME_LENGTH)
            }
        }

        fun normalizeVehicleProfile(profile: VehicleProfile): VehicleProfile {
            val normalizedMac = normalizeMac(profile.macAddress)
            return profile.copy(
                macAddress = normalizedMac,
                displayName = sanitizeDisplayName(profile.displayName, fallback = "Vehicle"),
                vehicleCategory = VehicleCategory.fromName(profile.vehicleCategory).name,
                gracePeriodSeconds = profile.gracePeriodSeconds.coerceIn(
                    VehicleProfile.MIN_GRACE_SECONDS,
                    VehicleProfile.MAX_GRACE_SECONDS
                ),
                customBatteryFloorPercent = profile.customBatteryFloorPercent?.coerceIn(
                    VehicleProfile.MIN_BATTERY_FLOOR,
                    VehicleProfile.MAX_BATTERY_FLOOR
                ),
                quietStartHour = profile.quietStartHour.coerceIn(
                    VehicleProfile.MIN_HOUR,
                    VehicleProfile.MAX_HOUR
                ),
                quietEndHour = profile.quietEndHour.coerceIn(
                    VehicleProfile.MIN_HOUR,
                    VehicleProfile.MAX_HOUR
                ),
                totalSessions = profile.totalSessions.coerceAtLeast(0)
            )
        }

        fun computeHistorySummary(sessions: List<DriveSession>): HistorySummary {
            if (sessions.isEmpty()) return HistorySummary()
            var totalDuration = 0L
            var totalBytes = 0L
            var totalRx = 0L
            var totalTx = 0L
            var totalHotspotSeconds = 0L
            var validBatterySum = 0L
            var validBatteryCount = 0
            var handsFree = 0
            var charging = 0

            for (session in sessions) {
                totalDuration += session.durationSeconds.coerceAtLeast(0L)
                val sessionBytes = session.effectiveMobileBytes
                totalBytes = if (Long.MAX_VALUE - totalBytes >= sessionBytes) totalBytes + sessionBytes else Long.MAX_VALUE
                val rx = session.mobileRxBytesDelta.coerceAtLeast(0L)
                val tx = session.mobileTxBytesDelta.coerceAtLeast(0L)
                totalRx = if (Long.MAX_VALUE - totalRx >= rx) totalRx + rx else Long.MAX_VALUE
                totalTx = if (Long.MAX_VALUE - totalTx >= tx) totalTx + tx else Long.MAX_VALUE
                totalHotspotSeconds += session.effectiveHotspotSeconds
                if (session.hasValidBatteryTelemetry) {
                    validBatterySum += session.batteryDeltaPercent.toLong()
                    validBatteryCount++
                }
                if (session.hotspotAutoToggled) handsFree++
                if (session.wasCharging) charging++
            }

            val avgDelta = if (validBatteryCount == 0) {
                0
            } else {
                (validBatterySum.toDouble() / validBatteryCount.toDouble()).roundToInt()
            }
            val avgDuration = totalDuration / sessions.size.toLong()

            return HistorySummary(
                totalDrives = sessions.size,
                totalDurationSeconds = totalDuration,
                totalMobileBytes = totalBytes,
                averageBatteryDeltaPercent = avgDelta,
                averageDurationSeconds = avgDuration,
                handsFreeCount = handsFree,
                chargingSessionCount = charging,
                totalRxBytes = totalRx,
                totalTxBytes = totalTx,
                totalHotspotSeconds = totalHotspotSeconds
            )
        }
    }
}
