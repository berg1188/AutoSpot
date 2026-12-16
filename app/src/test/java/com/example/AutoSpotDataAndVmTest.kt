package com.example

import android.app.Application
import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AutoSpotDao
import com.example.data.local.AutoSpotDatabase
import com.example.data.local.GuardrailPreferencesStore
import com.example.data.local.GuardrailSettings
import com.example.data.model.DriveSession
import com.example.data.model.SessionEndReason
import com.example.data.model.VehicleCategory
import com.example.data.model.VehicleProfile
import com.example.data.repository.AutoSpotRepository
import com.example.service.AutomationPhase
import com.example.service.LiveAutomationBus
import com.example.service.LiveAutomationState
import com.example.service.ToggleResult
import com.example.system.BatteryTelemetry
import com.example.system.PairedBluetoothDeviceInfo
import com.example.system.PixelDiagnosticsSnapshot
import com.example.ui.AutoSpotPlatformBridge
import com.example.ui.AutoSpotViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoSpotDataAndVmTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var application: Application
    private lateinit var database: AutoSpotDatabase
    private lateinit var dao: AutoSpotDao
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var prefsFile: File
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var preferencesStore: GuardrailPreferencesStore
    private lateinit var repository: AutoSpotRepository

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        resetBus()
        application = ApplicationProvider.getApplicationContext()
        context = application.applicationContext
        database = AutoSpotDatabase.createInMemory(context)
        dao = database.autoSpotDao()
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        prefsFile = tempFolder.newFile("test_prefs.preferences_pb").apply { delete() }
        dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = dataStoreScope,
            produceFile = { prefsFile }
        )
        preferencesStore = GuardrailPreferencesStore(dataStore)
        repository = AutoSpotRepository(dao, preferencesStore)
    }

    @After
    fun tearDown() {
        resetBus()
        database.close()
        dataStoreScope.cancel()
        Dispatchers.resetMain()
    }

    private fun resetBus() {
        LiveAutomationBus.update { LiveAutomationState() }
        LiveAutomationBus.clearTrace()
    }

    @Test
    fun daoAndRepositoryNormalizeMacsAndPreventCaseDuplicates() = runBlocking {
        withTimeout(5_000L) {
            // Simulate legacy lowercase/untrimmed row inserted directly into DAO
            dao.upsertVehicle(
                VehicleProfile(
                    macAddress = "aa:bb:cc:dd:ee:ff",
                    displayName = "Legacy Model 3",
                    totalSessions = 4
                )
            )

            // Case-insensitive & whitespace-insensitive lookup succeeds
            val found = repository.getVehicleByMac("  AA:BB:CC:DD:EE:FF ")
            assertNotNull(found)
            assertEquals("Legacy Model 3", found?.displayName)

            // Upserting normalized/dash-formatted MAC replaces case-variant instead of duplicating
            repository.upsertVehicle(
                VehicleProfile(
                    macAddress = "  aa-bb-cc-dd-ee-ff ",
                    displayName = "  Model 3 Highland\n ",
                    gracePeriodSeconds = 300,
                    customBatteryFloorPercent = 5,
                    quietStartHour = -2,
                    quietEndHour = 27
                )
            )

            val all = repository.getAllVehiclesOnce()
            assertEquals(1, all.size)
            val saved = all.single()
            assertEquals("AA:BB:CC:DD:EE:FF", saved.macAddress)
            assertEquals("Model 3 Highland", saved.displayName)
            assertEquals(120, saved.gracePeriodSeconds)
            assertEquals(10, saved.customBatteryFloorPercent)
            assertEquals(0, saved.quietStartHour)
            assertEquals(23, saved.quietEndHour)

            // Case-insensitive delete removes the row
            repository.deleteVehicle("aa:bb:cc:dd:ee:ff")
            assertTrue(repository.getAllVehiclesOnce().isEmpty())
        }
    }

    @Test
    fun daoSortsCaseInsensitivelyAndRecordsSessionsAtomically() = runBlocking {
        withTimeout(5_000L) {
            repository.upsertVehicle(
                VehicleProfile(macAddress = "11:11:11:11:11:11", displayName = "tesla", isEnabled = false)
            )
            repository.upsertVehicle(
                VehicleProfile(macAddress = "22:22:22:22:22:22", displayName = "BMW", isEnabled = true)
            )
            repository.upsertVehicle(
                VehicleProfile(macAddress = "33:33:33:33:33:33", displayName = "audi", isEnabled = true)
            )

            val sorted = repository.vehiclesFlow.first()
            assertEquals(listOf("audi", "BMW", "tesla"), sorted.map { it.displayName })

            val insertedId = repository.recordSession(
                DriveSession(
                    vehicleMac = " 33:33:33:33:33:33 ",
                    vehicleName = "  ",
                    startedAt = 2_000L,
                    endedAt = 1_000L, // out-of-order timestamp gets clamped >= startedAt
                    durationSeconds = -10L,
                    mobileBytesDelta = -500L,
                    startBatteryPercent = -1,
                    endBatteryPercent = 82,
                    wasCharging = false,
                    hotspotAutoToggled = true,
                    endReason = SessionEndReason.AUTO_OFF_GRACE.name
                )
            )
            assertTrue(insertedId > 0L)

            val audi = repository.getVehicleByMac("33:33:33:33:33:33")
            assertNotNull(audi)
            assertEquals(1, audi?.totalSessions)
            assertEquals(2_000L, audi?.lastConnectedAt)

            val session = repository.sessionsFlow.first().single()
            assertEquals("33:33:33:33:33:33", session.vehicleMac)
            assertEquals("Vehicle", session.vehicleName)
            assertEquals(2_000L, session.endedAt)
            assertEquals(0L, session.durationSeconds)
            assertEquals(0L, session.mobileBytesDelta)
            assertFalse(session.hasValidBatteryTelemetry)
            assertEquals(0, session.batteryDeltaPercent)
        }
    }

    @Test
    fun deletingVehiclePreservesHistoryAndLateSessionRecordingDoesNotCrash() = runBlocking {
        withTimeout(5_000L) {
            val mac = "AA:11:22:33:44:55"
            repository.upsertVehicle(VehicleProfile(macAddress = mac, displayName = "Rivian R1S"))
            repository.recordSession(
                DriveSession(
                    vehicleMac = mac,
                    vehicleName = "Rivian R1S",
                    startedAt = 1_000L,
                    endedAt = 2_000L,
                    durationSeconds = 60L,
                    mobileBytesDelta = 2_048L,
                    startBatteryPercent = 80,
                    endBatteryPercent = 75,
                    wasCharging = false,
                    hotspotAutoToggled = true
                )
            )
            repository.recordSession(
                DriveSession(
                    vehicleMac = mac,
                    vehicleName = "Rivian R1S",
                    startedAt = 3_000L,
                    endedAt = 4_000L,
                    durationSeconds = 120L,
                    mobileBytesDelta = 4_096L,
                    startBatteryPercent = 60,
                    endBatteryPercent = 65,
                    wasCharging = true,
                    hotspotAutoToggled = true
                )
            )

            repository.deleteVehicle(mac)
            assertNull(repository.getVehicleByMac(mac))

            val sessions = repository.sessionsFlow.first()
            assertEquals(2, sessions.size)
            val filtered = repository.observeSessionsForVehicle("aa:11:22:33:44:55").first()
            assertEquals(2, filtered.size)

            val summary = repository.historySummaryFlow.first()
            assertEquals(2, summary.totalDrives)
            assertEquals(180L, summary.totalDurationSeconds)
            assertEquals(6_144L, summary.totalMobileBytes)
            assertEquals(0, summary.averageBatteryDeltaPercent)

            // Late session flush after vehicle deletion must succeed safely
            val lateId = repository.recordSession(
                DriveSession(
                    vehicleMac = mac,
                    vehicleName = "Rivian R1S",
                    startedAt = 5_000L,
                    endedAt = 6_000L,
                    durationSeconds = 30L,
                    mobileBytesDelta = 512L,
                    startBatteryPercent = 50,
                    endBatteryPercent = 49,
                    wasCharging = false,
                    hotspotAutoToggled = false
                )
            )
            assertTrue(lateId > 0L)
            assertEquals(3, repository.getSessionsOnce().size)

            repository.deleteSession(lateId)
            assertEquals(2, repository.getSessionsOnce().size)

            repository.clearAllSessions()
            val emptySummary = repository.historySummaryFlow.first()
            assertEquals(0, emptySummary.totalDrives)
            assertEquals(0L, emptySummary.totalDurationSeconds)
            assertEquals(0, emptySummary.averageBatteryDeltaPercent)
        }
    }

    @Test
    fun preferencesStoreClampsBatteryFloorOnReadAndWrite() = runBlocking {
        withTimeout(5_000L) {
            assertEquals(GuardrailSettings(), preferencesStore.getSettingsOnce())

            val floorKey = intPreferencesKey("global_battery_floor")
            dataStore.edit { it[floorKey] = 95 }
            assertEquals(50, preferencesStore.getSettingsOnce().globalBatteryFloorPercent)

            dataStore.edit { it[floorKey] = -10 }
            assertEquals(10, preferencesStore.getSettingsOnce().globalBatteryFloorPercent)

            preferencesStore.setGlobalBatteryFloor(2)
            assertEquals(10, preferencesStore.getSettingsOnce().globalBatteryFloorPercent)

            preferencesStore.setGlobalBatteryFloor(80)
            assertEquals(50, preferencesStore.getSettingsOnce().globalBatteryFloorPercent)

            preferencesStore.setGlobalBatteryFloor(35)
            preferencesStore.setMonitoringEnabled(false)
            preferencesStore.setCarWifiSavedConfirmed(true)
            val updated = preferencesStore.getSettingsOnce()
            assertEquals(35, updated.globalBatteryFloorPercent)
            assertFalse(updated.monitoringEnabled)
            assertTrue(updated.carWifiSavedConfirmed)
        }
    }

    @Test
    fun preferencesStoreHandlesIoCorruptionAndGarbageFileGracefully() = runBlocking {
        withTimeout(5_000L) {
            val ioFailingStore = GuardrailPreferencesStore(
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> = flow { throw IOException("Read I/O failure") }
                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                        throw IOException("Write I/O failure")
                    }
                }
            )
            assertEquals(GuardrailSettings(), ioFailingStore.settingsFlow.first())
            assertEquals(GuardrailSettings(), ioFailingStore.getSettingsOnce())
            // Writes should not throw
            ioFailingStore.setMonitoringEnabled(false)
            ioFailingStore.setGlobalBatteryFloor(30)

            val corruptFlowStore = GuardrailPreferencesStore(
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> = flow { throw CorruptionException("Corrupt protobuf") }
                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                        throw CorruptionException("Corrupt protobuf")
                    }
                }
            )
            assertEquals(GuardrailSettings(), corruptFlowStore.settingsFlow.first())
            assertEquals(GuardrailSettings(), corruptFlowStore.getSettingsOnce())
            corruptFlowStore.setOverrideWhenCharging(false)

            // Real corrupt bytes on disk recovered by ReplaceFileCorruptionHandler
            val corruptFile = tempFolder.newFile("corrupt.preferences_pb")
            corruptFile.writeBytes(byteArrayOf(0x01, 0x02, 0x7F, 0x80.toByte(), 0x55))
            val corruptScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val diskStore = PreferenceDataStoreFactory.create(
                    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                    scope = corruptScope,
                    produceFile = { corruptFile }
                )
                val recovered = GuardrailPreferencesStore(diskStore)
                assertEquals(GuardrailSettings(), recovered.getSettingsOnce())
                recovered.setGlobalBatteryFloor(30)
                assertEquals(30, recovered.getSettingsOnce().globalBatteryFloorPercent)
            } finally {
                corruptScope.cancel()
            }
        }
    }

    @Test
    fun viewModelHandlesValidationDeduplicationOneShotSnackbarsAndProbes() = runBlocking {
        withTimeout(5_000L) {
            val bridge = FakePlatformBridge()
            val vm = AutoSpotViewModel(application, repository, bridge)
            val collectorJob = launch(Dispatchers.Unconfined) { vm.uiState.collect {} }
            try {
                // Invalid custom vehicle inputs emit one-shot snackbars without saving
                vm.addCustomVehicle("   ", "AA:BB:CC:DD:EE:FF", VehicleCategory.EV)
                assertEquals("Enter a vehicle name", vm.snackbarMessages.first())

                vm.addCustomVehicle("My EV", "not-a-mac", VehicleCategory.EV)
                assertTrue(vm.snackbarMessages.first().contains("valid Bluetooth MAC"))
                assertTrue(repository.getAllVehiclesOnce().isEmpty())

                // Add valid vehicle with lowercase/dash MAC
                vm.addCustomVehicle("  Model Y  ", "aa-bb-cc-dd-ee-ff", VehicleCategory.SUV)
                assertEquals("Saved vehicle profile: Model Y", vm.snackbarMessages.first())

                // Queued message without an active collector is delivered once and not replayed
                vm.showMessage("Queued across rotation")
                assertEquals("Queued across rotation", vm.snackbarMessages.first())

                // Customize rules & record a drive, then re-add same MAC -> preserves rules & session count
                val existing = repository.getVehicleByMac("AA:BB:CC:DD:EE:FF")!!
                vm.updateVehicle(existing.copy(gracePeriodSeconds = 45, customBatteryFloorPercent = 30))
                assertEquals("Updated rules for Model Y", vm.snackbarMessages.first())

                val sessionId = repository.recordSession(
                    DriveSession(
                        vehicleMac = "AA:BB:CC:DD:EE:FF",
                        vehicleName = "Model Y",
                        startedAt = 10_000L,
                        endedAt = 20_000L,
                        durationSeconds = 300L,
                        mobileBytesDelta = 10_000L,
                        startBatteryPercent = 80,
                        endBatteryPercent = 78,
                        wasCharging = false,
                        hotspotAutoToggled = true
                    )
                )

                vm.addCustomVehicle("Model Y Renamed", "AA:BB:CC:DD:EE:FF", VehicleCategory.EV)
                assertEquals("Updated existing vehicle: Model Y Renamed", vm.snackbarMessages.first())
                val preserved = repository.getVehicleByMac("AA:BB:CC:DD:EE:FF")!!
                assertEquals(45, preserved.gracePeriodSeconds)
                assertEquals(30, preserved.customBatteryFloorPercent)
                assertEquals(1, preserved.totalSessions)
                assertEquals(VehicleCategory.EV, preserved.categoryEnum)

                // Re-enabling a disabled vehicle via paired device list preserves custom name & rules
                vm.toggleVehicleEnabled(preserved, false)
                vm.addVehicleFromPairedDevice(
                    PairedBluetoothDeviceInfo(
                        name = "Paired Name Ignored",
                        macAddress = "aa:bb:cc:dd:ee:ff",
                        isLikelyVehicleAudio = true,
                        suggestedCategory = VehicleCategory.TRUCK
                    )
                )
                assertEquals("Model Y Renamed is already configured", vm.snackbarMessages.first())
                assertTrue(repository.getVehicleByMac("AA:BB:CC:DD:EE:FF")!!.isEnabled)

                // Missing BT permission blocks enabling monitoring
                bridge.startCount = 0
                bridge.btPermissionGranted = false
                bridge.diagnostics = bridge.diagnostics.copy(bluetoothPermissionGranted = false)
                vm.setMonitoringEnabled(true)
                assertTrue(vm.snackbarMessages.first().contains("Grant Nearby Bluetooth permission"))
                assertEquals(0, bridge.startCount)

                // Grant BT permission -> SecurityException reverts preference; normal start succeeds
                bridge.btPermissionGranted = true
                bridge.diagnostics = bridge.diagnostics.copy(bluetoothPermissionGranted = true)
                bridge.startFailure = SecurityException("revoked")
                vm.setMonitoringEnabled(true)
                assertTrue(vm.snackbarMessages.first().contains("Bluetooth permission required"))
                assertFalse(preferencesStore.getSettingsOnce().monitoringEnabled)

                bridge.startFailure = null
                vm.setMonitoringEnabled(true)
                assertEquals("Auto-start enabled", vm.snackbarMessages.first())
                assertEquals(1, bridge.startCount)

                // Cancel grace delegates cleanly
                vm.cancelActiveGraceCountdown()
                assertEquals("Auto-off countdown cancelled", vm.snackbarMessages.first())
                assertEquals(1, bridge.cancelGraceCount)

                // Manual self-test outcomes & stale tile clearing on refreshSystemState
                bridge.nextToggleResult = ToggleResult.Toggled(nowOn = true)
                LiveAutomationBus.update { it.copy(isHotspotActive = true, hotspotObservedByTile = true) }
                vm.runHotspotToggleTest(true)
                assertEquals("Success: Hotspot switched ON via Quick Settings", vm.snackbarMessages.first())
                val afterToggle = vm.uiState.first { !it.isSelfTestRunning }
                assertTrue(afterToggle.live.isHotspotActive)

                bridge.nextToggleResult = ToggleResult.AlreadyInDesiredState(isOn = true)
                vm.runHotspotToggleTest(true)
                assertEquals("Verified: Hotspot is already ON (no tap needed)", vm.snackbarMessages.first())

                bridge.nextToggleResult = ToggleResult.WaitingForUnlock("Unlock Pixel first")
                vm.runHotspotToggleTest(true)
                assertEquals("Unlock Pixel first", vm.snackbarMessages.first())

                bridge.nextToggleResult = ToggleResult.FallbackRequired("Tile missing")
                vm.runHotspotToggleTest(true)
                assertEquals("Tile missing", vm.snackbarMessages.first())

                // When hotspot is turned off outside app and no active session, refresh clears stale tile state
                bridge.diagnostics = bridge.diagnostics.copy(hotspotInterfaceActive = false)
                LiveAutomationBus.update { it.copy(isHotspotActive = true, hotspotObservedByTile = true) }
                vm.refreshSystemState()
                val refreshed = vm.uiState.first { !it.live.isHotspotActive }
                assertFalse(refreshed.live.isHotspotActive)
                assertNull(refreshed.live.hotspotObservedByTile)

                // Self-test throwing exception recovers cleanly without leaving spinner stuck
                bridge.toggleException = IllegalStateException("SystemUI disconnected")
                vm.runHotspotToggleTest(true)
                assertTrue(vm.snackbarMessages.first().contains("SystemUI disconnected"))
                assertFalse(vm.uiState.first { !it.isSelfTestRunning }.isSelfTestRunning)

                // Setup checklist readiness tracking
                vm.setCarWifiSavedConfirmed(true)
                vm.setQsTilePositionedConfirmed(true)
                val readyState = vm.uiState.first { it.isFullyReady }
                assertEquals(5, readyState.setupCompletedSteps)

                // Remove vehicle clears GUARDRAIL_BLOCKED bus state while preserving history summary
                LiveAutomationBus.update {
                    it.copy(
                        phase = AutomationPhase.GUARDRAIL_BLOCKED,
                        connectedVehicleMac = "aa:bb:cc:dd:ee:ff",
                        connectedVehicleName = "Model Y Renamed",
                        guardrailStatusNote = "Low battery"
                    )
                }
                vm.removeVehicle("aa:bb:cc:dd:ee:ff", "Model Y Renamed")
                assertEquals("Removed Model Y Renamed", vm.snackbarMessages.first())
                assertNull(LiveAutomationBus.state.value.connectedVehicleMac)
                val stateAfterDelete = vm.uiState.first {
                    it.vehicles.isEmpty() && it.live.connectedVehicleMac == null
                }
                assertNull(stateAfterDelete.live.connectedVehicleMac)
                assertNull(stateAfterDelete.live.guardrailStatusNote)
                assertEquals(1, stateAfterDelete.historySummary.totalDrives)
                assertEquals(300L, stateAfterDelete.historySummary.totalDurationSeconds)

                vm.deleteSession(sessionId)
                assertEquals("Drive session deleted", vm.snackbarMessages.first())
                assertEquals(0, vm.uiState.first { it.sessions.isEmpty() }.historySummary.totalDrives)

                vm.clearAllSessions()
                assertEquals("Cleared all drive history", vm.snackbarMessages.first())
            } finally {
                collectorJob.cancel()
                vm.viewModelScope.cancel()
            }
        }
    }

    private class FakePlatformBridge : AutoSpotPlatformBridge {
        var btPermissionGranted: Boolean = true
        var startCount: Int = 0
        var stopCount: Int = 0
        var cancelGraceCount: Int = 0
        var startFailure: Exception? = null
        var nextToggleResult: ToggleResult = ToggleResult.AlreadyInDesiredState(isOn = false)
        var toggleException: Exception? = null

        var diagnostics = PixelDiagnosticsSnapshot(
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
            androidVersionLabel = "Android 16 (API 36)",
            deviceModelLabel = "Google Pixel"
        )

        var battery = BatteryTelemetry(percent = 80, isCharging = false, sourceLabel = "On Battery")
        var pairedDevices: List<PairedBluetoothDeviceInfo> = emptyList()

        override fun captureDiagnostics(context: Context): PixelDiagnosticsSnapshot = diagnostics
        override fun readBatteryTelemetry(context: Context): BatteryTelemetry = battery
        override fun getPairedBluetoothDevices(context: Context): List<PairedBluetoothDeviceInfo> = pairedDevices
        override fun hasBluetoothConnectPermission(context: Context): Boolean = btPermissionGranted

        override fun startMonitorService(context: Context) {
            startFailure?.let { throw it }
            startCount++
        }

        override fun stopMonitorService(context: Context) {
            stopCount++
        }

        override fun cancelGraceCountdown(context: Context) {
            cancelGraceCount++
        }

        override suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult {
            toggleException?.let { throw it }
            return nextToggleResult
        }
    }
}
