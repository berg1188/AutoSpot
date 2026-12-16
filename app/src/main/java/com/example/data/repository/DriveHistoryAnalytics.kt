package com.example.data.repository

import com.example.data.model.DriveSession
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

enum class HistoryTimeRange(val label: String, val days: Int?) {
    LAST_7_DAYS("7D", 7),
    LAST_30_DAYS("30D", 30),
    ALL_TIME("All", null)
}

data class DailyDriveBucket(
    val dayKey: Long,
    val shortDayLabel: String,
    val fullDateLabel: String,
    val totalBytes: Long,
    val rxBytes: Long,
    val txBytes: Long,
    val totalDurationSeconds: Long,
    val hotspotActiveSeconds: Long,
    val driveCount: Int,
    val netBatteryDeltaPercent: Int?,
    val sessions: List<DriveSession>
)

data class DailyChartBar(
    val dayKey: Long,
    val axisLabel: String,
    val fullDateLabel: String,
    val totalBytes: Long,
    val driveCount: Int,
    val isToday: Boolean
)

object DriveHistoryAnalytics {

    fun startOfDayEpochMs(
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMs.coerceAtLeast(0L)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun shiftCalendarDays(
        dayStartEpochMs: Long,
        deltaDays: Int,
        timeZone: TimeZone
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = dayStartEpochMs
            add(Calendar.DAY_OF_YEAR, deltaDays)
        }
        return startOfDayEpochMs(cal.timeInMillis, timeZone)
    }

    fun filterByRange(
        sessions: List<DriveSession>,
        range: HistoryTimeRange,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<DriveSession> {
        val days = range.days ?: return sessions
        val todayStart = startOfDayEpochMs(nowEpochMs, timeZone)
        val cutoffStart = shiftCalendarDays(todayStart, -(days - 1), timeZone)
        return sessions.filter { it.startedAt >= cutoffStart }
    }

    fun groupByDay(
        sessions: List<DriveSession>,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<DailyDriveBucket> {
        if (sessions.isEmpty()) return emptyList()
        val todayKey = startOfDayEpochMs(nowEpochMs, timeZone)
        val yesterdayKey = shiftCalendarDays(todayKey, -1, timeZone)

        val dateHeaderFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }
        val shortAxisFmt = SimpleDateFormat("MMM d", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }

        val grouped = sessions.groupBy { startOfDayEpochMs(it.startedAt, timeZone) }
        return grouped.entries
            .sortedByDescending { it.key }
            .map { (dayKey, daySessions) ->
                val sortedSessions = daySessions.sortedByDescending { it.startedAt }
                var totalBytes = 0L
                var rxBytes = 0L
                var txBytes = 0L
                var totalDuration = 0L
                var hotspotSeconds = 0L
                var batteryDeltaSum = 0
                var validBatteryCount = 0

                for (s in sortedSessions) {
                    val bytes = s.effectiveMobileBytes
                    totalBytes = if (Long.MAX_VALUE - totalBytes >= bytes) totalBytes + bytes else Long.MAX_VALUE
                    val rx = s.mobileRxBytesDelta.coerceAtLeast(0L)
                    val tx = s.mobileTxBytesDelta.coerceAtLeast(0L)
                    rxBytes = if (Long.MAX_VALUE - rxBytes >= rx) rxBytes + rx else Long.MAX_VALUE
                    txBytes = if (Long.MAX_VALUE - txBytes >= tx) txBytes + tx else Long.MAX_VALUE
                    totalDuration += s.durationSeconds.coerceAtLeast(0L)
                    hotspotSeconds += s.effectiveHotspotSeconds
                    if (s.hasValidBatteryTelemetry) {
                        batteryDeltaSum += s.batteryDeltaPercent
                        validBatteryCount++
                    }
                }

                val netBattery = if (validBatteryCount > 0) {
                    batteryDeltaSum
                } else {
                    null
                }

                val fullLabel = when (dayKey) {
                    todayKey -> "Today"
                    yesterdayKey -> "Yesterday"
                    else -> dateHeaderFmt.format(Date(dayKey))
                }
                val shortLabel = when (dayKey) {
                    todayKey -> "Today"
                    yesterdayKey -> "Yest"
                    else -> shortAxisFmt.format(Date(dayKey))
                }

                DailyDriveBucket(
                    dayKey = dayKey,
                    shortDayLabel = shortLabel,
                    fullDateLabel = fullLabel,
                    totalBytes = totalBytes,
                    rxBytes = rxBytes,
                    txBytes = txBytes,
                    totalDurationSeconds = totalDuration,
                    hotspotActiveSeconds = hotspotSeconds,
                    driveCount = sortedSessions.size,
                    netBatteryDeltaPercent = netBattery,
                    sessions = sortedSessions
                )
            }
    }

    fun buildChartBars(
        sessions: List<DriveSession>,
        range: HistoryTimeRange,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<DailyChartBar> {
        val todayKey = startOfDayEpochMs(nowEpochMs, timeZone)
        val yesterdayKey = shiftCalendarDays(todayKey, -1, timeZone)
        val bucketsByKey = groupByDay(sessions, nowEpochMs, timeZone).associateBy { it.dayKey }

        val weekdayFmt = SimpleDateFormat("EEE", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }
        val monthDayFmt = SimpleDateFormat("MMM d", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }
        val fullDateFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }

        return when (range) {
            HistoryTimeRange.LAST_7_DAYS -> {
                (6 downTo 0).map { offset ->
                    val key = shiftCalendarDays(todayKey, -offset, timeZone)
                    val bucket = bucketsByKey[key]
                    val isToday = key == todayKey
                    val axis = if (isToday) "Today" else weekdayFmt.format(Date(key))
                    val full = when (key) {
                        todayKey -> "Today"
                        yesterdayKey -> "Yesterday"
                        else -> fullDateFmt.format(Date(key))
                    }
                    DailyChartBar(
                        dayKey = key,
                        axisLabel = axis,
                        fullDateLabel = full,
                        totalBytes = bucket?.totalBytes ?: 0L,
                        driveCount = bucket?.driveCount ?: 0,
                        isToday = isToday
                    )
                }
            }

            HistoryTimeRange.LAST_30_DAYS -> {
                (29 downTo 0).map { offset ->
                    val key = shiftCalendarDays(todayKey, -offset, timeZone)
                    val bucket = bucketsByKey[key]
                    val isToday = key == todayKey
                    val axis = if (isToday) "Today" else monthDayFmt.format(Date(key))
                    val full = when (key) {
                        todayKey -> "Today"
                        yesterdayKey -> "Yesterday"
                        else -> fullDateFmt.format(Date(key))
                    }
                    DailyChartBar(
                        dayKey = key,
                        axisLabel = axis,
                        fullDateLabel = full,
                        totalBytes = bucket?.totalBytes ?: 0L,
                        driveCount = bucket?.driveCount ?: 0,
                        isToday = isToday
                    )
                }
            }

            HistoryTimeRange.ALL_TIME -> {
                bucketsByKey.values
                    .sortedByDescending { it.dayKey }
                    .take(14)
                    .sortedBy { it.dayKey }
                    .map { bucket ->
                        DailyChartBar(
                            dayKey = bucket.dayKey,
                            axisLabel = bucket.shortDayLabel,
                            fullDateLabel = bucket.fullDateLabel,
                            totalBytes = bucket.totalBytes,
                            driveCount = bucket.driveCount,
                            isToday = bucket.dayKey == todayKey
                        )
                    }
            }
        }
    }

    fun computeTodayStats(
        sessions: List<DriveSession>,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): DailyDriveBucket? {
        if (sessions.isEmpty()) return null
        val todayKey = startOfDayEpochMs(nowEpochMs, timeZone)
        return groupByDay(sessions, nowEpochMs, timeZone).firstOrNull { it.dayKey == todayKey }
    }
}
