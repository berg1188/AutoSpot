package com.example

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.data.model.VehicleCategory
import com.example.data.model.VehicleProfile
import com.example.service.AutomationPhase
import com.example.service.LiveAutomationState
import com.example.service.TraceEntry
import com.example.system.PixelDiagnosticsSnapshot
import com.example.ui.AutoSpotUiState
import com.example.ui.components.formatBatteryPercent
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.formatHourLabel
import com.example.ui.components.safeLaunchSettings
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.VehiclesScreen
import com.example.ui.theme.AutoSpotTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val lazyListMatcher = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    @Test
    fun `strings plurals and shared formatters handle singular plural and edge values`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("AutoSpot", context.getString(R.string.app_name))
        assertEquals("Keep Hotspot ON", context.getString(R.string.action_keep_hotspot_on))
        assertEquals("Cancel Auto-Off", context.getString(R.string.action_cancel_grace))

        assertEquals(
            "Watching 1 configured vehicle",
            context.resources.getQuantityString(R.plurals.watching_configured_vehicles, 1, 1)
        )
        assertEquals(
            "Watching 3 configured vehicles",
            context.resources.getQuantityString(R.plurals.watching_configured_vehicles, 3, 3)
        )
        assertEquals(
            "1 Configured Vehicle",
            context.resources.getQuantityString(R.plurals.configured_vehicles_count, 1, 1)
        )
        assertEquals(
            "1 drive session logged locally",
            context.resources.getQuantityString(R.plurals.drive_sessions_logged, 1, 1)
        )
        assertEquals(
            "1 automated drive",
            context.resources.getQuantityString(R.plurals.automated_drives_count, 1, 1)
        )

        assertEquals("0s", formatDuration(-5L))
        assertEquals("2m 05s", formatDuration(125L))
        assertEquals("1h 01m", formatDuration(3660L))
        assertEquals("0 B", formatBytes(-10L))
        assertEquals("5.0 MB", formatBytes(5L * 1024L * 1024L))
        assertEquals("--%", formatBatteryPercent(-1))
        assertEquals("87%", formatBatteryPercent(87))
        assertEquals("12 AM", formatHourLabel(0))
        assertEquals("11 PM", formatHourLabel(23))

        var fallbackMessage = ""
        safeLaunchSettings(
            context = context,
            targetLabel = "Hotspot Settings",
            onError = { fallbackMessage = it },
            launch = { throw ActivityNotFoundException("No handler") }
        )
        assertTrue(fallbackMessage.contains("Hotspot Settings"))
    }

    @Test
    fun `mainActivity launches and navigates across all four tabs`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()
            composeRule.onNodeWithText("AutoSpot").assertIsDisplayed()
            composeRule.onNodeWithText("Pixel Hands-Free Vehicle Hotspot").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_vehicles").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Vehicles & Setup").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_diagnostics").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("OS optimizations, permissions & live auto-toggle test").assertIsDisplayed()
            composeRule.onNodeWithTag("refresh_diagnostics_button").assertIsDisplayed()
            composeRule.onNodeWithText("Live Auto-Toggle Self-Test").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_history").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Drive History").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_dashboard").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Pixel Hands-Free Vehicle Hotspot").assertIsDisplayed()
        }
    }

    @Test
    fun `dashboard renders active live beacon grace countdown progress and phase callouts`() {
        val stateHolder = mutableStateOf(
            AutoSpotUiState(
                vehicles = listOf(sampleVehicle()),
                settings = GuardrailSettings(),
                live = LiveAutomationState(
                    isMonitorRunning = true,
                    isAccessibilityBound = true,
                    phase = AutomationPhase.ACTIVE,
                    connectedVehicleMac = "AA:BB:CC:DD:EE:FF",
                    connectedVehicleName = "Rivian R1S",
                    isHotspotActive = true,
                    batteryPercent = 82,
                    isCharging = true,
                    chargingSource = "Car USB",
                    sessionDurationSeconds = 125L,
                    sessionMobileBytesDelta = 5L * 1024L * 1024L
                ),
                diagnostics = readyDiagnostics()
            )
        )
        var cancelGraceCalls = 0
        var openVehiclesCalls = 0
        var toggledMonitoring: Boolean? = null

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val uiState by stateHolder
                    AutoSpotTheme(dynamicColor = false) {
                        DashboardScreen(
                            state = uiState,
                            onToggleMonitoring = { toggledMonitoring = it },
                            onCancelGrace = { cancelGraceCalls++ },
                            onManualToggleHotspot = {},
                            onOpenVehiclesSetup = { openVehiclesCalls++ },
                            onOpenDiagnostics = {},
                            onUpdateBatteryFloor = {},
                            onUpdateChargingOverride = {},
                            onUpdateAutoDisableOnDisconnect = {},
                            onUpdateMidDrivePause = {}
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithTag("active_live_beacon").assertIsDisplayed()
            composeRule.onNodeWithText("Connected to Rivian R1S").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasText("2m 05s"))
            composeRule.onNodeWithText("2m 05s").assertIsDisplayed()
            composeRule.onNodeWithText("5.0 MB").assertIsDisplayed()
            composeRule.onNodeWithText("82%").assertIsDisplayed()

            // Verify whole-row toggleable switch toggles cleanly when clicked
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("master_monitor_switch"))
            composeRule.onNodeWithTag("master_monitor_switch").performClick()
            assertEquals(false, toggledMonitoring)

            // Transition to GRACE_COUNTDOWN and tap "Keep Hotspot ON"
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.GRACE_COUNTDOWN,
                        graceRemainingSeconds = 7,
                        graceTotalSeconds = 10
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("cancel_grace_button"))
            composeRule.onNodeWithTag("grace_countdown_banner").assertIsDisplayed()
            composeRule.onNodeWithText("Hotspot OFF in 7s").assertIsDisplayed()
            composeRule.onNodeWithTag("cancel_grace_button").performClick()
            assertEquals(1, cancelGraceCalls)

            // Transition to WAITING_FOR_UNLOCK
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.WAITING_FOR_UNLOCK,
                        graceRemainingSeconds = null,
                        lastOutcomeSummary = "Pixel is locked — will start hotspot automatically when unlocked"
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("callout_waiting_for_unlock"))
            composeRule.onNodeWithTag("callout_waiting_for_unlock").assertIsDisplayed()

            // Transition to GUARDRAIL_BLOCKED
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.GUARDRAIL_BLOCKED,
                        guardrailStatusNote = "Battery at 14% (below 20% floor)"
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("callout_guardrail_blocked"))
            composeRule.onNodeWithTag("callout_guardrail_blocked").assertIsDisplayed()

            // Transition to FALLBACK_REQUIRED and 0-vehicle empty state
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    vehicles = emptyList(),
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.FALLBACK_REQUIRED,
                        isAccessibilityBound = false,
                        connectedVehicleName = null,
                        guardrailStatusNote = null,
                        lastOutcomeSummary = "Accessibility engine is not enabled"
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("callout_fallback_required"))
            composeRule.onNodeWithTag("callout_fallback_required").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("manage_vehicles_button"))
            composeRule.onNodeWithText("No Configured Vehicles Yet").assertIsDisplayed()
            composeRule.onNodeWithTag("manage_vehicles_button").performClick()
            assertEquals(1, openVehiclesCalls)
        }
    }

    @Test
    fun `vehicles screen verifies celebratory readiness mac validation and delete confirmation`() {
        val longNameVehicle = sampleVehicle(
            mac = "11:22:33:44:55:66",
            name = "2026 Rivian R1S Quad-Motor Long Range Adventure Edition",
            requireCharging = true,
            customFloor = 30,
            quietHours = true,
            totalSessions = 1
        )
        var removedMac: String? = null
        var addedManualMac: String? = null

        val stateHolder = mutableStateOf(
            AutoSpotUiState(
                vehicles = listOf(longNameVehicle),
                settings = GuardrailSettings(
                    carWifiSavedConfirmed = true,
                    qsTilePositionedConfirmed = true
                ),
                diagnostics = readyDiagnostics()
            )
        )

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val uiState by stateHolder
                    AutoSpotTheme(dynamicColor = false) {
                        VehiclesScreen(
                            state = uiState,
                            onRequestPermissions = {},
                            onRefreshDevices = {},
                            onAddPairedDevice = {},
                            onAddCustomVehicle = { _, mac, _ -> addedManualMac = mac },
                            onToggleVehicleEnabled = { _, _ -> },
                            onUpdateVehicle = {},
                            onRemoveVehicle = { mac, _ -> removedMac = mac },
                            onSetCarWifiConfirmed = {},
                            onSetQsTileConfirmed = {}
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("toggle_setup_checklist"))
            composeRule.onNodeWithTag("setup_all_done_badge", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("vehicle_card_11:22:33:44:55:66"))
            composeRule.onNodeWithText("1 automated drive").assertIsDisplayed()
            composeRule.onNodeWithText("Charger Required").assertIsDisplayed()
            composeRule.onNodeWithText("Floor 30%").assertIsDisplayed()

            // Open Edit Rules and verify destructive confirmation dialog prevents accidental delete
            composeRule.onNodeWithTag("edit_vehicle_rules_11:22:33:44:55:66").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("delete_vehicle_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("confirm_delete_vehicle_button").assertIsDisplayed().performClick()
            assertEquals("11:22:33:44:55:66", removedMac)

            // Open Add sheet and verify MAC validation blocks invalid MAC
            composeRule.onNodeWithTag("add_vehicle_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("toggle_manual_vehicle_entry").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("manual_vehicle_name_input").performScrollTo().performTextInput("Model Y")
            composeRule.onNodeWithTag("manual_vehicle_mac_input").performScrollTo().performTextInput("invalid-mac")
            composeRule.onNodeWithTag("save_manual_vehicle_button").performScrollTo().assertIsNotEnabled()
        }

        // Fresh launch for valid manual MAC addition
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AutoSpotTheme(dynamicColor = false) {
                        VehiclesScreen(
                            state = AutoSpotUiState(diagnostics = readyDiagnostics()),
                            onRequestPermissions = {},
                            onRefreshDevices = {},
                            onAddPairedDevice = {},
                            onAddCustomVehicle = { _, mac, _ -> addedManualMac = mac },
                            onToggleVehicleEnabled = { _, _ -> },
                            onUpdateVehicle = {},
                            onRemoveVehicle = { _, _ -> },
                            onSetCarWifiConfirmed = {},
                            onSetQsTileConfirmed = {}
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("add_vehicle_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("toggle_manual_vehicle_entry").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("manual_vehicle_name_input").performScrollTo().performTextInput("Model Y")
            composeRule.onNodeWithTag("manual_vehicle_mac_input").performScrollTo().performTextInput("aa-bb-cc-dd-ee-11")
            composeRule.onNodeWithTag("save_manual_vehicle_button").performScrollTo().assertIsEnabled().performClick()
            assertEquals("AA:BB:CC:DD:EE:11", addedManualMac)
        }
    }

    @Test
    fun `diagnostics screen shows readiness gauge trace console and failed check ctas`() {
        var selfTestRuns = 0
        val partialDiag = PixelDiagnosticsSnapshot(
            bluetoothPermissionGranted = false,
            notificationPermissionGranted = true,
            bluetoothEnabled = false,
            accessibilitySettingEnabled = false,
            accessibilityServiceBound = false,
            ignoringBatteryOptimizations = false,
            cellularAvailable = true,
            hotspotInterfaceActive = false,
            activeHotspotInterfaceName = null,
            isDeviceLocked = false,
            androidVersionLabel = "Android 17 (API 37)",
            deviceModelLabel = "Google Pixel 11"
        )
        val uiState = AutoSpotUiState(
            diagnostics = partialDiag,
            live = LiveAutomationState(
                traceLog = listOf(
                    TraceEntry("10:15:01", "Pixel is locked — will start hotspot automatically when unlocked"),
                    TraceEntry("10:15:02", "Accessibility engine is not enabled", isError = true)
                )
            )
        )

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AutoSpotTheme(dynamicColor = false) {
                        DiagnosticsScreen(
                            state = uiState,
                            onRefresh = {},
                            onRequestPermissions = {},
                            onRunSelfTest = { selfTestRuns++ },
                            onClearTrace = {},
                            onToggleDynamicColor = {}
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithTag("readiness_gauge").assertIsDisplayed()
            composeRule.onNodeWithText("20%").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("self_test_console_surface"))
            composeRule.onNodeWithTag("self_test_console_surface").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("self_test_guidance_banner"))
            composeRule.onNodeWithTag("self_test_guidance_banner").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("self_test_on_button"))
            composeRule.onNodeWithTag("self_test_on_button").performClick()
            assertEquals(1, selfTestRuns)

            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("diag_open_accessibility"))
            composeRule.onNodeWithTag("diag_open_accessibility").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("diag_fix_battery_button"))
            composeRule.onNodeWithTag("diag_fix_battery_button").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("diag_grant_bt_button"))
            composeRule.onNodeWithTag("diag_grant_bt_button").assertIsDisplayed()
        }
    }

    @Test
    fun `history screen resets stale vehicle filter and confirms clear all`() {
        val model3Session = DriveSession(
            id = 1L,
            vehicleMac = "AA:BB:CC:DD:EE:01",
            vehicleName = "Model 3",
            startedAt = 1_700_000_000_000L,
            endedAt = 1_700_000_600_000L,
            durationSeconds = 600L,
            mobileBytesDelta = 12_000_000L,
            startBatteryPercent = 80,
            endBatteryPercent = 78,
            wasCharging = false,
            hotspotAutoToggled = true,
            endReason = SessionEndReason.AUTO_OFF_GRACE.name
        )
        val rivianSession = DriveSession(
            id = 2L,
            vehicleMac = "AA:BB:CC:DD:EE:02",
            vehicleName = "Rivian R1S",
            startedAt = 1_700_010_000_000L,
            endedAt = 1_700_010_900_000L,
            durationSeconds = 900L,
            mobileBytesDelta = 24_000_000L,
            startBatteryPercent = 50,
            endBatteryPercent = 56,
            wasCharging = true,
            hotspotAutoToggled = true,
            endReason = SessionEndReason.BATTERY_GUARDRAIL.name
        )
        val stateHolder = mutableStateOf(
            AutoSpotUiState(sessions = listOf(model3Session, rivianSession))
        )
        var clearedAll = false

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val uiState by stateHolder
                    AutoSpotTheme(dynamicColor = false) {
                        HistoryScreen(
                            state = uiState,
                            onDeleteSession = {},
                            onClearAllSessions = { clearedAll = true }
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("filter_vehicle_Model 3"))
            composeRule.onNodeWithTag("filter_vehicle_Model 3").performClick()
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("session_card_1"))
            composeRule.onNodeWithTag("session_card_1").assertIsDisplayed()
            composeRule.onNodeWithTag("session_card_2").assertDoesNotExist()

            // Remove Model 3 session while Model 3 filter was active -> filter must reset cleanly
            scenario.onActivity {
                stateHolder.value = AutoSpotUiState(sessions = listOf(rivianSession))
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("session_card_2"))
            composeRule.onNodeWithTag("session_card_2").assertIsDisplayed()

            // Verify clear history confirmation dialog
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("clear_history_button"))
            composeRule.onNodeWithTag("clear_history_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("confirm_clear_history_button").assertIsDisplayed().performClick()
            assertTrue(clearedAll)
        }
    }

    private fun sampleVehicle(
        mac: String = "AA:BB:CC:DD:EE:FF",
        name: String = "Rivian R1S",
        requireCharging: Boolean = false,
        customFloor: Int? = null,
        quietHours: Boolean = false,
        totalSessions: Int = 4
    ) = VehicleProfile(
        macAddress = mac,
        displayName = name,
        vehicleCategory = VehicleCategory.EV.name,
        isEnabled = true,
        gracePeriodSeconds = 10,
        requireCharging = requireCharging,
        customBatteryFloorPercent = customFloor,
        quietHoursEnabled = quietHours,
        quietStartHour = 23,
        quietEndHour = 6,
        totalSessions = totalSessions
    )

    private fun readyDiagnostics() = PixelDiagnosticsSnapshot(
        bluetoothPermissionGranted = true,
        notificationPermissionGranted = true,
        bluetoothEnabled = true,
        accessibilitySettingEnabled = true,
        accessibilityServiceBound = true,
        ignoringBatteryOptimizations = true,
        cellularAvailable = true,
        hotspotInterfaceActive = false,
        activeHotspotInterfaceName = null,
        isDeviceLocked = false,
        androidVersionLabel = "Android 17 (API 37)",
        deviceModelLabel = "Google Pixel 11"
    )
}
