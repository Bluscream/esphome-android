package io.esphome.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** One network offered in "Move Wi-Fi…": its password is known for recent and saved ones, null for scanned ones. */
data class WifiChoice(val ssid: String, val password: String?, val source: String) {
    override fun toString(): String = "WifiChoice(ssid=$ssid, password=${if (password == null) "none" else "set"}, source=$source)"
}

/** The suggestions of the "Move Wi-Fi…" network field: recently entered, from settings, and nearby. */
object WifiChoices {
    private const val PREFS = "wifi_move"
    private const val KEY = "recent"
    private const val MAX_RECENT = 5

    /** Recently used networks with their passwords, newest first; stored sealed (Keystore), like device keys. */
    fun recent(context: Context): List<WifiChoice> {
        val sealed = prefs(context).getString(KEY, null) ?: return emptyList()
        val json = SecretBox.open(sealed) ?: return emptyList()
        return try {
            val a = JSONArray(json)
            List(a.length()) { a.getJSONObject(it) }.map { WifiChoice(it.getString("ssid"), it.getString("password"), "last entered") }
        } catch (_: org.json.JSONException) {
            emptyList()
        }
    }

    fun remember(context: Context, ssid: String, password: String) {
        val list = (listOf(WifiChoice(ssid, password, "")) + recent(context).filter { it.ssid != ssid }).take(MAX_RECENT)
        val json = JSONArray(list.map { JSONObject().put("ssid", it.ssid).put("password", it.password) }).toString()
        val sealed = SecretBox.seal(json) ?: return
        prefs(context).edit { putString(KEY, sealed) }
    }

    /**
     * Networks the phone last saw, strongest first. Needs NEARBY_WIFI_DEVICES (Android 13+) or location (older);
     * without it Android returns nothing, which is fine. A fresh scan is asked for; its results show next time.
     */
    @SuppressLint("MissingPermission")
    fun nearby(context: Context): List<WifiChoice> {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return emptyList()
        return try {
            @Suppress("DEPRECATION") // The only way to ask for a fresh scan; throttled by Android, harmless if refused.
            wifi.startScan()
            wifi.scanResults.orEmpty()
                .sortedByDescending { it.level }
                .mapNotNull { r -> ssidOf(r).removeSurrounding("\"").takeIf { it.isNotBlank() && it != "<unknown ssid>" } }
                .distinct()
                .map { WifiChoice(it, null, "nearby") }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    private fun ssidOf(r: android.net.wifi.ScanResult): String =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            r.wifiSsid?.toString().orEmpty()
        } else {
            @Suppress("DEPRECATION") // The only field before Android 13.
            r.SSID.orEmpty()
        }

    /** Merged, each SSID once: the first source with a known password wins its place and password. */
    fun merge(vararg lists: List<WifiChoice>): List<WifiChoice> {
        val out = LinkedHashMap<String, WifiChoice>()
        for (c in lists.flatMap { it }) {
            val old = out[c.ssid]
            if (old == null) out[c.ssid] = c else if (old.password == null && c.password != null) out[c.ssid] = c.copy(source = "${old.source}, ${c.source}")
        }
        return out.values.toList()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
