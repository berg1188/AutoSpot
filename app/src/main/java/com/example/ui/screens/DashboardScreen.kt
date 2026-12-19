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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ElectricCar
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsEthernet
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.service.AutomationPhase
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.AutomationPulseOrb
import com.example.ui.components.LivePulsingBeacon
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.components.formatBatteryPercent
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.safeLaunchSettings
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetryLargeStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    state: AutoSpotUiState,
    onToggleMonitoring: (Boolean) -> Unit,
    onCancelGrace: () -> Unit,
    onOverrideGuardrail: () -> Unit,
    onPauseDrive: () -> Unit = {},
    onResumeDrive: () -> Unit = {},
    onManualToggleHotspot: (Boolean) -> Unit,
    onOpenVehiclesSetup: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    val live = state.live
    val fontScale = LocalDensity.current.fontScale

    val effectivePhase = when {
        !state.settings.monitoringEnabled && live.connectedVehicleMac == null -> AutomationPhase.PAUSED
        state.settings.monitoringEnabled && live.phase == AutomationPhase.PAUSED -> AutomationPhase.IDLE
        else -> live.phase
    }

    val isPulsing = effectivePhase == AutomationPhase.ACTIVE ||
        effectivePhase == AutomationPhase.TOGGLING_ON ||
        effectivePhase == AutomationPhase.GRACE_COUNTDOWN

    val targetAccentColor = when (effectivePhase) {
        AutomationPhase.ACTIVE, AutomationPhase.TOGGLING_ON -> semantic.success
        AutomationPhase.GRACE_COUNTDOWN,
        AutomationPhase.GUARDRAIL_BLOCKED,
        AutomationPhase.WAITING_FOR_UNLOCK -> semantic.warning
        AutomationPhase.FALLBACK_REQUIRED -> MaterialTheme.colorScheme.error
        AutomationPhase.IDLE, AutomationPhase.CONNECTED -> MaterialTheme.colorScheme.primary
        AutomationPhase.TOGGLING_OFF,
        AutomationPhase.PAUSED,
        AutomationPhase.PAUSED_FOR_DRIVE -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val targetOrbContainer = when (effectivePhase) {
        AutomationPhase.ACTIVE, AutomationPhase.TOGGLING_ON -> semantic.successContainer
        AutomationPhase.GRACE_COUNTDOWN,
        AutomationPhase.GUARDRAIL_BLOCKED,
        AutomationPhase.WAITING_FOR_UNLOCK -> semantic.warningContainer
        AutomationPhase.FALLBACK_REQUIRED -> MaterialTheme.colorScheme.errorContainer
        AutomationPhase.IDLE, AutomationPhase.CONNECTED -> MaterialTheme.colorScheme.primaryContainer
        AutomationPhase.TOGGLING_OFF,
        AutomationPhase.PAUSED,
        AutomationPhase.PAUSED_FOR_DRIVE -> MaterialTheme.colorScheme.surfaceContainerHighest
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
        targetValue = when (effectivePhase) {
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
        // Screen Header with Brand Mark & Settings/Health Action
        item(key = "home_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_autospot_mark),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Hands-free car hotspot",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("open_settings_button")
                ) {
                    Box {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.nav_settings),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (state.hasHealthIssue) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(semantic.warning)
                                    .testTag("settings_health_dot")
                            )
                        }
                    }
                }
            }
        }

        // Quick Setup Card (only shown when setup is incomplete)
        if (state.diagnostics != null && !state.isFullyReady) {
            item(key = "home_setup_banner") {
                val setupProgress by animateFloatAsState(
                    targetValue = (state.setupCompletedSteps.toFloat() / state.setupTotalSteps.toFloat())
                        .coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 400),
                    label = "home_setup_progress"
                )
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_setup_card")
                ) {
                    Column {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 136.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.img_autospot_hero),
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
                                    text = "Finish Quick Setup",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = Color.White
                                )
                                Text(
                                    text = "${state.setupCompletedSteps} of ${state.setupTotalSteps} steps ready",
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
                                    Text("Continue Setup")
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                FilledTonalButton(
                                    onClick = onOpenSettings,
                                    modifier = Modifier.testTag("open_system_health_shortcut")
                                ) {
                                    Text("System Health")
                                }
                            }
                        }
                    }
                }
            }
        } else if (state.isFullyReady && state.hasHealthIssue) {
            // Calm attention banner when setup was completed but Bluetooth was turned off etc.
            item(key = "home_health_attention_banner") {
                Surface(
                    color = semantic.warningContainer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable(onClick = onOpenSettings)
                        .testTag("home_health_attention_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = semantic.warning
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Bluetooth is turned off",
                                style = MaterialTheme.typography.titleSmall,
                                color = semantic.warning
                            )
                            Text(
                                text = "Turn on Bluetooth or tap to check System Health.",
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.warning
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = semantic.warning
                        )
                    }
                }
            }
        }

        // Hero Status & Live Drive Card
        item(key = "home_hero_card") {
            val showLiveTelemetry = live.connectedVehicleMac != null && (
                live.activeSessionStartMs != null ||
                    effectivePhase == AutomationPhase.ACTIVE ||
                    effectivePhase == AutomationPhase.GRACE_COUNTDOWN ||
                    effectivePhase == AutomationPhase.TOGGLING_ON
                )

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
                                targetState = effectivePhase,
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

                            val enabledCars = state.vehicles.filter { it.isEnabled }
                            val subtitle = when {
                                effectivePhase == AutomationPhase.PAUSED_FOR_DRIVE ->
                                    live.connectedVehicleName?.let { "Connected to $it • Resets next drive" }
                                        ?: "Resets on your next drive"
                                live.connectedVehicleName != null -> "Connected to ${live.connectedVehicleName}"
                                !state.settings.monitoringEnabled -> "Auto-start is paused"
                                enabledCars.isEmpty() -> "Add your car to start hands-free hotspot"
                                enabledCars.size == 1 -> "Watching ${enabledCars.first().displayName}"
                                else -> pluralStringResource(
                                    R.plurals.watching_configured_vehicles,
                                    enabledCars.size,
                                    enabledCars.size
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

                    // Interactive Grace Countdown Banner
                    AnimatedVisibility(
                        visible = live.graceRemainingSeconds != null || effectivePhase == AutomationPhase.GRACE_COUNTDOWN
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
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Car Disconnected",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = semantic.warning
                                    )
                                    AnimatedContent(
                                        targetState = remainingSecs,
                                        label = "grace_countdown"
                                    ) { secs ->
                                        Text(
                                            text = "Hotspot off in ${secs}s",
                                            style = TelemetryLargeStyle,
                                            color = semantic.warning
                                        )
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

                    // Contextual Callouts
                    when (effectivePhase) {
                        AutomationPhase.WAITING_FOR_UNLOCK -> {
                            PhaseActionCallout(
                                icon = Icons.Default.LockOpen,
                                title = "Unlock Phone to Start Hotspot",
                                message = live.lastOutcomeSummary
                                    ?: "Unlock your phone and AutoSpot will start Hotspot automatically. Tip: turn on Extend Unlock (Trusted Devices) with your car for hands-free starts.",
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
                                title = "Paused by Battery Rules",
                                message = live.guardrailStatusNote
                                    ?: live.lastOutcomeSummary
                                    ?: "Hotspot auto-start is paused to save battery.",
                                containerColor = semantic.warningContainer,
                                contentColor = semantic.warning,
                                testTag = "callout_guardrail_blocked",
                                actions = {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = onOverrideGuardrail,
                                            modifier = Modifier.testTag("override_guardrail_button")
                                        ) {
                                            Text(stringResource(R.string.action_turn_on_anyway))
                                        }
                                        OutlinedButton(onClick = onOpenVehiclesSetup) {
                                            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Car Rules")
                                        }
                                    }
                                }
                            )
                        }

                        AutomationPhase.FALLBACK_REQUIRED -> {
                            PhaseActionCallout(
                                icon = Icons.Default.WarningAmber,
                                title = "Manual Action Needed",
                                message = live.lastOutcomeSummary
                                    ?: "AutoSpot could not toggle your Hotspot tile automatically.",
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
                                            OutlinedButton(onClick = onOpenSettings) {
                                                Text("Check Health")
                                            }
                                        }
                                    }
                                }
                            )
                        }

                        AutomationPhase.PAUSED_FOR_DRIVE -> {
                            PhaseActionCallout(
                                icon = Icons.Default.PauseCircleOutline,
                                title = "Paused for This Drive",
                                message = "Hotspot stays off while connected to ${live.connectedVehicleName ?: "your car"} and will auto-start again on your next trip.",
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                testTag = "callout_paused_for_drive",
                                actions = {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = onResumeDrive,
                                            modifier = Modifier.testTag("resume_drive_button")
                                        ) {
                                            Text(stringResource(R.string.action_resume_hotspot))
                                        }
                                        OutlinedButton(onClick = launchHotspotSettings) {
                                            Text(hotspotSettingsLabel)
                                        }
                                    }
                                }
                            )
                        }

                        else -> Unit
                    }

                    // Live Telemetry Strip — hidden while idle, visible only during active drive/grace
                    AnimatedVisibility(visible = showLiveTelemetry) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_telemetry_strip")
                        ) {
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
                                        label = "DURATION",
                                        value = formatDuration(live.sessionDurationSeconds),
                                        icon = Icons.Default.Timer,
                                        modifier = Modifier.weight(1f),
                                        compact = true
                                    )
                                    TelemetryMetricCell(
                                        label = "HOTSPOT DATA",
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
                                            label = "DURATION",
                                            value = formatDuration(live.sessionDurationSeconds),
                                            icon = Icons.Default.Timer,
                                            modifier = Modifier.weight(1f),
                                            compact = true
                                        )
                                        TelemetryMetricCell(
                                            label = "HOTSPOT DATA",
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
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Master Auto-Start Switch bound to persisted settings.monitoringEnabled
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .toggleable(
                                value = state.settings.monitoringEnabled,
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
                                tint = if (state.settings.monitoringEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Column {
                                Text(
                                    text = "Auto-Start Hotspot",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (state.settings.monitoringEnabled) {
                                        "Ready whenever you get in your car"
                                    } else {
                                        "Paused — turn on for hands-free drives"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = state.settings.monitoringEnabled,
                            onCheckedChange = null
                        )
                    }

                    // Clean Manual Actions
                    if (effectivePhase != AutomationPhase.PAUSED_FOR_DRIVE) {
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val sideBySide = maxWidth >= 300.dp && fontScale < 1.35f
                            val isActiveDrive = effectivePhase == AutomationPhase.ACTIVE &&
                                live.connectedVehicleMac != null
                            val manualLabel = when {
                                isActiveDrive -> stringResource(R.string.action_pause_this_drive)
                                live.isHotspotActive -> stringResource(R.string.action_toggle_hotspot_off)
                                else -> stringResource(R.string.action_toggle_hotspot_on)
                            }
                            val manualTag = if (isActiveDrive) {
                                "pause_drive_button"
                            } else {
                                "dashboard_manual_toggle_button"
                            }
                            val manualEnabled = if (isActiveDrive) true else !state.isSelfTestRunning
                            val manualIcon = when {
                                isActiveDrive -> Icons.Default.PauseCircleOutline
                                live.isHotspotActive -> Icons.Default.WifiTetheringOff
                                else -> Icons.Default.WifiTethering
                            }
                            val manualAction: () -> Unit = if (isActiveDrive) {
                                onPauseDrive
                            } else {
                                { onManualToggleHotspot(!live.isHotspotActive) }
                            }

                            if (sideBySide) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = manualAction,
                                        enabled = manualEnabled,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag(manualTag)
                                    ) {
                                        if (!isActiveDrive && state.isSelfTestRunning) {
                                            CircularProgressIndicator(
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(16.dp),
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        } else {
                                            Icon(
                                                imageVector = manualIcon,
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
                                        onClick = manualAction,
                                        enabled = manualEnabled,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag(manualTag)
                                    ) {
                                        if (!isActiveDrive && state.isSelfTestRunning) {
                                            CircularProgressIndicator(
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(16.dp),
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        } else {
                                            Icon(
                                                imageVector = manualIcon,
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
        }

        // Glanceable Today & Cars Card
        item(key = "home_today_and_cars_card") {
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
                                    text = "No Cars Added Yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Add your car's Bluetooth pairing so AutoSpot knows when you're driving.",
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
                            Text("Add Your First Car")
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val today = state.todayStats
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenHistory)
                                .padding(horizontal = 18.dp, vertical = 14.dp)
                                .testTag("dashboard_today_usage_row"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DataUsage,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column {
                                    Text(
                                        text = "Today's Hotspot",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (today != null) {
                                            val driveWord = if (today.driveCount == 1) "drive" else "drives"
                                            "${formatBytes(today.totalBytes)} • ${today.driveCount} $driveWord • ${formatDuration(today.hotspotActiveSeconds)}"
                                        } else {
                                            "No hotspot drives logged today"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Open Drive History",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            modifier = Modifier.padding(horizontal = 18.dp)
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenVehiclesSetup)
                                .padding(horizontal = 18.dp, vertical = 14.dp)
                                .testTag("manage_vehicles_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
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
                                        style = MaterialTheme.typography.titleSmall,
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
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Manage Saved Cars",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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
