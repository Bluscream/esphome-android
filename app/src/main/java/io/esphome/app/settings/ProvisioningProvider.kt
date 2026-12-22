package io.esphome.app.settings

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import io.esphome.app.esphome.NoiseInitiator
import io.esphome.app.esphome.ProtocolException
import kotlinx.coroutines.runBlocking
import io.esphome.app.hotspot.Hotspot.Companion.MAX_WPA2_LEN
import io.esphome.app.hotspot.Hotspot.Companion.MIN_WPA2_LEN
import org.json.JSONObject
import kotlin.concurrent.thread

/** Checks shared by the settings form and ADB provisioning, so neither can store values that cannot work. */
object SettingsCheck {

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
 * Lets settings be pushed over ADB without touching the UI. Secrets go as JSON over stdin, which adbd does not log
 * (it logs `content call` arguments verbatim, so the key and password must never be passed as extras):
 *
 *   adb shell content write --uri content://io.esphome.app.provision/config < settings.json
 *     settings.json: {"ssid":"blu-tablet","password":"…","api_key":"…","keep_hotspot":true}
 *
 * Non-secret values can still use `content call … --method set --extra keep_hotspot:b:true --extra hotspot_minutes:i:30`.
 *
 * The provider is guarded by WRITE_SECURE_SETTINGS (manifest and code), which the ADB shell holds and normal apps
 * cannot obtain. Absent keys keep their current value; refused values store nothing. The outcome is logged under
 * `ESPHomeProvision` without any secret.
 */
class ProvisioningProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        require(method == "set") { "unknown method '$method'" }
        val ctx = checkedContext()
        val e = extras ?: Bundle()
        if (e.containsKey("password") || e.containsKey("api_key") || e.containsKey("ota_password") || e.containsKey("ap_password") || e.containsKey("web_password")) {
            return Bundle().apply { putString("result", "refused: send secrets with `content write` (adbd logs call extras)") }
        }
        // Bundle.get is the only accessor that returns any type (`:i:30` is an Int, `:s:30` a String).
        @Suppress("DEPRECATION")
        val values = e.keySet().associateWith { k -> e.get(k) }
        return Bundle().apply { putString("result", apply(ctx, values)) }
    }

    /** `content write` streams the JSON settings into the pipe returned here. */
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = checkedContext()
        require(mode.contains('w')) { "write only" }
        val (read, write) = ParcelFileDescriptor.createPipe()
        thread(name = "provision") {
            val result = try {
                val text = ParcelFileDescriptor.AutoCloseInputStream(read).bufferedReader().readText()
                val json = JSONObject(text)
                apply(ctx, json.keys().asSequence().associateWith { k -> json.get(k) })
            } catch (_: org.json.JSONException) {
                // The exception text quotes the input ("… at character 12 of {"password":…"), secrets included.
                "refused: not a JSON object"
            } catch (e: java.io.IOException) {
                "refused: ${e.message}"
            }
            Log.i(TAG, "provisioning: $result")
        }
        return write
    }

    private fun checkedContext(): Context {
        val ctx = context ?: error("no context")
        // The manifest already keeps other apps out; checked again so the guarantee does not hinge on one attribute.
        ctx.enforceCallingPermission(Manifest.permission.WRITE_SECURE_SETTINGS, "provisioning is for ADB only")
        return ctx
    }

    /** Applies the given keys (strings or booleans) to the settings; returns "saved" or why nothing was stored. */
    private fun apply(ctx: Context, v: Map<String, Any?>): String = runBlocking {
        val settings = AppSettings(ctx)
        val c = settings.current()
        fun str(k: String, current: String) = (v[k] as? String) ?: current
        fun bool(k: String, current: Boolean) = (v[k] as? Boolean) ?: current
        val apiKey = str("api_key", c.apiKey)
        val password = str("password", c.password)
        SettingsCheck.problem(apiKey, password)?.let { return@runBlocking "refused: $it" }
        settings.save(
            c.copy(
                ssid = str("ssid", c.ssid),
                password = password,
                apiKey = apiKey,
                manualAddress = str("address", c.manualAddress),
                keepHotspot = bool("keep_hotspot", c.keepHotspot),
                logsTab = bool("logs_tab", c.logsTab),
                otaPassword = str("ota_password", c.otaPassword),
                apPassword = str("ap_password", c.apPassword),
                webUser = str("web_user", c.webUser),
                webPassword = str("web_password", c.webPassword),
                // Minutes from now, for unattended tests on devices that lose ADB while the hotspot runs.
                hotspotUntil = (v["hotspot_minutes"] as? Number)?.let { System.currentTimeMillis() + it.toLong() * MINUTE_MS }
                    ?: (v["hotspot_minutes"] as? String)?.toLongOrNull()?.let { System.currentTimeMillis() + it * MINUTE_MS }
                    ?: c.hotspotUntil,
            ),
        )
        "saved"
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0

    private companion object {
        const val TAG = "ESPHomeProvision"
        const val MINUTE_MS = 60_000L
    }
}
