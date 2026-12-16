package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class SessionEndReason(val label: String) {
    AUTO_OFF_GRACE("Auto-Off"),
    MANUAL_OFF("Turned Off Manually"),
    BATTERY_GUARDRAIL("Battery Protection"),
    DISCONNECTED("Car Disconnected"),
    SERVICE_STOPPED("Auto-Start Paused");

    companion object {
        fun fromName(name: String): SessionEndReason =
            entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: DISCONNECTED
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
    val endReason: String = SessionEndReason.AUTO_OFF_GRACE.name,
    val mobileRxBytesDelta: Long = 0L,
    val mobileTxBytesDelta: Long = 0L,
    val hotspotActiveSeconds: Long = 0L,
    val chargingSource: String = ""
) {
    val hasValidBatteryTelemetry: Boolean
        get() = startBatteryPercent in 0..100 && endBatteryPercent in 0..100

    val batteryDeltaPercent: Int
        get() = if (hasValidBatteryTelemetry) endBatteryPercent - startBatteryPercent else 0

    val endReasonEnum: SessionEndReason
        get() = SessionEndReason.fromName(endReason)

    val effectiveHotspotSeconds: Long
        get() = if (hotspotActiveSeconds > 0L) hotspotActiveSeconds else durationSeconds.coerceAtLeast(0L)

    val hasSplitTrafficTelemetry: Boolean
        get() = mobileRxBytesDelta > 0L || mobileTxBytesDelta > 0L

    val effectiveMobileBytes: Long
        get() {
            val rx = mobileRxBytesDelta.coerceAtLeast(0L)
            val tx = mobileTxBytesDelta.coerceAtLeast(0L)
            val splitSum = if (Long.MAX_VALUE - rx >= tx) rx + tx else Long.MAX_VALUE
            return maxOf(mobileBytesDelta.coerceAtLeast(0L), splitSum)
        }

    val averageBytesPerMinute: Long
        get() {
            val secs = effectiveHotspotSeconds
            val bytes = effectiveMobileBytes
            if (secs <= 0L || bytes <= 0L) return 0L
            return ((bytes.toDouble() * 60.0) / secs.toDouble()).toLong().coerceAtLeast(0L)
        }
}
