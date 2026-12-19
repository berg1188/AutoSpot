package com.example.data.local

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.autoSpotDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "autospot_guardrail_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class GuardrailSettings(
    val monitoringEnabled: Boolean = true,
    val globalBatteryFloorPercent: Int = DEFAULT_BATTERY_FLOOR,
    val overrideFloorWhenCharging: Boolean = true,
    val autoDisableOnDisconnect: Boolean = true,
    val pauseHotspotOnMidDriveLowBattery: Boolean = true,
    val carWifiSavedConfirmed: Boolean = false,
    val qsTilePositionedConfirmed: Boolean = false,
    val qsSelfTestVerified: Boolean = false,
    val setupBannerDismissed: Boolean = false,
    val useDynamicColor: Boolean = true,
    val billingCycleStartDay: Int = DEFAULT_BILLING_CYCLE_START_DAY,
    val monthlyDataBudgetGb: Int = DEFAULT_MONTHLY_DATA_BUDGET_GB
) {
    companion object {
        const val DEFAULT_BATTERY_FLOOR = 20
        const val MIN_BATTERY_FLOOR = 10
        const val MAX_BATTERY_FLOOR = 50
        const val DEFAULT_BILLING_CYCLE_START_DAY = 1
        const val MIN_BILLING_CYCLE_DAY = 1
        const val MAX_BILLING_CYCLE_DAY = 31
        const val DEFAULT_MONTHLY_DATA_BUDGET_GB = 0
        const val MIN_MONTHLY_DATA_BUDGET_GB = 0
        const val MAX_MONTHLY_DATA_BUDGET_GB = 500
    }
}

class GuardrailPreferencesStore(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.applicationContext.autoSpotDataStore)

    private object Keys {
        val MONITORING_ENABLED = booleanPreferencesKey("monitoring_enabled")
        val GLOBAL_BATTERY_FLOOR = intPreferencesKey("global_battery_floor")
        val OVERRIDE_WHEN_CHARGING = booleanPreferencesKey("override_when_charging")
        val AUTO_DISABLE_ON_DISCONNECT = booleanPreferencesKey("auto_disable_on_disconnect")
        val PAUSE_MID_DRIVE_LOW_BATTERY = booleanPreferencesKey("pause_mid_drive_low_battery")
        val CAR_WIFI_CONFIRMED = booleanPreferencesKey("car_wifi_confirmed")
        val QS_TILE_CONFIRMED = booleanPreferencesKey("qs_tile_confirmed")
        val QS_SELF_TEST_VERIFIED = booleanPreferencesKey("qs_self_test_verified")
        val SETUP_BANNER_DISMISSED = booleanPreferencesKey("setup_banner_dismissed")
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
        val BILLING_CYCLE_START_DAY = intPreferencesKey("billing_cycle_start_day")
        val MONTHLY_DATA_BUDGET_GB = intPreferencesKey("monthly_data_budget_gb")
    }

    val settingsFlow: Flow<GuardrailSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException || exception is CorruptionException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs -> prefs.toGuardrailSettings() }

    private fun Preferences.toGuardrailSettings(): GuardrailSettings {
        val rawFloor = this[Keys.GLOBAL_BATTERY_FLOOR] ?: GuardrailSettings.DEFAULT_BATTERY_FLOOR
        val rawCycleDay = this[Keys.BILLING_CYCLE_START_DAY] ?: GuardrailSettings.DEFAULT_BILLING_CYCLE_START_DAY
        val rawBudgetGb = this[Keys.MONTHLY_DATA_BUDGET_GB] ?: GuardrailSettings.DEFAULT_MONTHLY_DATA_BUDGET_GB
        return GuardrailSettings(
            monitoringEnabled = this[Keys.MONITORING_ENABLED] ?: true,
            globalBatteryFloorPercent = rawFloor.coerceIn(
                GuardrailSettings.MIN_BATTERY_FLOOR,
                GuardrailSettings.MAX_BATTERY_FLOOR
            ),
            overrideFloorWhenCharging = this[Keys.OVERRIDE_WHEN_CHARGING] ?: true,
            autoDisableOnDisconnect = this[Keys.AUTO_DISABLE_ON_DISCONNECT] ?: true,
            pauseHotspotOnMidDriveLowBattery = this[Keys.PAUSE_MID_DRIVE_LOW_BATTERY] ?: true,
            carWifiSavedConfirmed = this[Keys.CAR_WIFI_CONFIRMED] ?: false,
            qsTilePositionedConfirmed = this[Keys.QS_TILE_CONFIRMED] ?: false,
            qsSelfTestVerified = this[Keys.QS_SELF_TEST_VERIFIED] ?: false,
            setupBannerDismissed = this[Keys.SETUP_BANNER_DISMISSED] ?: false,
            useDynamicColor = this[Keys.USE_DYNAMIC_COLOR] ?: true,
            billingCycleStartDay = rawCycleDay.coerceIn(
                GuardrailSettings.MIN_BILLING_CYCLE_DAY,
                GuardrailSettings.MAX_BILLING_CYCLE_DAY
            ),
            monthlyDataBudgetGb = rawBudgetGb.coerceIn(
                GuardrailSettings.MIN_MONTHLY_DATA_BUDGET_GB,
                GuardrailSettings.MAX_MONTHLY_DATA_BUDGET_GB
            )
        )
    }

    suspend fun getSettingsOnce(): GuardrailSettings {
        return try {
            settingsFlow.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            GuardrailSettings()
        } catch (_: CorruptionException) {
            GuardrailSettings()
        }
    }

    private suspend fun safeEdit(block: (MutablePreferences) -> Unit) {
        try {
            dataStore.edit(block)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            // Gracefully survive transient storage I/O failures without crashing callers
        } catch (_: CorruptionException) {
            // Gracefully survive unrecovered corruption on custom DataStore instances
        }
    }

    suspend fun setMonitoringEnabled(enabled: Boolean) {
        safeEdit { it[Keys.MONITORING_ENABLED] = enabled }
    }

    suspend fun setGlobalBatteryFloor(percent: Int) {
        val clamped = percent.coerceIn(
            GuardrailSettings.MIN_BATTERY_FLOOR,
            GuardrailSettings.MAX_BATTERY_FLOOR
        )
        safeEdit { it[Keys.GLOBAL_BATTERY_FLOOR] = clamped }
    }

    suspend fun setOverrideWhenCharging(override: Boolean) {
        safeEdit { it[Keys.OVERRIDE_WHEN_CHARGING] = override }
    }

    suspend fun setAutoDisableOnDisconnect(enabled: Boolean) {
        safeEdit { it[Keys.AUTO_DISABLE_ON_DISCONNECT] = enabled }
    }

    suspend fun setPauseMidDriveLowBattery(enabled: Boolean) {
        safeEdit { it[Keys.PAUSE_MID_DRIVE_LOW_BATTERY] = enabled }
    }

    suspend fun setCarWifiSavedConfirmed(confirmed: Boolean) {
        safeEdit { it[Keys.CAR_WIFI_CONFIRMED] = confirmed }
    }

    suspend fun setQsTilePositionedConfirmed(confirmed: Boolean) {
        safeEdit { it[Keys.QS_TILE_CONFIRMED] = confirmed }
    }

    suspend fun setQsSelfTestVerified(verified: Boolean) {
        safeEdit { it[Keys.QS_SELF_TEST_VERIFIED] = verified }
    }

    suspend fun setSetupBannerDismissed(dismissed: Boolean) {
        safeEdit { it[Keys.SETUP_BANNER_DISMISSED] = dismissed }
    }

    suspend fun setUseDynamicColor(enabled: Boolean) {
        safeEdit { it[Keys.USE_DYNAMIC_COLOR] = enabled }
    }

    suspend fun setBillingCycleStartDay(day: Int) {
        val clamped = day.coerceIn(
            GuardrailSettings.MIN_BILLING_CYCLE_DAY,
            GuardrailSettings.MAX_BILLING_CYCLE_DAY
        )
        safeEdit { it[Keys.BILLING_CYCLE_START_DAY] = clamped }
    }

    suspend fun setMonthlyDataBudgetGb(gb: Int) {
        val clamped = gb.coerceIn(
            GuardrailSettings.MIN_MONTHLY_DATA_BUDGET_GB,
            GuardrailSettings.MAX_MONTHLY_DATA_BUDGET_GB
        )
        safeEdit { it[Keys.MONTHLY_DATA_BUDGET_GB] = clamped }
    }

    suspend fun setMonthlyTrackerConfig(cycleStartDay: Int, budgetGb: Int) {
        val clampedDay = cycleStartDay.coerceIn(
            GuardrailSettings.MIN_BILLING_CYCLE_DAY,
            GuardrailSettings.MAX_BILLING_CYCLE_DAY
        )
        val clampedBudget = budgetGb.coerceIn(
            GuardrailSettings.MIN_MONTHLY_DATA_BUDGET_GB,
            GuardrailSettings.MAX_MONTHLY_DATA_BUDGET_GB
        )
        safeEdit {
            it[Keys.BILLING_CYCLE_START_DAY] = clampedDay
            it[Keys.MONTHLY_DATA_BUDGET_GB] = clampedBudget
        }
    }
}
