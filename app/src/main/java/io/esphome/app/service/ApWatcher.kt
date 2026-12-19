package io.esphome.app.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.util.Log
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

    /** The last request ended without finding the access point (out of range, refused, wrong password). */
    @Volatile var unavailable = false
        private set

    @Synchronized
    fun hold(ssid: String, password: String) {
        if (requested == ssid && !unavailable) return
        release()
        val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                WifiTracker.addRequested(network, lp)
                gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
                    ?: lp.linkAddresses.firstNotNullOfOrNull { la -> (la.address as? Inet4Address)?.let { gatewayGuess(it) } }
                Log.i(TAG, "joined $ssid, device at $gateway")
            }

            override fun onLost(network: Network) {
                WifiTracker.removeRequested(network)
                gateway = null
                Log.i(TAG, "left $ssid")
            }

            override fun onUnavailable() {
                unavailable = true
            }
        }
        requested = ssid
        unavailable = false
        callback = cb
        try {
            cm.requestNetwork(request, cb, REQUEST_TIMEOUT_MS)
        } catch (e: SecurityException) {
            Log.w(TAG, "cannot request $ssid: ${e.message}")
            unavailable = true
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "cannot request $ssid: ${e.message}")
            unavailable = true
        }
    }

    @Synchronized
    fun release() {
        callback?.let { runCatchingUnregister(it) }
        callback = null
        requested = null
        gateway = null
        unavailable = false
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

        /** ESPHome's default AP SSID is the node name, cut to Wi-Fi's 32 bytes. */
        fun ssidFor(deviceName: String): String = deviceName.take(MAX_SSID)

        private const val MAX_SSID = 32
    }
}
