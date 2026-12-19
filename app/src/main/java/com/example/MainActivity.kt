package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.system.PixelSystemProbes
import com.example.ui.AutoSpotTab
import com.example.ui.AutoSpotViewModel
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VehiclesScreen
import com.example.ui.theme.AutoSpotTheme

class MainActivity : ComponentActivity() {

    private val viewModel: AutoSpotViewModel by viewModels {
        AutoSpotViewModel.Factory(application as AutoSpotApplication)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            AutoSpotTheme(dynamicColor = uiState.settings.useDynamicColor) {
                AutoSpotAppShell(viewModel = viewModel)
            }
        }
    }
}

private data class NavItemSpec(
    val tab: AutoSpotTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@Composable
private fun AutoSpotAppShell(viewModel: AutoSpotViewModel) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var currentTab by rememberSaveable { mutableStateOf(AutoSpotTab.HOME) }
    var showSettingsScreen by rememberSaveable { mutableStateOf(false) }
    var pendingEnableMonitoring by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val showFeedback: (String) -> Unit = viewModel::showMessage

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemState()
        if (pendingEnableMonitoring) {
            pendingEnableMonitoring = false
            if (PixelSystemProbes.hasBluetoothConnectPermission(context)) {
                viewModel.setMonitoringEnabled(true)
            }
        }
    }

    val requestCorePermissions: () -> Unit = {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            permissionsLauncher.launch(needed.toTypedArray())
        } else {
            pendingEnableMonitoring = false
            viewModel.refreshSystemState()
        }
    }

    // Automatically refresh system probes, permissions, and Bluetooth state on resume from Settings
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemState()
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessages.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    BackHandler(enabled = showSettingsScreen) {
        showSettingsScreen = false
    }

    BackHandler(enabled = !showSettingsScreen && currentTab != AutoSpotTab.HOME) {
        currentTab = AutoSpotTab.HOME
    }

    val navItems = remember {
        listOf(
            NavItemSpec(
                tab = AutoSpotTab.HOME,
                labelRes = R.string.nav_home,
                selectedIcon = Icons.Filled.Home,
                unselectedIcon = Icons.Outlined.Home,
                testTag = "nav_tab_home"
            ),
            NavItemSpec(
                tab = AutoSpotTab.CARS,
                labelRes = R.string.nav_cars,
                selectedIcon = Icons.Filled.DirectionsCar,
                unselectedIcon = Icons.Outlined.DirectionsCar,
                testTag = "nav_tab_cars"
            ),
            NavItemSpec(
                tab = AutoSpotTab.HISTORY,
                labelRes = R.string.nav_history,
                selectedIcon = Icons.Filled.History,
                unselectedIcon = Icons.Outlined.History,
                testTag = "nav_tab_history"
            )
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                ) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = RoundedCornerShape(16.dp)
                    )
                }
            },
            bottomBar = {
                if (!useNavigationRail && !showSettingsScreen) {
                    NavigationBar {
                        navItems.forEach { item ->
                            val selected = currentTab == item.tab
                            val label = stringResource(item.labelRes)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = item.tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail && !showSettingsScreen) {
                    NavigationRail(
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        navItems.forEach { item ->
                            val selected = currentTab == item.tab
                            val label = stringResource(item.labelRes)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = item.tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 760.dp)

                    if (showSettingsScreen) {
                        SettingsScreen(
                            state = state,
                            onBack = { showSettingsScreen = false },
                            onRefresh = viewModel::refreshSystemState,
                            onRequestPermissions = requestCorePermissions,
                            onRunSelfTest = viewModel::runHotspotToggleTest,
                            onClearTrace = viewModel::clearTraceLog,
                            onUpdateBatteryFloor = viewModel::updateGlobalBatteryFloor,
                            onUpdateChargingOverride = viewModel::updateOverrideWhenCharging,
                            onUpdateAutoDisableOnDisconnect = viewModel::updateAutoDisableOnDisconnect,
                            onUpdateMidDrivePause = viewModel::updatePauseMidDriveLowBattery,
                            onToggleDynamicColor = viewModel::updateUseDynamicColor,
                            onShowMessage = showFeedback,
                            modifier = contentModifier
                        )
                    } else {
                        when (currentTab) {
                            AutoSpotTab.HOME -> DashboardScreen(
                                state = state,
                                onToggleMonitoring = { enabled ->
                                    if (enabled && state.diagnostics?.bluetoothPermissionGranted != true) {
                                        pendingEnableMonitoring = true
                                        requestCorePermissions()
                                    } else {
                                        pendingEnableMonitoring = false
                                        viewModel.setMonitoringEnabled(enabled)
                                    }
                                },
                                onCancelGrace = viewModel::cancelActiveGraceCountdown,
                                onOverrideGuardrail = viewModel::overrideGuardrailNow,
                                onPauseDrive = viewModel::pauseHotspotForThisDrive,
                                onResumeDrive = viewModel::resumePausedDrive,
                                onManualToggleHotspot = viewModel::runHotspotToggleTest,
                                onOpenVehiclesSetup = { currentTab = AutoSpotTab.CARS },
                                onOpenHistory = { currentTab = AutoSpotTab.HISTORY },
                                onOpenSettings = { showSettingsScreen = true },
                                onShowMessage = showFeedback,
                                modifier = contentModifier
                            )

                            AutoSpotTab.CARS -> VehiclesScreen(
                                state = state,
                                onRequestPermissions = requestCorePermissions,
                                onRefreshDevices = viewModel::refreshSystemState,
                                onAddPairedDevice = viewModel::addVehicleFromPairedDevice,
                                onAddCustomVehicle = viewModel::addCustomVehicle,
                                onToggleVehicleEnabled = viewModel::toggleVehicleEnabled,
                                onUpdateVehicle = viewModel::updateVehicle,
                                onRemoveVehicle = viewModel::removeVehicle,
                                onDismissTips = viewModel::dismissSetupBanner,
                                onShowMessage = showFeedback,
                                modifier = contentModifier
                            )

                            AutoSpotTab.HISTORY -> HistoryScreen(
                                state = state,
                                onDeleteSession = viewModel::deleteSession,
                                onClearAllSessions = viewModel::clearAllSessions,
                                onUpdateMonthlyTracker = viewModel::updateMonthlyTrackerConfig,
                                modifier = contentModifier
                            )
                        }
                    }
                }
            }
        }
    }
}
