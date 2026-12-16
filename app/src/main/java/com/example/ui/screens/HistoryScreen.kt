package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.components.formatBatteryPercent
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.formatSessionDate
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetrySmallStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    state: AutoSpotUiState,
    onDeleteSession: (Long) -> Unit,
    onClearAllSessions: () -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalAutoSpotColors.current
    var selectedVehicleFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var showClearDialog by remember { mutableStateOf(false) }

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

    val filteredSessions by remember(state.sessions, effectiveVehicleFilter) {
        derivedStateOf {
            if (effectiveVehicleFilter == null) {
                state.sessions
            } else {
                state.sessions.filter { it.vehicleName == effectiveVehicleFilter }
            }
        }
    }

    val totalDurationSec by remember(filteredSessions) {
        derivedStateOf { filteredSessions.sumOf { it.durationSeconds.coerceAtLeast(0L) } }
    }
    val totalBytes by remember(filteredSessions) {
        derivedStateOf { filteredSessions.sumOf { it.mobileBytesDelta.coerceAtLeast(0L) } }
    }
    val avgBatteryDelta by remember(filteredSessions) {
        derivedStateOf {
            val valid = filteredSessions.filter {
                it.startBatteryPercent in 0..100 && it.endBatteryPercent in 0..100
            }
            if (valid.isEmpty()) null else {
                valid.sumOf { it.batteryDeltaPercent } / valid.size
            }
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
                        text = effectiveVehicleFilter?.let { "Showing drives for $it" }
                            ?: "100% on-device hotspot session logs & usage totals",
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

        // Summary Telemetry Stat Strip
        item(key = "history_summary_strip") {
            val avgBatteryLabel = when (val avg = avgBatteryDelta) {
                null -> "--%"
                else -> if (avg > 0) "+$avg%" else "$avg%"
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TelemetryMetricCell(
                        label = "DRIVES LOGGED",
                        value = "${filteredSessions.size}",
                        icon = Icons.Default.DirectionsCar,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryMetricCell(
                        label = "TOTAL TIME",
                        value = formatDuration(totalDurationSec),
                        icon = Icons.Default.Timer,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TelemetryMetricCell(
                        label = "MOBILE DATA",
                        value = formatBytes(totalBytes),
                        icon = Icons.Default.DataUsage,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryMetricCell(
                        label = "AVG BATTERY",
                        value = avgBatteryLabel,
                        icon = if ((avgBatteryDelta ?: 0) >= 0) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                        tint = when {
                            avgBatteryDelta == null -> MaterialTheme.colorScheme.primary
                            (avgBatteryDelta ?: 0) >= 0 -> semantic.success
                            else -> semantic.warning
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Vehicle Filter Chips
        if (vehicleNames.size > 1) {
            item(key = "history_filter_chips") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "filter_all") {
                        FilterChip(
                            selected = effectiveVehicleFilter == null,
                            onClick = { selectedVehicleFilter = null },
                            label = { Text("All Vehicles", maxLines = 1) },
                            modifier = Modifier.testTag("filter_all_vehicles")
                        )
                    }
                    items(vehicleNames, key = { it }) { name ->
                        FilterChip(
                            selected = effectiveVehicleFilter == name,
                            onClick = {
                                selectedVehicleFilter = if (effectiveVehicleFilter == name) null else name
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

        if (filteredSessions.isEmpty()) {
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
                            painter = painterResource(id = R.drawable.img_ev_hotspot_hero_1797376231208),
                            contentDescription = stringResource(R.string.cd_ev_hero_artwork),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp)
                                .clip(RoundedCornerShape(18.dp))
                        )
                        StatusPill(
                            label = if (state.live.isMonitorRunning) "Monitor Armed — Ready for First Drive" else "Auto-Start Paused",
                            contentColor = if (state.live.isMonitorRunning) semantic.success else semantic.warning,
                            containerColor = if (state.live.isMonitorRunning) semantic.successContainer else semantic.warningContainer,
                            icon = Icons.Default.Shield
                        )
                        Text(
                            text = "No drive sessions recorded yet",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Once AutoSpot is armed and your Pixel connects to a configured car via Bluetooth, every hotspot drive will log its duration, mobile data delta, and battery impact right here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(filteredSessions, key = { it.id }) { session ->
                DriveSessionCard(
                    session = session,
                    onDelete = { onDeleteSession(session.id) }
                )
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear all drive history?") },
            text = { Text("This removes all locally stored hotspot session logs from your Pixel. Your configured vehicles remain untouched.") },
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriveSessionCard(
    session: DriveSession,
    onDelete: () -> Unit
) {
    val semantic = LocalAutoSpotColors.current
    val validBattery = session.startBatteryPercent in 0..100 && session.endBatteryPercent in 0..100
    val delta = session.batteryDeltaPercent
    val batterySummary = if (validBattery) {
        val deltaText = if (delta > 0) "+$delta%" else "$delta%"
        "${formatBatteryPercent(session.startBatteryPercent)} → ${formatBatteryPercent(session.endBatteryPercent)} ($deltaText)"
    } else {
        "Battery telemetry unavailable"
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
                        text = formatSessionDate(session.startedAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_session_${session.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_delete_session),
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
                    text = formatDuration(session.durationSeconds),
                    style = TelemetrySmallStyle,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = formatBytes(session.mobileBytesDelta),
                    style = TelemetrySmallStyle,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = batterySummary,
                    style = TelemetrySmallStyle,
                    color = if (validBattery && delta >= 0) semantic.success else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FlowRow(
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
        }
    }
}
