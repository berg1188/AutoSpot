package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.autoSpotDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "autospot_guardrail_prefs"
)

data class GuardrailSettings(
    val monitoringEnabled: Boolean = false,
    val globalBatteryFloorPercent: Int = 20,
    val overrideFloorWhenCharging: Boolean = true,
    val autoDisableOnDisconnect: Boolean = true,
    val pauseHotspotOnMidDriveLowBattery: Boolean = true,
    val carWifiSavedConfirmed: Boolean = false,
    val qsTilePositionedConfirmed: Boolean = false,
    val setupBannerDismissed: Boolean = false,
    val useDynamicColor: Boolean = true
)

class GuardrailPreferencesStore(private val context: Context) {

    private object Keys {
        val MONITORING_ENABLED = booleanPreferencesKey("monitoring_enabled")
        val GLOBAL_BATTERY_FLOOR = intPreferencesKey("global_battery_floor")
        val OVERRIDE_WHEN_CHARGING = booleanPreferencesKey("override_when_charging")
        val AUTO_DISABLE_ON_DISCONNECT = booleanPreferencesKey("auto_disable_on_disconnect")
        val PAUSE_MID_DRIVE_LOW_BATTERY = booleanPreferencesKey("pause_mid_drive_low_battery")
        val CAR_WIFI_CONFIRMED = booleanPreferencesKey("car_wifi_confirmed")
        val QS_TILE_CONFIRMED = booleanPreferencesKey("qs_tile_confirmed")
        val SETUP_BANNER_DISMISSED = booleanPreferencesKey("setup_banner_dismissed")
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
    }

    val settingsFlow: Flow<GuardrailSettings> = context.autoSpotDataStore.data.map { prefs ->
        GuardrailSettings(
            monitoringEnabled = prefs[Keys.MONITORING_ENABLED] ?: false,
            globalBatteryFloorPercent = prefs[Keys.GLOBAL_BATTERY_FLOOR] ?: 20,
            overrideFloorWhenCharging = prefs[Keys.OVERRIDE_WHEN_CHARGING] ?: true,
            autoDisableOnDisconnect = prefs[Keys.AUTO_DISABLE_ON_DISCONNECT] ?: true,
            pauseHotspotOnMidDriveLowBattery = prefs[Keys.PAUSE_MID_DRIVE_LOW_BATTERY] ?: true,
            carWifiSavedConfirmed = prefs[Keys.CAR_WIFI_CONFIRMED] ?: false,
            qsTilePositionedConfirmed = prefs[Keys.QS_TILE_CONFIRMED] ?: false,
            setupBannerDismissed = prefs[Keys.SETUP_BANNER_DISMISSED] ?: false,
            useDynamicColor = prefs[Keys.USE_DYNAMIC_COLOR] ?: true
        )
    }

    suspend fun getSettingsOnce(): GuardrailSettings = settingsFlow.first()

    suspend fun setMonitoringEnabled(enabled: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.MONITORING_ENABLED] = enabled }
    }

    suspend fun setGlobalBatteryFloor(percent: Int) {
        context.autoSpotDataStore.edit {
            it[Keys.GLOBAL_BATTERY_FLOOR] = percent.coerceIn(5, 60)
        }
    }

    suspend fun setOverrideWhenCharging(override: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.OVERRIDE_WHEN_CHARGING] = override }
    }

    suspend fun setAutoDisableOnDisconnect(enabled: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.AUTO_DISABLE_ON_DISCONNECT] = enabled }
    }

    suspend fun setPauseMidDriveLowBattery(enabled: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.PAUSE_MID_DRIVE_LOW_BATTERY] = enabled }
    }

    suspend fun setCarWifiSavedConfirmed(confirmed: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.CAR_WIFI_CONFIRMED] = confirmed }
    }

    suspend fun setQsTilePositionedConfirmed(confirmed: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.QS_TILE_CONFIRMED] = confirmed }
    }

    suspend fun setSetupBannerDismissed(dismissed: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.SETUP_BANNER_DISMISSED] = dismissed }
    }

    suspend fun setUseDynamicColor(enabled: Boolean) {
        context.autoSpotDataStore.edit { it[Keys.USE_DYNAMIC_COLOR] = enabled }
    }
}
