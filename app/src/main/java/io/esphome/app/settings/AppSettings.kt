package io.esphome.app.settings

import android.content.Context
import android.os.Build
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
    /** Password of the devices' own fallback access points (`wifi: ap: password:`); blank = do not join them. */
    val apPassword: String = "",
    /** Default `web_server: auth:` login, put into the web interface links as `user:password@host`. */
    val webUser: String = "",
    val webPassword: String = "",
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

class AppSettings internal constructor(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.store)

    val config: Flow<Config> = store.data.map { p ->
        Config(
            ssid = p[SSID] ?: defaultSsid(),
            password = p[PASSWORD] ?: "",
            apiKey = p[API_KEY] ?: "",
            keepHotspot = p[KEEP_HOTSPOT] ?: true,
            serviceEnabled = p[SERVICE_ENABLED] ?: false,
            manualAddress = p[MANUAL_ADDRESS] ?: "",
            logsTab = p[LOGS_TAB] ?: false,
            hotspotUntil = p[HOTSPOT_UNTIL] ?: 0L,
            otaPassword = p[OTA_PASSWORD] ?: "",
            apPassword = p[AP_PASSWORD] ?: "",
            webUser = p[WEB_USER] ?: "",
            webPassword = p[WEB_PASSWORD] ?: "",
        )
    }

    suspend fun current(): Config = config.first()

    suspend fun save(c: Config) {
        store.edit { p ->
            p[SSID] = c.ssid.trim()
            p[PASSWORD] = c.password
            p[API_KEY] = c.apiKey.trim()
            p[KEEP_HOTSPOT] = c.keepHotspot
            p[SERVICE_ENABLED] = c.serviceEnabled
            p[MANUAL_ADDRESS] = c.manualAddress.trim()
            p[LOGS_TAB] = c.logsTab
            p[HOTSPOT_UNTIL] = c.hotspotUntil
            p[OTA_PASSWORD] = c.otaPassword
            p[AP_PASSWORD] = c.apPassword
            p[WEB_USER] = c.webUser.trim()
            p[WEB_PASSWORD] = c.webPassword
        }
    }

    suspend fun setServiceEnabled(enabled: Boolean) {
        store.edit { it[SERVICE_ENABLED] = enabled }
    }

    /** The timed hotspot ran out: keep-alive off and the timer cleared; every other setting stays as it is. */
    suspend fun endTimedHotspot() {
        store.edit {
            it[KEEP_HOTSPOT] = false
            it[HOTSPOT_UNTIL] = 0L
        }
    }

    /** A starting hotspot name; devices only join it when their firmware lists it, so provisioning sets the real one. */
    private fun defaultSsid(): String = "ESPHome-${Build.MODEL.filter { it.isLetterOrDigit() }.take(MODEL_CHARS)}"

    private companion object {
        const val MODEL_CHARS = 12
        val SSID = stringPreferencesKey("ssid")
        val PASSWORD = stringPreferencesKey("password")
        val API_KEY = stringPreferencesKey("api_key")
        val KEEP_HOTSPOT = booleanPreferencesKey("keep_hotspot")
        val SERVICE_ENABLED = booleanPreferencesKey("service_enabled")
        val MANUAL_ADDRESS = stringPreferencesKey("manual_address")
        val LOGS_TAB = booleanPreferencesKey("logs_tab")
        val HOTSPOT_UNTIL = longPreferencesKey("hotspot_until")
        val OTA_PASSWORD = stringPreferencesKey("ota_password")
        val AP_PASSWORD = stringPreferencesKey("ap_password")
        val WEB_USER = stringPreferencesKey("web_user")
        val WEB_PASSWORD = stringPreferencesKey("web_password")
    }
}
