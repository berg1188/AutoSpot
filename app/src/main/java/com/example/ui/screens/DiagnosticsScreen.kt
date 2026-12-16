package com.example.ui.screens

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.service.TraceEntry
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.safeLaunchSettings
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetryMediumStyle
import com.example.ui.theme.TelemetrySmallStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    state: AutoSpotUiState,
    onRefresh: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRunSelfTest: (Boolean) -> Unit,
    onClearTrace: () -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    val diag = state.diagnostics

    val appInfoLabel = stringResource(R.string.action_open_app_info)
    val accessibilityLabel = stringResource(R.string.action_open_accessibility)
    val batteryLabel = stringResource(R.string.action_open_battery_settings)
    val bluetoothLabel = stringResource(R.string.action_open_bluetooth_settings)
    val hotspotLabel = stringResource(R.string.action_open_hotspot_settings)

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "diag_header") {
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
                        text = "Pixel Check",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "OS optimizations, permissions & live auto-toggle test",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_diagnostics_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh diagnostics"
                    )
                }
            }
        }

        // Animated Readiness Gauge & Score Card
        if (diag != null) {
            item(key = "diag_readiness_card") {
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
                    shape = RoundedCornerShape(26.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(76.dp)
                                    .semantics { contentDescription = gaugeDescription }
                                    .testTag("readiness_gauge"),
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(modifier = Modifier.size(76.dp)) {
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
                                    style = MaterialTheme.typography.titleLarge,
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

                        Text(
                            text = if (allPassed) {
                                "All ${diag.coreChecksTotalCount} core Pixel background & accessibility optimizations verified."
                            } else {
                                "${diag.coreChecksPassedCount} of ${diag.coreChecksTotalCount} core Pixel checks passed. Fix amber items below for flawless reliability."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Enhanced Live Auto-Toggle Self-Test Console
        item(key = "diag_self_test_console") {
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
                it.message.contains("accessibility", ignoreCase = true) && it.isError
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
                        modifier = Modifier.fillMaxWidth(),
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
                            Text(
                                text = "Live Auto-Toggle Self-Test",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        if (state.live.traceLog.isNotEmpty()) {
                            TextButton(
                                onClick = onClearTrace,
                                modifier = Modifier.testTag("clear_trace_button")
                            ) {
                                Text("Clear")
                            }
                        }
                    }

                    Text(
                        text = "Verifies AutoSpot can expand Quick Settings, read your Pixel Hotspot tile state idempotently, tap it, and dismiss the shade cleanly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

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
                                    text = "No trace events yet. Tap Test ON or Test OFF to inspect the Accessibility engine live.",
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
                                "Accessibility service isn't bound yet. For sideloaded APKs, open App Info → ⋮ → Allow restricted settings, then enable AutoSpot in Accessibility Settings."
                            tileGuidanceNeeded ->
                                "Hotspot tile tip: Swipe down twice from status bar → tap Edit (pencil) → drag Hotspot onto Page 1 so Quick Settings finds it immediately."
                            else ->
                                "Lock-screen tip: Pixel protects network Quick Settings tiles while locked. AutoSpot queues your toggle and fires automatically upon unlock."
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
                                        text = "Troubleshooting Tip",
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

        // Individual Real-Time OS Optimization Audits
        if (diag != null) {
            item(key = "diag_audits_heading") {
                Text(
                    text = "System & Optimization Audits",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            item(key = "diag_audit_accessibility") {
                DiagnosticAuditCard(
                    icon = Icons.Default.AccessibilityNew,
                    title = "Hotspot Accessibility Engine",
                    statusText = when {
                        diag.accessibilityServiceBound -> "Active & Bound (SystemUI only)"
                        diag.accessibilitySettingEnabled -> "Enabled in Settings — Re-toggle if idle"
                        else -> "Not Enabled (Required for hands-free)"
                    },
                    description = if (diag.accessibilitySettingEnabled && !diag.accessibilityServiceBound) {
                        "Setting appears enabled but the service isn't bound yet. Toggle AutoSpot Hotspot Engine OFF and ON in Accessibility Settings (or verify App Info → ⋮ → Allow restricted settings)."
                    } else {
                        "Strictly limited to com.android.systemui. Sideloaded APKs require: App Info → ⋮ → Allow restricted settings first."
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
                                    Text("Enable Engine")
                                }
                            }
                        }
                    }
                )
            }

            item(key = "diag_audit_battery") {
                DiagnosticAuditCard(
                    icon = Icons.Default.BatterySaver,
                    title = "Pixel Battery Optimization",
                    statusText = if (diag.ignoringBatteryOptimizations) "Unrestricted (Optimal)" else "Optimized (May Sleep)",
                    description = "Setting AutoSpot to Unrestricted stops Pixel Adaptive Battery and Doze mode from delaying Bluetooth connection wakes.",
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
                                Text("Set Unrestricted")
                            }
                        }
                    }
                )
            }

            item(key = "diag_audit_bluetooth") {
                DiagnosticAuditCard(
                    icon = Icons.Default.Bluetooth,
                    title = "Bluetooth Radio & Nearby Permission",
                    statusText = when {
                        diag.bluetoothPermissionGranted && diag.bluetoothEnabled -> "Granted & Radio ON"
                        !diag.bluetoothPermissionGranted -> "Permission Missing"
                        else -> "Bluetooth Radio OFF"
                    },
                    description = "Reads paired vehicles and HFP/A2DP audio profile connections with zero location permissions.",
                    isPassed = diag.bluetoothPermissionGranted && diag.bluetoothEnabled,
                    actionContent = {
                        when {
                            !diag.bluetoothPermissionGranted -> {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = onRequestPermissions,
                                        modifier = Modifier.testTag("diag_grant_bt_button")
                                    ) {
                                        Text("Grant Bluetooth")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            safeLaunchSettings(
                                                context = context,
                                                targetLabel = appInfoLabel,
                                                onError = onShowMessage,
                                                launch = PixelSystemProbes::openAppInfoSettings
                                            )
                                        }
                                    ) {
                                        Text("App Info")
                                    }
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
                                    Text("Turn ON Bluetooth")
                                }
                            }
                        }
                    }
                )
            }

            item(key = "diag_audit_notifications") {
                DiagnosticAuditCard(
                    icon = Icons.Default.NotificationsActive,
                    title = "Notifications & Live Grace Alerts",
                    statusText = if (diag.notificationPermissionGranted) "Allowed" else "Permission Missing",
                    description = "Displays the ongoing connectedDevice telemetry strip, Cancel Auto-Off action, and low-battery alerts.",
                    isPassed = diag.notificationPermissionGranted,
                    actionContent = {
                        if (!diag.notificationPermissionGranted) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = onRequestPermissions,
                                    modifier = Modifier.testTag("diag_grant_notif_button")
                                ) {
                                    Text("Allow Notifications")
                                }
                                OutlinedButton(
                                    onClick = {
                                        safeLaunchSettings(
                                            context = context,
                                            targetLabel = appInfoLabel,
                                            onError = onShowMessage,
                                            launch = PixelSystemProbes::openAppInfoSettings
                                        )
                                    }
                                ) {
                                    Text("App Info")
                                }
                            }
                        }
                    }
                )
            }

            item(key = "diag_audit_softap") {
                DiagnosticAuditCard(
                    icon = Icons.Default.WifiTethering,
                    title = "Live SoftAP Interface & Cellular Probe",
                    statusText = when {
                        diag.hotspotInterfaceActive -> "Hotspot Active (${diag.activeHotspotInterfaceName ?: "SoftAP"})"
                        diag.cellularAvailable -> "Hotspot Idle • Network Ready"
                        else -> "Hotspot Idle • Offline"
                    },
                    description = "Uses non-reflection Android NetworkInterface inspection to confirm whether tethering is live without hidden APIs.",
                    isPassed = diag.cellularAvailable || diag.hotspotInterfaceActive,
                    actionContent = {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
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
                            if (!diag.cellularAvailable && !diag.hotspotInterfaceActive) {
                                FilledTonalButton(onClick = onRefresh) {
                                    Text("Re-check Network")
                                }
                            }
                        }
                    }
                )
            }

            item(key = "diag_lockscreen_appearance") {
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
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Pixel Lock-Screen & Appearance",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Text(
                            text = "Lock-screen tip: Keep Pixel's Hotspot Quick Settings tile on Page 1. On Android 15/16+, if your carrier or security policy requires unlock to toggle network tiles, AutoSpot automatically sends a 1-tap fallback notification.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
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
                                Text("Pixel Dynamic Color (Material You)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (dynamicSupported) {
                                        "Match app accents to your Pixel wallpaper palette"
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
        }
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
        listOf("already", "switched", "dismissed", "verified", "connected", "→ on", "→ off", "tapped").any { lower.contains(it) } -> {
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
private fun DiagnosticAuditCard(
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
