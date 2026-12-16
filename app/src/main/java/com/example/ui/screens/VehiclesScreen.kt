package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ElectricCar
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TipsAndUpdates
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.VehicleCategory
import com.example.data.model.VehicleProfile
import com.example.system.PairedBluetoothDeviceInfo
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.formatBytes
import com.example.ui.components.formatHourLabel
import com.example.ui.components.safeLaunchSettings
import com.example.ui.theme.LocalAutoSpotColors
import kotlin.math.roundToInt

private val macAddressPattern = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VehiclesScreen(
    state: AutoSpotUiState,
    onRequestPermissions: () -> Unit,
    onRefreshDevices: () -> Unit,
    onAddPairedDevice: (PairedBluetoothDeviceInfo) -> Unit,
    onAddCustomVehicle: (String, String, VehicleCategory) -> Unit,
    onToggleVehicleEnabled: (VehicleProfile, Boolean) -> Unit,
    onUpdateVehicle: (VehicleProfile) -> Unit,
    onRemoveVehicle: (String, String) -> Unit,
    onDismissTips: () -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    var showAddSheet by remember { mutableStateOf(false) }
    var editingVehicle by remember { mutableStateOf<VehicleProfile?>(null) }
    var vehiclePendingDelete by remember { mutableStateOf<VehicleProfile?>(null) }
    var setupExpanded by rememberSaveable { mutableStateOf(!state.isFullyReady) }

    LaunchedEffect(state.isFullyReady) {
        if (state.isFullyReady) {
            setupExpanded = false
        }
    }

    val bytesByVehicleMac = remember(state.sessions) {
        state.sessions.groupBy { it.vehicleMac.trim().uppercase() }
            .mapValues { (_, list) -> list.sumOf { it.effectiveMobileBytes } }
    }

    val btSettingsLabel = stringResource(R.string.action_open_bluetooth_settings)
    val appInfoLabel = stringResource(R.string.action_open_app_info)
    val accessibilityLabel = stringResource(R.string.action_open_accessibility)
    val batterySettingsLabel = stringResource(R.string.action_open_battery_settings)
    val securitySettingsLabel = stringResource(R.string.action_open_security_settings)

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "cars_header") {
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
                        text = "Your Cars",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Pick which vehicles trigger hotspot automatically",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = {
                        onRefreshDevices()
                        showAddSheet = true
                    },
                    modifier = Modifier.testTag("add_vehicle_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add")
                }
            }
        }

        // Interactive 4-Step Automatic Quick Setup Card (no manual checkboxes!)
        item(key = "cars_setup_card") {
            val diag = state.diagnostics
            val setupFraction by animateFloatAsState(
                targetValue = (state.setupCompletedSteps.toFloat() / state.setupTotalSteps.toFloat())
                    .coerceIn(0f, 1f),
                animationSpec = tween(durationMillis = 400),
                label = "cars_setup_progress"
            )
            val cardBorder by animateColorAsState(
                targetValue = if (state.isFullyReady) semantic.success.copy(alpha = 0.4f) else Color.Transparent,
                animationSpec = tween(durationMillis = 350),
                label = "setup_card_border"
            )
            val collapseDesc = stringResource(R.string.cd_toggle_checklist)

            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                border = if (cardBorder != Color.Transparent) BorderStroke(1.dp, cardBorder) else null,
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
                            .clickable(
                                role = Role.Button,
                                onClickLabel = collapseDesc
                            ) { setupExpanded = !setupExpanded }
                            .testTag("toggle_setup_checklist"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Quick Setup (${state.setupCompletedSteps}/${state.setupTotalSteps})",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (state.isFullyReady) {
                                    StatusPill(
                                        label = "All Set",
                                        contentColor = semantic.success,
                                        containerColor = semantic.successContainer,
                                        icon = Icons.Default.Verified,
                                        modifier = Modifier.testTag("setup_all_done_badge")
                                    )
                                }
                            }
                            Text(
                                text = if (state.isFullyReady) {
                                    "All 4 steps verified automatically — ready for hands-free drives"
                                } else {
                                    "4 quick steps so your hotspot starts & stops automatically"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.isFullyReady) semantic.success else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (setupExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = collapseDesc,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    LinearProgressIndicator(
                        progress = { setupFraction },
                        color = if (state.isFullyReady) semantic.success else MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(100.dp))
                    )

                    AnimatedVisibility(visible = setupExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                            // Step 1: Bluetooth + Notifications
                            val permsDone = diag?.bluetoothPermissionGranted == true &&
                                diag.notificationPermissionGranted
                            SetupStepRow(
                                stepNumber = 1,
                                title = "Allow Bluetooth & Notifications",
                                description = "Detects when your car connects and shows live countdown controls.",
                                completed = permsDone
                            ) {
                                if (!permsDone) {
                                    FilledTonalButton(
                                        onClick = onRequestPermissions,
                                        modifier = Modifier.testTag("setup_grant_permissions_button")
                                    ) {
                                        Text("Allow Permissions")
                                    }
                                }
                            }

                            // Step 2: Pick Your Car
                            SetupStepRow(
                                stepNumber = 2,
                                title = "Pick Your Car",
                                description = "Pair your car in Bluetooth settings first, then choose it here.",
                                completed = state.vehicles.isNotEmpty()
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilledTonalButton(
                                        onClick = {
                                            onRefreshDevices()
                                            showAddSheet = true
                                        },
                                        modifier = Modifier.testTag("setup_pick_vehicle_button")
                                    ) {
                                        Text("Pick Paired Car")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            safeLaunchSettings(
                                                context = context,
                                                targetLabel = btSettingsLabel,
                                                onError = onShowMessage,
                                                launch = PixelSystemProbes::openBluetoothSettings
                                            )
                                        }
                                    ) {
                                        Text("Bluetooth Settings")
                                    }
                                }
                            }

                            // Step 3: Enable Auto-Toggle Helper
                            val accDone = diag?.accessibilityServiceBound == true
                            SetupStepRow(
                                stepNumber = 3,
                                title = "Enable Auto-Toggle Helper",
                                description = "1) Open App Info → tap ⋮ (top right) → Allow restricted settings. 2) Open Accessibility → turn ON \"AutoSpot Hotspot Helper\".",
                                completed = accDone
                            ) {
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
                                        modifier = Modifier.testTag("setup_open_app_info_button")
                                    ) {
                                        Text("1. App Info")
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
                                        modifier = Modifier.testTag("setup_open_accessibility_button")
                                    ) {
                                        Text("2. Accessibility")
                                    }
                                }
                            }

                            // Step 4: Allow Background Battery (1-tap dialog)
                            val battDone = diag?.ignoringBatteryOptimizations == true
                            SetupStepRow(
                                stepNumber = 4,
                                title = "Allow Background Battery",
                                description = "Keeps car detection reliable even when your phone has been in a pocket or purse.",
                                completed = battDone
                            ) {
                                if (!battDone) {
                                    FilledTonalButton(
                                        onClick = {
                                            safeLaunchSettings(
                                                context = context,
                                                targetLabel = batterySettingsLabel,
                                                onError = onShowMessage,
                                                launch = PixelSystemProbes::openBatteryOptimizationSettings
                                            )
                                        },
                                        modifier = Modifier.testTag("setup_battery_unrestricted_button")
                                    ) {
                                        Text(batterySettingsLabel)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Contextual Dismissible Pro Tips (shown once ready until dismissed)
        if (state.isFullyReady && !state.settings.setupBannerDismissed) {
            item(key = "cars_pro_tips") {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cars_pro_tips_card")
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                    imageVector = Icons.Default.TipsAndUpdates,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Tips for Smooth Drives",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(
                                onClick = onDismissTips,
                                modifier = Modifier
                                    .size(32.dp)
                                    .testTag("dismiss_tips_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.action_dismiss),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        if (state.hasTeslaVehicle) {
                            Text(
                                text = "• Tesla tip: In your car's Wi-Fi settings for your phone, check \"Remain connected in Drive\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "• Quick Settings: Place Android's Hotspot tile on Page 1 so AutoSpot finds it instantly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "• In-pocket/purse start: Add your car to Extend Unlock (Trusted Devices) so hotspot starts even when your screen is off.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = {
                                safeLaunchSettings(
                                    context = context,
                                    targetLabel = securitySettingsLabel,
                                    onError = onShowMessage,
                                    launch = PixelSystemProbes::openExtendUnlockSettings
                                )
                            }
                        ) {
                            Text(securitySettingsLabel)
                        }
                    }
                }
            }
        }

        // Saved Cars Section Header
        item(key = "cars_list_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Saved Cars",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (state.vehicles.isNotEmpty()) {
                    StatusPill(
                        label = "${state.enabledVehicleCount}/${state.vehicles.size} Active",
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                }
            }
        }

        if (state.vehicles.isEmpty()) {
            item(key = "cars_empty_state") {
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vehicles_empty_state_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ElectricCar,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "No cars added yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Select your car's Bluetooth pairing so AutoSpot turns hotspot on when you drive and off when you park.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = {
                                onRefreshDevices()
                                showAddSheet = true
                            },
                            modifier = Modifier.testTag("empty_add_vehicle_button")
                        ) {
                            Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Choose Paired Car")
                        }
                    }
                }
            }
        } else {
            items(state.vehicles, key = { it.macAddress }) { vehicle ->
                val isConnected = state.live.connectedVehicleMac?.equals(vehicle.macAddress, ignoreCase = true) == true
                val totalCarBytes = bytesByVehicleMac[vehicle.macAddress.trim().uppercase()] ?: 0L
                val drivesText = pluralStringResource(
                    R.plurals.automated_drives_count,
                    vehicle.totalSessions,
                    vehicle.totalSessions
                )
                val summaryFoot = if (totalCarBytes > 0L) {
                    "$drivesText • ${formatBytes(totalCarBytes)} used"
                } else {
                    drivesText
                }

                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isConnected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        }
                    ),
                    border = if (isConnected) BorderStroke(1.dp, semantic.success.copy(alpha = 0.4f)) else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingVehicle = vehicle }
                        .testTag("vehicle_card_${vehicle.macAddress}")
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                                Surface(
                                    color = if (isConnected) semantic.successContainer else MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Icon(
                                        imageVector = vehicleIconFor(vehicle.categoryEnum),
                                        contentDescription = stringResource(R.string.cd_vehicle_icon),
                                        tint = if (isConnected) semantic.success else MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = vehicle.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = vehicle.categoryEnum.label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Switch(
                                checked = vehicle.isEnabled,
                                onCheckedChange = { onToggleVehicleEnabled(vehicle, it) },
                                modifier = Modifier
                                    .testTag("vehicle_switch_${vehicle.macAddress}")
                                    .semantics {
                                        contentDescription = "Enable hotspot automation for ${vehicle.displayName}"
                                    }
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (isConnected) {
                                StatusPill(
                                    label = "Connected",
                                    contentColor = semantic.success,
                                    containerColor = semantic.successContainer,
                                    icon = Icons.Default.Bluetooth
                                )
                            }
                            if (!vehicle.isEnabled) {
                                StatusPill(
                                    label = "Paused",
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    icon = Icons.Default.PauseCircleOutline
                                )
                            }
                            StatusPill(
                                label = if (vehicle.gracePeriodSeconds == 0) "Instant Off" else "Auto-off ${vehicle.gracePeriodSeconds}s",
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                icon = Icons.Default.Timer
                            )
                            if (vehicle.requireCharging) {
                                StatusPill(
                                    label = "Charger Required",
                                    contentColor = semantic.warning,
                                    containerColor = semantic.warningContainer,
                                    icon = Icons.Default.BatteryChargingFull
                                )
                            }
                            vehicle.customBatteryFloorPercent?.let { floor ->
                                StatusPill(
                                    label = "Floor ${floor.coerceIn(10, 50)}%",
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                                )
                            }
                            if (vehicle.quietHoursEnabled && vehicle.quietStartHour != vehicle.quietEndHour) {
                                StatusPill(
                                    label = "${formatHourLabel(vehicle.quietStartHour)}–${formatHourLabel(vehicle.quietEndHour)}",
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    icon = Icons.Default.NightsStay
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = summaryFoot,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(
                                onClick = { editingVehicle = vehicle },
                                modifier = Modifier.testTag("edit_vehicle_rules_${vehicle.macAddress}")
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Edit")
                            }
                        }
                    }
                }
            }
        }
    }

    // Add Paired Car Bottom Sheet
    if (showAddSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var manualMode by remember { mutableStateOf(false) }
        var manualName by remember { mutableStateOf("") }
        var manualMac by remember { mutableStateOf("") }
        var manualCategory by remember { mutableStateOf(VehicleCategory.EV) }

        val trimmedName = manualName.trim()
        val trimmedMac = manualMac.trim()
        val normalizedMac = trimmedMac.uppercase().replace('-', ':')
        val isMacValid = macAddressPattern.matches(trimmedMac)
        val macInputHasError = trimmedMac.isNotEmpty() && !isMacValid
        val configuredMacs = state.vehicles.map { it.macAddress.trim().uppercase() }.toSet()
        val macAlreadyExists = isMacValid && normalizedMac in configuredMacs

        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Add a Car",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Pick your car's Bluetooth pairing from your phone's paired devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val availablePaired = state.pairedDevices.filter {
                    it.macAddress.trim().uppercase() !in configuredMacs
                }

                if (state.diagnostics?.bluetoothPermissionGranted != true) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Bluetooth permission is needed to see your paired cars.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Button(onClick = onRequestPermissions) {
                                Text("Allow Bluetooth")
                            }
                        }
                    }
                } else if (availablePaired.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "No new paired cars found",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Pair your car in Bluetooth Settings first, then come back here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = {
                                    safeLaunchSettings(
                                        context = context,
                                        targetLabel = btSettingsLabel,
                                        onError = onShowMessage,
                                        launch = PixelSystemProbes::openBluetoothSettings
                                    )
                                }
                            ) {
                                Text(btSettingsLabel)
                            }
                        }
                    }
                } else {
                    availablePaired.forEach { device ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    onAddPairedDevice(device)
                                    showAddSheet = false
                                }
                                .testTag("paired_device_item_${device.macAddress}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                ) {
                                    Text(
                                        text = device.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = device.macAddress,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (device.isLikelyVehicleAudio) {
                                    StatusPill(
                                        label = "Car Audio",
                                        contentColor = semantic.success,
                                        containerColor = semantic.successContainer
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Icon(Icons.Default.Add, contentDescription = "Add ${device.name}")
                            }
                        }
                    }
                }

                HorizontalDivider()

                TextButton(
                    onClick = { manualMode = !manualMode },
                    modifier = Modifier.testTag("toggle_manual_vehicle_entry")
                ) {
                    Text(if (manualMode) "Hide Advanced Entry" else "Advanced: Add by Bluetooth address")
                }

                AnimatedVisibility(visible = manualMode) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = manualName,
                            onValueChange = { manualName = it.take(48) },
                            label = { Text("Car Name (e.g., Model 3)") },
                            singleLine = true,
                            isError = manualName.isNotEmpty() && trimmedName.isEmpty(),
                            supportingText = if (manualName.isNotEmpty() && trimmedName.isEmpty()) {
                                { Text("Enter a name for your car") }
                            } else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_vehicle_name_input")
                        )
                        OutlinedTextField(
                            value = manualMac,
                            onValueChange = { manualMac = it.take(17) },
                            label = { Text("Bluetooth Address (e.g., AA:BB:CC:DD:EE:FF)") },
                            singleLine = true,
                            isError = macInputHasError,
                            supportingText = {
                                when {
                                    macInputHasError -> Text("Enter 6 pairs like AA:BB:CC:DD:EE:FF")
                                    macAlreadyExists -> Text("This car is already saved — saving updates its name & type")
                                    else -> Text("Format: AA:BB:CC:DD:EE:FF")
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_vehicle_mac_input")
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VehicleCategory.entries.forEach { cat ->
                                FilterChip(
                                    selected = manualCategory == cat,
                                    onClick = { manualCategory = cat },
                                    label = { Text(cat.label) }
                                )
                            }
                        }
                        Button(
                            onClick = {
                                onAddCustomVehicle(trimmedName, normalizedMac, manualCategory)
                                showAddSheet = false
                            },
                            enabled = trimmedName.isNotBlank() && isMacValid,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("save_manual_vehicle_button")
                        ) {
                            Text("Save Car")
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // Edit Car Bottom Sheet
    editingVehicle?.let { current ->
        VehicleRuleEditorSheet(
            vehicle = current,
            globalFloor = state.settings.globalBatteryFloorPercent.coerceIn(10, 50),
            onDismiss = { editingVehicle = null },
            onSave = { updated ->
                onUpdateVehicle(updated)
                editingVehicle = null
            },
            onRequestDelete = {
                vehiclePendingDelete = current
            }
        )
    }

    // Delete Confirmation Dialog
    vehiclePendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { vehiclePendingDelete = null },
            title = { Text("Remove ${target.displayName}?") },
            text = {
                Text("AutoSpot will stop automating hotspot for ${target.displayName}. Your drive history stays on your phone.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveVehicle(target.macAddress, target.displayName)
                        vehiclePendingDelete = null
                        editingVehicle = null
                    },
                    modifier = Modifier.testTag("confirm_delete_vehicle_button")
                ) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { vehiclePendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun VehicleRuleEditorSheet(
    vehicle: VehicleProfile,
    globalFloor: Int,
    onDismiss: () -> Unit,
    onSave: (VehicleProfile) -> Unit,
    onRequestDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var displayName by remember(vehicle.macAddress) { mutableStateOf(vehicle.displayName) }
    var category by remember(vehicle.macAddress) { mutableStateOf(vehicle.categoryEnum) }
    var graceSeconds by remember(vehicle.macAddress) { mutableIntStateOf(vehicle.gracePeriodSeconds) }
    var requireCharging by remember(vehicle.macAddress) { mutableStateOf(vehicle.requireCharging) }
    var useCustomFloor by remember(vehicle.macAddress) { mutableStateOf(vehicle.customBatteryFloorPercent != null) }
    var customFloor by remember(vehicle.macAddress) {
        mutableIntStateOf((vehicle.customBatteryFloorPercent ?: globalFloor).coerceIn(10, 50))
    }
    var quietEnabled by remember(vehicle.macAddress) { mutableStateOf(vehicle.quietHoursEnabled) }
    var quietStart by remember(vehicle.macAddress) { mutableIntStateOf(vehicle.quietStartHour.coerceIn(0, 23)) }
    var quietEnd by remember(vehicle.macAddress) { mutableIntStateOf(vehicle.quietEndHour.coerceIn(0, 23)) }

    var advancedExpanded by remember(vehicle.macAddress) {
        mutableStateOf(
            vehicle.requireCharging ||
                vehicle.customBatteryFloorPercent != null ||
                vehicle.quietHoursEnabled
        )
    }

    val trimmedName = displayName.trim()
    val nameInvalid = trimmedName.isEmpty()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Car Settings",
                    style = MaterialTheme.typography.headlineSmall
                )
                IconButton(
                    onClick = onRequestDelete,
                    modifier = Modifier.testTag("delete_vehicle_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it.take(48) },
                label = { Text("Car Name") },
                singleLine = true,
                isError = nameInvalid,
                supportingText = if (nameInvalid) {
                    { Text("Car name cannot be blank") }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edit_vehicle_name_input")
            )

            Text(
                text = "Car Type",
                style = MaterialTheme.typography.titleSmall
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VehicleCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = category == cat,
                        onClick = { category = cat },
                        label = { Text(cat.label) }
                    )
                }
            }

            Text(
                text = "Auto-Off Delay",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "Wait before turning Hotspot off after parking (prevents toggling during brief stops).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 10, 15, 30, 60).forEach { secs ->
                    FilterChip(
                        selected = graceSeconds == secs,
                        onClick = { graceSeconds = secs },
                        label = { Text(if (secs == 0) "Instant" else "${secs}s") },
                        modifier = Modifier.testTag("grace_chip_${secs}s")
                    )
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { advancedExpanded = !advancedExpanded }
                    .padding(vertical = 4.dp)
                    .testTag("toggle_advanced_car_rules"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Advanced Rules",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Charger requirement, custom battery limit & quiet hours",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = "Toggle advanced rules"
                )
            }

            AnimatedVisibility(visible = advancedExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = requireCharging,
                                role = Role.Switch,
                                onValueChange = { requireCharging = it }
                            )
                            .padding(vertical = 4.dp)
                            .testTag("vehicle_require_charging_switch"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text("Require Car Charger", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Only start hotspot when phone is charging in this car",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = requireCharging,
                            onCheckedChange = null
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = useCustomFloor,
                                role = Role.Switch,
                                onValueChange = { useCustomFloor = it }
                            )
                            .padding(vertical = 4.dp)
                            .testTag("vehicle_custom_floor_switch"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text("Custom Battery Limit", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (useCustomFloor) "Override global limit with $customFloor%" else "Using global limit ($globalFloor%)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = useCustomFloor,
                            onCheckedChange = null
                        )
                    }
                    AnimatedVisibility(visible = useCustomFloor) {
                        Slider(
                            value = customFloor.toFloat(),
                            onValueChange = { raw ->
                                customFloor = (((raw - 10f) / 5f).roundToInt() * 5 + 10).coerceIn(10, 50)
                            },
                            valueRange = 10f..50f,
                            steps = 7,
                            modifier = Modifier.semantics { stateDescription = "$customFloor%" }
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = quietEnabled,
                                role = Role.Switch,
                                onValueChange = { quietEnabled = it }
                            )
                            .padding(vertical = 4.dp)
                            .testTag("vehicle_quiet_hours_switch"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text("Quiet Hours", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Skip auto-hotspot between ${formatHourLabel(quietStart)} – ${formatHourLabel(quietEnd)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = quietEnabled,
                            onCheckedChange = null
                        )
                    }
                    AnimatedVisibility(visible = quietEnabled) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val useRow = maxWidth >= 320.dp
                                if (useRow) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        HourStepperCard(
                                            label = "Start",
                                            hour = quietStart,
                                            onDecrease = { quietStart = (quietStart + 23) % 24 },
                                            onIncrease = { quietStart = (quietStart + 1) % 24 },
                                            modifier = Modifier.weight(1f)
                                        )
                                        HourStepperCard(
                                            label = "End",
                                            hour = quietEnd,
                                            onDecrease = { quietEnd = (quietEnd + 23) % 24 },
                                            onIncrease = { quietEnd = (quietEnd + 1) % 24 },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        HourStepperCard(
                                            label = "Start",
                                            hour = quietStart,
                                            onDecrease = { quietStart = (quietStart + 23) % 24 },
                                            onIncrease = { quietStart = (quietStart + 1) % 24 },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        HourStepperCard(
                                            label = "End",
                                            hour = quietEnd,
                                            onDecrease = { quietEnd = (quietEnd + 23) % 24 },
                                            onIncrease = { quietEnd = (quietEnd + 1) % 24 },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                            if (quietStart == quietEnd) {
                                Text(
                                    text = "Same start & end hour disables quiet hours.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    onSave(
                        vehicle.copy(
                            displayName = trimmedName,
                            vehicleCategory = category.name,
                            gracePeriodSeconds = graceSeconds,
                            requireCharging = requireCharging,
                            customBatteryFloorPercent = if (useCustomFloor) customFloor else null,
                            quietHoursEnabled = quietEnabled,
                            quietStartHour = quietStart,
                            quietEndHour = quietEnd
                        )
                    )
                },
                enabled = !nameInvalid,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_vehicle_rules_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun HourStepperCard(
    label: String,
    hour: Int,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onDecrease) {
                Icon(
                    imageVector = Icons.Default.Remove,
                    contentDescription = "Decrease $label hour"
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatHourLabel(hour),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }
            IconButton(onClick = onIncrease) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Increase $label hour"
                )
            }
        }
    }
}

@Composable
private fun SetupStepRow(
    stepNumber: Int,
    title: String,
    description: String,
    completed: Boolean,
    actionContent: @Composable () -> Unit
) {
    val semantic = LocalAutoSpotColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = if (completed) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
            contentDescription = if (completed) "Completed" else "Pending",
            tint = if (completed) semantic.success else MaterialTheme.colorScheme.outline,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(22.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "$stepNumber. $title",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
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

private fun vehicleIconFor(category: VehicleCategory) = when (category) {
    VehicleCategory.EV -> Icons.Default.ElectricCar
    VehicleCategory.TRUCK -> Icons.Default.LocalShipping
    VehicleCategory.SUV, VehicleCategory.SEDAN -> Icons.Default.DirectionsCar
}
