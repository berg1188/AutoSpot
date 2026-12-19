package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.data.repository.BillingCycleSummary
import com.example.data.repository.DailyChartBar
import com.example.data.repository.DriveHistoryAnalytics
import com.example.data.repository.HistoryTimeRange
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.formatBatteryPercent
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDataRate
import com.example.ui.components.formatDuration
import com.example.ui.components.formatShortBytes
import com.example.ui.components.formatTimeRange
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetryMediumStyle
import com.example.ui.theme.TelemetrySmallStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    state: AutoSpotUiState,
    onDeleteSession: (Long) -> Unit,
    onClearAllSessions: () -> Unit,
    onUpdateMonthlyTracker: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val semantic = LocalAutoSpotColors.current
    var selectedVehicleFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var userSelectedRange by rememberSaveable { mutableStateOf<HistoryTimeRange?>(null) }
    var selectedDayKey by rememberSaveable { mutableStateOf<Long?>(null) }
    var showClearDialog by remember { mutableStateOf(false) }
    var showMonthlyTrackerDialog by remember { mutableStateOf(false) }

    val vehicleNames by remember(state.sessions) {
        derivedStateOf {
            state.sessions.map { it.vehicleName }.distinct().sorted()
        }
    }

    val effectiveVehicleFilter = remember(vehicleNames, selectedVehicleFilter) {
        if (vehicleNames.size > 1 && selectedVehicleFilter != null && selectedVehicleFilter in vehicleNames) {
            selectedVehicleFilter
        } else {
            null
        }
    }

    LaunchedEffect(vehicleNames) {
        if (selectedVehicleFilter != null && (vehicleNames.size <= 1 || selectedVehicleFilter !in vehicleNames)) {
            selectedVehicleFilter = null
        }
    }

    val carFilteredSessions by remember(state.sessions, effectiveVehicleFilter) {
        derivedStateOf {
            if (effectiveVehicleFilter == null) {
                state.sessions
            } else {
                state.sessions.filter { it.vehicleName == effectiveVehicleFilter }
            }
        }
    }

    val monthlyCycleSummary by remember(state.sessions, state.settings.billingCycleStartDay) {
        derivedStateOf {
            DriveHistoryAnalytics.computeBillingCycleSummary(
                sessions = state.sessions,
                cycleStartDay = state.settings.billingCycleStartDay
            )
        }
    }

    val effectiveRange by remember(carFilteredSessions, userSelectedRange) {
        derivedStateOf {
            userSelectedRange ?: if (
                carFilteredSessions.isNotEmpty() &&
                DriveHistoryAnalytics.filterByRange(carFilteredSessions, HistoryTimeRange.LAST_7_DAYS).isEmpty()
            ) {
                HistoryTimeRange.ALL_TIME
            } else {
                HistoryTimeRange.LAST_7_DAYS
            }
        }
    }

    val rangeFilteredSessions by remember(carFilteredSessions, effectiveRange) {
        derivedStateOf {
            DriveHistoryAnalytics.filterByRange(carFilteredSessions, effectiveRange)
        }
    }

    val chartBars by remember(rangeFilteredSessions, effectiveRange) {
        derivedStateOf {
            DriveHistoryAnalytics.buildChartBars(rangeFilteredSessions, effectiveRange)
        }
    }

    val dayBuckets by remember(rangeFilteredSessions) {
        derivedStateOf {
            DriveHistoryAnalytics.groupByDay(rangeFilteredSessions)
        }
    }

    LaunchedEffect(dayBuckets) {
        if (selectedDayKey != null && dayBuckets.none { it.dayKey == selectedDayKey }) {
            selectedDayKey = null
        }
    }

    val visibleBuckets by remember(dayBuckets, selectedDayKey) {
        derivedStateOf {
            val dayKey = selectedDayKey
            if (dayKey == null) dayBuckets else dayBuckets.filter { it.dayKey == dayKey }
        }
    }

    val periodBytes by remember(rangeFilteredSessions) {
        derivedStateOf { rangeFilteredSessions.sumOf { it.effectiveMobileBytes } }
    }
    val periodHotspotSeconds by remember(rangeFilteredSessions) {
        derivedStateOf { rangeFilteredSessions.sumOf { it.effectiveHotspotSeconds } }
    }
    val dailyAverageBytes by remember(dayBuckets, periodBytes) {
        derivedStateOf {
            if (dayBuckets.isEmpty()) 0L else periodBytes / dayBuckets.size.toLong()
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "history_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = "Drive History",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = effectiveVehicleFilter?.let { "Hotspot usage for $it" }
                            ?: "Daily hotspot data & per-drive breakdown",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (state.sessions.isNotEmpty()) {
                    IconButton(
                        onClick = { showClearDialog = true },
                        modifier = Modifier.testTag("clear_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = stringResource(R.string.action_clear_history)
                        )
                    }
                }
            }
        }

        // Informational Monthly Hotspot Data Tracker (never cuts off or limits hotspot)
        if (state.sessions.isNotEmpty()) {
            item(key = "history_monthly_tracker") {
                MonthlyCycleCard(
                    summary = monthlyCycleSummary,
                    monthlyBudgetGb = state.settings.monthlyDataBudgetGb,
                    onEditClick = { showMonthlyTrackerDialog = true }
                )
            }
        }

        // Range Chips + Optional Car Filter Chips
        if (state.sessions.isNotEmpty()) {
            item(key = "history_filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HistoryTimeRange.entries.forEach { range ->
                            val tag = when (range) {
                                HistoryTimeRange.LAST_7_DAYS -> "history_range_7d"
                                HistoryTimeRange.LAST_30_DAYS -> "history_range_30d"
                                HistoryTimeRange.ALL_TIME -> "history_range_all"
                            }
                            FilterChip(
                                selected = effectiveRange == range,
                                onClick = {
                                    userSelectedRange = range
                                    selectedDayKey = null
                                },
                                label = { Text(range.label) },
                                modifier = Modifier.testTag(tag)
                            )
                        }
                    }

                    if (vehicleNames.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item(key = "filter_all") {
                                FilterChip(
                                    selected = effectiveVehicleFilter == null,
                                    onClick = {
                                        selectedVehicleFilter = null
                                        selectedDayKey = null
                                    },
                                    label = { Text("All Cars", maxLines = 1) },
                                    modifier = Modifier.testTag("filter_all_vehicles")
                                )
                            }
                            items(vehicleNames, key = { it }) { name ->
                                FilterChip(
                                    selected = effectiveVehicleFilter == name,
                                    onClick = {
                                        selectedVehicleFilter = if (effectiveVehicleFilter == name) null else name
                                        selectedDayKey = null
                                    },
                                    label = {
                                        Text(
                                            text = name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag("filter_vehicle_$name")
                                )
                            }
                        }
                    }
                }
            }
        }

        // Daily Hotspot Usage Chart Card
        if (rangeFilteredSessions.isNotEmpty()) {
            item(key = "history_daily_chart") {
                DailyUsageChartCard(
                    bars = chartBars,
                    range = effectiveRange,
                    periodTotalBytes = periodBytes,
                    periodDriveCount = rangeFilteredSessions.size,
                    periodHotspotSeconds = periodHotspotSeconds,
                    dailyAvgBytes = dailyAverageBytes,
                    selectedDayKey = selectedDayKey,
                    onSelectDay = { clickedKey ->
                        selectedDayKey = if (selectedDayKey == clickedKey) null else clickedKey
                    }
                )
            }
        }

        // Active Day Filter Chip
        selectedDayKey?.let { activeDayKey ->
            val matchingDay = dayBuckets.firstOrNull { it.dayKey == activeDayKey }
            if (matchingDay != null) {
                item(key = "active_day_filter_chip") {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(100.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(100.dp))
                            .clickable { selectedDayKey = null }
                            .testTag("selected_day_filter_chip")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Showing ${matchingDay.fullDateLabel} • ${formatBytes(matchingDay.totalBytes)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear day filter",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        if (visibleBuckets.isEmpty()) {
            item(key = "history_empty_state") {
                Card(
                    shape = RoundedCornerShape(26.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("history_empty_state_card")
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_autospot_hero),
                            contentDescription = stringResource(R.string.cd_ev_hero_artwork),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp)
                                .clip(RoundedCornerShape(18.dp))
                        )
                        StatusPill(
                            label = if (state.settings.monitoringEnabled) "Ready for Next Drive" else "Auto-Start Paused",
                            contentColor = if (state.settings.monitoringEnabled) semantic.success else semantic.warning,
                            containerColor = if (state.settings.monitoringEnabled) semantic.successContainer else semantic.warningContainer,
                            icon = Icons.Default.Shield
                        )
                        Text(
                            text = if (state.sessions.isEmpty()) {
                                "No hotspot drives yet"
                            } else {
                                "No drives in ${effectiveRange.label}"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (state.sessions.isEmpty()) {
                                "Once your phone connects to a saved car, every hotspot drive will appear here with a daily usage chart and per-drive breakdown."
                            } else {
                                "Try selecting All above to see earlier drives."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            visibleBuckets.forEach { bucket ->
                item(key = "day_header_${bucket.dayKey}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("day_header_${bucket.dayKey}"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = bucket.fullDateLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        val driveWord = if (bucket.driveCount == 1) "drive" else "drives"
                        val batteryNote = bucket.netBatteryDeltaPercent?.let { delta ->
                            val sign = if (delta > 0) "+$delta%" else "$delta%"
                            " • $sign"
                        }.orEmpty()
                        Text(
                            text = "${formatShortBytes(bucket.totalBytes)} • ${bucket.driveCount} $driveWord • ${formatDuration(bucket.hotspotActiveSeconds)}$batteryNote",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                items(bucket.sessions, key = { it.id }) { session ->
                    DriveSessionCard(
                        session = session,
                        onDelete = { onDeleteSession(session.id) }
                    )
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear all drive history?") },
            text = { Text("This removes all saved hotspot drive logs from your phone. Your saved cars stay untouched.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearAllSessions()
                        showClearDialog = false
                    },
                    modifier = Modifier.testTag("confirm_clear_history_button")
                ) {
                    Text("Clear All", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showMonthlyTrackerDialog) {
        MonthlyTrackerDialog(
            initialCycleStartDay = state.settings.billingCycleStartDay,
            initialBudgetGb = state.settings.monthlyDataBudgetGb,
            onDismiss = { showMonthlyTrackerDialog = false },
            onSave = { day, budgetGb ->
                onUpdateMonthlyTracker(day, budgetGb)
                showMonthlyTrackerDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MonthlyCycleCard(
    summary: BillingCycleSummary,
    monthlyBudgetGb: Int,
    onEditClick: () -> Unit
) {
    val semantic = LocalAutoSpotColors.current
    val title = if (summary.cycleStartDay == 1) "This Month" else "This Billing Cycle"
    val daysPill = if (summary.daysRemaining == 1) "Resets tomorrow" else "${summary.daysRemaining}d left"

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("monthly_tracker_card")
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = summary.cycleLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onEditClick,
                    modifier = Modifier.testTag("edit_monthly_tracker_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Edit monthly tracker",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatBytes(summary.totalBytes),
                    style = TelemetryMediumStyle,
                    color = MaterialTheme.colorScheme.onSurface
                )
                StatusPill(
                    label = daysPill,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            }

            if (monthlyBudgetGb > 0) {
                val budgetBytes = monthlyBudgetGb.toLong() * 1_073_741_824L
                val ratio = summary.totalBytes.toDouble() / budgetBytes.toDouble()
                val fraction = ratio.toFloat().coerceIn(0f, 1f)
                val percent = (ratio * 100.0).roundToInt()
                val barColor = if (fraction >= 0.8f) semantic.warning else MaterialTheme.colorScheme.primary

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        color = barColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(100.dp))
                            .testTag("monthly_budget_progress")
                    )
                    Text(
                        text = "${formatShortBytes(summary.totalBytes)} of $monthlyBudgetGb GB reference (${percent}%) · Tracking only",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "${summary.driveCount} ${if (summary.driveCount == 1) "drive" else "drives"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${formatDuration(summary.hotspotActiveSeconds)} active",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (summary.previousCycleDriveCount > 0) {
                    Text(
                        text = "Last cycle: ${formatShortBytes(summary.previousCycleBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MonthlyTrackerDialog(
    initialCycleStartDay: Int,
    initialBudgetGb: Int,
    onDismiss: () -> Unit,
    onSave: (cycleStartDay: Int, budgetGb: Int) -> Unit
) {
    var cycleDay by rememberSaveable {
        mutableIntStateOf(
            initialCycleStartDay.coerceIn(
                GuardrailSettings.MIN_BILLING_CYCLE_DAY,
                GuardrailSettings.MAX_BILLING_CYCLE_DAY
            )
        )
    }
    var budgetGb by rememberSaveable {
        mutableIntStateOf(
            initialBudgetGb.coerceIn(
                GuardrailSettings.MIN_MONTHLY_DATA_BUDGET_GB,
                GuardrailSettings.MAX_MONTHLY_DATA_BUDGET_GB
            )
        )
    }
    val budgetPresets = remember { listOf(0, 5, 15, 30, 50, 100) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("monthly_tracker_dialog"),
        title = { Text("Monthly Hotspot Tracker") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Billing cycle reset day",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(
                            onClick = {
                                cycleDay = (cycleDay - 1).coerceAtLeast(GuardrailSettings.MIN_BILLING_CYCLE_DAY)
                            },
                            enabled = cycleDay > GuardrailSettings.MIN_BILLING_CYCLE_DAY,
                            modifier = Modifier.testTag("cycle_day_minus")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Remove,
                                contentDescription = "Previous day"
                            )
                        }
                        Text(
                            text = "Day $cycleDay",
                            style = TelemetrySmallStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                cycleDay = (cycleDay + 1).coerceAtMost(GuardrailSettings.MAX_BILLING_CYCLE_DAY)
                            },
                            enabled = cycleDay < GuardrailSettings.MAX_BILLING_CYCLE_DAY,
                            modifier = Modifier.testTag("cycle_day_plus")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Next day"
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = cycleDay == 1,
                            onClick = { cycleDay = 1 },
                            label = { Text("1st") },
                            modifier = Modifier.testTag("cycle_day_preset_1")
                        )
                        FilterChip(
                            selected = cycleDay == 15,
                            onClick = { cycleDay = 15 },
                            label = { Text("15th") },
                            modifier = Modifier.testTag("cycle_day_preset_15")
                        )
                    }
                    Text(
                        text = "Day of the month your mobile plan resets.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Optional monthly reference",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        budgetPresets.forEach { preset ->
                            FilterChip(
                                selected = budgetGb == preset,
                                onClick = { budgetGb = preset },
                                label = { Text(if (preset == 0) "None" else "$preset GB") },
                                modifier = Modifier.testTag("budget_preset_$preset")
                            )
                        }
                    }
                    Text(
                        text = "Optional visual target only — AutoSpot never turns off or limits your hotspot.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(cycleDay, budgetGb) },
                modifier = Modifier.testTag("save_monthly_tracker_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DailyUsageChartCard(
    bars: List<DailyChartBar>,
    range: HistoryTimeRange,
    periodTotalBytes: Long,
    periodDriveCount: Int,
    periodHotspotSeconds: Long,
    dailyAvgBytes: Long,
    selectedDayKey: Long?,
    onSelectDay: (Long) -> Unit
) {
    val maxBytes = remember(bars) {
        bars.maxOfOrNull { it.totalBytes }?.coerceAtLeast(1L) ?: 1L
    }
    val showAllLabels = bars.size <= 14

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("daily_usage_chart_card")
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (range == HistoryTimeRange.ALL_TIME) "Total Hotspot Data" else "Last ${range.label} Hotspot Data",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = formatBytes(periodTotalBytes),
                        style = TelemetryMediumStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                StatusPill(
                    label = "Peak ${formatShortBytes(maxBytes)}",
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "$periodDriveCount ${if (periodDriveCount == 1) "drive" else "drives"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${formatDuration(periodHotspotSeconds)} active",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Avg ${formatShortBytes(dailyAvgBytes)}/day",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Interactive Daily Bar Chart
            if (bars.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(118.dp)
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (bars.size > 16) 2.dp else 6.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    bars.forEachIndexed { idx, bar ->
                        val isSelected = selectedDayKey == bar.dayKey
                        val fraction = if (bar.totalBytes <= 0L) {
                            0f
                        } else {
                            (bar.totalBytes.toFloat() / maxBytes.toFloat()).coerceIn(0.08f, 1f)
                        }
                        val animatedFraction by animateFloatAsState(
                            targetValue = fraction,
                            animationSpec = tween(durationMillis = 380),
                            label = "day_bar_${bar.dayKey}"
                        )
                        val barColor = when {
                            isSelected -> MaterialTheme.colorScheme.primary
                            selectedDayKey != null -> MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                            bar.isToday -> MaterialTheme.colorScheme.primary
                            bar.totalBytes > 0L -> MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        }

                        val showLabel = showAllLabels ||
                            idx == 0 ||
                            idx == bars.lastIndex ||
                            idx % 5 == 0

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = bar.driveCount > 0) {
                                    onSelectDay(bar.dayKey)
                                }
                                .semantics {
                                    contentDescription = "${bar.fullDateLabel}: ${formatBytes(bar.totalBytes)}, ${bar.driveCount} drives"
                                }
                                .testTag("chart_day_bar_${bar.dayKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Bottom
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                val barMod = if (bar.totalBytes > 0L) {
                                    Modifier
                                        .fillMaxWidth(if (bars.size > 16) 0.75f else 0.56f)
                                        .fillMaxHeight(animatedFraction)
                                } else {
                                    Modifier
                                        .fillMaxWidth(if (bars.size > 16) 0.65f else 0.45f)
                                        .height(4.dp)
                                }
                                Box(
                                    modifier = barMod
                                        .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                                        .background(barColor)
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (showLabel) bar.axisLabel else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected || bar.isToday) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            Text(
                text = "Estimated from phone cellular usage while hotspot is active. Tap any day to filter.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriveSessionCard(
    session: DriveSession,
    onDelete: () -> Unit
) {
    val semantic = LocalAutoSpotColors.current
    var expanded by rememberSaveable(session.id) { mutableStateOf(false) }

    val validBattery = session.hasValidBatteryTelemetry
    val delta = session.batteryDeltaPercent
    val batterySummary = if (validBattery) {
        val deltaText = if (delta > 0) "+$delta%" else "$delta%"
        "${formatBatteryPercent(session.startBatteryPercent)} → ${formatBatteryPercent(session.endBatteryPercent)} ($deltaText)"
    } else {
        "Battery unavailable"
    }

    val (reasonColor, reasonContainer, reasonIcon) = when (session.endReasonEnum) {
        SessionEndReason.AUTO_OFF_GRACE -> Triple(
            MaterialTheme.colorScheme.onSecondaryContainer,
            MaterialTheme.colorScheme.secondaryContainer,
            Icons.Default.Timer
        )
        SessionEndReason.BATTERY_GUARDRAIL -> Triple(
            semantic.warning,
            semantic.warningContainer,
            Icons.Default.BatteryAlert
        )
        SessionEndReason.MANUAL_OFF -> Triple(
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            Icons.Default.TouchApp
        )
        SessionEndReason.DISCONNECTED -> Triple(
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            Icons.Default.BluetoothDisabled
        )
        SessionEndReason.SERVICE_STOPPED -> Triple(
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            Icons.Default.PauseCircleOutline
        )
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(role = Role.Button) { expanded = !expanded }
            .testTag("session_card_${session.id}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = session.vehicleName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = formatTimeRange(session.startedAt, session.endedAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(
                        label = formatBytes(session.effectiveMobileBytes),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        icon = Icons.Default.DataUsage
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse drive details" else "Expand drive details",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = formatDuration(session.effectiveHotspotSeconds),
                    style = TelemetrySmallStyle,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = batterySummary,
                    style = TelemetrySmallStyle,
                    color = if (validBattery && delta >= 0) semantic.success else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Expandable Per-Drive Data & Telemetry Breakdown
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag("session_detail_${session.id}"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (session.hasSplitTrafficTelemetry) {
                                val total = session.effectiveMobileBytes.coerceAtLeast(1L)
                                val rxFraction = (session.mobileRxBytesDelta.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ArrowDownward,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "Down ${formatBytes(session.mobileRxBytesDelta)}",
                                            style = TelemetrySmallStyle,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ArrowUpward,
                                            contentDescription = null,
                                            tint = semantic.success,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "Up ${formatBytes(session.mobileTxBytesDelta)}",
                                            style = TelemetrySmallStyle,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(100.dp))
                                        .background(semantic.success.copy(alpha = 0.65f))
                                ) {
                                    if (rxFraction > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .fillMaxWidth(rxFraction)
                                                .background(MaterialTheme.colorScheme.primary)
                                        )
                                    }
                                }
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Speed,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Avg ${formatDataRate(session.averageBytesPerMinute)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                val powerLabel = session.chargingSource.ifBlank {
                                    if (session.wasCharging) "Charging" else "On Battery"
                                }
                                Text(
                                    text = "Power: $powerLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (session.durationSeconds > session.effectiveHotspotSeconds + 5L) {
                                    Text(
                                        text = "In car: ${formatDuration(session.durationSeconds)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (session.hotspotAutoToggled) {
                                StatusPill(
                                    label = "Hands-Free",
                                    contentColor = semantic.success,
                                    containerColor = semantic.successContainer,
                                    icon = Icons.Default.AutoAwesome
                                )
                            }
                            if (session.wasCharging) {
                                StatusPill(
                                    label = "Charged",
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    icon = Icons.Default.BatteryChargingFull
                                )
                            }
                            StatusPill(
                                label = session.endReasonEnum.label,
                                contentColor = reasonColor,
                                containerColor = reasonContainer,
                                icon = reasonIcon
                            )
                        }
                        TextButton(
                            onClick = onDelete,
                            modifier = Modifier.testTag("delete_session_${session.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = stringResource(R.string.cd_delete_session),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Delete", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
