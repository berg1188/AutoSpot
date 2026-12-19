package com.example.ui.screens

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.WifiTethering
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.service.TraceEntry
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.safeLaunchSettings
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetryMediumStyle
import com.example.ui.theme.TelemetrySmallStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: AutoSpotUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRunSelfTest: (Boolean) -> Unit,
    onClearTrace: () -> Unit,
    onUpdateBatteryFloor: (Int) -> Unit,
    onUpdateChargingOverride: (Boolean) -> Unit,
    onUpdateAutoDisableOnDisconnect: (Boolean) -> Unit,
    onUpdateMidDrivePause: (Boolean) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    val diag = state.diagnostics

    var advancedDiagExpanded by rememberSaveable {
        mutableStateOf(state.live.traceLog.any { it.isError })
    }

    val appInfoLabel = stringResource(R.string.action_open_app_info)
    val accessibilityLabel = stringResource(R.string.action_open_accessibility)
    val batteryLabel = stringResource(R.string.action_open_battery_settings)
    val bluetoothLabel = stringResource(R.string.action_open_bluetooth_settings)
    val hotspotLabel = stringResource(R.string.action_open_hotspot_settings)
    val securityLabel = stringResource(R.string.action_open_security_settings)

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header with Back Arrow & Refresh
        item(key = "settings_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.nav_settings),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Battery rules, health & troubleshooting",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_diagnostics_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh status"
                    )
                }
            }
        }

        // Section 1: Battery Protection (moved from Home)
        item(key = "settings_battery_protection") {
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
                    modifier = Modifier.padding(18.dp),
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
                                text = "Battery Protection",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Keeps your phone battery safe during drives",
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
                                text = "Minimum Battery Limit",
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
                            text = "Hotspot won't auto-start when phone battery is under $sliderFloor%.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    SettingsToggleRow(
                        title = "Allow While Charging",
                        subtitle = "Start hotspot anytime your phone is plugged in or on a wireless charger",
                        checked = state.settings.overrideFloorWhenCharging,
                        onCheckedChange = onUpdateChargingOverride,
                        testTag = "override_charging_switch"
                    )

                    SettingsToggleRow(
                        title = "Auto-Off When Parked",
                        subtitle = "Turn off hotspot automatically after each car's delay expires",
                        checked = state.settings.autoDisableOnDisconnect,
                        onCheckedChange = onUpdateAutoDisableOnDisconnect,
                        testTag = "auto_disable_disconnect_switch"
                    )

                    SettingsToggleRow(
                        title = "Pause on Low Battery Mid-Drive",
                        subtitle = "Turn off hotspot if battery drops below your limit while unplugged",
                        checked = state.settings.pauseHotspotOnMidDriveLowBattery,
                        onCheckedChange = onUpdateMidDrivePause,
                        testTag = "mid_drive_pause_switch"
                    )
                }
            }
        }

        // Section 2: Appearance
        item(key = "settings_appearance") {
            val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Palette,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Appearance",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = state.settings.useDynamicColor,
                                enabled = dynamicSupported,
                                role = Role.Switch,
                                onValueChange = onToggleDynamicColor
                            )
                            .padding(vertical = 4.dp)
                            .testTag("dynamic_color_switch"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text("Wallpaper Dynamic Color", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (dynamicSupported) {
                                    "Match app colors to your phone's wallpaper"
                                } else {
                                    "Requires Android 12 or newer (using AutoSpot Teal)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.settings.useDynamicColor,
                            enabled = dynamicSupported,
                            onCheckedChange = null
                        )
                    }
                }
            }
        }

        // Section 3: System Health & Readiness
        if (diag != null) {
            item(key = "settings_health_heading") {
                Text(
                    text = "System Health",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            item(key = "settings_readiness_card") {
                val allPassed = diag.coreChecksPassedCount == diag.coreChecksTotalCount
                val targetFraction = (diag.readinessScorePercent / 100f).coerceIn(0f, 1f)
                val animatedFraction by animateFloatAsState(
                    targetValue = targetFraction,
                    animationSpec = tween(durationMillis = 550),
                    label = "readiness_gauge_progress"
                )
                val gaugeColor by animateColorAsState(
                    targetValue = if (allPassed) semantic.success else semantic.warning,
                    animationSpec = tween(durationMillis = 350),
                    label = "readiness_gauge_color"
                )
                val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                val gaugeDescription = stringResource(R.string.cd_readiness_gauge, diag.readinessScorePercent)

                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .semantics { contentDescription = gaugeDescription }
                                    .testTag("readiness_gauge"),
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(modifier = Modifier.size(72.dp)) {
                                    val strokeWidth = 8.dp.toPx()
                                    drawArc(
                                        color = trackColor,
                                        startAngle = -90f,
                                        sweepAngle = 360f,
                                        useCenter = false,
                                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                                    )
                                    drawArc(
                                        color = gaugeColor,
                                        startAngle = -90f,
                                        sweepAngle = 360f * animatedFraction,
                                        useCenter = false,
                                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                                    )
                                }
                                Text(
                                    text = "${diag.readinessScorePercent}%",
                                    style = TelemetryMediumStyle,
                                    color = gaugeColor
                                )
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = diag.deviceModelLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = diag.androidVersionLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                StatusPill(
                                    label = "${diag.coreChecksPassedCount}/${diag.coreChecksTotalCount} Checks Ready",
                                    contentColor = if (allPassed) semantic.success else semantic.warning,
                                    containerColor = if (allPassed) semantic.successContainer else semantic.warningContainer,
                                    icon = if (allPassed) Icons.Default.CheckCircle else Icons.Default.WarningAmber
                                )
                            }
                        }

                        LinearProgressIndicator(
                            progress = { animatedFraction },
                            color = gaugeColor,
                            trackColor = trackColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(100.dp))
                        )
                    }
                }
            }

            item(key = "health_accessibility") {
                HealthAuditCard(
                    icon = Icons.Default.AccessibilityNew,
                    title = "Auto-Toggle Helper",
                    statusText = when {
                        diag.accessibilityServiceBound -> "Connected"
                        diag.accessibilitySettingEnabled -> "Needs Re-toggle"
                        else -> "Off"
                    },
                    description = if (diag.accessibilitySettingEnabled && !diag.accessibilityServiceBound) {
                        "Toggle AutoSpot Hotspot Helper OFF and ON in Accessibility Settings."
                    } else {
                        "Used only with Android Quick Settings to toggle your Hotspot. First tap App Info → ⋮ → Allow restricted settings."
                    },
                    isPassed = diag.accessibilityServiceBound,
                    actionContent = {
                        if (!diag.accessibilityServiceBound) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        safeLaunchSettings(
                                            context = context,
                                            targetLabel = appInfoLabel,
                                            onError = onShowMessage,
                                            launch = PixelSystemProbes::openAppInfoSettings
                                        )
                                    },
                                    modifier = Modifier.testTag("diag_open_app_info")
                                ) {
                                    Text("App Info (⋮)")
                                }
                                Button(
                                    onClick = {
                                        safeLaunchSettings(
                                            context = context,
                                            targetLabel = accessibilityLabel,
                                            onError = onShowMessage,
                                            launch = PixelSystemProbes::openAccessibilitySettings
                                        )
                                    },
                                    modifier = Modifier.testTag("diag_open_accessibility")
                                ) {
                                    Text("Enable Helper")
                                }
                            }
                        }
                    }
                )
            }

            item(key = "health_battery") {
                HealthAuditCard(
                    icon = Icons.Default.BatterySaver,
                    title = "Background Battery",
                    statusText = if (diag.ignoringBatteryOptimizations) "Unrestricted" else "Restricted",
                    description = "Prevents Android from sleeping AutoSpot between drives.",
                    isPassed = diag.ignoringBatteryOptimizations,
                    actionContent = {
                        if (!diag.ignoringBatteryOptimizations) {
                            FilledTonalButton(
                                onClick = {
                                    safeLaunchSettings(
                                        context = context,
                                        targetLabel = batteryLabel,
                                        onError = onShowMessage,
                                        launch = PixelSystemProbes::openBatteryOptimizationSettings
                                    )
                                },
                                modifier = Modifier.testTag("diag_fix_battery_button")
                            ) {
                                Text(batteryLabel)
                            }
                        }
                    }
                )
            }

            item(key = "health_bluetooth") {
                HealthAuditCard(
                    icon = Icons.Default.Bluetooth,
                    title = "Bluetooth & Car Detection",
                    statusText = when {
                        diag.bluetoothPermissionGranted && diag.bluetoothEnabled -> "Ready"
                        !diag.bluetoothPermissionGranted -> "Permission Needed"
                        else -> "Bluetooth Off"
                    },
                    description = "Watches your saved car pairings with zero location access.",
                    isPassed = diag.bluetoothPermissionGranted && diag.bluetoothEnabled,
                    actionContent = {
                        when {
                            !diag.bluetoothPermissionGranted -> {
                                Button(
                                    onClick = onRequestPermissions,
                                    modifier = Modifier.testTag("diag_grant_bt_button")
                                ) {
                                    Text("Allow Bluetooth")
                                }
                            }
                            !diag.bluetoothEnabled -> {
                                FilledTonalButton(
                                    onClick = {
                                        safeLaunchSettings(
                                            context = context,
                                            targetLabel = bluetoothLabel,
                                            onError = onShowMessage,
                                            launch = PixelSystemProbes::openBluetoothSettings
                                        )
                                    },
                                    modifier = Modifier.testTag("diag_enable_bt_button")
                                ) {
                                    Text("Open Bluetooth")
                                }
                            }
                        }
                    }
                )
            }

            item(key = "health_notifications") {
                HealthAuditCard(
                    icon = Icons.Default.NotificationsActive,
                    title = "Notifications",
                    statusText = if (diag.notificationPermissionGranted) "Allowed" else "Permission Needed",
                    description = "Shows the Keep Hotspot On countdown when you park.",
                    isPassed = diag.notificationPermissionGranted,
                    actionContent = {
                        if (!diag.notificationPermissionGranted) {
                            FilledTonalButton(
                                onClick = onRequestPermissions,
                                modifier = Modifier.testTag("diag_grant_notif_button")
                            ) {
                                Text("Allow Notifications")
                            }
                        }
                    }
                )
            }

            item(key = "health_hotspot_network") {
                HealthAuditCard(
                    icon = Icons.Default.WifiTethering,
                    title = "Hotspot & Mobile Data",
                    statusText = when {
                        diag.hotspotInterfaceActive -> "Hotspot On (${diag.activeHotspotInterfaceName ?: "Active"})"
                        diag.cellularAvailable -> "Cellular Ready"
                        else -> "Waiting for Cellular"
                    },
                    description = "Checks whether your phone's hotspot interface and mobile connection are ready.",
                    isPassed = diag.cellularAvailable || diag.hotspotInterfaceActive,
                    actionContent = {
                        OutlinedButton(
                            onClick = {
                                safeLaunchSettings(
                                    context = context,
                                    targetLabel = hotspotLabel,
                                    onError = onShowMessage,
                                    launch = PixelSystemProbes::openHotspotSettings
                                )
                            }
                        ) {
                            Text(hotspotLabel)
                        }
                    }
                )
            }

            // Extend Unlock Card for Hands-Free While Screen Off
            item(key = "health_extend_unlock") {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.LockOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Hands-Free While Locked (Extend Unlock)",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Text(
                            text = "Android blocks Hotspot toggling while PIN-locked. Add your car under Extend Unlock → Trusted Devices so AutoSpot can wake and start hotspot even from a pocket or purse.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = {
                                safeLaunchSettings(
                                    context = context,
                                    targetLabel = securityLabel,
                                    onError = onShowMessage,
                                    launch = PixelSystemProbes::openExtendUnlockSettings
                                )
                            },
                            modifier = Modifier.testTag("diag_open_extend_unlock_button")
                        ) {
                            Text(securityLabel)
                        }
                    }
                }
            }
        }

        // Section 4: Collapsible Advanced Troubleshooting (Self-Test & Trace Log)
        item(key = "settings_advanced_troubleshooting") {
            val recentTrace = state.live.traceLog.take(8)
            val lockGuidanceNeeded = recentTrace.any {
                it.message.contains("locked", ignoreCase = true) ||
                    it.message.contains("unlock", ignoreCase = true)
            }
            val tileGuidanceNeeded = recentTrace.any {
                it.message.contains("tile not found", ignoreCase = true) ||
                    it.message.contains("page 2", ignoreCase = true) ||
                    it.message.contains("unavailable", ignoreCase = true)
            }
            val accessibilityGuidanceNeeded = recentTrace.any {
                (it.message.contains("accessibility", ignoreCase = true) ||
                    it.message.contains("helper", ignoreCase = true)) && it.isError
            }

            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) {
                                advancedDiagExpanded = !advancedDiagExpanded
                            }
                            .testTag("toggle_advanced_diagnostics"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Terminal,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "Advanced Troubleshooting",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "Test Hotspot toggle & view recent activity log",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            imageVector = if (advancedDiagExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle troubleshooting"
                        )
                    }

                    AnimatedVisibility(visible = advancedDiagExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = { onRunSelfTest(true) },
                                    enabled = !state.isSelfTestRunning,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("self_test_on_button")
                                ) {
                                    if (state.isSelfTestRunning) {
                                        CircularProgressIndicator(
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp),
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    } else {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text("Test ON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                FilledTonalButton(
                                    onClick = { onRunSelfTest(false) },
                                    enabled = !state.isSelfTestRunning,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("self_test_off_button")
                                ) {
                                    Text("Test OFF", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            if (state.live.traceLog.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = onClearTrace,
                                        modifier = Modifier.testTag("clear_trace_button")
                                    ) {
                                        Text("Clear Log")
                                    }
                                }
                            }

                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("self_test_console_surface")
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (recentTrace.isEmpty()) {
                                        Text(
                                            text = "No recent activity yet. Tap Test ON or Test OFF to test Quick Settings.",
                                            style = TelemetrySmallStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        recentTrace.forEach { entry ->
                                            TraceConsoleLine(entry = entry)
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = lockGuidanceNeeded || tileGuidanceNeeded || accessibilityGuidanceNeeded
                            ) {
                                val guidanceText = when {
                                    accessibilityGuidanceNeeded ->
                                        "Auto-Toggle Helper isn't active yet. Open App Info → ⋮ → Allow restricted settings, then enable AutoSpot in Accessibility Settings."
                                    tileGuidanceNeeded ->
                                        "Quick Settings tip: Swipe down twice → Edit → move your Hotspot tile onto Page 1."
                                    else ->
                                        "Lock-screen tip: Add your car to Extend Unlock (Trusted Devices) for automatic starts without unlocking."
                                }
                                Surface(
                                    color = semantic.warningContainer,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("self_test_guidance_banner")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Info,
                                                contentDescription = null,
                                                tint = semantic.warning,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = "Tip",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = semantic.warning
                                            )
                                        }
                                        Text(
                                            text = guidanceText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = semantic.warning
                                        )
                                        if (accessibilityGuidanceNeeded) {
                                            OutlinedButton(
                                                onClick = {
                                                    safeLaunchSettings(
                                                        context = context,
                                                        targetLabel = accessibilityLabel,
                                                        onError = onShowMessage,
                                                        launch = PixelSystemProbes::openAccessibilitySettings
                                                    )
                                                }
                                            ) {
                                                Text("Open Accessibility")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "settings_version_footer") {
            Text(
                text = "AutoSpot v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) · 100% On-Device",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .testTag("settings_version_footer")
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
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

@Composable
private fun TraceConsoleLine(entry: TraceEntry) {
    val semantic = LocalAutoSpotColors.current
    val lower = entry.message.lowercase()
    val dotColor: Color
    val textColor: Color

    when {
        entry.isError -> {
            dotColor = MaterialTheme.colorScheme.error
            textColor = MaterialTheme.colorScheme.error
        }
        listOf("locked", "unlock", "page 2", "interrupted", "blocked", "unavailable").any { lower.contains(it) } -> {
            dotColor = semantic.warning
            textColor = semantic.warning
        }
        listOf("already", "switched", "closed", "verified", "connected", "→ on", "→ off", "tapped", "woke").any { lower.contains(it) } -> {
            dotColor = semantic.success
            textColor = MaterialTheme.colorScheme.onSurface
        }
        else -> {
            dotColor = MaterialTheme.colorScheme.primary
            textColor = MaterialTheme.colorScheme.onSurface
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = "[${entry.timestamp}] ${entry.message}",
            style = TelemetrySmallStyle,
            color = textColor,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HealthAuditCard(
    icon: ImageVector,
    title: String,
    statusText: String,
    description: String,
    isPassed: Boolean,
    actionContent: @Composable () -> Unit
) {
    val semantic = LocalAutoSpotColors.current
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier.fillMaxWidth()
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isPassed) semantic.success else semantic.warning
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Icon(
                    imageVector = if (isPassed) Icons.Default.CheckCircle else Icons.Default.WarningAmber,
                    contentDescription = stringResource(R.string.cd_diagnostic_status),
                    tint = if (isPassed) semantic.success else semantic.warning,
                    modifier = Modifier.size(22.dp)
                )
            }

            StatusPill(
                label = statusText,
                contentColor = if (isPassed) semantic.success else semantic.warning,
                containerColor = if (isPassed) semantic.successContainer else semantic.warningContainer,
                icon = if (isPassed) Icons.Default.CheckCircle else Icons.Default.ErrorOutline
            )

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            actionContent()
        }
    }
}
