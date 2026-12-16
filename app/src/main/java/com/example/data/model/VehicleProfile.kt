package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class VehicleCategory(val label: String) {
    EV("Electric Vehicle"),
    SEDAN("Sedan"),
    SUV("SUV / Crossover"),
    TRUCK("Truck / Van");

    companion object {
        fun fromName(name: String): VehicleCategory =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: EV
    }
}

@Entity(tableName = "vehicle_profiles")
data class VehicleProfile(
    @PrimaryKey
    val macAddress: String,
    val displayName: String,
    val vehicleCategory: String = VehicleCategory.EV.name,
    val isEnabled: Boolean = true,
    val gracePeriodSeconds: Int = 10,
    val requireCharging: Boolean = false,
    val customBatteryFloorPercent: Int? = null,
    val quietHoursEnabled: Boolean = false,
    val quietStartHour: Int = 23,
    val quietEndHour: Int = 6,
    val lastConnectedAt: Long? = null,
    val totalSessions: Int = 0
) {
    val categoryEnum: VehicleCategory
        get() = VehicleCategory.fromName(vehicleCategory)

    companion object {
        const val MIN_GRACE_SECONDS = 0
        const val MAX_GRACE_SECONDS = 120
        const val MIN_BATTERY_FLOOR = 10
        const val MAX_BATTERY_FLOOR = 50
        const val MIN_HOUR = 0
        const val MAX_HOUR = 23
        const val MAX_DISPLAY_NAME_LENGTH = 60
    }
}
