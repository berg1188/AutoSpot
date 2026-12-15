package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class SessionEndReason(val label: String) {
    AUTO_OFF_GRACE("Auto-Off After Grace"),
    MANUAL_OFF("Manually Ended"),
    BATTERY_GUARDRAIL("Paused by Battery Floor"),
    DISCONNECTED("Vehicle Disconnected"),
    SERVICE_STOPPED("Monitor Paused");

    companion object {
        fun fromName(name: String): SessionEndReason =
            entries.firstOrNull { it.name == name } ?: DISCONNECTED
    }
}

@Entity(tableName = "drive_sessions")
data class DriveSession(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val vehicleMac: String,
    val vehicleName: String,
    val startedAt: Long,
    val endedAt: Long,
    val durationSeconds: Long,
    val mobileBytesDelta: Long,
    val startBatteryPercent: Int,
    val endBatteryPercent: Int,
    val wasCharging: Boolean,
    val hotspotAutoToggled: Boolean,
    val endReason: String = SessionEndReason.AUTO_OFF_GRACE.name
) {
    val batteryDeltaPercent: Int
        get() = endBatteryPercent - startBatteryPercent

    val endReasonEnum: SessionEndReason
        get() = SessionEndReason.fromName(endReason)
}
