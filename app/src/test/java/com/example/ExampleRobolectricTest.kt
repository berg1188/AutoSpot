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
import androidx.compose.ui.test.hasAnyDescendant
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
import com.example.data.repository.DriveHistoryAnalytics
import com.example.service.AutomationPhase
import com.example.service.LiveAutomationState
import com.example.service.TraceEntry
import com.example.system.PixelDiagnosticsSnapshot
import com.example.ui.AutoSpotUiState
import com.example.ui.components.formatBatteryPercent
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDataRate
import com.example.ui.components.formatDuration
import com.example.ui.components.formatHourLabel
import com.example.ui.components.formatShortBytes
import com.example.ui.components.formatTimeRange
import com.example.ui.components.safeLaunchSettings
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.SettingsScreen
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
        assertEquals("Keep Hotspot On", context.getString(R.string.action_keep_hotspot_on))
        assertEquals("Turn On Anyway", context.getString(R.string.action_turn_on_anyway))

        assertEquals(
            "Watching 1 saved car",
            context.resources.getQuantityString(R.plurals.watching_configured_vehicles, 1, 1)
        )
        assertEquals(
            "Watching 3 saved cars",
            context.resources.getQuantityString(R.plurals.watching_configured_vehicles, 3, 3)
        )
        assertEquals(
            "1 Saved Car",
            context.resources.getQuantityString(R.plurals.configured_vehicles_count, 1, 1)
        )
        assertEquals(
            "1 drive logged on phone",
            context.resources.getQuantityString(R.plurals.drive_sessions_logged, 1, 1)
        )
        assertEquals(
            "1 drive",
            context.resources.getQuantityString(R.plurals.automated_drives_count, 1, 1)
        )

        assertEquals("0s", formatDuration(-5L))
        assertEquals("2m 05s", formatDuration(125L))
        assertEquals("1h 01m", formatDuration(3660L))
        assertEquals("0 B", formatBytes(-10L))
        assertEquals("5.0 MB", formatBytes(5L * 1024L * 1024L))
        assertEquals("0 B", formatShortBytes(0L))
        assertEquals("1.50 GB", formatShortBytes(1_610_612_736L))
        assertEquals("2.0 MB/min", formatDataRate(2L * 1024L * 1024L))
        assertEquals("--%", formatBatteryPercent(-1))
        assertEquals("87%", formatBatteryPercent(87))
        assertEquals("12 AM", formatHourLabel(0))
        assertEquals("11 PM", formatHourLabel(23))
        assertTrue(formatTimeRange(1_700_000_000_000L, 1_700_000_600_000L).contains("–"))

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
    fun `mainActivity launches and navigates across three tabs and settings`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()
            composeRule.onNodeWithText("AutoSpot").assertIsDisplayed()
            composeRule.onNodeWithText("Hands-free car hotspot").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_cars").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Your Cars").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_history").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Drive History").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_home").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Hands-free car hotspot").assertIsDisplayed()

            composeRule.onNodeWithTag("open_settings_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Settings & Health").assertIsDisplayed()
            composeRule.onNodeWithTag("refresh_diagnostics_button").assertIsDisplayed()

            composeRule.onNodeWithTag("settings_back_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Hands-free car hotspot").assertIsDisplayed()
        }
    }

    @Test
    fun `dashboard hides idle telemetry and shows live drive grace and override callouts`() {
        val stateHolder = mutableStateOf(
            AutoSpotUiState(
                vehicles = listOf(sampleVehicle()),
                settings = GuardrailSettings(monitoringEnabled = true),
                live = LiveAutomationState(
                    isMonitorRunning = false, // boot-deferred state must still show enabled switch
                    isMonitoringEnabled = true,
                    isAccessibilityBound = true,
                    phase = AutomationPhase.IDLE
                ),
                diagnostics = readyDiagnostics()
            )
        )
        var cancelGraceCalls = 0
        var overrideCalls = 0
        var pauseDriveCalls = 0
        var resumeDriveCalls = 0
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
                            onOverrideGuardrail = { overrideCalls++ },
                            onPauseDrive = { pauseDriveCalls++ },
                            onResumeDrive = { resumeDriveCalls++ },
                            onManualToggleHotspot = {},
                            onOpenVehiclesSetup = { openVehiclesCalls++ },
                            onOpenHistory = {},
                            onOpenSettings = {}
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            // Idle telemetry must remain hidden while parked
            composeRule.onNodeWithTag("live_telemetry_strip").assertDoesNotExist()
            composeRule.onNodeWithText("Watching Rivian R1S").assertIsDisplayed()

            // Verify whole-row switch toggles cleanly based on settings.monitoringEnabled
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("master_monitor_switch"))
            composeRule.onNodeWithTag("master_monitor_switch").performClick()
            assertEquals(false, toggledMonitoring)

            // Transition to ACTIVE drive -> live telemetry strip & Pause for This Drive appear
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        isMonitorRunning = true,
                        phase = AutomationPhase.ACTIVE,
                        connectedVehicleMac = "AA:BB:CC:DD:EE:FF",
                        connectedVehicleName = "Rivian R1S",
                        isHotspotActive = true,
                        activeSessionStartMs = 1_700_000_000_000L,
                        batteryPercent = 82,
                        isCharging = true,
                        chargingSource = "Car USB",
                        sessionDurationSeconds = 125L,
                        sessionMobileBytesDelta = 5L * 1024L * 1024L
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("active_live_beacon").assertIsDisplayed()
            composeRule.onNodeWithText("Connected to Rivian R1S").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("live_telemetry_strip"))
            composeRule.onNodeWithText("2m 05s").assertIsDisplayed()
            composeRule.onNodeWithText("5.0 MB").assertIsDisplayed()
            composeRule.onNodeWithText("82%").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("pause_drive_button"))
            composeRule.onNodeWithTag("pause_drive_button").assertIsDisplayed().performClick()
            assertEquals(1, pauseDriveCalls)

            // Transition to PAUSED_FOR_DRIVE -> verify callout and Resume Hotspot button
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.PAUSED_FOR_DRIVE,
                        isHotspotActive = false,
                        activeSessionStartMs = null
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("callout_paused_for_drive"))
            composeRule.onNodeWithTag("callout_paused_for_drive").assertIsDisplayed()
            composeRule.onNodeWithTag("pause_drive_button").assertDoesNotExist()
            composeRule.onNodeWithTag("dashboard_manual_toggle_button").assertDoesNotExist()
            composeRule.onNodeWithTag("resume_drive_button").assertIsDisplayed().performClick()
            assertEquals(1, resumeDriveCalls)

            // Restore ACTIVE context before testing GRACE_COUNTDOWN
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.ACTIVE,
                        isHotspotActive = true,
                        activeSessionStartMs = 1_700_000_000_000L
                    )
                )
            }

            // Transition to GRACE_COUNTDOWN and tap "Keep Hotspot On"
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
            composeRule.onNodeWithText("Hotspot off in 7s").assertIsDisplayed()
            composeRule.onNodeWithTag("cancel_grace_button").performClick()
            assertEquals(1, cancelGraceCalls)

            // Transition to WAITING_FOR_UNLOCK
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.WAITING_FOR_UNLOCK,
                        graceRemainingSeconds = null,
                        lastOutcomeSummary = "Phone is locked — hotspot will start as soon as you unlock"
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("callout_waiting_for_unlock"))
            composeRule.onNodeWithTag("callout_waiting_for_unlock").assertIsDisplayed()

            // Transition to GUARDRAIL_BLOCKED -> verify "Turn On Anyway" button works
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.GUARDRAIL_BLOCKED,
                        guardrailStatusNote = "Battery at 14% (below 20% floor)"
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("override_guardrail_button"))
            composeRule.onNodeWithTag("callout_guardrail_blocked").assertIsDisplayed()
            composeRule.onNodeWithTag("override_guardrail_button").performClick()
            assertEquals(1, overrideCalls)

            // Transition to FALLBACK_REQUIRED and 0-vehicle empty state
            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    vehicles = emptyList(),
                    live = stateHolder.value.live.copy(
                        phase = AutomationPhase.FALLBACK_REQUIRED,
                        isAccessibilityBound = false,
                        connectedVehicleMac = null,
                        connectedVehicleName = null,
                        guardrailStatusNote = null,
                        lastOutcomeSummary = "Auto-toggle helper is not enabled"
                    )
                )
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("callout_fallback_required"))
            composeRule.onNodeWithTag("callout_fallback_required").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("manage_vehicles_button"))
            composeRule.onNodeWithText("No Cars Added Yet").assertIsDisplayed()
            composeRule.onNodeWithTag("manage_vehicles_button").performClick()
            assertEquals(1, openVehiclesCalls)
        }
    }

    @Test
    fun vehiclesScreenVerifies4StepSetupTipsCollapsibleRulesAndDeleteConfirmation() {
        val longNameVehicle = sampleVehicle(
            mac = "11:22:33:44:55:66",
            name = "2026 Tesla Model Y Long Range",
            requireCharging = true,
            customFloor = 30,
            quietHours = true,
            totalSessions = 1
        )
        var removedMac: String? = null
        var addedManualMac: String? = null
        var dismissedTips = false

        val stateHolder = mutableStateOf(
            AutoSpotUiState(
                vehicles = listOf(longNameVehicle),
                settings = GuardrailSettings(),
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
                            onDismissTips = { dismissedTips = true }
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("toggle_setup_checklist"))
            composeRule.onNodeWithTag("setup_all_done_badge", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("cars_pro_tips_card"))
            composeRule.onNodeWithTag("dismiss_tips_button").performClick()
            assertTrue(dismissedTips)

            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("vehicle_card_11:22:33:44:55:66"))
            composeRule.onNodeWithText("1 drive").assertIsDisplayed()
            composeRule.onNodeWithText("Charger Required").assertIsDisplayed()
            composeRule.onNodeWithText("Floor 30%").assertIsDisplayed()

            composeRule.onNodeWithTag("edit_vehicle_rules_11:22:33:44:55:66").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("toggle_advanced_car_rules").assertIsDisplayed()
            composeRule.onNodeWithTag("delete_vehicle_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("confirm_delete_vehicle_button").assertIsDisplayed().performClick()
            assertEquals("11:22:33:44:55:66", removedMac)

            composeRule.onNodeWithTag("add_vehicle_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("toggle_manual_vehicle_entry").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("manual_vehicle_name_input").performScrollTo().performTextInput("Model Y")
            composeRule.onNodeWithTag("manual_vehicle_mac_input").performScrollTo().performTextInput("invalid-mac")
            composeRule.onNodeWithTag("save_manual_vehicle_button").performScrollTo().assertIsNotEnabled()
        }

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
                            onRemoveVehicle = { _, _ -> }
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
    fun settingsScreenShowsBatteryRulesReadinessGaugeAndCollapsibleTroubleshooting() {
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
                    TraceEntry("10:15:01", "Phone is locked — hotspot will start as soon as you unlock"),
                    TraceEntry("10:15:02", "Auto-toggle helper is not enabled", isError = true)
                )
            )
        )

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AutoSpotTheme(dynamicColor = false) {
                        SettingsScreen(
                            state = uiState,
                            onBack = {},
                            onRefresh = {},
                            onRequestPermissions = {},
                            onRunSelfTest = { selfTestRuns++ },
                            onClearTrace = {},
                            onUpdateBatteryFloor = {},
                            onUpdateChargingOverride = {},
                            onUpdateAutoDisableOnDisconnect = {},
                            onUpdateMidDrivePause = {},
                            onToggleDynamicColor = {}
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("battery_floor_slider"))
            composeRule.onNodeWithTag("battery_floor_slider").assertIsDisplayed()

            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("readiness_gauge"))
            composeRule.onNodeWithTag("readiness_gauge").assertIsDisplayed()
            composeRule.onNode(
                hasTestTag("readiness_gauge") and hasAnyDescendant(hasText("20%"))
            ).assertIsDisplayed()

            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("diag_open_accessibility"))
            composeRule.onNodeWithTag("diag_open_accessibility").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("diag_fix_battery_button"))
            composeRule.onNodeWithTag("diag_fix_battery_button").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("diag_grant_bt_button"))
            composeRule.onNodeWithTag("diag_grant_bt_button").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("diag_open_extend_unlock_button"))
            composeRule.onNodeWithTag("diag_open_extend_unlock_button").assertIsDisplayed()

            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("self_test_console_surface"))
            composeRule.onNodeWithTag("self_test_console_surface").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("self_test_guidance_banner"))
            composeRule.onNodeWithTag("self_test_guidance_banner").assertIsDisplayed()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("self_test_on_button"))
            composeRule.onNodeWithTag("self_test_on_button").performClick()
            assertEquals(1, selfTestRuns)

            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("settings_version_footer"))
            composeRule.onNodeWithTag("settings_version_footer").assertIsDisplayed()
        }
    }

    @Test
    fun historyScreenShowsDailyChartRangeFiltersExpandableDriveDetailsAndStaleReset() {
        val nowMs = System.currentTimeMillis()
        val model3Session = DriveSession(
            id = 1L,
            vehicleMac = "AA:BB:CC:DD:EE:01",
            vehicleName = "Model 3",
            startedAt = nowMs - 1_200_000L,
            endedAt = nowMs - 600_000L,
            durationSeconds = 600L,
            mobileBytesDelta = 12_000_000L,
            startBatteryPercent = 80,
            endBatteryPercent = 78,
            wasCharging = false,
            hotspotAutoToggled = true,
            endReason = SessionEndReason.AUTO_OFF_GRACE.name,
            mobileRxBytesDelta = 10_000_000L,
            mobileTxBytesDelta = 2_000_000L,
            hotspotActiveSeconds = 590L,
            chargingSource = "On Battery"
        )
        val rivianSession = DriveSession(
            id = 2L,
            vehicleMac = "AA:BB:CC:DD:EE:02",
            vehicleName = "Rivian R1S",
            startedAt = nowMs - 2L * 86_400_000L,
            endedAt = nowMs - 2L * 86_400_000L + 900_000L,
            durationSeconds = 900L,
            mobileBytesDelta = 24_000_000L,
            startBatteryPercent = 50,
            endBatteryPercent = 56,
            wasCharging = true,
            hotspotAutoToggled = true,
            endReason = SessionEndReason.BATTERY_GUARDRAIL.name,
            mobileRxBytesDelta = 20_000_000L,
            mobileTxBytesDelta = 4_000_000L,
            hotspotActiveSeconds = 880L,
            chargingSource = "Car USB"
        )
        val stateHolder = mutableStateOf(
            AutoSpotUiState(sessions = listOf(model3Session, rivianSession))
        )
        var clearedAll = false
        var deletedId: Long? = null

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val uiState by stateHolder
                    AutoSpotTheme(dynamicColor = false) {
                        HistoryScreen(
                            state = uiState,
                            onDeleteSession = { deletedId = it },
                            onClearAllSessions = { clearedAll = true }
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithTag("history_range_7d").assertIsDisplayed()
            composeRule.onNodeWithTag("history_range_30d").assertIsDisplayed()
            composeRule.onNodeWithTag("history_range_all").assertIsDisplayed()
            composeRule.onNodeWithTag("daily_usage_chart_card").assertIsDisplayed()

            // Filter by Model 3
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("filter_vehicle_Model 3"))
            composeRule.onNodeWithTag("filter_vehicle_Model 3").performClick()
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("session_card_1"))
            composeRule.onNodeWithTag("session_card_1").assertIsDisplayed()
            composeRule.onNodeWithTag("session_card_2").assertDoesNotExist()

            // Expand drive #1 to inspect detailed RX/TX breakdown & delete CTA
            composeRule.onNodeWithTag("session_card_1").performClick()
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("delete_session_1"))
            composeRule.onNodeWithTag("session_detail_1", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithText("Power: On Battery", substring = true, useUnmergedTree = true).assertIsDisplayed()

            // Tap day bar for Model 3's day -> shows selected_day_filter_chip
            val dayKey1 = DriveHistoryAnalytics.startOfDayEpochMs(model3Session.startedAt)
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("chart_day_bar_$dayKey1"))
            composeRule.onNodeWithTag("chart_day_bar_$dayKey1").performClick()
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("selected_day_filter_chip"))
            composeRule.onNodeWithTag("selected_day_filter_chip").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            // Remove Model 3 session while Model 3 filter was active -> filter resets cleanly
            scenario.onActivity {
                stateHolder.value = AutoSpotUiState(sessions = listOf(rivianSession))
            }
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("session_card_2"))
            composeRule.onNodeWithTag("session_card_2").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("delete_session_2"))
            composeRule.onNodeWithTag("delete_session_2").performClick()
            assertEquals(2L, deletedId)

            // Verify clear history confirmation dialog
            composeRule.onNode(lazyListMatcher).performScrollToNode(hasTestTag("clear_history_button"))
            composeRule.onNodeWithTag("clear_history_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("confirm_clear_history_button").assertIsDisplayed().performClick()
            assertTrue(clearedAll)
        }
    }

    @Test
    fun monthlyTrackerCardAndDialogConfigureCycleDayAndOptionalReference() {
        val nowMs = System.currentTimeMillis()
        val session = DriveSession(
            id = 10L,
            vehicleMac = "AA:BB:CC:DD:EE:01",
            vehicleName = "Model 3",
            startedAt = nowMs - 600_000L,
            endedAt = nowMs,
            durationSeconds = 600L,
            mobileBytesDelta = 3L * 1_073_741_824L,
            startBatteryPercent = 80,
            endBatteryPercent = 78,
            wasCharging = false,
            hotspotAutoToggled = true,
            hotspotActiveSeconds = 600L
        )
        val stateHolder = mutableStateOf(
            AutoSpotUiState(
                sessions = listOf(session),
                settings = GuardrailSettings(billingCycleStartDay = 1, monthlyDataBudgetGb = 0)
            )
        )
        var savedCycleDay: Int? = null
        var savedBudgetGb: Int? = null

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val uiState by stateHolder
                    AutoSpotTheme(dynamicColor = false) {
                        HistoryScreen(
                            state = uiState,
                            onDeleteSession = {},
                            onClearAllSessions = {},
                            onUpdateMonthlyTracker = { day, gb ->
                                savedCycleDay = day
                                savedBudgetGb = gb
                            }
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithTag("monthly_tracker_card").assertIsDisplayed()
            composeRule.onNodeWithTag("monthly_budget_progress").assertDoesNotExist()
            composeRule.onNodeWithText("This Month").assertIsDisplayed()

            composeRule.onNodeWithTag("edit_monthly_tracker_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("monthly_tracker_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("cycle_day_preset_15").performClick()
            composeRule.onNodeWithTag("budget_preset_15").performClick()
            composeRule.onNodeWithTag("save_monthly_tracker_button").performClick()
            composeRule.waitForIdle()

            assertEquals(15, savedCycleDay)
            assertEquals(15, savedBudgetGb)

            scenario.onActivity {
                stateHolder.value = stateHolder.value.copy(
                    settings = GuardrailSettings(billingCycleStartDay = 15, monthlyDataBudgetGb = 15)
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("This Billing Cycle").assertIsDisplayed()
            composeRule.onNodeWithTag("monthly_budget_progress").assertIsDisplayed()
            composeRule.onNodeWithText("Tracking only", substring = true).assertIsDisplayed()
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
