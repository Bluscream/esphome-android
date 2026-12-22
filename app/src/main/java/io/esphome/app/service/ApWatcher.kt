package io.esphome.app.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import androidx.core.content.edit
import io.esphome.app.data.AppLog
import io.esphome.app.data.Repeats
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
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Access points Android has joined for the app before, so the user approved them. Only these are asked for in
     * the background: for any other one Android shows its "searching for device" dialog on every request, over
     * whatever app is open, which must only happen when the user asked for it ([GuardState.joinAp]).
     */
    fun approved(ssid: String): Boolean = ssid in prefs.getStringSet(KEY_APPROVED, emptySet()).orEmpty()

    private fun markApproved(ssid: String) {
        val set = prefs.getStringSet(KEY_APPROVED, emptySet()).orEmpty()
        if (ssid !in set) prefs.edit { putStringSet(KEY_APPROVED, set + ssid) }
    }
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

    /** The joined network, to take it out of [WifiTracker] again; guarded by this. */
    private var network: Network? = null

    /**
     * An access point that is not there is the normal case for a device that is simply switched off, and it is
     * asked for again every round: only the first such outcome per access point goes to the app's own log.
     */
    private val outcomes = Repeats()

    @Synchronized
    fun hold(ssid: String, password: String) {
        if (requested == ssid && !unavailable) return
        requested?.let { old ->
            // An ended request already said why (lost, not joined); only a stuck one is news here.
            if (failed) {
                AppLog.d(TAG, "renewing the request for $old: it ended (not found, refused or lost)")
            } else {
                note(old, "stuck", "renewing the request for $old: it neither joined nor failed within ${STUCK_MS / 1000} s")
            }
        }
        release()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = ifCurrent(this) {
                outcomes.forget(ssid)
                markApproved(ssid)
                AppLog.i(TAG, "Android joined $ssid (network $network)")
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                AppLog.d(TAG, "$ssid capabilities: $caps")
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = ifCurrent(this) {
                this@ApWatcher.network = network
                WifiTracker.addRequested(network, lp)
                gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
                    ?: lp.linkAddresses.firstNotNullOfOrNull { la -> (la.address as? Inet4Address)?.let { gatewayGuess(it) } }
                AppLog.i(
                    TAG,
                    "$ssid link: ${lp.interfaceName} ${lp.linkAddresses.joinToString()} routes ${lp.routes.joinToString { it.toString() }}; device at $gateway",
                )
            }

            override fun onLost(network: Network) = ifCurrent(this) {
                WifiTracker.removeRequested(network)
                this@ApWatcher.network = null
                gateway = null
                failed = true
                AppLog.i(TAG, "lost $ssid")
            }

            override fun onUnavailable() = ifCurrent(this) {
                failed = true
                val secs = (System.currentTimeMillis() - since) / 1000
                // At once (well before the timeout) means Android refused it outright, e.g. while the phone's own
                // hotspot runs; after the timeout the access point was not found, approved or accepted.
                val why = if (secs < REQUEST_TIMEOUT_MS / 1000 - 1) "refused by Android after $secs s (is the phone's hotspot on?)" else
                    "not joined within ${REQUEST_TIMEOUT_MS / 1000} s: not in range, not approved or the password is wrong"
                note(ssid, "not joined", "$ssid $why")
            }
        }
        requested = ssid
        failed = false
        since = System.currentTimeMillis()
        callback = cb
        if (outcomes.known(ssid)) AppLog.d(TAG, "requesting $ssid") else AppLog.i(TAG, "requesting $ssid")
        try {
            // Built in here: the builder itself throws IllegalArgumentException for a passphrase that is not ASCII.
            val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            cm.requestNetwork(request, cb, REQUEST_TIMEOUT_MS)
        } catch (e: SecurityException) {
            refused(ssid, e)
        } catch (e: IllegalArgumentException) {
            refused(ssid, e)
        }
    }

    private fun refused(ssid: String, e: RuntimeException) {
        failed = true
        note(ssid, "refused: ${e.message}", "cannot request $ssid: ${e.message}")
    }

    private fun note(ssid: String, outcome: String, text: String) =
        if (outcomes.isNew(ssid, outcome)) AppLog.i(TAG, text) else AppLog.d(TAG, text)

    /**
     * Callbacks arrive on Android's connectivity thread. One already under way when its request is released must
     * not write its access point's state (gateway, failure, tracked network) over that of the request made since.
     */
    private fun ifCurrent(cb: ConnectivityManager.NetworkCallback, block: () -> Unit): Unit = synchronized(this) {
        if (callback === cb) block()
    }

    @Synchronized
    fun release() {
        callback?.let { runCatchingUnregister(it) }
        callback = null
        // No onLost follows an unregistered callback: left in, sockets to the access point's subnet (192.168.4.x,
        // the same for every device) would keep being bound to a network that no longer exists.
        network?.let { WifiTracker.removeRequested(it) }
        network = null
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
        private const val PREFS = "ap_watcher"
        private const val KEY_APPROVED = "approved"
        private const val REQUEST_TIMEOUT_MS = 30_000
        private const val STUCK_MS = REQUEST_TIMEOUT_MS + 15_000L

        /** ESPHome's default AP SSID is the node name, cut to Wi-Fi's 32 bytes. */
        fun ssidFor(deviceName: String): String = deviceName.take(MAX_SSID)

        private const val MAX_SSID = 32
    }
}
