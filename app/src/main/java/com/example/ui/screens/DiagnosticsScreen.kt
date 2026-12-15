package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.theme.LocalAutoSpotColors
import com.example.ui.theme.TelemetryLargeStyle
import com.example.ui.theme.TelemetrySmallStyle

@Composable
fun DiagnosticsScreen(
    state: AutoSpotUiState,
    onRefresh: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRunSelfTest: (Boolean) -> Unit,
    onClearTrace: () -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    val diag = state.diagnostics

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

        // Readiness Score Card
        if (diag != null) {
            item {
                val allPassed = diag.coreChecksPassedCount == diag.coreChecksTotalCount
                Card(
                    shape = RoundedCornerShape(26.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = diag.deviceModelLabel,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = diag.androidVersionLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "${diag.readinessScorePercent}%",
                                style = TelemetryLargeStyle,
                                color = if (allPassed) semantic.success else semantic.warning
                            )
                        }
                        LinearProgressIndicator(
                            progress = { diag.readinessScorePercent / 100f },
                            color = if (allPassed) semantic.success else semantic.warning,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(100.dp))
                        )
                        Text(
                            text = if (allPassed) {
                                "All 5 core Pixel background & accessibility optimizations verified."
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

        // Live Auto-Toggle Self-Test Console
        item {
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                            Text("Test ON")
                        }
                        FilledTonalButton(
                            onClick = { onRunSelfTest(false) },
                            enabled = !state.isSelfTestRunning,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("self_test_off_button")
                        ) {
                            Text("Test OFF")
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (state.live.traceLog.isEmpty()) {
                                Text(
                                    text = "No trace events yet. Tap Test ON or Test OFF to inspect the Accessibility engine live.",
                                    style = TelemetrySmallStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                state.live.traceLog.take(8).forEach { entry ->
                                    Text(
                                        text = "[${entry.timestamp}] ${entry.message}",
                                        style = TelemetrySmallStyle,
                                        color = if (entry.isError) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Individual Real-Time OS Optimization Audits
        if (diag != null) {
            item {
                Text(
                    text = "System & Optimization Audits",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            item {
                DiagnosticAuditCard(
                    icon = Icons.Default.AccessibilityNew,
                    title = "Hotspot Accessibility Engine",
                    statusText = when {
                        diag.accessibilityServiceBound -> "Active & Bound (SystemUI only)"
                        diag.accessibilitySettingEnabled -> "Enabled in Settings — Re-toggle if idle"
                        else -> "Not Enabled (Required for hands-free)"
                    },
                    description = "Strictly limited to com.android.systemui. Sideloaded APKs require: App Info → ⋮ → Allow restricted settings first.",
                    isPassed = diag.accessibilityServiceBound,
                    actionContent = {
                        if (!diag.accessibilityServiceBound) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { PixelSystemProbes.openAppInfoSettings(context) },
                                    modifier = Modifier.testTag("diag_open_app_info")
                                ) {
                                    Text("App Info (⋮)")
                                }
                                Button(
                                    onClick = { PixelSystemProbes.openAccessibilitySettings(context) },
                                    modifier = Modifier.testTag("diag_open_accessibility")
                                ) {
                                    Text("Enable Engine")
                                }
                            }
                        }
                    }
                )
            }

            item {
                DiagnosticAuditCard(
                    icon = Icons.Default.BatterySaver,
                    title = "Pixel Battery Optimization",
                    statusText = if (diag.ignoringBatteryOptimizations) "Unrestricted (Optimal)" else "Optimized (May Sleep)",
                    description = "Setting AutoSpot to Unrestricted stops Pixel Adaptive Battery and Doze mode from delaying Bluetooth connection wakes.",
                    isPassed = diag.ignoringBatteryOptimizations,
                    actionContent = {
                        if (!diag.ignoringBatteryOptimizations) {
                            FilledTonalButton(
                                onClick = { PixelSystemProbes.openBatteryOptimizationSettings(context) },
                                modifier = Modifier.testTag("diag_fix_battery_button")
                            ) {
                                Text("Set Unrestricted")
                            }
                        }
                    }
                )
            }

            item {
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
                                Button(
                                    onClick = onRequestPermissions,
                                    modifier = Modifier.testTag("diag_grant_bt_button")
                                ) {
                                    Text("Grant Bluetooth")
                                }
                            }
                            !diag.bluetoothEnabled -> {
                                FilledTonalButton(
                                    onClick = { PixelSystemProbes.openBluetoothSettings(context) }
                                ) {
                                    Text("Turn ON Bluetooth")
                                }
                            }
                        }
                    }
                )
            }

            item {
                DiagnosticAuditCard(
                    icon = Icons.Default.NotificationsActive,
                    title = "Notifications & Live Grace Alerts",
                    statusText = if (diag.notificationPermissionGranted) "Allowed" else "Permission Missing",
                    description = "Displays the ongoing connectedDevice telemetry strip, Cancel Auto-Off action, and low-battery alerts.",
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

            item {
                DiagnosticAuditCard(
                    icon = Icons.Default.WifiTethering,
                    title = "Live SoftAP Interface & Cellular Probe",
                    statusText = if (diag.hotspotInterfaceActive) {
                        "Hotspot Active (${diag.activeHotspotInterfaceName})"
                    } else if (diag.cellularAvailable) {
                        "Hotspot Idle • Network Ready"
                    } else {
                        "Hotspot Idle • Offline"
                    },
                    description = "Uses non-reflection Android NetworkInterface inspection to confirm whether tethering is live without hidden APIs.",
                    isPassed = diag.cellularAvailable || diag.hotspotInterfaceActive,
                    actionContent = {
                        OutlinedButton(
                            onClick = { PixelSystemProbes.openHotspotSettings(context) }
                        ) {
                            Text(stringResource(R.string.action_open_hotspot_settings))
                        }
                    }
                )
            }

            item {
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Pixel Dynamic Color (Material You)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Match app accents to your Pixel wallpaper palette",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.settings.useDynamicColor,
                                onCheckedChange = onToggleDynamicColor,
                                modifier = Modifier.testTag("dynamic_color_switch")
                            )
                        }
                    }
                }
            }
        }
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
                    modifier = Modifier.weight(1f)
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
