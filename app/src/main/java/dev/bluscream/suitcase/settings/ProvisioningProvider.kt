package dev.bluscream.suitcase.settings

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.runBlocking

/**
 * Lets settings be pushed over ADB without touching the UI:
 *
 *   adb shell content call --uri content://dev.bluscream.suitcase.provision --method set \
 *     --extra ssid:s:blu-tablet --extra password:s:… --extra api_key:s:… --extra keep_hotspot:b:true
 *
 * The provider is guarded by WRITE_SECURE_SETTINGS (see the manifest), which the ADB shell holds and normal apps
 * cannot obtain, so only a developer at the keyboard can change the device key or hotspot credentials this way.
 * Extras that are absent keep their current value. Returns no secrets.
 */
class ProvisioningProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        require(method == "set") { "unknown method '$method'" }
        val ctx = context ?: error("no context")
        val settings = AppSettings(ctx)
        val e = extras ?: Bundle()
        runBlocking {
            val c = settings.current()
            settings.save(
                c.copy(
                    ssid = e.getString("ssid") ?: c.ssid,
                    password = e.getString("password") ?: c.password,
                    deviceName = e.getString("device") ?: c.deviceName,
                    apiKey = e.getString("api_key") ?: c.apiKey,
                    manualAddress = e.getString("address") ?: c.manualAddress,
                    keepHotspot = if (e.containsKey("keep_hotspot")) e.getBoolean("keep_hotspot") else c.keepHotspot,
                    logsTab = if (e.containsKey("logs_tab")) e.getBoolean("logs_tab") else c.logsTab,
                ),
            )
        }
        return Bundle().apply { putString("result", "saved") }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0
}
