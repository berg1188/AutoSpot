package com.example

import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.data.model.VehicleCategory
import com.example.data.model.VehicleProfile
import com.example.data.repository.AutoSpotRepository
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
    fun guardrailBlocksWhenChargingIfOverrideWhenChargingDisabled() {
        val result = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 25, overrideFloorWhenCharging = false),
            batteryPercent = 15,
            isCharging = true,
            currentHourOfDay = 14
        )
        assertTrue(result is GuardrailEvaluation.Blocked)
        assertEquals(GuardrailBlockCode.LOW_BATTERY, (result as GuardrailEvaluation.Blocked).code)
    }

    @Test
    fun guardrailAllowsExactBatteryBoundaryAndZeroWithoutOverrideApplied() {
        val atFloor = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 25, overrideFloorWhenCharging = true),
            batteryPercent = 25,
            isCharging = true,
            currentHourOfDay = 14
        )
        assertEquals(GuardrailEvaluation.Allowed(chargingOverrideApplied = false), atFloor)

        val oneBelowFloor = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 25, overrideFloorWhenCharging = true),
            batteryPercent = 24,
            isCharging = false,
            currentHourOfDay = 14
        )
        assertEquals(GuardrailBlockCode.LOW_BATTERY, (oneBelowFloor as GuardrailEvaluation.Blocked).code)

        val atZero = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 10, overrideFloorWhenCharging = true),
            batteryPercent = 0,
            isCharging = false,
            currentHourOfDay = 14
        )
        assertEquals(GuardrailBlockCode.LOW_BATTERY, (atZero as GuardrailEvaluation.Blocked).code)
    }

    @Test
    fun guardrailAllowsUnknownBatteryWithoutChargingOverride() {
        val unpluggedUnknown = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 30, overrideFloorWhenCharging = true),
            batteryPercent = -1,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailEvaluation.Allowed(chargingOverrideApplied = false), unpluggedUnknown)

        val chargingUnknown = GuardrailEvaluator.evaluate(
            vehicle = defaultVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 30, overrideFloorWhenCharging = true),
            batteryPercent = -1,
            isCharging = true,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailEvaluation.Allowed(chargingOverrideApplied = false), chargingUnknown)
    }

    @Test
    fun guardrailClampsCustomVehicleBatteryFloorBetween10And50() {
        val tooLowFloorVehicle = defaultVehicle.copy(customBatteryFloorPercent = 2)
        // Clamped up to 10%, so 9% blocks and 10% allows
        val blockedAt9 = GuardrailEvaluator.evaluate(
            vehicle = tooLowFloorVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 20),
            batteryPercent = 9,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailBlockCode.LOW_BATTERY, (blockedAt9 as GuardrailEvaluation.Blocked).code)
        assertTrue(blockedAt9.reason.contains("10%"))

        val allowedAt10 = GuardrailEvaluator.evaluate(
            vehicle = tooLowFloorVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 20),
            batteryPercent = 10,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailEvaluation.Allowed(chargingOverrideApplied = false), allowedAt10)

        val tooHighFloorVehicle = defaultVehicle.copy(customBatteryFloorPercent = 90)
        // Clamped down to 50%, so 49% blocks and 50% allows
        val blockedAt49 = GuardrailEvaluator.evaluate(
            vehicle = tooHighFloorVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 20),
            batteryPercent = 49,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailBlockCode.LOW_BATTERY, (blockedAt49 as GuardrailEvaluation.Blocked).code)
        assertTrue(blockedAt49.reason.contains("50%"))

        val allowedAt50 = GuardrailEvaluator.evaluate(
            vehicle = tooHighFloorVehicle,
            settings = GuardrailSettings(globalBatteryFloorPercent = 20),
            batteryPercent = 50,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailEvaluation.Allowed(chargingOverrideApplied = false), allowedAt50)
    }

    @Test
    fun guardrailEnforcesBlockPriorityOrder() {
        // All four block conditions active simultaneously: disabled > quiet > requireCharging > lowBattery
        val allBlocked = defaultVehicle.copy(
            isEnabled = false,
            quietHoursEnabled = true,
            quietStartHour = 22,
            quietEndHour = 6,
            requireCharging = true
        )
        val first = GuardrailEvaluator.evaluate(
            vehicle = allBlocked,
            settings = GuardrailSettings(globalBatteryFloorPercent = 30, overrideFloorWhenCharging = false),
            batteryPercent = 5,
            isCharging = false,
            currentHourOfDay = 23
        )
        assertEquals(GuardrailBlockCode.VEHICLE_DISABLED, (first as GuardrailEvaluation.Blocked).code)

        // Enable vehicle -> quiet hours wins even if unplugged & low battery
        val second = GuardrailEvaluator.evaluate(
            vehicle = allBlocked.copy(isEnabled = true),
            settings = GuardrailSettings(globalBatteryFloorPercent = 30, overrideFloorWhenCharging = true),
            batteryPercent = 5,
            isCharging = true,
            currentHourOfDay = 23
        )
        assertEquals(GuardrailBlockCode.QUIET_HOURS, (second as GuardrailEvaluation.Blocked).code)

        // Outside quiet hours -> requireCharging wins over low battery
        val third = GuardrailEvaluator.evaluate(
            vehicle = allBlocked.copy(isEnabled = true),
            settings = GuardrailSettings(globalBatteryFloorPercent = 30, overrideFloorWhenCharging = false),
            batteryPercent = 5,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailBlockCode.REQUIRE_CHARGING, (third as GuardrailEvaluation.Blocked).code)

        // Charging satisfies requireCharging -> low battery blocks when overrideFloorWhenCharging=false
        val fourth = GuardrailEvaluator.evaluate(
            vehicle = allBlocked.copy(isEnabled = true),
            settings = GuardrailSettings(globalBatteryFloorPercent = 30, overrideFloorWhenCharging = false),
            batteryPercent = 5,
            isCharging = true,
            currentHourOfDay = 12
        )
        assertEquals(GuardrailBlockCode.LOW_BATTERY, (fourth as GuardrailEvaluation.Blocked).code)
    }

    @Test
    fun quietHoursHandlesSameDayOvernightEqualAndBoundaryHours() {
        // Same start and end -> disabled
        assertFalse(GuardrailEvaluator.isWithinQuietHours(hour = 12, startHour = 12, endHour = 12))
        assertFalse(GuardrailEvaluator.isWithinQuietHours(hour = 0, startHour = 0, endHour = 0))

        // Same-day window [9, 17)
        assertFalse(GuardrailEvaluator.isWithinQuietHours(hour = 8, startHour = 9, endHour = 17))
        assertTrue(GuardrailEvaluator.isWithinQuietHours(hour = 9, startHour = 9, endHour = 17))
        assertTrue(GuardrailEvaluator.isWithinQuietHours(hour = 16, startHour = 9, endHour = 17))
        assertFalse(GuardrailEvaluator.isWithinQuietHours(hour = 17, startHour = 9, endHour = 17))

        // Overnight window [23, 6)
        assertFalse(GuardrailEvaluator.isWithinQuietHours(hour = 22, startHour = 23, endHour = 6))
        assertTrue(GuardrailEvaluator.isWithinQuietHours(hour = 23, startHour = 23, endHour = 6))
        assertTrue(GuardrailEvaluator.isWithinQuietHours(hour = 0, startHour = 23, endHour = 6))
        assertTrue(GuardrailEvaluator.isWithinQuietHours(hour = 5, startHour = 23, endHour = 6))
        assertFalse(GuardrailEvaluator.isWithinQuietHours(hour = 6, startHour = 23, endHour = 6))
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
    fun repositoryNormalizesMacNamesAndClampsProfileBounds() {
        assertEquals("AA:BB:CC:DD:EE:FF", AutoSpotRepository.normalizeMac("  aa:bb:cc:dd:ee:ff "))
        assertEquals("AA:BB:CC:DD:EE:FF", AutoSpotRepository.normalizeMac("aa-bb-cc-dd-ee-ff"))
        assertTrue(AutoSpotRepository.isValidMacAddress("aa:bb:cc:dd:ee:ff"))
        assertTrue(AutoSpotRepository.isValidMacAddress("00-11-22-33-44-55"))
        assertFalse(AutoSpotRepository.isValidMacAddress("not-a-mac"))
        assertFalse(AutoSpotRepository.isValidMacAddress("ZZ:BB:CC:DD:EE:FF"))

        val dirty = VehicleProfile(
            macAddress = "  aa-bb-cc-dd-ee-ff  ",
            displayName = "   \n  ",
            vehicleCategory = "unknown_type",
            gracePeriodSeconds = 999,
            customBatteryFloorPercent = 5,
            quietStartHour = -4,
            quietEndHour = 29,
            totalSessions = -3
        )
        val normalized = AutoSpotRepository.normalizeVehicleProfile(dirty)
        assertEquals("AA:BB:CC:DD:EE:FF", normalized.macAddress)
        assertEquals("Vehicle", normalized.displayName)
        assertEquals(VehicleCategory.EV, normalized.categoryEnum)
        assertEquals(120, normalized.gracePeriodSeconds)
        assertEquals(10, normalized.customBatteryFloorPercent)
        assertEquals(0, normalized.quietStartHour)
        assertEquals(23, normalized.quietEndHour)
        assertEquals(0, normalized.totalSessions)
    }

    @Test
    fun driveSessionAndHistorySummaryHandleEmptyAndUnknownBatterySafely() {
        val emptySummary = AutoSpotRepository.computeHistorySummary(emptyList())
        assertEquals(0, emptySummary.totalDrives)
        assertEquals(0L, emptySummary.totalDurationSeconds)
        assertEquals(0L, emptySummary.totalMobileBytes)
        assertEquals(0, emptySummary.averageBatteryDeltaPercent)
        assertEquals(0L, emptySummary.averageDurationSeconds)

        val unknownBatterySession = DriveSession(
            id = 1L,
            vehicleMac = "AA:BB:CC:DD:EE:FF",
            vehicleName = "Model 3",
            startedAt = 1000L,
            endedAt = 2000L,
            durationSeconds = 60L,
            mobileBytesDelta = 1024L,
            startBatteryPercent = -1,
            endBatteryPercent = 80,
            wasCharging = false,
            hotspotAutoToggled = true,
            endReason = "unknown_reason"
        )
        assertFalse(unknownBatterySession.hasValidBatteryTelemetry)
        assertEquals(0, unknownBatterySession.batteryDeltaPercent)
        assertEquals(SessionEndReason.DISCONNECTED, unknownBatterySession.endReasonEnum)

        val validSession = unknownBatterySession.copy(
            id = 2L,
            durationSeconds = 120L,
            mobileBytesDelta = 2048L,
            startBatteryPercent = 70,
            endBatteryPercent = 76,
            wasCharging = true
        )
        val summary = AutoSpotRepository.computeHistorySummary(listOf(unknownBatterySession, validSession))
        assertEquals(2, summary.totalDrives)
        assertEquals(180L, summary.totalDurationSeconds)
        assertEquals(3072L, summary.totalMobileBytes)
        assertEquals(6, summary.averageBatteryDeltaPercent)
        assertEquals(90L, summary.averageDurationSeconds)
        assertEquals(2, summary.handsFreeCount)
        assertEquals(1, summary.chargingSessionCount)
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
