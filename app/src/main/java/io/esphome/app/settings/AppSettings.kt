package io.esphome.app.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class Config(
    /** Hotspot this phone/tablet opens for the ESP (must be one of the networks in the ESP's YAML). */
    val ssid: String,
    val password: String,
    /** ESPHome `name:`, used for mDNS lookup and to verify the device found by a scan. */
    val deviceName: String,
    /** Base64 `api: encryption: key:` of the device. */
    val apiKey: String,
    /** Restart the hotspot via Shizuku whenever it goes down. */
    val keepHotspot: Boolean,
    /** Run the guard service (also after reboot). */
    val serviceEnabled: Boolean,
    /** Optional fixed `host[:port]`; skips mDNS and the subnet scan when set. */
    val manualAddress: String = "",
    /** Shows the Logs tab (logcat filtered to the app, its devices, hotspot and Wi-Fi). */
    val logsTab: Boolean = false,
    /** Epoch millis after which the hotspot is stopped and keep-alive switched off; 0 = keep it forever. */
    val hotspotUntil: Long = 0,
    /** Default OTA password (`ota: password:`), offered when uploading firmware. */
    val otaPassword: String = "",
) {
    /** The default API key is all the service needs; devices that refuse it get their own key. */
    val complete: Boolean get() = apiKey.isNotBlank()

    /**
     * The part the guard service acts on. UI-only switches are normalised away, so that toggling the Logs tab
     * does not count as a new configuration and tear down a working session.
     */
    fun forGuard(): Config = copy(serviceEnabled = true, logsTab = false)
}

private val Context.store: DataStore<Preferences> by preferencesDataStore(name = "settings")

class AppSettings(private val context: Context) {
    val config: Flow<Config> = context.store.data.map { p ->
        Config(
            ssid = p[SSID] ?: defaultSsid(),
            password = p[PASSWORD] ?: "",
            deviceName = p[DEVICE] ?: DEFAULT_DEVICE,
            apiKey = p[API_KEY] ?: "",
            keepHotspot = p[KEEP_HOTSPOT] ?: true,
            serviceEnabled = p[SERVICE_ENABLED] ?: false,
            manualAddress = p[MANUAL_ADDRESS] ?: "",
            logsTab = p[LOGS_TAB] ?: false,
            hotspotUntil = p[HOTSPOT_UNTIL] ?: 0L,
            otaPassword = p[OTA_PASSWORD] ?: "",
        )
    }

    suspend fun current(): Config = config.first()

    suspend fun save(c: Config) {
        context.store.edit { p ->
            p[SSID] = c.ssid.trim()
            p[PASSWORD] = c.password
            p[DEVICE] = c.deviceName.trim()
            p[API_KEY] = c.apiKey.trim()
            p[KEEP_HOTSPOT] = c.keepHotspot
            p[SERVICE_ENABLED] = c.serviceEnabled
            p[MANUAL_ADDRESS] = c.manualAddress.trim()
            p[LOGS_TAB] = c.logsTab
            p[HOTSPOT_UNTIL] = c.hotspotUntil
            p[OTA_PASSWORD] = c.otaPassword
        }
    }

    suspend fun setServiceEnabled(enabled: Boolean) {
        context.store.edit { it[SERVICE_ENABLED] = enabled }
    }

    /** blu-tablet on tablets, blu-phone otherwise: the two hotspots the suitcase firmware knows. */
    private fun defaultSsid(): String =
        if (context.resources.configuration.smallestScreenWidthDp >= TABLET_DP) "blu-tablet" else "blu-phone"

    private companion object {
        const val DEFAULT_DEVICE = "esphome-suitcase"
        const val TABLET_DP = 600
        val SSID = stringPreferencesKey("ssid")
        val PASSWORD = stringPreferencesKey("password")
        val DEVICE = stringPreferencesKey("device")
        val API_KEY = stringPreferencesKey("api_key")
        val KEEP_HOTSPOT = booleanPreferencesKey("keep_hotspot")
        val SERVICE_ENABLED = booleanPreferencesKey("service_enabled")
        val MANUAL_ADDRESS = stringPreferencesKey("manual_address")
        val LOGS_TAB = booleanPreferencesKey("logs_tab")
        val HOTSPOT_UNTIL = longPreferencesKey("hotspot_until")
        val OTA_PASSWORD = stringPreferencesKey("ota_password")
    }
}
