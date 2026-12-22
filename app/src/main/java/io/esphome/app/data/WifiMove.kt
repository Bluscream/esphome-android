package io.esphome.app.data

import io.esphome.app.esphome.EspHomeClient
import io.esphome.app.esphome.SocketRouting
import io.esphome.app.service.GuardState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import io.esphome.app.ui.WebLogin
import java.util.Base64

/**
 * Moves a device to another Wi-Fi network. Two ways, tried in this order:
 * - its `set_wifi` action (`api: actions:` calling `wifi.configure`), over the live session: works wherever it is;
 * - its captive portal (`/wifisave`), while the app is on the device's own access point.
 * Either way the device saves the network and joins it; if it cannot, it falls back to its access point again.
 */
object WifiMove {
    private const val TAG = "ESPHomeWifi"
    const val ACTION = "set_wifi"
    const val VIA_AP = "device access point"
    private const val PORTAL_PORT = 80
    private const val TIMEOUT_MS = 10_000
    private val HTTP_SUCCESS = 200..399

    /** How [device] can be moved right now, or null when it cannot (offline and not on its access point). */
    fun route(device: String): Route? {
        val link = GuardState.status.value.devices[device]
        val client = live(device)
        return when {
            client != null && ACTION in client.services.value -> Route.Action
            link?.via == VIA_AP && link.host.isNotBlank() -> Route.Portal(link.host)
            else -> null
        }
    }

    sealed interface Route {
        data object Action : Route
        data class Portal(val host: String) : Route
    }

    /** What [move] did: [sent] when the device took the network, and a message for the user. */
    data class Outcome(val sent: Boolean, val message: String)

    /** Sends the new network. Never logs the password. */
    suspend fun move(device: String, ssid: String, password: String, web: Pair<String, String>): Outcome = withContext(Dispatchers.IO) {
        var sent = false
        val outcome = try {
            when (val r = route(device)) {
                Route.Action -> {
                    val client = live(device) ?: throw IOException("the connection just ended")
                    client.execute(ACTION, mapOf("ssid" to ssid, "password" to password))
                    sent = true
                    "Sent to $device. It now joins $ssid; it falls back to its own access point if it cannot."
                }
                is Route.Portal -> {
                    portal(r.host, ssid, password, web)
                    sent = true
                    "Saved on $device through its access point. It now joins $ssid."
                }
                null -> "Not possible right now: $device is not connected and the phone is not on its access point."
            }
        } catch (e: IOException) {
            "Failed: ${e.message}"
        } catch (e: IllegalArgumentException) {
            "Failed: ${e.message}"
        } catch (e: IllegalStateException) {
            "Failed: ${e.message}"
        }
        AppLog.i(TAG, "move to '$ssid': $outcome", device = device)
        Outcome(sent, outcome)
    }

    private fun live(device: String): EspHomeClient? =
        GuardState.clients[device]?.takeIf { it.ready.value && GuardState.status.value.online(device) }

    /** ESPHome's captive portal form; bound to the access point's network like every other socket to it. */
    private fun portal(host: String, ssid: String, password: String, web: Pair<String, String>) {
        Socket().use { s ->
            SocketRouting.prepare(s, host)
            s.connect(InetSocketAddress(host, PORTAL_PORT), TIMEOUT_MS)
            s.soTimeout = TIMEOUT_MS
            val auth = if (web.first.isNotEmpty()) {
                "Authorization: Basic " + Base64.getEncoder().encodeToString("${web.first}:${web.second}".toByteArray()) + "\r\n"
            } else {
                ""
            }
            val request = "GET ${portalPath(ssid, password)} HTTP/1.1\r\nHost: $host\r\n${auth}Connection: close\r\n\r\n"
            s.getOutputStream().apply { write(request.toByteArray()); flush() }
            val status = s.getInputStream().bufferedReader().readLine() ?: throw IOException("no answer from $host")
            val code = status.split(' ').getOrNull(1)?.toIntOrNull()
            if (!portalAccepted(code)) throw IOException("the device answered '$status'")
        }
    }

    /** A saved form is answered with 200, or by some firmware versions with a redirect back to the portal page. */
    internal fun portalAccepted(code: Int?): Boolean = code != null && code in HTTP_SUCCESS

    internal fun portalPath(ssid: String, password: String): String = "/wifisave?ssid=${enc(ssid)}&psk=${enc(password)}"

    private fun enc(v: String) = WebLogin.encode(v)
}
