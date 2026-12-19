package com.example

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.service.quicksettings.Tile
import com.example.data.local.GuardrailSettings
import com.example.data.model.SessionEndReason
import com.example.data.model.VehicleProfile
import com.example.data.repository.GuardrailBlockCode
import com.example.service.AutomationPhase
import com.example.service.BatteryUpdateOutcome
import com.example.service.BluetoothEventClassifier
import com.example.service.BtEventDecision
import com.example.service.CancelGraceOutcome
import com.example.service.ConnectOutcome
import com.example.service.DisconnectOutcome
import com.example.service.HotspotObservationChange
import com.example.service.LiveAutomationBus
import com.example.service.LiveAutomationState
import com.example.service.PauseDriveOutcome
import com.example.service.ResumeDriveOutcome
import com.example.service.TilePresentationResolver
import com.example.service.ToggleOnOutcome
import com.example.service.ToggleResult
import com.example.service.TrafficStatsDeltaTracker
import com.example.service.UnlockOutcome
import com.example.service.VehicleMonitorStateEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class VehicleMonitorStateTest {

    private val vehicleA = VehicleProfile(
        macAddress = "AA:BB:CC:DD:EE:01",
        displayName = "Model 3",
        isEnabled = true,
        gracePeriodSeconds = 12
    )

    private val vehicleB = VehicleProfile(
        macAddress = "AA:BB:CC:DD:EE:02",
        displayName = "Rivian R1S",
        isEnabled = true,
        gracePeriodSeconds = 20
    )

    private val defaultSettings = GuardrailSettings(
        monitoringEnabled = true,
        globalBatteryFloorPercent = 20,
        overrideFloorWhenCharging = true,
        autoDisableOnDisconnect = true,
        pauseHotspotOnMidDriveLowBattery = true
    )

    @Before
    fun setUp() {
        LiveAutomationBus.resetForTesting()
    }

    @Test
    fun blePhoneKeyPingsAreFilteredWhileAudioAndClassicEventsPass() {
        assertEquals(
            BtEventDecision.IGNORE,
            BluetoothEventClassifier.classify(
                action = BluetoothDevice.ACTION_ACL_CONNECTED,
                transport = BluetoothDevice.TRANSPORT_LE,
                deviceType = BluetoothDevice.DEVICE_TYPE_DUAL
            )
        )
        assertEquals(
            BtEventDecision.IGNORE,
            BluetoothEventClassifier.classify(
                action = BluetoothDevice.ACTION_ACL_DISCONNECTED,
                transport = BluetoothDevice.TRANSPORT_LE,
                deviceType = BluetoothDevice.DEVICE_TYPE_LE
            )
        )
        assertEquals(
            BtEventDecision.IGNORE,
            BluetoothEventClassifier.classify(
                action = BluetoothDevice.ACTION_ACL_CONNECTED,
                transport = -1,
                deviceType = BluetoothDevice.DEVICE_TYPE_DUAL
            )
        )
        assertEquals(
            BtEventDecision.ACL_PROBE,
            BluetoothEventClassifier.classify(
                action = BluetoothDevice.ACTION_ACL_CONNECTED,
                transport = BluetoothDevice.TRANSPORT_BREDR,
                deviceType = BluetoothDevice.DEVICE_TYPE_DUAL
            )
        )
        assertEquals(
            BtEventDecision.ACL_DISCONNECT,
            BluetoothEventClassifier.classify(
                action = BluetoothDevice.ACTION_ACL_DISCONNECTED,
                transport = -1,
                deviceType = BluetoothDevice.DEVICE_TYPE_CLASSIC
            )
        )
        assertEquals(
            BtEventDecision.AUDIO_CONNECT,
            BluetoothEventClassifier.classify(
                action = BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                profileState = BluetoothProfile.STATE_CONNECTED
            )
        )
        assertEquals(
            BtEventDecision.AUDIO_DISCONNECT,
            BluetoothEventClassifier.classify(
                action = BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                profileState = BluetoothProfile.STATE_DISCONNECTED
            )
        )
        assertEquals(
            BtEventDecision.IGNORE,
            BluetoothEventClassifier.classify(
                action = BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                profileState = BluetoothProfile.STATE_CONNECTING
            )
        )
        assertEquals("AA:BB:CC:DD:EE:01", BluetoothEventClassifier.normalizeMac("  aa:bb:cc:dd:ee:01 "))
        assertNull(BluetoothEventClassifier.normalizeMac("   "))
    }

    @Test
    fun caseInsensitiveMacAndMultiProfileAudioDisconnectHandling() {
        val engine = VehicleMonitorStateEngine()
        val lowercaseVehicle = vehicleA.copy(macAddress = "aa:bb:cc:dd:ee:01")

        val hfpConnect = engine.onBluetoothProfileConnected(
            profile = lowercaseVehicle,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )
        assertTrue(hfpConnect is ConnectOutcome.StartNewSession)
        assertEquals(1, engine.connectedProfileCount("AA:BB:CC:DD:EE:01"))

        val a2dpConnect = engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12,
            profileType = BluetoothProfile.A2DP,
            nowEpochMs = 1_200L
        )
        assertTrue(a2dpConnect is ConnectOutcome.AlreadyActive)
        assertEquals(2, engine.connectedProfileCount("AA:BB:CC:DD:EE:01"))

        // HFP disconnects while A2DP media is still connected -> do NOT start grace yet
        val hfpDrop = engine.onBluetoothProfileDisconnected(
            mac = "aa:bb:cc:dd:ee:01",
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings
        )
        assertTrue(hfpDrop is DisconnectOutcome.IgnoreOtherProfileStillActive)
        assertFalse(engine.isGraceCountdownActive)

        // Stale ACL disconnect while A2DP proxy still confirms audio active -> ignore
        val staleAcl = engine.onBluetoothProfileDisconnected(
            mac = "AA:BB:CC:DD:EE:01",
            profileType = BluetoothEventClassifier.PROFILE_ACL,
            settings = defaultSettings,
            stillHasAudioProfileActiveFromProxy = true
        )
        assertTrue(staleAcl is DisconnectOutcome.IgnoreOtherProfileStillActive)

        // Now A2DP disconnects -> last profile gone, start 12s grace countdown
        val a2dpDrop = engine.onBluetoothProfileDisconnected(
            mac = "AA:BB:CC:DD:EE:01",
            profileType = BluetoothProfile.A2DP,
            settings = defaultSettings
        )
        assertTrue(a2dpDrop is DisconnectOutcome.StartGraceCountdown)
        assertEquals(12, (a2dpDrop as DisconnectOutcome.StartGraceCountdown).graceSeconds)
        assertTrue(engine.isGraceCountdownActive)
    }

    @Test
    fun reconnectDuringGraceCancelsCountdownAndResumesSeamlessly() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 10,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 10_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = true
        )

        val disconnect = engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings
        )
        assertTrue(disconnect is DisconnectOutcome.StartGraceCountdown)

        // Duplicate disconnect during active grace must NOT re-trigger/restart countdown
        val duplicateDisconnect = engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothEventClassifier.PROFILE_ACL,
            settings = defaultSettings
        )
        assertTrue(duplicateDisconnect is DisconnectOutcome.Ignore)

        // Reconnect before grace ends -> resumes ACTIVE cleanly
        val reconnect = engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 79,
            isCharging = false,
            currentHourOfDay = 10,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 15_000L
        )
        assertTrue(reconnect is ConnectOutcome.ResumedFromGrace)
        assertEquals(AutomationPhase.ACTIVE, (reconnect as ConnectOutcome.ResumedFromGrace).restoredPhase)
        assertFalse(engine.isGraceCountdownActive)

        // Even if an old grace coroutine tries to expire, engine rejects it
        assertNull(engine.onGraceCountdownExpired(vehicleA.macAddress))
        assertNotNull(engine.activeVehicle)
    }

    @Test
    fun cancelAutoOffHoldsHotspotWithoutImmediateRetriggerThenRearmsOnReconnect() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 75,
            isCharging = false,
            currentHourOfDay = 14,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = true
        )

        // Not in grace yet -> Cancel returns NotInGrace
        assertTrue(engine.onCancelGraceByUser() is CancelGraceOutcome.NotInGrace)

        engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings
        )
        assertTrue(engine.isGraceCountdownActive)

        val cancelled = engine.onCancelGraceByUser()
        assertTrue(cancelled is CancelGraceOutcome.Cancelled)
        assertEquals(AutomationPhase.ACTIVE, (cancelled as CancelGraceOutcome.Cancelled).restoredPhase)
        assertFalse(engine.isGraceCountdownActive)
        assertTrue(engine.autoOffSuppressedForDisconnect)

        // Secondary profile / ACL disconnect arriving right after "Cancel Auto-Off" must NOT re-trigger shutdown
        val secondDisconnect = engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothEventClassifier.PROFILE_ACL,
            settings = defaultSettings
        )
        assertTrue(secondDisconnect is DisconnectOutcome.Ignore)
        assertFalse(engine.isGraceCountdownActive)

        // Later, driver gets back into the same car -> clears manual hold so next park auto-disables again
        val resumed = engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 74,
            isCharging = false,
            currentHourOfDay = 15,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 60_000L
        )
        assertTrue(resumed is ConnectOutcome.ResumedFromManualHold)
        assertFalse(engine.autoOffSuppressedForDisconnect)

        val nextDisconnect = engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings
        )
        assertTrue(nextDisconnect is DisconnectOutcome.StartGraceCountdown)
    }

    @Test
    fun disconnectWhileWaitingForUnlockCancelsPendingActivation() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 85,
            isCharging = false,
            currentHourOfDay = 11,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )
        val toggleOutcome = engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.WaitingForUnlock("Pixel is locked"),
            hotspotInterfaceActive = false
        )
        assertTrue(toggleOutcome is ToggleOnOutcome.WaitingForUnlock)
        assertEquals(true, engine.pendingToggleAfterUnlock)

        // Car turns off before user unlocks phone -> cancel pending activation immediately (no grace!)
        val disconnect = engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings,
            nowEpochMs = 5_000L
        )
        assertTrue(disconnect is DisconnectOutcome.CancelledPendingUnlockAndEnded)
        assertNull(engine.pendingToggleAfterUnlock)
        assertNull(engine.activeVehicle)
        assertFalse(engine.isGraceCountdownActive)

        // Unlocking later must do NOTHING (hotspot must never fire post-disconnect)
        val unlockOutcome = engine.onDeviceUnlocked(
            freshVehicle = vehicleA,
            settings = defaultSettings,
            batteryPercent = 85,
            isCharging = false,
            currentHourOfDay = 11
        )
        assertTrue(unlockOutcome is UnlockOutcome.NothingPending)
    }

    @Test
    fun unlockReevaluatesGuardrailsWhenQuietHoursOrBatteryChanged() {
        val quietVehicle = vehicleA.copy(
            quietHoursEnabled = true,
            quietStartHour = 23,
            quietEndHour = 6
        )
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = quietVehicle,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 22,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = quietVehicle.macAddress,
            result = ToggleResult.WaitingForUnlock("Locked"),
            hotspotInterfaceActive = false
        )

        // User unlocks after 23:00 -> quiet hours now active -> block cleanly instead of enabling hotspot!
        val unlockAt23 = engine.onDeviceUnlocked(
            freshVehicle = quietVehicle,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 23
        )
        assertTrue(unlockAt23 is UnlockOutcome.BlockedByGuardrail)
        assertEquals(
            GuardrailBlockCode.QUIET_HOURS,
            (unlockAt23 as UnlockOutcome.BlockedByGuardrail).evaluation.code
        )
        assertEquals(quietVehicle.macAddress, engine.pendingBlockedVehicleMac)
        assertNull(engine.activeVehicle)
    }

    @Test
    fun switchingVehicleAtoVehicleBFreesGraceTimerAndPersistsSessionA() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 90,
            isCharging = false,
            currentHourOfDay = 9,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L,
            mobileTxBytes = 1000L,
            mobileRxBytes = 2000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = true
        )

        // Vehicle A disconnects -> grace countdown begins
        engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings
        )
        assertTrue(engine.isGraceCountdownActive)

        // Immediately switch into Vehicle B
        val switchOutcome = engine.onBluetoothProfileConnected(
            profile = vehicleB,
            settings = defaultSettings,
            batteryPercent = 88,
            isCharging = true,
            currentHourOfDay = 9,
            profileType = BluetoothProfile.A2DP,
            nowEpochMs = 20_000L,
            mobileTxBytes = 1500L,
            mobileRxBytes = 2500L
        )
        assertTrue(switchOutcome is ConnectOutcome.SwitchedToAllowedVehicle)
        val switched = switchOutcome as ConnectOutcome.SwitchedToAllowedVehicle
        assertNotNull(switched.previousEnded)
        assertEquals(vehicleA.macAddress, switched.previousEnded?.session?.vehicleMac)
        assertEquals(19L, switched.previousEnded?.session?.durationSeconds)
        assertEquals(1000L, switched.previousEnded?.session?.mobileBytesDelta)
        assertFalse(switched.triggerHotspotOffPrevious)
        assertFalse(engine.isGraceCountdownActive)
        assertEquals(vehicleB.macAddress, engine.activeVehicle?.macAddress)

        // Stale grace expiry from Vehicle A must be rejected
        assertNull(engine.onGraceCountdownExpired(vehicleA.macAddress))
        assertEquals(vehicleB.macAddress, engine.activeVehicle?.macAddress)
    }

    @Test
    fun switchingFromActiveVehicleAToBlockedVehicleBStopsHotspot() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = true
        )

        val blockedB = vehicleB.copy(requireCharging = true)
        val switchOutcome = engine.onBluetoothProfileConnected(
            profile = blockedB,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 10_000L
        )
        assertTrue(switchOutcome is ConnectOutcome.SwitchedToBlockedVehicle)
        val blockedSwitch = switchOutcome as ConnectOutcome.SwitchedToBlockedVehicle
        assertTrue(blockedSwitch.triggerHotspotOffPrevious)
        assertEquals(vehicleA.macAddress, blockedSwitch.previousEnded?.session?.vehicleMac)
        assertEquals(blockedB.macAddress, engine.pendingBlockedVehicleMac)
        assertNull(engine.activeVehicle)
    }

    @Test
    fun midDriveLowBatteryShutoffSetsPendingBlockedAndAutoResumesWhenPluggedIn() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings.copy(globalBatteryFloorPercent = 20),
            batteryPercent = 25,
            isCharging = false,
            currentHourOfDay = 16,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = true
        )

        // Unplugged battery drops to 18% (< 20%) -> triggers shutoff AND arms charger auto-resume
        val shutoff = engine.onBatteryUpdate(
            settings = defaultSettings.copy(globalBatteryFloorPercent = 20),
            batteryPercent = 18,
            isCharging = false,
            nowEpochMs = 31_000L
        )
        assertTrue(shutoff is BatteryUpdateOutcome.MidDriveLowBatteryShutoff)
        val shutoffResult = shutoff as BatteryUpdateOutcome.MidDriveLowBatteryShutoff
        assertTrue(shutoffResult.waitForChargerToResume)
        assertEquals(SessionEndReason.BATTERY_GUARDRAIL.name, shutoffResult.endedSession?.session?.endReason)
        assertEquals(vehicleA.macAddress, engine.pendingBlockedVehicleMac)
        assertEquals(GuardrailBlockCode.LOW_BATTERY, engine.pendingBlockedCode)

        // Driver plugs Pixel into car USB -> battery update requests re-evaluation -> unblocks!
        val batteryPlugged = engine.onBatteryUpdate(
            settings = defaultSettings.copy(globalBatteryFloorPercent = 20),
            batteryPercent = 18,
            isCharging = true,
            nowEpochMs = 35_000L
        )
        assertTrue(batteryPlugged is BatteryUpdateOutcome.ReevaluateBlockedVehicle)
        val resumed = engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings.copy(globalBatteryFloorPercent = 20),
            batteryPercent = 18,
            isCharging = true,
            currentHourOfDay = 16,
            nowEpochMs = 35_000L
        )
        assertTrue(resumed is ConnectOutcome.StartNewSession)
        assertTrue((resumed as ConnectOutcome.StartNewSession).evaluation.chargingOverrideApplied)
        assertNull(engine.pendingBlockedVehicleMac)
    }

    @Test
    fun trafficStatsTrackerClampsUnsupportedNegativeAndCounterWrapSafely() {
        val tracker = TrafficStatsDeltaTracker()
        // Unsupported at start (-1)
        tracker.reset(txBytes = TrafficStatsDeltaTracker.UNSUPPORTED, rxBytes = TrafficStatsDeltaTracker.UNSUPPORTED)
        assertEquals(0L, tracker.sample(TrafficStatsDeltaTracker.UNSUPPORTED, 500L))

        // First valid reading establishes baseline without bogus spike
        assertEquals(0L, tracker.sample(txBytes = 10_000L, rxBytes = 20_000L))
        // Normal accumulation
        assertEquals(1_500L, tracker.sample(txBytes = 10_500L, rxBytes = 21_000L))
        // Transient UNSUPPORTED keeps existing accumulated delta
        assertEquals(1_500L, tracker.sample(txBytes = -1L, rxBytes = -1L))
        // Counter wrap / modem reset (lower total than 31,500) clamps step to 0 and re-anchors
        assertEquals(1_500L, tracker.sample(txBytes = 100L, rxBytes = 200L))
        // Traffic after reset continues accumulating >= 0
        assertEquals(1_800L, tracker.sample(txBytes = 250L, rxBytes = 350L))

        assertEquals(0L, TrafficStatsDeltaTracker.clampDelta(-1L, 1000L))
        assertEquals(0L, TrafficStatsDeltaTracker.clampDelta(500L, -1L))
        assertEquals(0L, TrafficStatsDeltaTracker.clampDelta(500L, 400L))
        assertEquals(250L, TrafficStatsDeltaTracker.clampDelta(500L, 750L))
    }

    @Test
    fun snapshotPreventsDuplicatesAndClampsDurationOnClockSkew() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 65,
            isCharging = false,
            currentHourOfDay = 13,
            nowEpochMs = 100_000L,
            elapsedRealtimeMs = 10_000L,
            mobileTxBytes = 100L,
            mobileRxBytes = 200L
        )
        // Wall clock jumps backwards (nowEpochMs < startEpochMs), while elapsedRealtime advances 45s
        val ended = engine.snapshotAndClearActiveSession(
            reason = SessionEndReason.SERVICE_STOPPED,
            nowEpochMs = 50_000L,
            elapsedRealtimeMs = 55_000L,
            batteryPercent = 60,
            isCharging = false,
            mobileTxBytes = 400L,
            mobileRxBytes = 600L
        )
        assertNotNull(ended)
        assertEquals(45L, ended!!.session.durationSeconds)
        assertEquals(100_000L, ended.session.endedAt) // never < startedAt
        assertEquals(700L, ended.session.mobileBytesDelta)

        // Second snapshot (e.g. concurrent onDestroy after stop) must return null (no duplicate)
        assertNull(engine.snapshotAndClearActiveSession(SessionEndReason.SERVICE_STOPPED))
    }

    @Test
    fun toggleResultNowOnFalseIsTreatedAsFallbackRequired() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12,
            nowEpochMs = 1_000L
        )
        val outcome = engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.Toggled(nowOn = false),
            hotspotInterfaceActive = false
        )
        assertTrue(outcome is ToggleOnOutcome.FallbackRequired)
        assertFalse(engine.sessionHotspotAutoToggled)
    }

    @Test
    fun tilePresentationResolverCoversActiveInactiveAndUnavailableStates() {
        val noAdapter = TilePresentationResolver.resolve(
            hasBtPermission = true,
            hasBluetoothAdapter = false,
            isBluetoothEnabled = false,
            live = LiveAutomationState()
        )
        assertEquals(Tile.STATE_UNAVAILABLE, noAdapter.tileState)

        val btOff = TilePresentationResolver.resolve(
            hasBtPermission = true,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = false,
            live = LiveAutomationState(isMonitorRunning = false)
        )
        assertEquals(Tile.STATE_UNAVAILABLE, btOff.tileState)
        assertEquals("Bluetooth OFF", btOff.subtitle)

        val noPerm = TilePresentationResolver.resolve(
            hasBtPermission = false,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = true,
            live = LiveAutomationState(isMonitorRunning = false)
        )
        assertEquals(Tile.STATE_INACTIVE, noPerm.tileState)
        assertEquals("Setup needed", noPerm.subtitle)

        val grace = TilePresentationResolver.resolve(
            hasBtPermission = true,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = true,
            live = LiveAutomationState(
                isMonitorRunning = true,
                phase = AutomationPhase.GRACE_COUNTDOWN,
                graceRemainingSeconds = 7,
                graceTotalSeconds = 10
            )
        )
        assertEquals(Tile.STATE_ACTIVE, grace.tileState)
        assertEquals("Off in 7s", grace.subtitle)

        val active = TilePresentationResolver.resolve(
            hasBtPermission = true,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = true,
            live = LiveAutomationState(
                isMonitorRunning = true,
                phase = AutomationPhase.ACTIVE,
                connectedVehicleName = "Model 3"
            )
        )
        assertEquals(Tile.STATE_ACTIVE, active.tileState)
        assertEquals("Model 3", active.subtitle)
    }

    @Test
    fun liveAutomationBusIsThreadSafeAndBoundsTraces() {
        LiveAutomationBus.appendTrace("   ")
        assertTrue(LiveAutomationBus.state.value.traceLog.isEmpty())

        val threads = 8
        val latch = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { idx ->
                pool.execute {
                    try {
                        repeat(10) { step ->
                            LiveAutomationBus.appendTrace("event-$idx-$step")
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        val log = LiveAutomationBus.state.value.traceLog
        assertEquals(25, log.size)
        val timeRegex = Regex("""^\d{2}:\d{2}:\d{2}$""")
        assertTrue(log.all { timeRegex.matches(it.timestamp) && it.message.isNotBlank() })
    }

    @Test
    fun unknownBatteryFailsOpenMidDriveAndPreservesMinusOneInSession() {
        val engine = VehicleMonitorStateEngine()
        val connect = engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = -1,
            isCharging = false,
            currentHourOfDay = 12,
            nowEpochMs = 1_000L
        )
        assertTrue(connect is ConnectOutcome.StartNewSession)

        val update = engine.onBatteryUpdate(
            settings = defaultSettings,
            batteryPercent = -1,
            isCharging = false,
            nowEpochMs = 5_000L
        )
        assertTrue(update is BatteryUpdateOutcome.TelemetryOnly)

        val ended = engine.snapshotAndClearActiveSession(
            reason = SessionEndReason.DISCONNECTED,
            nowEpochMs = 10_000L,
            batteryPercent = -1,
            isCharging = false
        )
        assertNotNull(ended)
        assertEquals(-1, ended!!.session.startBatteryPercent)
        assertEquals(-1, ended.session.endBatteryPercent)
        assertFalse(ended.session.hasValidBatteryTelemetry)
        assertEquals(0, ended.session.batteryDeltaPercent)
    }

    @Test
    fun vehicleCatalogUpdateReflectsEditedGraceAndHandlesDeletionMidDrive() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )

        // User edits gracePeriodSeconds from 12s to 45s mid-drive
        val edited = vehicleA.copy(gracePeriodSeconds = 45)
        val catalogUpdate = engine.onVehiclesCatalogChanged(listOf(edited))
        assertTrue(catalogUpdate is ConnectOutcome.AlreadyActive)

        val disconnect = engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings
        )
        assertTrue(disconnect is DisconnectOutcome.StartGraceCountdown)
        assertEquals(45, (disconnect as DisconnectOutcome.StartGraceCountdown).graceSeconds)

        // Removing the vehicle while still active/in-grace ends and persists cleanly
        val deleted = engine.onVehiclesCatalogChanged(emptyList(), nowEpochMs = 20_000L)
        assertTrue(deleted is ConnectOutcome.DisabledWhileActive)
        assertNotNull((deleted as ConnectOutcome.DisabledWhileActive).previousEnded)
        assertNull(engine.activeVehicle)
    }

    @Test
    fun trafficTrackerTracksRxTxIndependentlyAndSupportsPauseResume() {
        val tracker = TrafficStatsDeltaTracker()
        tracker.reset(txBytes = 1_000L, rxBytes = 5_000L, accumulating = true)
        assertEquals(6_000L, tracker.sample(txBytes = 2_000L, rxBytes = 10_000L))
        assertEquals(1_000L, tracker.accumulatedTxBytes)
        assertEquals(5_000L, tracker.accumulatedRxBytes)

        // Pause without resetting, traffic while paused must be ignored, then resume re-anchors
        tracker.setAccumulating(false)
        assertEquals(6_000L, tracker.sample(txBytes = 9_000L, rxBytes = 99_000L))
        tracker.setAccumulating(true, txBytes = 9_000L, rxBytes = 99_000L)
        assertEquals(7_500L, tracker.sample(txBytes = 9_500L, rxBytes = 100_000L))
        assertEquals(1_500L, tracker.accumulatedTxBytes)
        assertEquals(6_000L, tracker.accumulatedRxBytes)

        // Pause with reset clears accumulated totals
        tracker.setAccumulating(false, resetIfPausing = true)
        assertEquals(0L, tracker.accumulatedDeltaBytes)
        assertEquals(0L, tracker.accumulatedRxBytes)
        assertEquals(0L, tracker.accumulatedTxBytes)
    }

    @Test
    fun manualOverrideStartsBlockedVehicleAndSkipsMidDriveBatteryShutoff() {
        val engine = VehicleMonitorStateEngine()
        val blocked = engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings.copy(globalBatteryFloorPercent = 30),
            batteryPercent = 18,
            isCharging = false,
            currentHourOfDay = 12,
            nowEpochMs = 1_000L
        )
        assertTrue(blocked is ConnectOutcome.Blocked)
        assertEquals(vehicleA.macAddress, engine.pendingBlockedVehicleMac)

        // User taps "Turn On Anyway"
        val override = engine.onManualOverrideBlockedVehicle(
            profile = vehicleA,
            batteryPercent = 18,
            isCharging = false,
            chargingSource = "On Battery",
            nowEpochMs = 2_000L,
            elapsedRealtimeMs = 2_000L,
            mobileTxBytes = 100L,
            mobileRxBytes = 200L
        )
        assertTrue(override is ConnectOutcome.StartNewSession)
        assertNull(engine.pendingBlockedVehicleMac)
        assertTrue(engine.manualGuardrailOverrideForSession)

        engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = true,
            elapsedRealtimeMs = 4_000L,
            mobileTxBytes = 100L,
            mobileRxBytes = 200L
        )

        // Battery drops further mid-drive -> manual override keeps hotspot active for this drive
        val batteryDrop = engine.onBatteryUpdate(
            settings = defaultSettings.copy(globalBatteryFloorPercent = 30),
            batteryPercent = 12,
            isCharging = false,
            nowEpochMs = 64_000L
        )
        assertTrue(batteryDrop is BatteryUpdateOutcome.TelemetryOnly)
        assertNotNull(engine.activeVehicle)

        val ended = engine.snapshotAndClearActiveSession(
            reason = SessionEndReason.AUTO_OFF_GRACE,
            nowEpochMs = 124_000L,
            elapsedRealtimeMs = 124_000L,
            batteryPercent = 12,
            isCharging = false,
            mobileTxBytes = 1_100L,
            mobileRxBytes = 4_200L,
            chargingSource = "On Battery"
        )!!
        assertEquals(4_000L, ended.session.mobileRxBytesDelta)
        assertEquals(1_000L, ended.session.mobileTxBytesDelta)
        assertEquals(5_000L, ended.session.mobileBytesDelta)
        assertEquals(120L, ended.session.hotspotActiveSeconds)
        assertEquals("On Battery", ended.session.chargingSource)
    }

    @Test
    fun staleUnlockOffAndLockedWalkByPreventAnnoyingActionsAndPhantomLogs() {
        val engine = VehicleMonitorStateEngine()

        // 1. Locked walk-by disconnect marks shouldPersist = false
        engine.onBluetoothProfileConnected(
            profile = vehicleA,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = vehicleA.macAddress,
            result = ToggleResult.WaitingForUnlock("Locked"),
            hotspotInterfaceActive = false
        )
        val walkByDisconnect = engine.onBluetoothProfileDisconnected(
            mac = vehicleA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = defaultSettings,
            nowEpochMs = 4_000L
        ) as DisconnectOutcome.CancelledPendingUnlockAndEnded
        assertNotNull(walkByDisconnect.ended)
        assertFalse(walkByDisconnect.ended!!.shouldPersist)

        // 2. Queued unlock-OFF expires cleanly when SoftAP observed off or > 15m elapsed
        engine.queueUnlockAutoOff(elapsedRealtimeMs = 10_000L)
        val expiredOutcome = engine.onDeviceUnlocked(
            freshVehicle = null,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 14,
            elapsedRealtimeMs = 10_000L + VehicleMonitorStateEngine.STALE_UNLOCK_OFF_TIMEOUT_MS,
            hotspotInterfaceActive = false,
            hasObservedSoftApInterface = false
        )
        assertTrue(expiredOutcome is UnlockOutcome.AlreadyOffNoAction)

        engine.queueUnlockAutoOff(elapsedRealtimeMs = 20_000L)
        val softApOffOutcome = engine.onDeviceUnlocked(
            freshVehicle = null,
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 14,
            elapsedRealtimeMs = 25_000L,
            hotspotInterfaceActive = false,
            hasObservedSoftApInterface = true
        )
        assertTrue(softApOffOutcome is UnlockOutcome.AlreadyOffNoAction)
    }

    @Test
    fun updateActiveVehicleProfilePreservesBlockedCarAndTileShowsReadyAfterBoot() {
        val engine = VehicleMonitorStateEngine()
        engine.onBluetoothProfileConnected(
            profile = vehicleB.copy(requireCharging = true),
            settings = defaultSettings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 12
        )
        assertEquals(vehicleB.macAddress, engine.pendingBlockedVehicleMac)

        engine.updateActiveVehicleProfile(vehicleA.copy(gracePeriodSeconds = 30))
        assertEquals(vehicleB.macAddress, engine.pendingBlockedVehicleMac)

        val readyAfterBoot = TilePresentationResolver.resolve(
            hasBtPermission = true,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = true,
            live = LiveAutomationState(isMonitorRunning = false, isMonitoringEnabled = true)
        )
        assertEquals(Tile.STATE_ACTIVE, readyAfterBoot.tileState)
        assertEquals("Ready", readyAfterBoot.subtitle)

        val pausedByUser = TilePresentationResolver.resolve(
            hasBtPermission = true,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = true,
            live = LiveAutomationState(isMonitorRunning = false, isMonitoringEnabled = false)
        )
        assertEquals(Tile.STATE_INACTIVE, pausedByUser.tileState)
        assertEquals("Paused", pausedByUser.subtitle)

        val pausedForDrive = TilePresentationResolver.resolve(
            hasBtPermission = true,
            hasBluetoothAdapter = true,
            isBluetoothEnabled = true,
            live = LiveAutomationState(
                isMonitorRunning = true,
                isMonitoringEnabled = true,
                phase = AutomationPhase.PAUSED_FOR_DRIVE,
                connectedVehicleName = "Model 3"
            )
        )
        assertEquals(Tile.STATE_INACTIVE, pausedForDrive.tileState)
        assertEquals("Paused (Drive)", pausedForDrive.subtitle)
    }

    @Test
    fun pauseForCurrentDriveHoldsUntilDisconnectResumesAndClearsAcrossCars() {
        val engine = VehicleMonitorStateEngine()
        val settings = GuardrailSettings()
        val carA = VehicleProfile(macAddress = "AA:BB:CC:DD:EE:01", displayName = "Model 3", isEnabled = true, gracePeriodSeconds = 10)
        val carB = VehicleProfile(macAddress = "AA:BB:CC:DD:EE:02", displayName = "Rivian R1S", isEnabled = true, gracePeriodSeconds = 10)

        // Start session and turn hotspot ON
        assertTrue(
            engine.onBluetoothProfileConnected(
                profile = carA,
                settings = settings,
                batteryPercent = 80,
                isCharging = false,
                currentHourOfDay = 12,
                profileType = BluetoothProfile.A2DP,
                nowEpochMs = 1_000_000L,
                elapsedRealtimeMs = 10_000L,
                mobileTxBytes = 100L,
                mobileRxBytes = 200L
            ) is ConnectOutcome.StartNewSession
        )
        assertEquals(
            ToggleOnOutcome.Active,
            engine.applyHotspotToggleOnResult(
                targetMac = carA.macAddress,
                result = ToggleResult.Toggled(nowOn = true),
                hotspotInterfaceActive = true,
                elapsedRealtimeMs = 12_000L,
                mobileTxBytes = 100L,
                mobileRxBytes = 200L
            )
        )

        // Pause for current drive
        val paused = engine.onPauseForCurrentDrive(
            nowEpochMs = 1_060_000L,
            elapsedRealtimeMs = 70_000L,
            batteryPercent = 78,
            isCharging = false,
            mobileTxBytes = 600L,
            mobileRxBytes = 1_200L
        )
        assertTrue(paused is PauseDriveOutcome.PausedForDrive)
        paused as PauseDriveOutcome.PausedForDrive
        assertTrue(paused.triggerHotspotOff)
        assertEquals(SessionEndReason.MANUAL_OFF.name, paused.endedSession?.session?.endReason)
        assertEquals(1_500L, paused.endedSession?.session?.mobileBytesDelta)
        assertEquals(carA.macAddress, engine.pausedForDriveMac)
        assertNull(engine.activeVehicle)

        // Reconnect blip for same car stays paused; low battery update does nothing
        val blip = engine.onBluetoothProfileConnected(
            profile = carA,
            settings = settings,
            batteryPercent = 12,
            isCharging = false,
            currentHourOfDay = 12,
            profileType = BluetoothProfile.HEADSET,
            nowEpochMs = 1_070_000L,
            elapsedRealtimeMs = 80_000L
        )
        assertTrue(blip is ConnectOutcome.PausedForDrive)
        assertEquals(
            BatteryUpdateOutcome.TelemetryOnly,
            engine.onBatteryUpdate(settings = settings, batteryPercent = 12, isCharging = false)
        )

        // Disconnect one profile while another stays active -> stays paused
        val partialDisconnect = engine.onBluetoothProfileDisconnected(
            mac = carA.macAddress,
            profileType = BluetoothProfile.HEADSET,
            settings = settings
        )
        assertEquals(DisconnectOutcome.IgnoreOtherProfileStillActive, partialDisconnect)
        assertEquals(carA.macAddress, engine.pausedForDriveMac)

        // Resume explicitly during the drive
        val resumed = engine.onResumePausedDrive(
            profile = carA,
            batteryPercent = 12,
            isCharging = false,
            nowEpochMs = 1_080_000L,
            elapsedRealtimeMs = 90_000L,
            mobileTxBytes = 2_000L,
            mobileRxBytes = 3_000L
        )
        assertTrue(resumed is ResumeDriveOutcome.StartResumedSession)
        assertNull(engine.pausedForDriveMac)
        assertTrue(engine.manualGuardrailOverrideForSession)

        // Pause again, then switching to a different car clears pause and starts carB
        assertTrue(
            engine.onPauseForCurrentDrive(
                nowEpochMs = 1_090_000L,
                elapsedRealtimeMs = 100_000L,
                batteryPercent = 12
            ) is PauseDriveOutcome.PausedForDrive
        )
        assertTrue(
            engine.onBluetoothProfileConnected(
                profile = carB,
                settings = settings,
                batteryPercent = 80,
                isCharging = false,
                currentHourOfDay = 12,
                nowEpochMs = 1_100_000L,
                elapsedRealtimeMs = 110_000L
            ) is ConnectOutcome.StartNewSession
        )
        assertNull(engine.pausedForDriveMac)

        // Pause carB, disconnect completely -> clears paused state so next trip starts fresh
        assertTrue(
            engine.onPauseForCurrentDrive(
                nowEpochMs = 1_110_000L,
                elapsedRealtimeMs = 120_000L,
                batteryPercent = 79
            ) is PauseDriveOutcome.PausedForDrive
        )
        val cleared = engine.onBluetoothProfileDisconnected(
            mac = carB.macAddress,
            profileType = BluetoothEventClassifier.PROFILE_NONE,
            settings = settings
        )
        assertEquals(DisconnectOutcome.ClearedPausedDrive(carB.macAddress), cleared)
        assertNull(engine.pausedForDriveMac)
        assertTrue(
            engine.onBluetoothProfileConnected(
                profile = carB,
                settings = settings,
                batteryPercent = 79,
                isCharging = false,
                currentHourOfDay = 12,
                nowEpochMs = 1_200_000L,
                elapsedRealtimeMs = 210_000L
            ) is ConnectOutcome.StartNewSession
        )
    }

    @Test
    fun pauseAfterGraceCancelAndDuringPendingUnlockBehaveCleanly() {
        val engine = VehicleMonitorStateEngine()
        val settings = GuardrailSettings()
        val car = VehicleProfile(macAddress = "AA:BB:CC:DD:EE:10", displayName = "Model Y", isEnabled = true, gracePeriodSeconds = 10)

        // Pending unlock pause -> shouldPersist = false and triggerHotspotOff = false
        engine.onBluetoothProfileConnected(
            profile = car,
            settings = settings,
            batteryPercent = 75,
            isCharging = false,
            currentHourOfDay = 10,
            nowEpochMs = 1_000_000L,
            elapsedRealtimeMs = 10_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = car.macAddress,
            result = ToggleResult.WaitingForUnlock("Locked"),
            hotspotInterfaceActive = false,
            elapsedRealtimeMs = 11_000L
        )
        val unlockPaused = engine.onPauseForCurrentDrive(
            nowEpochMs = 1_015_000L,
            elapsedRealtimeMs = 25_000L,
            batteryPercent = 75
        ) as PauseDriveOutcome.PausedForDrive
        assertFalse(unlockPaused.triggerHotspotOff)
        assertFalse(unlockPaused.endedSession?.shouldPersist ?: true)

        // After cancelling grace (already disconnected), pause ends cleanly without holding pausedForDriveMac
        engine.clearPausedDriveState()
        engine.onBluetoothProfileConnected(
            profile = car,
            settings = settings,
            batteryPercent = 75,
            isCharging = false,
            currentHourOfDay = 10,
            nowEpochMs = 2_000_000L,
            elapsedRealtimeMs = 100_000L
        )
        engine.applyHotspotToggleOnResult(
            targetMac = car.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = true,
            elapsedRealtimeMs = 101_000L
        )
        engine.onBluetoothProfileDisconnected(mac = car.macAddress, settings = settings)
        assertTrue(engine.onCancelGraceByUser() is CancelGraceOutcome.Cancelled)
        val endedDisconnected = engine.onPauseForCurrentDrive(
            nowEpochMs = 2_060_000L,
            elapsedRealtimeMs = 160_000L,
            batteryPercent = 74
        )
        assertTrue(endedDisconnected is PauseDriveOutcome.EndedDisconnectedSession)
        assertTrue((endedDisconnected as PauseDriveOutcome.EndedDisconnectedSession).triggerHotspotOff)
        assertNull(engine.pausedForDriveMac)
    }

    @Test
    fun passiveManualSoftApOffDebouncesPausesTrackingResumesAndSkipsDisconnectToggle() {
        val engine = VehicleMonitorStateEngine()
        val settings = GuardrailSettings(pauseHotspotOnMidDriveLowBattery = true, globalBatteryFloorPercent = 20)
        val car = VehicleProfile(macAddress = "AA:BB:CC:DD:EE:20", displayName = "Rivian", isEnabled = true, gracePeriodSeconds = 15)

        engine.onBluetoothProfileConnected(
            profile = car,
            settings = settings,
            batteryPercent = 80,
            isCharging = false,
            currentHourOfDay = 14,
            nowEpochMs = 1_000_000L,
            elapsedRealtimeMs = 0L,
            mobileTxBytes = 100L,
            mobileRxBytes = 100L
        )
        // Before SoftAP is ever observed active, off ticks must NOT pause tracking
        engine.applyHotspotToggleOnResult(
            targetMac = car.macAddress,
            result = ToggleResult.Toggled(nowOn = true),
            hotspotInterfaceActive = false,
            elapsedRealtimeMs = 1_000L,
            mobileTxBytes = 100L,
            mobileRxBytes = 100L
        )
        repeat(5) { idx ->
            assertEquals(
                HotspotObservationChange.UNCHANGED,
                engine.onHotspotInterfaceObserved(false, 2_000L + idx * 1_000L, 100L, 100L)
            )
        }
        assertFalse(engine.isHotspotManuallyOffInSession)

        // Observe SoftAP active and accumulate 10s & 900 bytes
        assertEquals(
            HotspotObservationChange.UNCHANGED,
            engine.onHotspotInterfaceObserved(true, 10_000L, 100L, 100L)
        )
        assertEquals(900L, engine.trafficTracker.sample(400L, 700L))

        // 2 off ticks followed by active tick -> blip ignored
        assertEquals(HotspotObservationChange.UNCHANGED, engine.onHotspotInterfaceObserved(false, 11_000L, 400L, 700L))
        assertEquals(HotspotObservationChange.UNCHANGED, engine.onHotspotInterfaceObserved(false, 12_000L, 400L, 700L))
        assertEquals(HotspotObservationChange.UNCHANGED, engine.onHotspotInterfaceObserved(true, 13_000L, 400L, 700L))
        assertFalse(engine.isHotspotManuallyOffInSession)

        // 3 consecutive off ticks -> pauses tracking and freezes active time & bytes
        assertEquals(HotspotObservationChange.UNCHANGED, engine.onHotspotInterfaceObserved(false, 19_000L, 400L, 700L))
        assertEquals(HotspotObservationChange.UNCHANGED, engine.onHotspotInterfaceObserved(false, 20_000L, 400L, 700L))
        assertEquals(
            HotspotObservationChange.PAUSED_MANUALLY_OFF,
            engine.onHotspotInterfaceObserved(false, 21_000L, 400L, 700L)
        )
        assertTrue(engine.isHotspotManuallyOffInSession)
        assertEquals(20L, engine.currentHotspotActiveSeconds(50_000L))

        // Phone-only cellular traffic during pause is ignored
        assertEquals(900L, engine.trafficTracker.sample(5_400L, 9_700L))
        // Low battery update while manually off does NOT trigger mid-drive shutoff
        assertEquals(
            BatteryUpdateOutcome.TelemetryOnly,
            engine.onBatteryUpdate(settings = settings, batteryPercent = 12, isCharging = false)
        )

        // Turning SoftAP back on resumes tracking without counting paused bytes
        assertEquals(
            HotspotObservationChange.RESUMED_MANUALLY_ON,
            engine.onHotspotInterfaceObserved(true, 60_000L, 5_400L, 9_700L)
        )
        assertFalse(engine.isHotspotManuallyOffInSession)
        assertEquals(1_200L, engine.trafficTracker.sample(5_500L, 9_900L))
        assertEquals(25L, engine.currentHotspotActiveSeconds(65_000L))

        // Manual off again (3 ticks) then disconnect -> finishes immediately without grace or QS toggle
        engine.onHotspotInterfaceObserved(false, 66_000L, 5_500L, 9_900L)
        engine.onHotspotInterfaceObserved(false, 67_000L, 5_500L, 9_900L)
        assertEquals(
            HotspotObservationChange.PAUSED_MANUALLY_OFF,
            engine.onHotspotInterfaceObserved(false, 68_000L, 5_500L, 9_900L)
        )
        val disconnect = engine.onBluetoothProfileDisconnected(
            mac = car.macAddress,
            settings = settings,
            nowEpochMs = 1_120_000L,
            elapsedRealtimeMs = 120_000L,
            batteryPercent = 70,
            mobileTxBytes = 20_000L,
            mobileRxBytes = 30_000L
        )
        assertTrue(disconnect is DisconnectOutcome.FinishImmediately)
        disconnect as DisconnectOutcome.FinishImmediately
        assertFalse(disconnect.triggerHotspotOff)
        assertEquals(SessionEndReason.MANUAL_OFF.name, disconnect.ended?.session?.endReason)
        assertEquals(1_200L, disconnect.ended?.session?.mobileBytesDelta)
        assertEquals(28L, disconnect.ended?.session?.hotspotActiveSeconds)
    }
}
