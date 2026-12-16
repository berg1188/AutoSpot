package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ElectricCar
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.filled.WifiTetheringOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.service.AutomationPhase
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.AutomationPulseOrb
import com.example.ui.components.LivePulsingBeacon
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.components.formatBatteryPercent
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.safeLaunchSettings
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetryLargeStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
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
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    val live = state.live
    val fontScale = LocalDensity.current.fontScale

    val isPulsing = live.phase == AutomationPhase.ACTIVE ||
        live.phase == AutomationPhase.TOGGLING_ON ||
        live.phase == AutomationPhase.GRACE_COUNTDOWN

    val targetAccentColor = when (live.phase) {
        AutomationPhase.ACTIVE, AutomationPhase.TOGGLING_ON -> semantic.success
        AutomationPhase.GRACE_COUNTDOWN,
        AutomationPhase.GUARDRAIL_BLOCKED,
        AutomationPhase.WAITING_FOR_UNLOCK -> semantic.warning
        AutomationPhase.FALLBACK_REQUIRED -> MaterialTheme.colorScheme.error
        AutomationPhase.IDLE, AutomationPhase.CONNECTED -> MaterialTheme.colorScheme.primary
        AutomationPhase.TOGGLING_OFF, AutomationPhase.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val targetOrbContainer = when (live.phase) {
        AutomationPhase.ACTIVE, AutomationPhase.TOGGLING_ON -> semantic.successContainer
        AutomationPhase.GRACE_COUNTDOWN,
        AutomationPhase.GUARDRAIL_BLOCKED,
        AutomationPhase.WAITING_FOR_UNLOCK -> semantic.warningContainer
        AutomationPhase.FALLBACK_REQUIRED -> MaterialTheme.colorScheme.errorContainer
        AutomationPhase.IDLE, AutomationPhase.CONNECTED -> MaterialTheme.colorScheme.primaryContainer
        AutomationPhase.TOGGLING_OFF, AutomationPhase.PAUSED -> MaterialTheme.colorScheme.surfaceContainerHighest
    }

    val accentColor by animateColorAsState(
        targetValue = targetAccentColor,
        animationSpec = tween(durationMillis = 350),
        label = "hero_accent_color"
    )
    val orbContainer by animateColorAsState(
        targetValue = targetOrbContainer,
        animationSpec = tween(durationMillis = 350),
        label = "hero_orb_container"
    )
    val heroBorderColor by animateColorAsState(
        targetValue = when (live.phase) {
            AutomationPhase.ACTIVE,
            AutomationPhase.GRACE_COUNTDOWN,
            AutomationPhase.GUARDRAIL_BLOCKED,
            AutomationPhase.WAITING_FOR_UNLOCK,
            AutomationPhase.FALLBACK_REQUIRED -> targetAccentColor.copy(alpha = 0.35f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 350),
        label = "hero_border_color"
    )

    val hotspotSettingsLabel = stringResource(R.string.action_open_hotspot_settings)
    val launchHotspotSettings = {
        safeLaunchSettings(
            context = context,
            targetLabel = hotspotSettingsLabel,
            onError = onShowMessage,
            launch = PixelSystemProbes::openHotspotSettings
        )
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Screen Header
        item(key = "dashboard_header") {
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
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(100.dp))
                        .clickable(role = Role.Button, onClick = onOpenDiagnostics),
                    contentAlignment = Alignment.Center
                ) {
                    val engineLabel = when {
                        live.isAccessibilityBound -> "Engine Ready"
                        state.diagnostics?.accessibilitySettingEnabled == true -> "Re-toggle Engine"
                        else -> "Engine Off"
                    }
                    StatusPill(
                        label = engineLabel,
                        contentColor = if (live.isAccessibilityBound) semantic.success else semantic.warning,
                        containerColor = if (live.isAccessibilityBound) semantic.successContainer else semantic.warningContainer,
                        icon = Icons.Default.Shield
                    )
                }
            }
        }

        // Setup Progress Hero Banner (when setup is incomplete)
        if (!state.isFullyReady) {
            item(key = "dashboard_setup_banner") {
                val setupProgress by animateFloatAsState(
                    targetValue = (state.setupCompletedSteps.toFloat() / state.setupTotalSteps.toFloat())
                        .coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 400),
                    label = "dashboard_setup_progress"
                )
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
                                .heightIn(min = 140.dp)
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
                                                Color.Black.copy(alpha = 0.12f),
                                                Color.Black.copy(alpha = 0.78f)
                                            )
                                        )
                                    )
                            )
                            Column(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Complete Pixel Sideload Setup",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = Color.White
                                )
                                Text(
                                    text = "${state.setupCompletedSteps} of ${state.setupTotalSteps} readiness milestones verified",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.88f)
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = { setupProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(100.dp))
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onOpenVehiclesSetup,
                                    modifier = Modifier.testTag("open_setup_checklist_button")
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
        item(key = "dashboard_hero_card") {
            Card(
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                border = if (heroBorderColor != Color.Transparent) BorderStroke(1.dp, heroBorderColor) else null,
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
                            AnimatedContent(
                                targetState = live.phase,
                                transitionSpec = {
                                    fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                                },
                                label = "hero_phase_header"
                            ) { phase ->
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = phase.label,
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (phase == AutomationPhase.ACTIVE) {
                                        LivePulsingBeacon(
                                            label = "LIVE",
                                            accentColor = semantic.success,
                                            containerColor = semantic.successContainer,
                                            contentDescription = stringResource(R.string.cd_live_beacon),
                                            modifier = Modifier
                                                .align(Alignment.CenterVertically)
                                                .testTag("active_live_beacon")
                                        )
                                    }
                                }
                            }

                            val subtitle = live.connectedVehicleName?.let { "Connected to $it" }
                                ?: if (state.enabledVehicleCount == 0) {
                                    "Add a paired vehicle to start automating"
                                } else {
                                    pluralStringResource(
                                        R.plurals.watching_configured_vehicles,
                                        state.enabledVehicleCount,
                                        state.enabledVehicleCount
                                    )
                                }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Interactive Grace Countdown Banner + Progress Bar + Prominent CTA
                    AnimatedVisibility(
                        visible = live.graceRemainingSeconds != null || live.phase == AutomationPhase.GRACE_COUNTDOWN
                    ) {
                        val remainingSecs = (live.graceRemainingSeconds ?: 0).coerceAtLeast(0)
                        val totalSecs = live.graceTotalSeconds.coerceAtLeast(remainingSecs).coerceAtLeast(1)
                        val graceProgress by animateFloatAsState(
                            targetValue = (remainingSecs.toFloat() / totalSecs.toFloat()).coerceIn(0f, 1f),
                            animationSpec = tween(durationMillis = 300),
                            label = "grace_progress"
                        )
                        Surface(
                            color = semantic.warningContainer,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("grace_countdown_banner")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "Vehicle Disconnected — Grace Timer",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = semantic.warning
                                        )
                                        AnimatedContent(
                                            targetState = remainingSecs,
                                            label = "grace_countdown"
                                        ) { secs ->
                                            Text(
                                                text = "Hotspot OFF in ${secs}s",
                                                style = TelemetryLargeStyle,
                                                color = semantic.warning
                                            )
                                        }
                                    }
                                }
                                LinearProgressIndicator(
                                    progress = { graceProgress },
                                    color = semantic.warning,
                                    trackColor = semantic.warning.copy(alpha = 0.22f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(100.dp))
                                )
                                Button(
                                    onClick = onCancelGrace,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("cancel_grace_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WifiTethering,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.action_keep_hotspot_on))
                                }
                            }
                        }
                    }

                    // Distinct Contextual Callouts for WAITING_FOR_UNLOCK, GUARDRAIL_BLOCKED, FALLBACK_REQUIRED
                    when (live.phase) {
                        AutomationPhase.WAITING_FOR_UNLOCK -> {
                            PhaseActionCallout(
                                icon = Icons.Default.LockOpen,
                                title = "Unlock Pixel to Start Hotspot",
                                message = live.lastOutcomeSummary
                                    ?: "Android protects the Quick Settings Hotspot tile while locked. Unlock your Pixel and AutoSpot will enable Hotspot automatically.",
                                containerColor = semantic.warningContainer,
                                contentColor = semantic.warning,
                                testTag = "callout_waiting_for_unlock",
                                actions = {
                                    OutlinedButton(onClick = launchHotspotSettings) {
                                        Text(hotspotSettingsLabel)
                                    }
                                }
                            )
                        }

                        AutomationPhase.GUARDRAIL_BLOCKED -> {
                            PhaseActionCallout(
                                icon = Icons.Default.BatteryAlert,
                                title = "Paused by Smart Guardrail",
                                message = live.guardrailStatusNote
                                    ?: live.lastOutcomeSummary
                                    ?: "Hotspot auto-start is paused by your battery or quiet-hours rules.",
                                containerColor = semantic.warningContainer,
                                contentColor = semantic.warning,
                                testTag = "callout_guardrail_blocked",
                                actions = {
                                    FilledTonalButton(onClick = onOpenVehiclesSetup) {
                                        Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Vehicle Rules")
                                    }
                                }
                            )
                        }

                        AutomationPhase.FALLBACK_REQUIRED -> {
                            PhaseActionCallout(
                                icon = Icons.Default.WarningAmber,
                                title = "Manual Hotspot Action Needed",
                                message = live.lastOutcomeSummary
                                    ?: "AutoSpot could not toggle the Quick Settings Hotspot tile automatically.",
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                testTag = "callout_fallback_required",
                                actions = {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(onClick = launchHotspotSettings) {
                                            Text(hotspotSettingsLabel)
                                        }
                                        if (!live.isAccessibilityBound) {
                                            OutlinedButton(onClick = onOpenDiagnostics) {
                                                Text("Fix in Pixel Check")
                                            }
                                        }
                                    }
                                }
                            )
                        }

                        else -> {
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
                        }
                    }

                    // 3 Live Telemetry Counters (Duration, Mobile Data Delta, Pixel Battery)
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val useThreeColumns = maxWidth >= 320.dp && fontScale < 1.35f
                        val batteryValue = formatBatteryPercent(live.batteryPercent)
                        val batteryLabel = if (live.isCharging) live.chargingSource.uppercase() else "BATTERY"
                        val batteryIcon = if (live.isCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd
                        val batteryTint = if (live.isCharging) semantic.success else MaterialTheme.colorScheme.primary

                        if (useThreeColumns) {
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
                                    label = batteryLabel,
                                    value = batteryValue,
                                    icon = batteryIcon,
                                    tint = batteryTint,
                                    modifier = Modifier.weight(1f),
                                    compact = true
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                }
                                TelemetryMetricCell(
                                    label = batteryLabel,
                                    value = batteryValue,
                                    icon = batteryIcon,
                                    tint = batteryTint,
                                    modifier = Modifier.fillMaxWidth(),
                                    compact = true
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Master Arm / Pause Row (full-row toggleable for >=48dp touch target & TalkBack clarity)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .toggleable(
                                value = live.isMonitorRunning,
                                role = Role.Switch,
                                onValueChange = onToggleMonitoring
                            )
                            .padding(vertical = 4.dp)
                            .testTag("master_monitor_switch"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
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
                            onCheckedChange = null
                        )
                    }

                    // Instant Actions: Manual Engine Toggle + Direct Pixel Tether Settings
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val sideBySide = maxWidth >= 300.dp && fontScale < 1.35f
                        val manualLabel = if (live.isHotspotActive) {
                            stringResource(R.string.action_toggle_hotspot_off)
                        } else {
                            stringResource(R.string.action_toggle_hotspot_on)
                        }
                        if (sideBySide) {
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
                                    if (state.isSelfTestRunning) {
                                        CircularProgressIndicator(
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp),
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (live.isHotspotActive) Icons.Default.WifiTetheringOff else Icons.Default.WifiTethering,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = manualLabel,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                OutlinedButton(
                                    onClick = launchHotspotSettings,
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
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onManualToggleHotspot(!live.isHotspotActive) },
                                    enabled = !state.isSelfTestRunning,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("dashboard_manual_toggle_button")
                                ) {
                                    if (state.isSelfTestRunning) {
                                        CircularProgressIndicator(
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp),
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (live.isHotspotActive) Icons.Default.WifiTetheringOff else Icons.Default.WifiTethering,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Text(text = manualLabel)
                                }
                                OutlinedButton(
                                    onClick = launchHotspotSettings,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("open_tether_settings_button")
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
            }
        }

        // Smart Battery & Charging Guardrails Card
        item(key = "dashboard_guardrails_card") {
            val syncedFloor = state.settings.globalBatteryFloorPercent.coerceIn(10, 50)
            var sliderFloor by remember(syncedFloor) { mutableIntStateOf(syncedFloor) }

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
                                label = "${sliderFloor}%",
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            )
                        }
                        Slider(
                            value = sliderFloor.toFloat(),
                            onValueChange = { raw ->
                                val snapped = (((raw - 10f) / 5f).roundToInt() * 5 + 10).coerceIn(10, 50)
                                if (snapped != sliderFloor) {
                                    sliderFloor = snapped
                                    onUpdateBatteryFloor(snapped)
                                }
                            },
                            valueRange = 10f..50f,
                            steps = 7,
                            modifier = Modifier
                                .testTag("battery_floor_slider")
                                .semantics { stateDescription = "$sliderFloor%" }
                        )
                        Text(
                            text = "Hotspot will not auto-enable when Pixel battery is under $sliderFloor%.",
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

        // Quick Vehicles Overview / 0-Vehicles Empty State Card
        item(key = "dashboard_vehicles_overview_card") {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state.vehicles.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ElectricCar,
                                contentDescription = stringResource(R.string.cd_vehicle_icon),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "No Configured Vehicles Yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Add your car's Bluetooth pairing so AutoSpot knows when you start driving.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Button(
                            onClick = onOpenVehiclesSetup,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manage_vehicles_button")
                        ) {
                            Text("Set Up First Vehicle")
                        }
                    }
                } else {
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
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp)
                        ) {
                            Icon(
                                imageVector = if (live.connectedVehicleMac != null) Icons.Default.BluetoothConnected else Icons.Default.DirectionsCar,
                                contentDescription = stringResource(R.string.cd_vehicle_icon),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.configured_vehicles_count,
                                        state.vehicles.size,
                                        state.vehicles.size
                                    ),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.drive_sessions_logged,
                                        state.sessions.size,
                                        state.sessions.size
                                    ),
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
}

@Composable
private fun PhaseActionCallout(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    message: String,
    containerColor: Color,
    contentColor: Color,
    testTag: String,
    actions: @Composable () -> Unit
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = contentColor
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor
            )
            actions()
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
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 4.dp)
            .testTag(testTag),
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
            onCheckedChange = null
        )
    }
}
