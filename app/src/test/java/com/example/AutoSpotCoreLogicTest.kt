package com.example

import com.example.data.local.GuardrailSettings
import com.example.data.model.VehicleProfile
import com.example.data.repository.GuardrailBlockCode
import com.example.data.repository.GuardrailEvaluation
import com.example.data.repository.GuardrailEvaluator
import com.example.service.HotspotTileMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSpotCoreLogicTest {

    private val defaultVehicle = VehicleProfile(
        macAddress = "AA:BB:CC:DD:EE:FF",
        displayName = "Model 3",
        isEnabled = true,
        gracePeriodSeconds = 10
    )

    @Test
    fun guardrailBlocksWhenBatteryBelowFloorAndUnplugged() {
        val result = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 25, overrideFloorWhenCharging = true),
            batteryPercent = 18,
            isCharging = false,
            currentHourOfDay = 14
        )
        assertTrue(result is GuardrailEvaluation.Blocked)
        assertEquals(GuardrailBlockCode.LOW_BATTERY, (result as GuardrailEvaluation.Blocked).code)
    }

    @Test
    fun guardrailAllowsWithChargingOverrideWhenBatteryBelowFloor() {
        val result = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 25, overrideFloorWhenCharging = true),
            batteryPercent = 15,
            isCharging = true,
            currentHourOfDay = 14
        )
        assertTrue(result is GuardrailEvaluation.Allowed)
        assertTrue((result as GuardrailEvaluation.Allowed).chargingOverrideApplied)
    }

    @Test
    fun guardrailEnforcesRequireChargingAndQuietHoursAcrossMidnight() {
        val quietVehicle = defaultVehicle.copy(
            quietHoursEnabled = true,
            quietStartHour = 23,
            quietEndHour = 6
        )
        val midnightBlocked = GuardrailEvaluator.evaluate(
            vehicle = quietVehicle,
            settings = GuardrailSettings(),
            batteryPercent = 85,
            isCharging = true,
            currentHourOfDay = 2
        )
        assertTrue(midnightBlocked is GuardrailEvaluation.Blocked)
        assertEquals(GuardrailBlockCode.QUIET_HOURS, (midnightBlocked as GuardrailEvaluation.Blocked).code)

        val daytimeAllowed = GuardrailEvaluator.evaluate(
            vehicle = quietVehicle,
            settings = GuardrailSettings(),
            batteryPercent = 85,
            isCharging = false,
            currentHourOfDay = 9
        )
        assertTrue(daytimeAllowed is GuardrailEvaluation.Allowed)

        val chargerOnlyVehicle = defaultVehicle.copy(requireCharging = true)
        val unpluggedBlocked = GuardrailEvaluator.evaluate(
            vehicle = chargerOnlyVehicle,
            settings = GuardrailSettings(),
            batteryPercent = 90,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailBlockCode.REQUIRE_CHARGING, (unpluggedBlocked as GuardrailEvaluation.Blocked).code)
    }

    @Test
    fun hotspotTileMatcherMatchesPixelLabelsAndExcludesSelfTile() {
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Hotspot", "Hotspot, Off"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel(null, "Wi-Fi hotspot, On"))
        assertTrue(HotspotTileMatcher.matchesHotspotLabel("Hotspot", "Hotspot, 0 devices"))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("AutoSpot", "AutoSpot, Armed"))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Hotspot ON!", "Hotspot ON!"))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Turning Hotspot OFF in 1s...", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Hotspot Settings", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Model 3 • Hotspot ON", null))
        assertFalse(HotspotTileMatcher.matchesHotspotLabel("Enabling Pixel Wi-Fi Hotspot automatically", null))

        val (isOn, unavailable) = HotspotTileMatcher.parseTileActiveState(
            isChecked = true,
            isSelected = false,
            stateDescription = "On",
            text = "Hotspot",
            contentDescription = "Hotspot, On"
        )
        assertEquals(true, isOn)
        assertFalse(unavailable)

        val (isOff, unavailableOff) = HotspotTileMatcher.parseTileActiveState(
            isChecked = false,
            isSelected = false,
            stateDescription = "Off",
            text = "Hotspot",
            contentDescription = "Hotspot, Off"
        )
        assertEquals(false, isOff)
        assertFalse(unavailableOff)

        val (unavailState, isUnavail) = HotspotTileMatcher.parseTileActiveState(
            isChecked = false,
            isSelected = false,
            stateDescription = "Unavailable",
            text = "Hotspot",
            contentDescription = "Hotspot, Unavailable"
        )
        assertEquals(null, unavailState)
        assertTrue(isUnavail)
    }

    @Test
    fun hotspotTileMatcherDetectsPixelDeviceCountSubtitlesWhenActive() {
        val (zeroDevicesOn, zeroUnavail) = HotspotTileMatcher.parseTileActiveState(
            isChecked = false,
            isSelected = false,
            stateDescription = null,
            text = "Hotspot",
            contentDescription = null,
            secondaryTexts = listOf("Hotspot", "0 devices")
        )
        assertEquals(true, zeroDevicesOn)
        assertFalse(zeroUnavail)

        val (noDevicesOn, _) = HotspotTileMatcher.parseTileActiveState(
            isChecked = false,
            isSelected = false,
            stateDescription = null,
            text = "Hotspot",
            contentDescription = "Hotspot, No devices",
            secondaryTexts = listOf("No devices")
        )
        assertEquals(true, noDevicesOn)

        val (oneDeviceOn, _) = HotspotTileMatcher.parseTileActiveState(
            isChecked = false,
            isSelected = false,
            stateDescription = null,
            text = "Hotspot",
            contentDescription = null,
            secondaryTexts = listOf("Hotspot", "1 device")
        )
        assertEquals(true, oneDeviceOn)

        val (indeterminate, _) = HotspotTileMatcher.parseTileActiveState(
            isChecked = false,
            isSelected = false,
            stateDescription = null,
            text = "Hotspot",
            contentDescription = "Hotspot"
        )
        assertEquals(null, indeterminate)
    }
}
