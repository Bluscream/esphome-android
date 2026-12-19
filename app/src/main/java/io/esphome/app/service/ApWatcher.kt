package io.esphome.app.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import io.esphome.app.data.AppLog
import io.esphome.app.hotspot.WifiTracker
import java.net.Inet4Address

/**
 * Joins an offline device's own fallback access point (ESPHome names it like the device) as a private, local-only
 * network through [WifiNetworkSpecifier]. Unlike joining it in the Wi-Fi settings, Android keeps such a network up
 * while it is requested: no captive-portal or no-internet disconnect, and the phone's normal Wi-Fi and mobile data
 * stay as they are. The first time per access point Android asks the user to allow it and remembers the answer.
 *
 * One access point at a time. [hold] is called from the service loop with the SSID wanted now (or null).
 */
class ApWatcher(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** The SSID currently requested, or null. */
    @Volatile var requested: String? = null
        private set

    /** Joined and has an address: the device's gateway address (192.168.4.1 by default), else null. */
    @Volatile var gateway: String? = null
        private set

    /**
     * The request needs renewing: it ended without finding the access point (out of range, refused, wrong
     * password), the joined network was lost (Android does not rejoin a specifier network by itself), or it has
     * neither joined nor failed for longer than the request's own timeout.
     */
    val unavailable: Boolean
        get() = failed || requested != null && gateway == null && System.currentTimeMillis() - since > STUCK_MS

    @Volatile private var failed = false
    @Volatile private var since = 0L

    @Synchronized
    fun hold(ssid: String, password: String) {
        if (requested == ssid && !unavailable) return
        if (requested != null) {
            val why = if (failed) "it ended (not found, refused or lost)" else "it neither joined nor failed within ${STUCK_MS / 1000} s"
            AppLog.i(TAG, "renewing the request for $requested: $why")
        }
        release()
        val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                AppLog.i(TAG, "Android joined $ssid (network $network)")
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                AppLog.d(TAG, "$ssid capabilities: $caps")
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                WifiTracker.addRequested(network, lp)
                gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
                    ?: lp.linkAddresses.firstNotNullOfOrNull { la -> (la.address as? Inet4Address)?.let { gatewayGuess(it) } }
                AppLog.i(
                    TAG,
                    "$ssid link: ${lp.interfaceName} ${lp.linkAddresses.joinToString()} routes ${lp.routes.joinToString { it.toString() }}; device at $gateway",
                )
            }

            override fun onLost(network: Network) {
                WifiTracker.removeRequested(network)
                gateway = null
                failed = true
                AppLog.i(TAG, "lost $ssid")
            }

            override fun onUnavailable() {
                failed = true
                AppLog.i(TAG, "$ssid not joined within ${REQUEST_TIMEOUT_MS / 1000} s: not in range, not approved or the password is wrong")
            }
        }
        requested = ssid
        failed = false
        since = System.currentTimeMillis()
        callback = cb
        AppLog.i(TAG, "requesting $ssid")
        try {
            cm.requestNetwork(request, cb, REQUEST_TIMEOUT_MS)
        } catch (e: SecurityException) {
            AppLog.w(TAG, "cannot request $ssid: ${e.message}")
            failed = true
        } catch (e: IllegalArgumentException) {
            AppLog.w(TAG, "cannot request $ssid: ${e.message}")
            failed = true
        }
    }

    @Synchronized
    fun release() {
        callback?.let { runCatchingUnregister(it) }
        callback = null
        requested = null
        gateway = null
        failed = false
    }

    private fun runCatchingUnregister(cb: ConnectivityManager.NetworkCallback) {
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (_: IllegalArgumentException) {
            // Already released by the system after a timeout.
        }
    }

    /** ESPHome's access point is x.y.z.1 of its /24 when the route carries no gateway. */
    private fun gatewayGuess(own: Inet4Address): String {
        val b = own.address
        return "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}.1"
    }

    companion object {
        private const val TAG = "ESPHomeAp"
        private const val REQUEST_TIMEOUT_MS = 30_000
        private const val STUCK_MS = REQUEST_TIMEOUT_MS + 15_000L

        /** ESPHome's default AP SSID is the node name, cut to Wi-Fi's 32 bytes. */
        fun ssidFor(deviceName: String): String = deviceName.take(MAX_SSID)

        private const val MAX_SSID = 32
    }
}
