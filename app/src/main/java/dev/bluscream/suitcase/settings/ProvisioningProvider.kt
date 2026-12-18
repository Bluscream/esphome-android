package dev.bluscream.suitcase.settings

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import dev.bluscream.suitcase.esphome.NoiseInitiator
import dev.bluscream.suitcase.esphome.ProtocolException
import kotlinx.coroutines.runBlocking

/** Checks shared by the settings form and ADB provisioning, so neither can store values that cannot work. */
object SettingsCheck {
    private const val MIN_WPA2_LEN = 8
    private const val MAX_WPA2_LEN = 63

    /** Returns what is wrong with the values, or null. Blank means "not set" and is always accepted. */
    fun problem(apiKey: String, password: String): String? {
        if (apiKey.isNotBlank()) {
            try {
                NoiseInitiator.decodePsk(apiKey)
            } catch (e: ProtocolException) {
                // decodePsk's messages describe the shape of the key (length, base64), never its content.
                return e.message
            }
        }
        if (password.isNotEmpty() && password.length !in MIN_WPA2_LEN..MAX_WPA2_LEN) {
            return "The hotspot password must be $MIN_WPA2_LEN to $MAX_WPA2_LEN characters."
        }
        return null
    }
}

/**
 * Lets settings be pushed over ADB without touching the UI:
 *
 *   adb shell content call --uri content://dev.bluscream.suitcase.provision --method set \
 *     --extra ssid:s:blu-tablet --extra password:s:… --extra api_key:s:… --extra keep_hotspot:b:true
 *
 * The provider is guarded by WRITE_SECURE_SETTINGS (see the manifest), which the ADB shell holds and normal apps
 * cannot obtain, so only a developer at the keyboard can change the device key or hotspot credentials this way.
 * Extras that are absent keep their current value. Returns no secrets: `result` is "saved", or says why the
 * values were refused (nothing is stored then).
 */
class ProvisioningProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        require(method == "set") { "unknown method '$method'" }
        val ctx = context ?: error("no context")
        // The manifest already keeps other apps from reaching the provider; checked again here so the guarantee
        // does not hinge on one XML attribute.
        ctx.enforceCallingPermission(Manifest.permission.WRITE_SECURE_SETTINGS, "provisioning is for ADB only")
        val settings = AppSettings(ctx)
        val e = extras ?: Bundle()
        val problem = runBlocking {
            val c = settings.current()
            val apiKey = e.getString("api_key") ?: c.apiKey
            val password = e.getString("password") ?: c.password
            SettingsCheck.problem(apiKey, password)?.let { return@runBlocking it }
            settings.save(
                c.copy(
                    ssid = e.getString("ssid") ?: c.ssid,
                    password = password,
                    deviceName = e.getString("device") ?: c.deviceName,
                    apiKey = apiKey,
                    manualAddress = e.getString("address") ?: c.manualAddress,
                    keepHotspot = if (e.containsKey("keep_hotspot")) e.getBoolean("keep_hotspot") else c.keepHotspot,
                    logsTab = if (e.containsKey("logs_tab")) e.getBoolean("logs_tab") else c.logsTab,
                ),
            )
            null
        }
        return Bundle().apply { putString("result", problem ?: "saved") }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0
}
