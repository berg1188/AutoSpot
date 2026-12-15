package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Timer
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.DriveSession
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.formatSessionDate
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetrySmallStyle

@Composable
fun HistoryScreen(
    state: AutoSpotUiState,
    onDeleteSession: (Long) -> Unit,
    onClearAllSessions: () -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalAutoSpotColors.current
    var selectedVehicleFilter by remember { mutableStateOf<String?>(null) }
    var showClearDialog by remember { mutableStateOf(false) }

    val vehicleNames by remember(state.sessions) {
        derivedStateOf {
            state.sessions.map { it.vehicleName }.distinct().sorted()
        }
    }

    val filteredSessions by remember(state.sessions, selectedVehicleFilter) {
        derivedStateOf {
            if (selectedVehicleFilter == null) {
                state.sessions
            } else {
                state.sessions.filter { it.vehicleName == selectedVehicleFilter }
            }
        }
    }

    val totalDurationSec by remember(filteredSessions) {
        derivedStateOf { filteredSessions.sumOf { it.durationSeconds } }
    }
    val totalBytes by remember(filteredSessions) {
        derivedStateOf { filteredSessions.sumOf { it.mobileBytesDelta } }
    }
    val avgBatteryDelta by remember(filteredSessions) {
        derivedStateOf {
            if (filteredSessions.isEmpty()) 0 else {
                filteredSessions.sumOf { it.batteryDeltaPercent } / filteredSessions.size
            }
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Drive History",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "100% on-device hotspot session logs & usage totals",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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

        // Summary Telemetry Grid
        item {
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
                        value = if (avgBatteryDelta > 0) "+$avgBatteryDelta%" else "$avgBatteryDelta%",
                        icon = if (avgBatteryDelta >= 0) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                        tint = if (avgBatteryDelta >= 0) semantic.success else semantic.warning,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Vehicle Filter Chips
        if (vehicleNames.size > 1) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedVehicleFilter == null,
                            onClick = { selectedVehicleFilter = null },
                            label = { Text("All Vehicles") },
                            modifier = Modifier.testTag("filter_all_vehicles")
                        )
                    }
                    items(vehicleNames) { name ->
                        FilterChip(
                            selected = selectedVehicleFilter == name,
                            onClick = {
                                selectedVehicleFilter = if (selectedVehicleFilter == name) null else name
                            },
                            label = { Text(name) },
                            modifier = Modifier.testTag("filter_vehicle_$name")
                        )
                    }
                }
            }
        }

        if (filteredSessions.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(26.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.fillMaxWidth()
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
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DriveSessionCard(
    session: DriveSession,
    onDelete: () -> Unit
) {
    val semantic = LocalAutoSpotColors.current
    val delta = session.batteryDeltaPercent
    val deltaText = if (delta > 0) "+$delta%" else "$delta%"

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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session.vehicleName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = formatSessionDate(session.startedAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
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
                    text = "${session.startBatteryPercent}% → ${session.endBatteryPercent}% ($deltaText)",
                    style = TelemetrySmallStyle,
                    color = if (delta >= 0) semantic.success else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                )
            }
        }
    }
}
