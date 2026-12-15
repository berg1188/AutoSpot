package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ElectricCar
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.VehicleCategory
import com.example.data.model.VehicleProfile
import com.example.system.PairedBluetoothDeviceInfo
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.formatHourLabel
import com.example.ui.theme.LocalAutoSpotColors
import kotlin.math.roundToInt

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
    onSetCarWifiConfirmed: (Boolean) -> Unit,
    onSetQsTileConfirmed: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = LocalAutoSpotColors.current
    var showAddSheet by remember { mutableStateOf(false) }
    var editingVehicle by remember { mutableStateOf<VehicleProfile?>(null) }
    var setupExpanded by remember { mutableStateOf(!state.isFullyReady) }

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
                        text = "Vehicles & Setup",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Per-car Bluetooth rules & Pixel sideload checklist",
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

        // Interactive 5-Step Guided Setup Card (Hotspot ON! #setup + Pixel Sideload)
        item {
            val diag = state.diagnostics
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { setupExpanded = !setupExpanded }
                            .testTag("toggle_setup_checklist"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Pixel Guided Setup (${state.setupCompletedSteps}/${state.setupTotalSteps})",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (state.isFullyReady) {
                                    "All Pixel & vehicle setup checks complete"
                                } else {
                                    "Follow these 5 steps for 100% hands-free automation"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (setupExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Expand setup checklist",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = setupExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                            // Step 1: Bluetooth + Notifications
                            val permsDone = diag?.bluetoothPermissionGranted == true &&
                                diag.notificationPermissionGranted
                            SetupStepRow(
                                stepNumber = 1,
                                title = "Grant Nearby Bluetooth & Notifications",
                                description = "Monitors active car HFP/A2DP audio profiles with zero location permissions.",
                                completed = permsDone
                            ) {
                                if (!permsDone) {
                                    FilledTonalButton(
                                        onClick = onRequestPermissions,
                                        modifier = Modifier.testTag("setup_grant_permissions_button")
                                    ) {
                                        Text("Grant Permissions")
                                    }
                                }
                            }

                            // Step 2: Select Paired Vehicle
                            SetupStepRow(
                                stepNumber = 2,
                                title = "Pair & Select Your Vehicle(s)",
                                description = "Pair your EV or car for Calls/Media in Pixel Bluetooth settings (not BLE Phone Key), then add it below.",
                                completed = state.vehicles.isNotEmpty()
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                        onClick = { PixelSystemProbes.openBluetoothSettings(context) }
                                    ) {
                                        Text("BT Settings")
                                    }
                                }
                            }

                            // Step 3: Save Wi-Fi on Vehicle + Quick Settings Tile Page 1
                            SetupStepRow(
                                stepNumber = 3,
                                title = "Save Hotspot on Car & Place Tile on Page 1",
                                description = "Connect your car to your Pixel Hotspot once (Tesla: enable \"Remain connected in Drive\"). Put Pixel's Hotspot tile on Page 1 of Quick Settings.",
                                completed = state.settings.carWifiSavedConfirmed && state.settings.qsTilePositionedConfirmed
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onSetCarWifiConfirmed(!state.settings.carWifiSavedConfirmed)
                                            }
                                    ) {
                                        Checkbox(
                                            checked = state.settings.carWifiSavedConfirmed,
                                            onCheckedChange = onSetCarWifiConfirmed,
                                            modifier = Modifier.testTag("confirm_car_wifi_checkbox")
                                        )
                                        Text(
                                            text = "Car Wi-Fi saved (Remain connected in Drive enabled)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onSetQsTileConfirmed(!state.settings.qsTilePositionedConfirmed)
                                            }
                                    ) {
                                        Checkbox(
                                            checked = state.settings.qsTilePositionedConfirmed,
                                            onCheckedChange = onSetQsTileConfirmed,
                                            modifier = Modifier.testTag("confirm_qs_tile_checkbox")
                                        )
                                        Text(
                                            text = "Hotspot tile placed on Quick Settings Page 1",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { PixelSystemProbes.openHotspotSettings(context) }
                                    ) {
                                        Text(stringResource(R.string.action_open_hotspot_settings))
                                    }
                                }
                            }

                            // Step 4: Sideload Restricted Settings + Accessibility Engine
                            val accDone = diag?.accessibilityServiceBound == true
                            SetupStepRow(
                                stepNumber = 4,
                                title = "Allow Restricted Settings & Enable Hotspot Engine",
                                description = "For sideloaded APKs on Pixel: 1) Open App Info → tap ⋮ (top right) → Allow restricted settings. 2) Open Accessibility → turn ON \"AutoSpot Hotspot Engine\".",
                                completed = accDone
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { PixelSystemProbes.openAppInfoSettings(context) },
                                        modifier = Modifier.testTag("setup_open_app_info_button")
                                    ) {
                                        Text("1. App Info")
                                    }
                                    Button(
                                        onClick = { PixelSystemProbes.openAccessibilitySettings(context) },
                                        modifier = Modifier.testTag("setup_open_accessibility_button")
                                    ) {
                                        Text("2. Accessibility")
                                    }
                                }
                            }

                            // Step 5: Pixel Unrestricted Battery
                            val battDone = diag?.ignoringBatteryOptimizations == true
                            SetupStepRow(
                                stepNumber = 5,
                                title = "Set Pixel Battery to Unrestricted",
                                description = "Prevents Pixel Adaptive Battery / Doze from suspending Bluetooth listeners overnight.",
                                completed = battDone
                            ) {
                                if (!battDone) {
                                    FilledTonalButton(
                                        onClick = { PixelSystemProbes.openBatteryOptimizationSettings(context) },
                                        modifier = Modifier.testTag("setup_battery_unrestricted_button")
                                    ) {
                                        Text(stringResource(R.string.action_open_battery_settings))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Configured Vehicles Section Header
        item {
            Text(
                text = "Configured Vehicles",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        if (state.vehicles.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.fillMaxWidth()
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
                            text = "No vehicles added yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Select your car's Bluetooth Calls/Media pairing to enable custom grace timers and smart guardrails.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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
                            Text("Choose Paired Bluetooth Vehicle")
                        }
                    }
                }
            }
        } else {
            items(state.vehicles, key = { it.macAddress }) { vehicle ->
                val isConnected = state.live.connectedVehicleMac == vehicle.macAddress
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isConnected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        }
                    ),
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
                                modifier = Modifier.weight(1f)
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
                                Column {
                                    Text(
                                        text = vehicle.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${vehicle.categoryEnum.label} • ${vehicle.macAddress}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = vehicle.isEnabled,
                                onCheckedChange = { onToggleVehicleEnabled(vehicle, it) },
                                modifier = Modifier.testTag("vehicle_switch_${vehicle.macAddress}")
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (isConnected) {
                                StatusPill(
                                    label = "Connected Now",
                                    contentColor = semantic.success,
                                    containerColor = semantic.successContainer,
                                    icon = Icons.Default.Bluetooth
                                )
                            }
                            StatusPill(
                                label = "Grace ${vehicle.gracePeriodSeconds}s",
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
                                    label = "Floor $floor%",
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                                )
                            }
                            if (vehicle.quietHoursEnabled) {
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
                                text = "${vehicle.totalSessions} automated drive(s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(
                                onClick = { editingVehicle = vehicle },
                                modifier = Modifier.testTag("edit_vehicle_rules_${vehicle.macAddress}")
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Edit Rules")
                            }
                        }
                    }
                }
            }
        }
    }

    // Add Paired Vehicle Bottom Sheet
    if (showAddSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var manualMode by remember { mutableStateOf(false) }
        var manualName by remember { mutableStateOf("") }
        var manualMac by remember { mutableStateOf("") }
        var manualCategory by remember { mutableStateOf(VehicleCategory.EV) }

        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Add Bluetooth Vehicle",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Select your vehicle's active Calls/Media Bluetooth device from Pixel paired devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val configuredMacs = state.vehicles.map { it.macAddress }.toSet()
                val availablePaired = state.pairedDevices.filter { it.macAddress !in configuredMacs }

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
                                text = "Nearby Bluetooth permission is needed to read paired devices.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Button(onClick = onRequestPermissions) {
                                Text("Grant Bluetooth Permission")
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
                                text = "No new paired Bluetooth devices found on this device.",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Pair your car in Pixel Bluetooth Settings first, or add a profile manually below.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { PixelSystemProbes.openBluetoothSettings(context) }
                            ) {
                                Text(stringResource(R.string.action_open_bluetooth_settings))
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
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.name,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = device.macAddress,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (device.isLikelyVehicleAudio) {
                                    StatusPill(
                                        label = "Vehicle Audio",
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
                    Text(if (manualMode) "Hide Manual Entry" else "Enter Vehicle Bluetooth MAC Manually")
                }

                AnimatedVisibility(visible = manualMode) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = manualName,
                            onValueChange = { manualName = it },
                            label = { Text("Vehicle Name (e.g., Model 3)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_vehicle_name_input")
                        )
                        OutlinedTextField(
                            value = manualMac,
                            onValueChange = { manualMac = it },
                            label = { Text("Bluetooth MAC (e.g., AA:BB:CC:DD:EE:FF)") },
                            singleLine = true,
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
                                onAddCustomVehicle(manualName, manualMac, manualCategory)
                                showAddSheet = false
                            },
                            enabled = manualName.isNotBlank() && manualMac.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("save_manual_vehicle_button")
                        ) {
                            Text("Save Vehicle Profile")
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Edit Vehicle Rules Bottom Sheet
    editingVehicle?.let { current ->
        VehicleRuleEditorSheet(
            vehicle = current,
            globalFloor = state.settings.globalBatteryFloorPercent,
            onDismiss = { editingVehicle = null },
            onSave = { updated ->
                onUpdateVehicle(updated)
                editingVehicle = null
            },
            onDelete = {
                onRemoveVehicle(current.macAddress, current.displayName)
                editingVehicle = null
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
    onDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var displayName by remember(vehicle.macAddress) { mutableStateOf(vehicle.displayName) }
    var category by remember(vehicle.macAddress) { mutableStateOf(vehicle.categoryEnum) }
    var graceSeconds by remember(vehicle.macAddress) { mutableIntStateOf(vehicle.gracePeriodSeconds) }
    var requireCharging by remember(vehicle.macAddress) { mutableStateOf(vehicle.requireCharging) }
    var useCustomFloor by remember(vehicle.macAddress) { mutableStateOf(vehicle.customBatteryFloorPercent != null) }
    var customFloor by remember(vehicle.macAddress) {
        mutableIntStateOf(vehicle.customBatteryFloorPercent ?: globalFloor)
    }
    var quietEnabled by remember(vehicle.macAddress) { mutableStateOf(vehicle.quietHoursEnabled) }
    var quietStart by remember(vehicle.macAddress) { mutableIntStateOf(vehicle.quietStartHour) }
    var quietEnd by remember(vehicle.macAddress) { mutableIntStateOf(vehicle.quietEndHour) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                    text = "Vehicle Rules",
                    style = MaterialTheme.typography.headlineSmall
                )
                IconButton(
                    onClick = onDelete,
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
                onValueChange = { displayName = it },
                label = { Text("Display Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Vehicle Type",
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
                text = "Disconnect Grace Period",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "Wait before turning Hotspot OFF after Bluetooth disconnects (prevents toggling during brief stops).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(4, 10, 15, 30, 60).forEach { secs ->
                    FilterChip(
                        selected = graceSeconds == secs,
                        onClick = { graceSeconds = secs },
                        label = { Text("${secs}s") },
                        modifier = Modifier.testTag("grace_chip_${secs}s")
                    )
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Require Car Charger", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Only auto-enable hotspot when Pixel is charging in this vehicle",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = requireCharging,
                    onCheckedChange = { requireCharging = it },
                    modifier = Modifier.testTag("vehicle_require_charging_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Custom Battery Floor", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (useCustomFloor) "Override global floor with $customFloor%" else "Using global floor ($globalFloor%)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = useCustomFloor,
                    onCheckedChange = { useCustomFloor = it }
                )
            }
            AnimatedVisibility(visible = useCustomFloor) {
                Slider(
                    value = customFloor.toFloat(),
                    onValueChange = { customFloor = it.roundToInt() },
                    valueRange = 10f..50f,
                    steps = 7
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Quiet Hours Schedule", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Skip auto-hotspot during overnight hours (${formatHourLabel(quietStart)} – ${formatHourLabel(quietEnd)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = quietEnabled,
                    onCheckedChange = { quietEnabled = it }
                )
            }
            AnimatedVisibility(visible = quietEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { quietStart = (quietStart + 1) % 24 },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Start: ${formatHourLabel(quietStart)}")
                    }
                    OutlinedButton(
                        onClick = { quietEnd = (quietEnd + 1) % 24 },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("End: ${formatHourLabel(quietEnd)}")
                    }
                }
            }

            Button(
                onClick = {
                    onSave(
                        vehicle.copy(
                            displayName = displayName.trim().ifBlank { vehicle.displayName },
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
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_vehicle_rules_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
            Spacer(Modifier.height(24.dp))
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
