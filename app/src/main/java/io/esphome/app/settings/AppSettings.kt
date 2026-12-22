package io.esphome.app.settings

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import io.esphome.app.data.AppLog
import io.esphome.app.data.SecretBox

data class Config(
    /** Hotspot this phone/tablet opens for the ESP (must be one of the networks in the ESP's YAML). */
    val ssid: String,
    val password: String,
    /** Default base64 `api: encryption: key:`, tried on every device that has no key of its own. */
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
     * The part the guard service acts on. Fields only the screens use (Logs tab, OTA and web logins) are
     * normalised away, so that changing them does not count as a new configuration and tear down working sessions.
     */
    fun forGuard(): Config = copy(serviceEnabled = true, logsTab = false, otaPassword = "", webUser = "", webPassword = "")
}

/** Seals and opens stored secrets; [SecretBox] on a phone, a stand-in in JVM tests. */
interface Sealer {
    /** Null when sealing is not possible right now. */
    fun seal(plain: String): String?

    /** Null when [sealed] cannot be opened (not ours, or the Keystore key is gone). */
    fun open(sealed: String): String?
}

private object KeystoreSealer : Sealer {
    override fun seal(plain: String) = SecretBox.seal(plain)
    override fun open(sealed: String) = SecretBox.open(sealed)
}

private val Context.store: DataStore<Preferences> by preferencesDataStore(name = "settings")

/**
 * The app's settings. Secrets (default API key, hotspot, OTA, access point and web passwords) are stored sealed
 * with [SecretBox], like the per-device keys; a value still stored in plain text by an older version is sealed
 * and its plain copy removed the first time the settings are read.
 */
class AppSettings internal constructor(private val store: DataStore<Preferences>, private val sealer: Sealer = KeystoreSealer) {
    constructor(context: Context) : this(context.store)

    val config: Flow<Config> = store.data.onEach { p -> if (SECRETS.any { p[it] != null }) sealPlainSecrets() }.map { p ->
        Config(
            ssid = p[SSID] ?: defaultSsid(),
            password = secret(p, PASSWORD),
            apiKey = secret(p, API_KEY),
            keepHotspot = p[KEEP_HOTSPOT] ?: true,
            serviceEnabled = p[SERVICE_ENABLED] ?: false,
            manualAddress = p[MANUAL_ADDRESS] ?: "",
            logsTab = p[LOGS_TAB] ?: false,
            hotspotUntil = p[HOTSPOT_UNTIL] ?: 0L,
            otaPassword = secret(p, OTA_PASSWORD),
            apPassword = secret(p, AP_PASSWORD),
            webUser = p[WEB_USER] ?: "",
            webPassword = secret(p, WEB_PASSWORD),
        )
    }

    /** The sealed value if there is one, else a plain one not yet migrated; blank when neither can be read. */
    private fun secret(p: Preferences, plain: Preferences.Key<String>): String =
        p[sealedKey(plain)]?.let { sealer.open(it) } ?: p[plain] ?: ""

    /** Moves plain-text secrets to sealed ones; one the Keystore cannot seal now stays as it is for a later read. */
    private suspend fun sealPlainSecrets() {
        store.edit { p ->
            for (key in SECRETS) {
                val value = p[key] ?: continue
                val sealed = sealer.seal(value) ?: continue
                p[sealedKey(key)] = sealed
                p.remove(key)
            }
        }
    }

    private fun MutablePreferences.putSecret(plain: Preferences.Key<String>, value: String) {
        val sealed = sealer.seal(value)
        if (sealed != null) {
            this[sealedKey(plain)] = sealed
            remove(plain)
        } else {
            // Losing what the user just entered would be worse; sealed on a later read once the Keystore works.
            AppLog.w(TAG, "the Keystore is unavailable, ${plain.name} stored unsealed for now")
            this[plain] = value
            remove(sealedKey(plain))
        }
    }

    suspend fun current(): Config = config.first()

    suspend fun save(c: Config) {
        store.edit { p ->
            p[SSID] = c.ssid.trim()
            p.putSecret(PASSWORD, c.password)
            p.putSecret(API_KEY, c.apiKey.trim())
            p[KEEP_HOTSPOT] = c.keepHotspot
            p[SERVICE_ENABLED] = c.serviceEnabled
            p[MANUAL_ADDRESS] = c.manualAddress.trim()
            p[LOGS_TAB] = c.logsTab
            p[HOTSPOT_UNTIL] = c.hotspotUntil
            p.putSecret(OTA_PASSWORD, c.otaPassword)
            p.putSecret(AP_PASSWORD, c.apPassword)
            p[WEB_USER] = c.webUser.trim()
            p.putSecret(WEB_PASSWORD, c.webPassword)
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
        const val TAG = "ESPHomeSettings"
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
        val SECRETS = listOf(PASSWORD, API_KEY, OTA_PASSWORD, AP_PASSWORD, WEB_PASSWORD)

        fun sealedKey(plain: Preferences.Key<String>) = stringPreferencesKey("${plain.name}_sealed")
    }
}
