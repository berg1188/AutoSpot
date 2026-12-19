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
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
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
import com.example.data.repository.DriveHistoryAnalytics
import com.example.data.repository.HistoryTimeRange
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
import java.util.Calendar
import java.util.TimeZone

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
    fun roomMigration1To2PreservesExistingVehiclesAndSessionsWithCleanDefaults() = runBlocking {
        withTimeout(5_000L) {
            val dbFile = tempFolder.newFile("autospot_migration_v1.db").apply { delete() }
            val helper = FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbFile.absolutePath)
                    .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `vehicle_profiles` (
                                    `macAddress` TEXT NOT NULL,
                                    `displayName` TEXT NOT NULL,
                                    `vehicleCategory` TEXT NOT NULL,
                                    `isEnabled` INTEGER NOT NULL,
                                    `gracePeriodSeconds` INTEGER NOT NULL,
                                    `requireCharging` INTEGER NOT NULL,
                                    `customBatteryFloorPercent` INTEGER,
                                    `quietHoursEnabled` INTEGER NOT NULL,
                                    `quietStartHour` INTEGER NOT NULL,
                                    `quietEndHour` INTEGER NOT NULL,
                                    `lastConnectedAt` INTEGER,
                                    `totalSessions` INTEGER NOT NULL,
                                    PRIMARY KEY(`macAddress`)
                                )
                                """.trimIndent()
                            )
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `drive_sessions` (
                                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                    `vehicleMac` TEXT NOT NULL,
                                    `vehicleName` TEXT NOT NULL,
                                    `startedAt` INTEGER NOT NULL,
                                    `endedAt` INTEGER NOT NULL,
                                    `durationSeconds` INTEGER NOT NULL,
                                    `mobileBytesDelta` INTEGER NOT NULL,
                                    `startBatteryPercent` INTEGER NOT NULL,
                                    `endBatteryPercent` INTEGER NOT NULL,
                                    `wasCharging` INTEGER NOT NULL,
                                    `hotspotAutoToggled` INTEGER NOT NULL,
                                    `endReason` TEXT NOT NULL
                                )
                                """.trimIndent()
                            )
                            db.execSQL(
                                """
                                INSERT INTO `vehicle_profiles` VALUES (
                                    'AA:BB:CC:DD:EE:FF', 'Model Y', 'EV', 1, 10, 0, NULL, 0, 23, 6, 1700000000000, 3
                                )
                                """.trimIndent()
                            )
                            db.execSQL(
                                """
                                INSERT INTO `drive_sessions` VALUES (
                                    1, 'AA:BB:CC:DD:EE:FF', 'Model Y', 1700000000000, 1700000600000, 600, 5242880, 82, 85, 1, 1, 'AUTO_OFF_GRACE'
                                )
                                """.trimIndent()
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    })
                    .build()
            )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb = Room.databaseBuilder(
                context,
                AutoSpotDatabase::class.java,
                dbFile.absolutePath
            ).allowMainThreadQueries()
                .addMigrations(AutoSpotDatabase.MIGRATION_1_2)
                .build()

            try {
                val migratedDao = migratedDb.autoSpotDao()
                val vehicles = migratedDao.getAllVehiclesOnce()
                assertEquals(1, vehicles.size)
                assertEquals("Model Y", vehicles.single().displayName)
                assertEquals(3, vehicles.single().totalSessions)

                val sessions = migratedDao.getSessionsOnce()
                assertEquals(1, sessions.size)
                val v1Row = sessions.single()
                assertEquals(5_242_880L, v1Row.mobileBytesDelta)
                assertEquals(0L, v1Row.mobileRxBytesDelta)
                assertEquals(0L, v1Row.mobileTxBytesDelta)
                assertEquals(0L, v1Row.hotspotActiveSeconds)
                assertEquals("", v1Row.chargingSource)
                assertEquals(600L, v1Row.effectiveHotspotSeconds)

                // Verify new v2 writes succeed on the migrated DB
                val v2Repo = AutoSpotRepository(migratedDao, preferencesStore)
                v2Repo.recordSession(
                    DriveSession(
                        vehicleMac = "AA:BB:CC:DD:EE:FF",
                        vehicleName = "Model Y",
                        startedAt = 1_700_010_000_000L,
                        endedAt = 1_700_010_300_000L,
                        durationSeconds = 300L,
                        mobileBytesDelta = 0L,
                        startBatteryPercent = 85,
                        endBatteryPercent = 88,
                        wasCharging = true,
                        hotspotAutoToggled = true,
                        mobileRxBytesDelta = 8_000_000L,
                        mobileTxBytesDelta = 2_000_000L,
                        hotspotActiveSeconds = 290L,
                        chargingSource = "Wireless Pad"
                    )
                )
                val afterWrite = migratedDao.getSessionsOnce()
                assertEquals(2, afterWrite.size)
                val v2Row = afterWrite.first()
                assertEquals(10_000_000L, v2Row.mobileBytesDelta)
                assertEquals(8_000_000L, v2Row.mobileRxBytesDelta)
                assertEquals(2_000_000L, v2Row.mobileTxBytesDelta)
                assertEquals(290L, v2Row.hotspotActiveSeconds)
                assertEquals("Wireless Pad", v2Row.chargingSource)
            } finally {
                migratedDb.close()
            }
        }
    }

    @Test
    fun driveHistoryAnalyticsFiltersGroupsDailyBucketsAndBuildsChartBars() {
        val utc = TimeZone.getTimeZone("UTC")
        // Anchor "now" at 2026-12-16T15:00:00Z
        val dec16Noon = 1_797_433_200_000L
        val dec16Morning = dec16Noon - 3_600_000L
        val dec15Afternoon = dec16Noon - 24L * 3_600_000L
        val dec10Morning = dec16Noon - 6L * 24L * 3_600_000L
        val dec01Morning = dec16Noon - 15L * 24L * 3_600_000L

        val sessions = listOf(
            DriveSession(
                id = 1L,
                vehicleMac = "AA:11",
                vehicleName = "Model Y",
                startedAt = dec16Morning,
                endedAt = dec16Morning + 600_000L,
                durationSeconds = 600L,
                mobileBytesDelta = 5_000_000L,
                startBatteryPercent = 80,
                endBatteryPercent = 78,
                wasCharging = false,
                hotspotAutoToggled = true,
                mobileRxBytesDelta = 4_000_000L,
                mobileTxBytesDelta = 1_000_000L,
                hotspotActiveSeconds = 590L,
                chargingSource = "On Battery"
            ),
            DriveSession(
                id = 2L,
                vehicleMac = "AA:11",
                vehicleName = "Model Y",
                startedAt = dec16Noon,
                endedAt = dec16Noon + 900_000L,
                durationSeconds = 900L,
                mobileBytesDelta = 15_000_000L,
                startBatteryPercent = 78,
                endBatteryPercent = 84,
                wasCharging = true,
                hotspotAutoToggled = true,
                mobileRxBytesDelta = 12_000_000L,
                mobileTxBytesDelta = 3_000_000L,
                hotspotActiveSeconds = 880L,
                chargingSource = "Wireless Pad"
            ),
            DriveSession(
                id = 3L,
                vehicleMac = "AA:11",
                vehicleName = "Model Y",
                startedAt = dec15Afternoon,
                endedAt = dec15Afternoon + 300_000L,
                durationSeconds = 300L,
                mobileBytesDelta = 2_000_000L,
                startBatteryPercent = 90,
                endBatteryPercent = 89,
                wasCharging = false,
                hotspotAutoToggled = true,
                hotspotActiveSeconds = 295L
            ),
            DriveSession(
                id = 4L,
                vehicleMac = "AA:11",
                vehicleName = "Model Y",
                startedAt = dec10Morning,
                endedAt = dec10Morning + 300_000L,
                durationSeconds = 300L,
                mobileBytesDelta = 4_000_000L,
                startBatteryPercent = -1,
                endBatteryPercent = -1,
                wasCharging = false,
                hotspotAutoToggled = true
            ),
            DriveSession(
                id = 5L,
                vehicleMac = "AA:11",
                vehicleName = "Model Y",
                startedAt = dec01Morning,
                endedAt = dec01Morning + 300_000L,
                durationSeconds = 300L,
                mobileBytesDelta = 8_000_000L,
                startBatteryPercent = 60,
                endBatteryPercent = 65,
                wasCharging = true,
                hotspotAutoToggled = true
            )
        )

        val last7 = DriveHistoryAnalytics.filterByRange(sessions, HistoryTimeRange.LAST_7_DAYS, dec16Noon, utc)
        assertEquals(listOf(1L, 2L, 3L, 4L), last7.map { it.id })

        val last30 = DriveHistoryAnalytics.filterByRange(sessions, HistoryTimeRange.LAST_30_DAYS, dec16Noon, utc)
        assertEquals(5, last30.size)

        val buckets = DriveHistoryAnalytics.groupByDay(last7, dec16Noon, utc)
        assertEquals(3, buckets.size)
        assertEquals("Today", buckets[0].fullDateLabel)
        assertEquals(20_000_000L, buckets[0].totalBytes)
        assertEquals(16_000_000L, buckets[0].rxBytes)
        assertEquals(4_000_000L, buckets[0].txBytes)
        assertEquals(1_470L, buckets[0].hotspotActiveSeconds)
        assertEquals(2, buckets[0].driveCount)
        assertEquals(4, buckets[0].netBatteryDeltaPercent) // -2 + +6 = +4

        assertEquals("Yesterday", buckets[1].fullDateLabel)
        assertEquals(2_000_000L, buckets[1].totalBytes)
        assertNull(buckets[2].netBatteryDeltaPercent)

        val bars7 = DriveHistoryAnalytics.buildChartBars(last7, HistoryTimeRange.LAST_7_DAYS, dec16Noon, utc)
        assertEquals(7, bars7.size)
        assertTrue(bars7.last().isToday)
        assertEquals("Today", bars7.last().axisLabel)
        assertEquals(20_000_000L, bars7.last().totalBytes)

        val bars30 = DriveHistoryAnalytics.buildChartBars(last30, HistoryTimeRange.LAST_30_DAYS, dec16Noon, utc)
        assertEquals(30, bars30.size)

        val today = DriveHistoryAnalytics.computeTodayStats(sessions, dec16Noon, utc)
        assertNotNull(today)
        assertEquals(20_000_000L, today!!.totalBytes)
    }

    @Test
    fun daoAndRepositoryNormalizeMacsAndPreventCaseDuplicates() = runBlocking {
        withTimeout(5_000L) {
            dao.upsertVehicle(
                VehicleProfile(
                    macAddress = "aa:bb:cc:dd:ee:ff",
                    displayName = "Legacy Model 3",
                    totalSessions = 4
                )
            )

            val found = repository.getVehicleByMac("  AA:BB:CC:DD:EE:FF ")
            assertNotNull(found)
            assertEquals("Legacy Model 3", found?.displayName)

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
                    endedAt = 1_000L,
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
            preferencesStore.setQsSelfTestVerified(true)
            val updated = preferencesStore.getSettingsOnce()
            assertEquals(35, updated.globalBatteryFloorPercent)
            assertFalse(updated.monitoringEnabled)
            assertTrue(updated.qsSelfTestVerified)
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
    fun viewModelHandlesValidationDeduplicationOneShotSnackbarsOverridesAndProbes() = runBlocking {
        withTimeout(5_000L) {
            val bridge = FakePlatformBridge()
            val vm = AutoSpotViewModel(application, repository, bridge, testDispatcher)
            val collectorJob = launch(Dispatchers.Unconfined) { vm.uiState.collect {} }
            try {
                vm.addCustomVehicle("   ", "AA:BB:CC:DD:EE:FF", VehicleCategory.EV)
                assertEquals("Enter a car name", vm.snackbarMessages.first())

                vm.addCustomVehicle("My EV", "not-a-mac", VehicleCategory.EV)
                assertTrue(vm.snackbarMessages.first().contains("valid Bluetooth address"))
                assertTrue(repository.getAllVehiclesOnce().isEmpty())

                vm.addCustomVehicle("  Model Y  ", "aa-bb-cc-dd-ee-ff", VehicleCategory.SUV)
                assertEquals("Saved Model Y", vm.snackbarMessages.first())

                vm.showMessage("Queued across rotation")
                assertEquals("Queued across rotation", vm.snackbarMessages.first())

                val existing = repository.getVehicleByMac("AA:BB:CC:DD:EE:FF")!!
                vm.updateVehicle(existing.copy(gracePeriodSeconds = 45, customBatteryFloorPercent = 30))
                assertEquals("Saved settings for Model Y", vm.snackbarMessages.first())

                val nowMs = System.currentTimeMillis()
                val sessionId = repository.recordSession(
                    DriveSession(
                        vehicleMac = "AA:BB:CC:DD:EE:FF",
                        vehicleName = "Model Y",
                        startedAt = nowMs - 300_000L,
                        endedAt = nowMs,
                        durationSeconds = 300L,
                        mobileBytesDelta = 10_000L,
                        startBatteryPercent = 80,
                        endBatteryPercent = 78,
                        wasCharging = false,
                        hotspotAutoToggled = true
                    )
                )

                vm.addCustomVehicle("Model Y Renamed", "AA:BB:CC:DD:EE:FF", VehicleCategory.EV)
                assertEquals("Updated Model Y Renamed", vm.snackbarMessages.first())
                val preserved = repository.getVehicleByMac("AA:BB:CC:DD:EE:FF")!!
                assertEquals(45, preserved.gracePeriodSeconds)
                assertEquals(30, preserved.customBatteryFloorPercent)
                assertEquals(1, preserved.totalSessions)
                assertEquals(VehicleCategory.EV, preserved.categoryEnum)
                assertTrue(vm.uiState.first { it.hasTeslaVehicle }.hasTeslaVehicle)
                assertNotNull(vm.uiState.first { it.todayStats != null }.todayStats)

                vm.toggleVehicleEnabled(preserved, false)
                assertFalse(vm.uiState.first { it.vehicles.singleOrNull()?.isEnabled == false }.vehicles.single().isEnabled)
                vm.addVehicleFromPairedDevice(
                    PairedBluetoothDeviceInfo(
                        name = "Paired Name Ignored",
                        macAddress = "aa:bb:cc:dd:ee:ff",
                        isLikelyVehicleAudio = true,
                        suggestedCategory = VehicleCategory.TRUCK
                    )
                )
                assertEquals("Model Y Renamed is already saved", vm.snackbarMessages.first())
                assertTrue(repository.getVehicleByMac("AA:BB:CC:DD:EE:FF")!!.isEnabled)

                bridge.startCount = 0
                bridge.btPermissionGranted = false
                bridge.diagnostics = bridge.diagnostics.copy(bluetoothPermissionGranted = false)
                vm.setMonitoringEnabled(true)
                assertTrue(vm.snackbarMessages.first().contains("Allow Bluetooth permission"))
                assertEquals(0, bridge.startCount)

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

                vm.cancelActiveGraceCountdown()
                assertEquals("Keeping hotspot on", vm.snackbarMessages.first())
                assertEquals(1, bridge.cancelGraceCount)

                vm.overrideGuardrailNow()
                assertEquals("Turning hotspot on for this drive", vm.snackbarMessages.first())
                assertEquals(1, bridge.overrideCount)

                vm.pauseHotspotForThisDrive()
                assertEquals("Hotspot paused for this drive", vm.snackbarMessages.first())
                assertEquals(1, bridge.pauseDriveCount)

                vm.resumePausedDrive()
                assertEquals("Resuming hotspot for this drive", vm.snackbarMessages.first())
                assertEquals(1, bridge.resumeDriveCount)

                bridge.nextToggleResult = ToggleResult.Toggled(nowOn = true)
                LiveAutomationBus.update { it.copy(isHotspotActive = true, hotspotObservedByTile = true) }
                vm.runHotspotToggleTest(true)
                assertEquals("Success: Hotspot switched ON via Quick Settings", vm.snackbarMessages.first())
                assertTrue(preferencesStore.getSettingsOnce().qsSelfTestVerified)
                val afterToggle = vm.uiState.first { !it.isSelfTestRunning }
                assertTrue(afterToggle.live.isHotspotActive)

                bridge.nextToggleResult = ToggleResult.AlreadyInDesiredState(isOn = true)
                vm.runHotspotToggleTest(true)
                assertEquals("Verified: Hotspot is already ON", vm.snackbarMessages.first())

                bridge.nextToggleResult = ToggleResult.WaitingForUnlock("Unlock phone first")
                vm.runHotspotToggleTest(true)
                assertEquals("Unlock phone first", vm.snackbarMessages.first())

                bridge.nextToggleResult = ToggleResult.FallbackRequired("Tile missing")
                vm.runHotspotToggleTest(true)
                assertEquals("Tile missing", vm.snackbarMessages.first())

                bridge.diagnostics = bridge.diagnostics.copy(hotspotInterfaceActive = false)
                LiveAutomationBus.update { it.copy(isHotspotActive = true, hotspotObservedByTile = true) }
                vm.refreshSystemState()
                val refreshed = vm.uiState.first { !it.live.isHotspotActive }
                assertFalse(refreshed.live.isHotspotActive)
                assertNull(refreshed.live.hotspotObservedByTile)

                bridge.toggleException = IllegalStateException("SystemUI disconnected")
                vm.runHotspotToggleTest(true)
                assertTrue(vm.snackbarMessages.first().contains("SystemUI disconnected"))
                assertFalse(vm.uiState.first { !it.isSelfTestRunning }.isSelfTestRunning)

                // 4-step automatic setup readiness (no manual checkboxes needed)
                val readyState = vm.uiState.first { it.isFullyReady }
                assertEquals(4, readyState.setupCompletedSteps)
                assertEquals(4, readyState.setupTotalSteps)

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
                assertEquals("Drive deleted", vm.snackbarMessages.first())
                assertEquals(0, vm.uiState.first { it.sessions.isEmpty() }.historySummary.totalDrives)

                vm.clearAllSessions()
                assertEquals("Cleared all drive history", vm.snackbarMessages.first())
            } finally {
                collectorJob.cancel()
                vm.viewModelScope.cancel()
            }
        }
    }

    @Test
    fun billingCycleSummaryHandlesCalendarMonthMidMonthRolloverAndFebClamping() {
        val utc = TimeZone.getTimeZone("UTC")
        fun utcMs(year: Int, monthZeroBased: Int, day: Int, hour: Int = 12): Long {
            return Calendar.getInstance(utc).apply {
                clear()
                this.timeZone = utc
                set(year, monthZeroBased, day, hour, 0, 0)
            }.timeInMillis
        }

        // 1) Day-1 calendar month + previous month rollup
        val decSessions = listOf(
            sampleSession(id = 1L, startedAt = utcMs(2026, Calendar.DECEMBER, 1, 8), bytes = 1_000L, hotspotSec = 60L),
            sampleSession(id = 2L, startedAt = utcMs(2026, Calendar.DECEMBER, 19, 10), bytes = 2_500L, hotspotSec = 120L),
            sampleSession(id = 3L, startedAt = utcMs(2026, Calendar.NOVEMBER, 15, 9), bytes = 4_000L, hotspotSec = 180L),
            sampleSession(id = 4L, startedAt = utcMs(2026, Calendar.OCTOBER, 20, 9), bytes = 9_000L, hotspotSec = 300L)
        )
        val calSummary = DriveHistoryAnalytics.computeBillingCycleSummary(
            sessions = decSessions,
            cycleStartDay = 1,
            nowEpochMs = utcMs(2026, Calendar.DECEMBER, 19),
            timeZone = utc
        )
        assertEquals("Dec 1 – Dec 31", calSummary.cycleLabel)
        assertEquals(3_500L, calSummary.totalBytes)
        assertEquals(2, calSummary.driveCount)
        assertEquals(180L, calSummary.hotspotActiveSeconds)
        assertEquals(4_000L, calSummary.previousCycleBytes)
        assertEquals(1, calSummary.previousCycleDriveCount)
        assertEquals(19, calSummary.daysElapsed)
        assertEquals(31, calSummary.totalDaysInCycle)
        assertEquals(13, calSummary.daysRemaining)

        // 2) Mid-month reset (day 15): on/after 15th rolls over year (Dec 15 – Jan 14)
        val rolloverSessions = listOf(
            sampleSession(id = 5L, startedAt = utcMs(2026, Calendar.DECEMBER, 14, 23), bytes = 500L),
            sampleSession(id = 6L, startedAt = utcMs(2026, Calendar.DECEMBER, 15, 0), bytes = 1_200L),
            sampleSession(id = 7L, startedAt = utcMs(2027, Calendar.JANUARY, 10, 9), bytes = 800L)
        )
        val midAfter = DriveHistoryAnalytics.computeBillingCycleSummary(
            sessions = rolloverSessions,
            cycleStartDay = 15,
            nowEpochMs = utcMs(2026, Calendar.DECEMBER, 20),
            timeZone = utc
        )
        assertEquals("Dec 15 – Jan 14", midAfter.cycleLabel)
        assertEquals(2_000L, midAfter.totalBytes)
        assertEquals(2, midAfter.driveCount)
        assertEquals(500L, midAfter.previousCycleBytes)
        assertEquals(1, midAfter.previousCycleDriveCount)

        // 3) Mid-month reset (day 15): before 15th uses previous month's 15th
        val midBefore = DriveHistoryAnalytics.computeBillingCycleSummary(
            sessions = rolloverSessions,
            cycleStartDay = 15,
            nowEpochMs = utcMs(2027, Calendar.JANUARY, 10),
            timeZone = utc
        )
        assertEquals("Dec 15 – Jan 14", midBefore.cycleLabel)
        assertEquals(2_000L, midBefore.totalBytes)
        assertEquals(5, midBefore.daysRemaining)

        // 4) Reset day 31 clamps to Feb 28 in non-leap year 2026
        val feb2026 = DriveHistoryAnalytics.computeBillingCycleSummary(
            sessions = emptyList(),
            cycleStartDay = 31,
            nowEpochMs = utcMs(2026, Calendar.FEBRUARY, 10),
            timeZone = utc
        )
        assertEquals("Jan 31 – Feb 27", feb2026.cycleLabel)
        assertEquals(28, feb2026.totalDaysInCycle)

        // 5) Reset day 31 clamps to Feb 29 in leap year 2028
        val feb2028 = DriveHistoryAnalytics.computeBillingCycleSummary(
            sessions = emptyList(),
            cycleStartDay = 31,
            nowEpochMs = utcMs(2028, Calendar.FEBRUARY, 29),
            timeZone = utc
        )
        assertEquals("Feb 29 – Mar 30", feb2028.cycleLabel)
        assertEquals(31, feb2028.totalDaysInCycle)
    }

    @Test
    fun monthlyTrackerPreferencesPersistAndClampAndViewModelEmitsSnackbar() = runBlocking {
        withTimeout(5_000L) {
            preferencesStore.setMonthlyTrackerConfig(cycleStartDay = 0, budgetGb = -5)
            var saved = preferencesStore.getSettingsOnce()
            assertEquals(1, saved.billingCycleStartDay)
            assertEquals(0, saved.monthlyDataBudgetGb)

            preferencesStore.setMonthlyTrackerConfig(cycleStartDay = 42, budgetGb = 999)
            saved = preferencesStore.getSettingsOnce()
            assertEquals(31, saved.billingCycleStartDay)
            assertEquals(500, saved.monthlyDataBudgetGb)

            val bridge = FakePlatformBridge()
            val vm = AutoSpotViewModel(application, repository, bridge, testDispatcher)
            val collectorJob = launch(testDispatcher) { vm.uiState.collect {} }
            try {
                vm.updateMonthlyTrackerConfig(cycleStartDay = 15, budgetGb = 15)
                assertEquals("Updated monthly tracker", vm.snackbarMessages.first())
                val updated = vm.uiState.first {
                    it.settings.billingCycleStartDay == 15 && it.settings.monthlyDataBudgetGb == 15
                }
                assertEquals(15, updated.settings.billingCycleStartDay)
                assertEquals(15, updated.settings.monthlyDataBudgetGb)
            } finally {
                collectorJob.cancel()
                vm.viewModelScope.cancel()
            }
        }
    }

    private fun sampleSession(
        id: Long,
        startedAt: Long,
        bytes: Long,
        hotspotSec: Long = 60L
    ) = DriveSession(
        id = id,
        vehicleMac = "AA:BB:CC:DD:EE:FF",
        vehicleName = "Model Y",
        startedAt = startedAt,
        endedAt = startedAt + hotspotSec * 1_000L,
        durationSeconds = hotspotSec,
        mobileBytesDelta = bytes,
        startBatteryPercent = 80,
        endBatteryPercent = 79,
        wasCharging = false,
        hotspotAutoToggled = true,
        hotspotActiveSeconds = hotspotSec
    )

    private class FakePlatformBridge : AutoSpotPlatformBridge {
        var btPermissionGranted: Boolean = true
        var startCount: Int = 0
        var stopCount: Int = 0
        var cancelGraceCount: Int = 0
        var overrideCount: Int = 0
        var pauseDriveCount: Int = 0
        var resumeDriveCount: Int = 0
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

        override fun overrideGuardrail(context: Context) {
            overrideCount++
        }

        override fun pauseDrive(context: Context) {
            pauseDriveCount++
        }

        override fun resumeDrive(context: Context) {
            resumeDriveCount++
        }

        override suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult {
            toggleException?.let { throw it }
            return nextToggleResult
        }
    }
}
