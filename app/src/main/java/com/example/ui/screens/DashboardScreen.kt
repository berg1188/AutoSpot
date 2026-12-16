package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.filled.WifiTetheringOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.service.AutomationPhase
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.AutomationPulseOrb
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetryLargeStyle
import kotlin.math.roundToInt

@Composable
fun DashboardScreen(
    state: AutoSpotUiState,
    onToggleMonitoring: (Boolean) -> Unit,
    onCancelGrace: () -> Unit,
    onManualToggleHotspot: (Boolean) -> Unit,
    onOpenVehiclesSetup: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onUpdateBatteryFloor: (Int) -> Unit,
    onUpdateChargingOverride: (Boolean) -> Unit,
    onUpdateAutoDisableOnDisconnect: (Boolean) -> Unit,
    onUpdateMidDrivePause: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    val live = state.live

    val isPulsing = live.phase == AutomationPhase.ACTIVE ||
        live.phase == AutomationPhase.TOGGLING_ON ||
        live.phase == AutomationPhase.GRACE_COUNTDOWN

    val accentColor = when (live.phase) {
        AutomationPhase.ACTIVE, AutomationPhase.TOGGLING_ON -> semantic.success
        AutomationPhase.GRACE_COUNTDOWN,
        AutomationPhase.GUARDRAIL_BLOCKED,
        AutomationPhase.WAITING_FOR_UNLOCK,
        AutomationPhase.FALLBACK_REQUIRED -> semantic.warning
        AutomationPhase.IDLE -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val orbContainer = when (live.phase) {
        AutomationPhase.ACTIVE, AutomationPhase.TOGGLING_ON -> semantic.successContainer
        AutomationPhase.GRACE_COUNTDOWN,
        AutomationPhase.GUARDRAIL_BLOCKED,
        AutomationPhase.WAITING_FOR_UNLOCK,
        AutomationPhase.FALLBACK_REQUIRED -> semantic.warningContainer
        AutomationPhase.IDLE -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Screen Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Pixel Hands-Free Vehicle Hotspot",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(
                    label = if (live.isAccessibilityBound) "Engine Ready" else "Engine Off",
                    contentColor = if (live.isAccessibilityBound) semantic.success else semantic.warning,
                    containerColor = if (live.isAccessibilityBound) semantic.successContainer else semantic.warningContainer,
                    icon = Icons.Default.Shield
                )
            }
        }

        // Setup Progress Hero Banner (when setup is incomplete)
        if (!state.isFullyReady) {
            item {
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(136.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.img_ev_hotspot_hero_1797376231208),
                                contentDescription = stringResource(R.string.cd_ev_hero_artwork),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize()
                            )
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                Color.Black.copy(alpha = 0.72f)
                                            )
                                        )
                                    )
                            )
                            Column(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(16.dp)
                            ) {
                                Text(
                                    text = "Complete Pixel Sideload Setup",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = Color.White
                                )
                                Text(
                                    text = "${state.setupCompletedSteps} of ${state.setupTotalSteps} readiness milestones verified",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.86f)
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = {
                                    (state.setupCompletedSteps.toFloat() / state.setupTotalSteps.toFloat())
                                        .coerceIn(0f, 1f)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(100.dp))
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onOpenVehiclesSetup,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("open_setup_checklist_button")
                                ) {
                                    Text("Guided Setup")
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                FilledTonalButton(
                                    onClick = onOpenDiagnostics,
                                    modifier = Modifier.testTag("open_pixel_check_shortcut")
                                ) {
                                    Text("Pixel Check")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Hero Live Telemetry & Automation Card
        item {
            Card(
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        AutomationPulseOrb(
                            icon = if (live.isHotspotActive) Icons.Default.WifiTethering else Icons.Default.WifiTetheringOff,
                            contentDescription = stringResource(R.string.cd_hotspot_status_icon),
                            accentColor = accentColor,
                            containerColor = orbContainer,
                            isPulsing = isPulsing
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = live.phase.label,
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = live.connectedVehicleName?.let { "Connected to $it" }
                                    ?: if (state.enabledVehicleCount == 0) {
                                        "Add a paired vehicle to start automating"
                                    } else {
                                        "Watching ${state.enabledVehicleCount} configured vehicle(s)"
                                    },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Active Grace Countdown Banner
                    AnimatedVisibility(visible = live.graceRemainingSeconds != null) {
                        Surface(
                            color = semantic.warningContainer,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Vehicle Disconnected — Grace Timer",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = semantic.warning
                                    )
                                    AnimatedContent(
                                        targetState = live.graceRemainingSeconds ?: 0,
                                        label = "grace_countdown"
                                    ) { secs ->
                                        Text(
                                            text = "Hotspot OFF in ${secs}s",
                                            style = TelemetryLargeStyle,
                                            color = semantic.warning
                                        )
                                    }
                                }
                                FilledTonalButton(
                                    onClick = onCancelGrace,
                                    modifier = Modifier.testTag("cancel_grace_button")
                                ) {
                                    Text(stringResource(R.string.action_cancel_grace))
                                }
                            }
                        }
                    }

                    // Guardrail or Outcome Note
                    val statusBanner = live.guardrailStatusNote ?: live.lastOutcomeSummary
                    AnimatedVisibility(visible = !statusBanner.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = statusBanner.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }
                    }

                    // 3 Live Telemetry Counters (Duration, Mobile Data Delta, Pixel Battery)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TelemetryMetricCell(
                            label = "SESSION",
                            value = formatDuration(live.sessionDurationSeconds),
                            icon = Icons.Default.Timer,
                            modifier = Modifier.weight(1f),
                            compact = true
                        )
                        TelemetryMetricCell(
                            label = "DATA",
                            value = formatBytes(live.sessionMobileBytesDelta),
                            icon = Icons.Default.DataUsage,
                            modifier = Modifier.weight(1f),
                            compact = true
                        )
                        TelemetryMetricCell(
                            label = if (live.isCharging) live.chargingSource.uppercase() else "BATTERY",
                            value = "${live.batteryPercent}%",
                            icon = if (live.isCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                            tint = if (live.isCharging) semantic.success else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                            compact = true
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Master Arm / Pause Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PowerSettingsNew,
                                contentDescription = null,
                                tint = if (live.isMonitorRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Column {
                                Text(
                                    text = "Auto-Start Hotspot",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (live.isMonitorRunning) {
                                        "Active in background • Re-arms after restarts"
                                    } else {
                                        "Paused — turn on to resume hands-free hotspot"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = live.isMonitorRunning,
                            onCheckedChange = onToggleMonitoring,
                            modifier = Modifier.testTag("master_monitor_switch")
                        )
                    }

                    // Instant Actions: Manual Engine Toggle + Direct Pixel Tether Settings
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onManualToggleHotspot(!live.isHotspotActive) },
                            enabled = !state.isSelfTestRunning,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("dashboard_manual_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (live.isHotspotActive) Icons.Default.WifiTetheringOff else Icons.Default.WifiTethering,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (live.isHotspotActive) {
                                    stringResource(R.string.action_toggle_hotspot_off)
                                } else {
                                    stringResource(R.string.action_toggle_hotspot_on)
                                }
                            )
                        }
                        OutlinedButton(
                            onClick = { PixelSystemProbes.openHotspotSettings(context) },
                            modifier = Modifier.testTag("open_tether_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.SettingsEthernet,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Settings")
                        }
                    }
                }
            }
        }

        // Improvement #1: Smart Battery & Charging Guardrails Card
        item {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.BatteryChargingFull,
                            contentDescription = stringResource(R.string.cd_battery_icon),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "Smart Battery Guardrails",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Protects your Pixel battery automatically during long drives",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Minimum Battery Floor",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            StatusPill(
                                label = "${state.settings.globalBatteryFloorPercent}%",
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            )
                        }
                        Slider(
                            value = state.settings.globalBatteryFloorPercent.toFloat(),
                            onValueChange = { onUpdateBatteryFloor(it.roundToInt()) },
                            valueRange = 10f..50f,
                            steps = 7,
                            modifier = Modifier.testTag("battery_floor_slider")
                        )
                        Text(
                            text = "Hotspot will not auto-enable when Pixel battery is under ${state.settings.globalBatteryFloorPercent}%.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    GuardrailToggleRow(
                        title = "Override Floor While Charging",
                        subtitle = "Allow hotspot immediately when plugged into Car USB or Qi wireless pad",
                        checked = state.settings.overrideFloorWhenCharging,
                        onCheckedChange = onUpdateChargingOverride,
                        testTag = "override_charging_switch"
                    )

                    GuardrailToggleRow(
                        title = "Auto-Disable on Vehicle Disconnect",
                        subtitle = "Turn off Hotspot automatically after each car's grace timer expires",
                        checked = state.settings.autoDisableOnDisconnect,
                        onCheckedChange = onUpdateAutoDisableOnDisconnect,
                        testTag = "auto_disable_disconnect_switch"
                    )

                    GuardrailToggleRow(
                        title = "Mid-Drive Low-Battery Shutoff",
                        subtitle = "Pause Hotspot if battery drops below floor while unplugged",
                        checked = state.settings.pauseHotspotOnMidDriveLowBattery,
                        onCheckedChange = onUpdateMidDrivePause,
                        testTag = "mid_drive_pause_switch"
                    )
                }
            }
        }

        // Quick Vehicles Overview Card
        item {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (live.connectedVehicleMac != null) Icons.Default.BluetoothConnected else Icons.Default.DirectionsCar,
                            contentDescription = stringResource(R.string.cd_vehicle_icon),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "${state.vehicles.size} Configured Vehicle(s)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${state.sessions.size} total drive sessions logged locally",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onOpenVehiclesSetup,
                        modifier = Modifier.testTag("manage_vehicles_button")
                    ) {
                        Text("Manage")
                    }
                }
            }
        }
    }
}

@Composable
private fun GuardrailToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
