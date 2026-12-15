package com.example.data.repository

import com.example.data.local.AutoSpotDao
import com.example.data.local.GuardrailPreferencesStore
import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.VehicleProfile
import kotlinx.coroutines.flow.Flow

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

object GuardrailEvaluator {
    fun evaluate(
        vehicle: VehicleProfile,
        settings: GuardrailSettings,
        batteryPercent: Int,
        isCharging: Boolean,
        currentHourOfDay: Int
    ): GuardrailEvaluation {
        if (!vehicle.isEnabled) {
            return GuardrailEvaluation.Blocked(
                reason = "${vehicle.displayName} automation is paused",
                code = GuardrailBlockCode.VEHICLE_DISABLED
            )
        }

        if (vehicle.quietHoursEnabled && isWithinQuietHours(currentHourOfDay, vehicle.quietStartHour, vehicle.quietEndHour)) {
            return GuardrailEvaluation.Blocked(
                reason = "Quiet hours active (${formatHour(vehicle.quietStartHour)}–${formatHour(vehicle.quietEndHour)})",
                code = GuardrailBlockCode.QUIET_HOURS
            )
        }

        if (vehicle.requireCharging && !isCharging) {
            return GuardrailEvaluation.Blocked(
                reason = "Waiting for car charger (Require Charging is ON)",
                code = GuardrailBlockCode.REQUIRE_CHARGING
            )
        }

        val effectiveFloor = vehicle.customBatteryFloorPercent ?: settings.globalBatteryFloorPercent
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
        val h = hour.coerceIn(0, 23)
        val s = startHour.coerceIn(0, 23)
        val e = endHour.coerceIn(0, 23)
        if (s == e) return false
        return if (s < e) {
            h in s until e
        } else {
            h >= s || h < e
        }
    }

    private fun formatHour(hour: Int): String {
        val normalized = hour.coerceIn(0, 23)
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

    suspend fun getAllVehiclesOnce(): List<VehicleProfile> = dao.getAllVehiclesOnce()

    suspend fun getVehicleByMac(mac: String): VehicleProfile? = dao.getVehicleByMac(mac)

    suspend fun upsertVehicle(profile: VehicleProfile) = dao.upsertVehicle(profile)

    suspend fun updateVehicle(profile: VehicleProfile) = dao.updateVehicle(profile)

    suspend fun deleteVehicle(mac: String) = dao.deleteVehicle(mac)

    suspend fun recordSession(session: DriveSession): Long {
        val id = dao.insertSession(session)
        dao.markVehicleSessionRecorded(session.vehicleMac, session.endedAt)
        return id
    }

    suspend fun deleteSession(sessionId: Long) = dao.deleteSession(sessionId)

    suspend fun clearAllSessions() = dao.clearAllSessions()
}
