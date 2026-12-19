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

data class BillingCycleSummary(
    val cycleStartMs: Long,
    val cycleEndExclusiveMs: Long,
    val cycleLabel: String,
    val cycleStartDay: Int,
    val totalBytes: Long,
    val rxBytes: Long,
    val txBytes: Long,
    val driveCount: Int,
    val hotspotActiveSeconds: Long,
    val daysElapsed: Int,
    val totalDaysInCycle: Int,
    val daysRemaining: Int,
    val previousCycleBytes: Long,
    val previousCycleDriveCount: Int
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

    private fun cycleAnchorStartMs(
        year: Int,
        month: Int,
        desiredDay: Int,
        timeZone: TimeZone
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            clear()
            this.timeZone = timeZone
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        cal.set(Calendar.DAY_OF_MONTH, desiredDay.coerceIn(1, maxDay))
        return startOfDayEpochMs(cal.timeInMillis, timeZone)
    }

    private fun shiftMonthAnchorMs(
        year: Int,
        month: Int,
        monthDelta: Int,
        desiredDay: Int,
        timeZone: TimeZone
    ): Long {
        // Step from day 1 before adjusting month so day 29-31 never overflows into the following month.
        val cal = Calendar.getInstance(timeZone).apply {
            clear()
            this.timeZone = timeZone
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, monthDelta)
        }
        return cycleAnchorStartMs(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH),
            desiredDay = desiredDay,
            timeZone = timeZone
        )
    }

    private fun calendarDaysBetween(
        startDayMs: Long,
        endDayMs: Long,
        timeZone: TimeZone
    ): Int {
        val start = startOfDayEpochMs(startDayMs, timeZone)
        val end = startOfDayEpochMs(endDayMs, timeZone)
        if (end <= start) return 0
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = start
        }
        var days = 0
        while (startOfDayEpochMs(cal.timeInMillis, timeZone) < end && days < 400) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
            days++
        }
        return days
    }

    fun computeBillingCycleSummary(
        sessions: List<DriveSession>,
        cycleStartDay: Int = 1,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): BillingCycleSummary {
        val clampedDay = cycleStartDay.coerceIn(1, 31)
        val todayStart = startOfDayEpochMs(nowEpochMs, timeZone)
        val todayCal = Calendar.getInstance(timeZone).apply {
            timeInMillis = todayStart
        }
        val year = todayCal.get(Calendar.YEAR)
        val month = todayCal.get(Calendar.MONTH)
        val thisMonthAnchor = cycleAnchorStartMs(year, month, clampedDay, timeZone)

        val prevStart: Long
        val currentStart: Long
        val nextStart: Long
        if (todayStart >= thisMonthAnchor) {
            currentStart = thisMonthAnchor
            nextStart = shiftMonthAnchorMs(year, month, 1, clampedDay, timeZone)
            prevStart = shiftMonthAnchorMs(year, month, -1, clampedDay, timeZone)
        } else {
            currentStart = shiftMonthAnchorMs(year, month, -1, clampedDay, timeZone)
            nextStart = thisMonthAnchor
            prevStart = shiftMonthAnchorMs(year, month, -2, clampedDay, timeZone)
        }

        val lastDayInclusive = shiftCalendarDays(nextStart, -1, timeZone)
        val labelFmt = SimpleDateFormat("MMM d", Locale.getDefault()).apply {
            this.timeZone = timeZone
        }
        val cycleLabel = "${labelFmt.format(Date(currentStart))} – ${labelFmt.format(Date(lastDayInclusive))}"

        var totalBytes = 0L
        var rxBytes = 0L
        var txBytes = 0L
        var driveCount = 0
        var hotspotSeconds = 0L
        var prevBytes = 0L
        var prevDriveCount = 0

        for (session in sessions) {
            val startedAt = session.startedAt
            val bytes = session.effectiveMobileBytes
            if (startedAt >= currentStart && startedAt < nextStart) {
                totalBytes = if (Long.MAX_VALUE - totalBytes >= bytes) totalBytes + bytes else Long.MAX_VALUE
                val rx = session.mobileRxBytesDelta.coerceAtLeast(0L)
                val tx = session.mobileTxBytesDelta.coerceAtLeast(0L)
                rxBytes = if (Long.MAX_VALUE - rxBytes >= rx) rxBytes + rx else Long.MAX_VALUE
                txBytes = if (Long.MAX_VALUE - txBytes >= tx) txBytes + tx else Long.MAX_VALUE
                hotspotSeconds += session.effectiveHotspotSeconds
                driveCount++
            } else if (startedAt >= prevStart && startedAt < currentStart) {
                prevBytes = if (Long.MAX_VALUE - prevBytes >= bytes) prevBytes + bytes else Long.MAX_VALUE
                prevDriveCount++
            }
        }

        val totalDaysInCycle = calendarDaysBetween(currentStart, nextStart, timeZone).coerceAtLeast(1)
        val daysRemaining = calendarDaysBetween(todayStart, nextStart, timeZone).coerceAtLeast(1)
        val daysElapsed = (calendarDaysBetween(currentStart, todayStart, timeZone) + 1)
            .coerceIn(1, totalDaysInCycle)

        return BillingCycleSummary(
            cycleStartMs = currentStart,
            cycleEndExclusiveMs = nextStart,
            cycleLabel = cycleLabel,
            cycleStartDay = clampedDay,
            totalBytes = totalBytes,
            rxBytes = rxBytes,
            txBytes = txBytes,
            driveCount = driveCount,
            hotspotActiveSeconds = hotspotSeconds,
            daysElapsed = daysElapsed,
            totalDaysInCycle = totalDaysInCycle,
            daysRemaining = daysRemaining,
            previousCycleBytes = prevBytes,
            previousCycleDriveCount = prevDriveCount
        )
    }
}
