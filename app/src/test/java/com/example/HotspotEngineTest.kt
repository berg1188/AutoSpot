package com.example

import android.bluetooth.BluetoothClass
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.VehicleCategory
import com.example.service.HotspotAccessibilityService
import com.example.service.HotspotTileMatcher
import com.example.service.TileNodeSnapshot
import com.example.system.NetworkInterfaceSnapshot
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HotspotEngineTest {

    // -------------------------------------------------------------------------
    // 1. QS Tile Label Matching & Exclusion Guardrails
    // -------------------------------------------------------------------------

    @Test
    fun matchesPixelAndOemTileLabelsWithNormalizedUnicode() {
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Hotspot", "Hotspot, Off"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Hotspot", "Hotspot on"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Wi-Fi hotspot", "Wi-Fi hotspot on"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Wi-Fi hotspot", null))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Wi\u2011Fi hotspot", "Wi\u2011Fi hotspot, 0 devices"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Mobile Hotspot", "Mobile Hotspot\nOn"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Hotspot\nOn", null))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Hotspot", "On"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Personal Hotspot", "Personal Hotspot • 1 device"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Portable Hotspot", null))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Tethering", "Tethering | Off"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Wi-Fi tethering", null))
    }

    @Test
    fun rejectsAutoSpotNotificationsSentencesAndUnrelatedTiles() {
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Turning Hotspot OFF in 1s...", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("AutoSpot", "AutoSpot, Ready"))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Hotspot ON!", "Hotspot ON!"))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Model 3 • Hotspot ON", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Enabling Pixel Wi-Fi Hotspot automatically", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Hotspot Settings", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Instant Hotspot", "Instant Hotspot, Off"))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Connected to Model 3. Hotspot.", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Hotspot. Unlock your Pixel.", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Hotspot Paused for Rivian", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Wi-Fi", "Wi-Fi, Connected"))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel(null, null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("   ", ""))
    }

    // -------------------------------------------------------------------------
    // 2. Quick Settings Tree Matching & Container Pruning
    // -------------------------------------------------------------------------

    @Test
    fun findsQsTileInsideNotificationContainerParentWhilePruningNotificationStack() {
        val tree = TileNodeSnapshot(
            viewId = "com.android.systemui:id/notification_panel",
            isClickable = true,
            children = listOf(
                TileNodeSnapshot(
                    viewId = "com.android.systemui:id/notification_container_parent",
                    children = listOf(
                        // AutoSpot countdown notification that shares "Hotspot" child title!
                        TileNodeSnapshot(
                            viewId = "com.android.systemui:id/notification_stack_scroller",
                            children = listOf(
                                TileNodeSnapshot(
                                    viewId = "com.android.systemui:id/expandable_notification_row",
                                    isClickable = true,
                                    children = listOf(
                                        TileNodeSnapshot(text = "AutoSpot"),
                                        TileNodeSnapshot(text = "Hotspot"),
                                        TileNodeSnapshot(text = "Turning Hotspot OFF in 1s...")
                                    )
                                )
                            )
                        ),
                        // Real Quick Settings tile inside qs_frame -> qs_pager
                        TileNodeSnapshot(
                            viewId = "com.android.systemui:id/qs_frame",
                            children = listOf(
                                TileNodeSnapshot(
                                    viewId = "com.android.systemui:id/qs_pager",
                                    isScrollable = true,
                                    children = listOf(
                                        TileNodeSnapshot(
                                            viewId = "com.android.systemui:id/qs_tile",
                                            className = "com.android.systemui.qs.tileimpl.QSTileViewImpl",
                                            isClickable = true,
                                            isChecked = false,
                                            stateDescription = "Off",
                                            children = listOf(
                                                TileNodeSnapshot(
                                                    viewId = "com.android.systemui:id/tile_label",
                                                    text = "Hotspot"
                                                ),
                                                TileNodeSnapshot(
                                                    viewId = "com.android.systemui:id/app_label",
                                                    text = "Off"
                                                )
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )

        val match = HotspotTileMatcher.findBestTileInSnapshot(tree)
        assertNotNull(match)
        assertEquals("com.android.systemui:id/qs_tile", match!!.clickableNode.viewId)
        assertEquals(false, match.detectedOn)
        assertFalse(match.isUnavailable)
        assertTrue(match.inVerifiedQsContainer)
    }

    @Test
    fun rejectsUnlabeledNotificationCardAutoSpotTileFooterAndBackdrop() {
        val fakeTree = TileNodeSnapshot(
            viewId = "com.android.systemui:id/notification_panel",
            isClickable = true,
            children = listOf(
                // Notification row without viewIds whose child says "Hotspot" and sibling says "AutoSpot"
                TileNodeSnapshot(
                    className = "android.widget.FrameLayout",
                    isClickable = true,
                    children = listOf(
                        TileNodeSnapshot(text = "AutoSpot"),
                        TileNodeSnapshot(text = "Hotspot"),
                        TileNodeSnapshot(text = "Unlock your Pixel")
                    )
                ),
                // Notification row identified only by className
                TileNodeSnapshot(
                    className = "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow",
                    isClickable = true,
                    children = listOf(
                        TileNodeSnapshot(text = "Hotspot")
                    )
                ),
                // AutoSpot's own QS tile with a child subtitle
                TileNodeSnapshot(
                    viewId = "com.android.systemui:id/qs_pager",
                    isScrollable = true,
                    children = listOf(
                        TileNodeSnapshot(
                            viewId = "com.android.systemui:id/qs_tile",
                            isClickable = true,
                            children = listOf(
                                TileNodeSnapshot(text = "AutoSpot"),
                                TileNodeSnapshot(text = "Hotspot")
                            )
                        ),
                        // Non-clickable label directly under scrollable qs_pager must not climb to backdrop
                        TileNodeSnapshot(
                            text = "Hotspot",
                            isClickable = false
                        )
                    )
                ),
                // QS footer button
                TileNodeSnapshot(
                    viewId = "com.android.systemui:id/qs_footer",
                    children = listOf(
                        TileNodeSnapshot(
                            viewId = "com.android.systemui:id/settings_button_container",
                            isClickable = true,
                            contentDescription = "Hotspot"
                        )
                    )
                ),
                // Secondary settings button
                TileNodeSnapshot(
                    viewId = "com.android.systemui:id/quick_settings_container",
                    children = listOf(
                        TileNodeSnapshot(
                            isClickable = true,
                            contentDescription = "Hotspot settings",
                            children = listOf(TileNodeSnapshot(text = "Hotspot"))
                        )
                    )
                )
            )
        )

        assertNull(HotspotTileMatcher.findBestTileInSnapshot(fakeTree))
    }

    @Test
    fun prefersVerifiedQsTileOverAmbiguousNonQsCandidate() {
        val tree = TileNodeSnapshot(
            viewId = "root",
            children = listOf(
                TileNodeSnapshot(
                    isClickable = true,
                    children = listOf(TileNodeSnapshot(text = "Hotspot"))
                ),
                TileNodeSnapshot(
                    viewId = "com.android.systemui:id/quick_settings_panel",
                    children = listOf(
                        TileNodeSnapshot(
                            viewId = "com.android.systemui:id/qs_tile_hotspot",
                            isClickable = true,
                            isChecked = true,
                            stateDescription = "On",
                            children = listOf(
                                TileNodeSnapshot(text = "Wi-Fi hotspot"),
                                TileNodeSnapshot(text = "1 device")
                            )
                        )
                    )
                )
            )
        )

        val match = HotspotTileMatcher.findBestTileInSnapshot(tree)
        assertNotNull(match)
        assertEquals("com.android.systemui:id/qs_tile_hotspot", match!!.clickableNode.viewId)
        assertEquals(true, match.detectedOn)
        assertTrue(match.inVerifiedQsContainer)
    }

    // -------------------------------------------------------------------------
    // 3. Tile Active / Inactive / Unavailable State Parsing
    // -------------------------------------------------------------------------

    @Test
    fun parsesActiveDeviceCountsInactiveAndUnavailableStatesAccurately() {
        assertEquals(
            true to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = null,
                text = "Hotspot",
                contentDescription = null,
                secondaryTexts = listOf("Hotspot", "0 devices")
            )
        )
        assertEquals(
            true to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = null,
                text = "Hotspot",
                contentDescription = "Hotspot, No devices"
            )
        )
        assertEquals(
            true to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = null,
                text = "Hotspot",
                contentDescription = "Hotspot, 1 device"
            )
        )
        assertEquals(
            true to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Turning on…",
                text = "Hotspot",
                contentDescription = null
            )
        )
        assertEquals(
            true to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = true,
                isSelected = false,
                stateDescription = null,
                text = "Hotspot",
                contentDescription = "Hotspot, MyCar_5G"
            )
        )

        // Regression tests: "Inactive" / "Not active" must NOT false-match "active"
        assertEquals(
            false to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Inactive",
                text = "Hotspot",
                contentDescription = null
            )
        )
        assertEquals(
            false to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Not active",
                text = "Hotspot",
                contentDescription = null
            )
        )
        assertEquals(
            false to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Turning off…",
                text = "Hotspot",
                contentDescription = null
            )
        )
        // "Tap to turn on" must NOT match "on"
        assertEquals(
            false to false,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Off, Tap to turn on",
                text = "Hotspot",
                contentDescription = null
            )
        )

        // Unavailable states
        assertEquals(
            null to true,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Unavailable",
                text = "Hotspot",
                contentDescription = "Hotspot, Unavailable"
            )
        )
        assertEquals(
            null to true,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Disabled by admin",
                text = "Hotspot",
                contentDescription = null
            )
        )
        assertEquals(
            null to true,
            HotspotTileMatcher.parseTileActiveState(
                isChecked = false,
                isSelected = false,
                stateDescription = "Not available",
                text = "Hotspot",
                contentDescription = null
            )
        )
    }

    // -------------------------------------------------------------------------
    // 4. SoftAP Interface Detection
    // -------------------------------------------------------------------------

    @Test
    fun detectsActiveSoftApInterfacesAndIgnoresDownLoopbackOrSta() {
        val candidates = listOf(
            NetworkInterfaceSnapshot("lo", isUp = true, isLoopback = true, hasAddress = true),
            NetworkInterfaceSnapshot("wlan0", isUp = true, isLoopback = false, hasAddress = true),
            NetworkInterfaceSnapshot("rmnet_data0", isUp = true, isLoopback = false, hasAddress = true),
            NetworkInterfaceSnapshot("rndis0", isUp = true, isLoopback = false, hasAddress = true),
            NetworkInterfaceSnapshot("ap0", isUp = false, isLoopback = false, hasAddress = true),
            NetworkInterfaceSnapshot("wlan1", isUp = true, isLoopback = false, hasAddress = false),
            NetworkInterfaceSnapshot("ap_br_wlan2", isUp = true, isLoopback = false, hasAddress = true)
        )
        assertEquals("ap_br_wlan2", PixelSystemProbes.findActiveSoftApInterfaceName(candidates))

        assertTrue(PixelSystemProbes.isSoftApInterfaceName("ap0"))
        assertTrue(PixelSystemProbes.isSoftApInterfaceName("wlan1"))
        assertTrue(PixelSystemProbes.isSoftApInterfaceName("swlan0"))
        assertTrue(PixelSystemProbes.isSoftApInterfaceName("softap0"))
        assertTrue(PixelSystemProbes.isSoftApInterfaceName("ap_br_wlan1"))
        assertFalse(PixelSystemProbes.isSoftApInterfaceName("wlan0"))
        assertFalse(PixelSystemProbes.isSoftApInterfaceName("rndis0"))
        assertFalse(PixelSystemProbes.isSoftApInterfaceName("lo"))
        assertFalse(PixelSystemProbes.isSoftApInterfaceName(null))

        // Live JVM network probe must be exception-safe
        PixelSystemProbes.detectActiveHotspotInterface()
    }

    // -------------------------------------------------------------------------
    // 5. Battery & Charging Telemetry Probes
    // -------------------------------------------------------------------------

    @Test
    fun parsesBatteryScaleFallbackBitmaskChargingAndUnknownSafely() {
        // Normal scaled battery
        val scaled = PixelSystemProbes.parseBatteryTelemetry(
            level = 50,
            scale = 200,
            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0
        )
        assertEquals(25, scaled.percent)
        assertFalse(scaled.isCharging)
        assertEquals("On Battery", scaled.sourceLabel)

        // Invalid scale <= 0 uses BatteryManager fallback capacity
        val invalidScaleFallback = PixelSystemProbes.parseBatteryTelemetry(
            level = 50,
            scale = 0,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_AC,
            fallbackCapacity = 68
        )
        assertEquals(68, invalidScaleFallback.percent)
        assertTrue(invalidScaleFallback.isCharging)
        assertEquals("Fast Charger", invalidScaleFallback.sourceLabel)

        // Unknown sticky + no fallback returns -1 (fail-open unknown)
        val unknown = PixelSystemProbes.parseBatteryTelemetry(
            level = -1,
            scale = -1,
            status = -1,
            plugged = 0,
            fallbackCapacity = null,
            fallbackIsCharging = null
        )
        assertEquals(-1, unknown.percent)
        assertFalse(unknown.isCharging)
        assertEquals("On Battery", unknown.sourceLabel)

        // USB, Wireless, Dock & combined bitmask
        assertEquals(
            "Car USB",
            PixelSystemProbes.parseBatteryTelemetry(80, 100, BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_PLUGGED_USB).sourceLabel
        )
        assertEquals(
            "Wireless Pad",
            PixelSystemProbes.parseBatteryTelemetry(80, 100, BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_PLUGGED_WIRELESS).sourceLabel
        )
        assertEquals(
            "Car Dock",
            PixelSystemProbes.parseBatteryTelemetry(80, 100, BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_PLUGGED_DOCK).sourceLabel
        )
        assertEquals(
            "Wireless Pad",
            PixelSystemProbes.parseBatteryTelemetry(
                80,
                100,
                BatteryManager.BATTERY_STATUS_CHARGING,
                BatteryManager.BATTERY_PLUGGED_WIRELESS or BatteryManager.BATTERY_PLUGGED_DOCK
            ).sourceLabel
        )
        assertTrue(
            PixelSystemProbes.parseBatteryTelemetry(
                100,
                100,
                BatteryManager.BATTERY_STATUS_FULL,
                0
            ).isCharging
        )
    }

    @Test
    fun readBatteryTelemetryHandlesNullStickyIntentInRobolectric() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = PixelSystemProbes.readBatteryTelemetry(context)
        assertEquals(-1, telemetry.percent)
        assertFalse(telemetry.isCharging)
    }

    // -------------------------------------------------------------------------
    // 6. Bluetooth HFP/A2DP Active Device Probe & Proxy Cleanup
    // -------------------------------------------------------------------------

    @Test
    fun awaitProfileProxySafelyClosesProxyOnSuccessAndException() = runTest {
        val closed = mutableListOf<String>()
        val result = PixelSystemProbes.awaitProfileProxySafely<String, String>(
            timeoutMs = 500L,
            connect = { onConnected, _ ->
                onConnected("proxy-1")
                true
            },
            readDevices = { listOf("AA:BB:CC:DD:EE:FF") },
            closeProxy = { closed.add(it) }
        )
        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), result)
        assertEquals(listOf("proxy-1"), closed)

        val closedOnSecError = mutableListOf<String>()
        val secResult = PixelSystemProbes.awaitProfileProxySafely<String, String>(
            timeoutMs = 500L,
            connect = { onConnected, _ ->
                onConnected("proxy-sec")
                true
            },
            readDevices = { throw SecurityException("revoked") },
            closeProxy = { closedOnSecError.add(it) }
        )
        assertTrue(secResult.isEmpty())
        assertEquals(listOf("proxy-sec"), closedOnSecError)

        // Immediate return when getProfileProxy returns false
        val failedStart = PixelSystemProbes.awaitProfileProxySafely<String, String>(
            timeoutMs = 5000L,
            connect = { _, _ -> false },
            readDevices = { listOf("never") },
            closeProxy = {}
        )
        assertTrue(failedStart.isEmpty())
    }

    @Test
    fun awaitProfileProxySafelyClosesLateProxyAfterTimeoutOrCancellation() = runTest {
        var lateCallback: ((String) -> Unit)? = null
        val closedAfterTimeout = mutableListOf<String>()

        val timedOut = PixelSystemProbes.awaitProfileProxySafely<String, String>(
            timeoutMs = 40L,
            connect = { onConnected, _ ->
                lateCallback = onConnected
                true
            },
            readDevices = { listOf("11:22:33:44:55:66") },
            closeProxy = { closedAfterTimeout.add(it) }
        )
        assertTrue(timedOut.isEmpty())
        assertTrue(closedAfterTimeout.isEmpty())

        // Simulate late ServiceListener.onServiceConnected after timeout
        lateCallback?.invoke("late-proxy")
        assertEquals(listOf("late-proxy"), closedAfterTimeout)

        // Cancellation cleanup
        var cancelledCallback: ((String) -> Unit)? = null
        val closedOnCancel = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val job = launch {
            try {
                PixelSystemProbes.awaitProfileProxySafely<String, String>(
                    timeoutMs = 5000L,
                    connect = { onConnected, _ ->
                        cancelledCallback = onConnected
                        started.complete(Unit)
                        true
                    },
                    readDevices = { listOf("AA:11") },
                    closeProxy = { closedOnCancel.add(it) }
                )
            } catch (_: CancellationException) {
            }
        }
        started.await()
        job.cancel()
        job.join()
        cancelledCallback?.invoke("cancelled-late-proxy")
        assertEquals(listOf("cancelled-late-proxy"), closedOnCancel)
    }

    @Test
    fun queryBluetoothWithoutConnectPermissionReturnsEmptySafely() = runTest {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val deniedContext = object : ContextWrapper(base) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
                return PackageManager.PERMISSION_DENIED
            }
        }
        assertFalse(PixelSystemProbes.hasBluetoothConnectPermission(deniedContext))
        assertTrue(PixelSystemProbes.getPairedBluetoothDevices(deniedContext).isEmpty())
        assertTrue(PixelSystemProbes.queryConnectedBluetoothAudioDevices(deniedContext).isEmpty())
    }

    @Test
    fun buildPairedDeviceInfoNormalizesMacAndClassifiesVehicles() {
        val tesla = PixelSystemProbes.buildPairedDeviceInfo(
            name = "  Tesla Model 3 ",
            macAddress = " aa:bb:cc:dd:ee:ff ",
            majorDeviceClass = BluetoothClass.Device.Major.AUDIO_VIDEO,
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE
        )
        assertNotNull(tesla)
        assertEquals("AA:BB:CC:DD:EE:FF", tesla!!.macAddress)
        assertEquals("Tesla Model 3", tesla.name)
        assertTrue(tesla.isLikelyVehicleAudio)
        assertEquals(VehicleCategory.EV, tesla.suggestedCategory)

        assertNull(PixelSystemProbes.buildPairedDeviceInfo("Car", "   ", 0, 0))
        assertNull(PixelSystemProbes.buildPairedDeviceInfo("Car", null, 0, 0))
    }

    // -------------------------------------------------------------------------
    // 7. Accessibility Settings Detection & Safe Settings Launchers
    // -------------------------------------------------------------------------

    @Test
    fun matchesAccessibilityServiceComponentRejectsSubstringsAndHonorsGlobalFlag() {
        val pkg = "com.aistudio.autospot.kxrvqp"
        val cls = "com.example.service.HotspotAccessibilityService"

        assertTrue(
            PixelSystemProbes.matchesAccessibilityServiceComponent(
                enabledServicesValue = "com.other/com.other.Svc:$pkg/$cls",
                expectedPackage = pkg,
                expectedClass = cls,
                accessibilityGloballyEnabled = true
            )
        )
        // Short class notation relative to package
        assertTrue(
            PixelSystemProbes.matchesAccessibilityServiceComponent(
                enabledServicesValue = "com.example/.service.HotspotAccessibilityService",
                expectedPackage = "com.example",
                expectedClass = "com.example.service.HotspotAccessibilityService",
                accessibilityGloballyEnabled = true
            )
        )
        // Rejects substring/prefix spoof
        assertFalse(
            PixelSystemProbes.matchesAccessibilityServiceComponent(
                enabledServicesValue = "com.evil.$pkg/$cls:$pkg/${cls}Fake",
                expectedPackage = pkg,
                expectedClass = cls,
                accessibilityGloballyEnabled = true
            )
        )
        // Rejects when global accessibility toggle is off
        assertFalse(
            PixelSystemProbes.matchesAccessibilityServiceComponent(
                enabledServicesValue = "$pkg/$cls",
                expectedPackage = pkg,
                expectedClass = cls,
                accessibilityGloballyEnabled = false
            )
        )
    }

    @Test
    fun robolectricSettingsProbeAndSafeActivityLaunchersNeverCrash() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val expected = ComponentName(base, HotspotAccessibilityService::class.java).flattenToString()

        Settings.Secure.putInt(base.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Settings.Secure.putString(base.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, expected)
        assertTrue(PixelSystemProbes.isAccessibilityEnabledInSettings(base))

        Settings.Secure.putInt(base.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        assertFalse(PixelSystemProbes.isAccessibilityEnabledInSettings(base))

        val throwingContext = object : ContextWrapper(base) {
            override fun startActivity(intent: Intent?) {
                throw ActivityNotFoundException("No matching activity")
            }
        }
        // None of these may throw ActivityNotFoundException
        PixelSystemProbes.openHotspotSettings(throwingContext)
        PixelSystemProbes.openBluetoothSettings(throwingContext)
        PixelSystemProbes.openAppInfoSettings(throwingContext)
        PixelSystemProbes.openAccessibilitySettings(throwingContext)
        PixelSystemProbes.openBatteryOptimizationSettings(throwingContext)

        val tetherIntent = PixelSystemProbes.createHotspotSettingsIntent(base)
        assertNotNull(tetherIntent.action)
    }
}
