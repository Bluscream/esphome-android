package io.esphome.app.hotspot

import io.esphome.app.data.AppLog
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import io.esphome.app.esphome.SocketRouting
import java.net.Inet4Address
import java.net.NetworkInterface

/** An interface with an IPv4 address, e.g. the hotspot's `ap0`/`swlan0` or the Wi-Fi client `wlan0`. */
data class HotspotResult(val ok: Boolean, val message: String)

data class LocalNet(val iface: String, val address: Inet4Address, val prefix: Int)

class Hotspot(private val context: Context) {
    /** The interface the hotspot serves on, or null when no hotspot is up. */
    fun current(): LocalNet? {
        val stationIfaces = stationInterfaces()
        val all = ipv4Interfaces()
        val found = all.firstOrNull { net -> net.iface !in stationIfaces && HOTSPOT_IFACE.matches(net.iface) }
        AppLog.d(TAG, "interfaces=${all.map { it.iface }} wifiClient=$stationIfaces hotspot=${found?.iface}")
        return found
    }

    /** The Wi-Fi client network the phone itself is on (home Wi-Fi), if any. */
    fun station(): LocalNet? {
        val names = stationInterfaces()
        return ipv4Interfaces().firstOrNull { it.iface in names }
    }

    /**
     * Starts a 2.4 GHz WPA2 hotspot with the configured SSID (ESP8266/ESP32 only speak 2.4 GHz). Needs Shizuku.
     * Uses real tethering (shares mobile data, works as `shell`); falls back to `cmd wifi start-softap`, which
     * user builds allow only when Shizuku runs as root.
     */
    fun start(ssid: String, password: String): HotspotResult {
        // Reported, not thrown: this is reached from a button and from the guard's keep-alive loop.
        if (ssid.isBlank()) return HotspotResult(false, "Set a hotspot SSID in Settings first.")
        if (password.length !in MIN_WPA2_LEN..MAX_WPA2_LEN) {
            return HotspotResult(false, "The hotspot password must be $MIN_WPA2_LEN to $MAX_WPA2_LEN characters.")
        }
        val tetherError = tethering { ShizukuTethering.start(ssid, password) }
        if (tetherError == null) return HotspotResult(true, "Hotspot started (tethering)")
        // The password comes in on stdin rather than in the `sh -c` text. `cmd wifi start-softap` has no stdin
        // option, so it is still an argument of that short-lived `cmd` process (visible only to shell and root).
        val r = ShizukuShell.run("IFS= read -r p; cmd wifi start-softap ${ShizukuShell.quote(ssid)} wpa2 \"\$p\" -b 2", stdin = password)
        return if (r.ok) {
            HotspotResult(true, "Hotspot started (local only, no internet sharing)")
        } else {
            HotspotResult(false, "Tethering: $tetherError; softap: ${r.stderr.lineSequence().firstOrNull() ?: r.stdout}")
        }
    }

    fun stop(): HotspotResult {
        val tetherError = tethering { ShizukuTethering.stop() }
        // A softap started by the fallback is not a tethering session; stopping it is harmless when none runs.
        val softap = ShizukuShell.run("cmd wifi stop-softap")
        return if (tetherError == null || softap.ok) HotspotResult(true, "Hotspot stopped") else HotspotResult(false, tetherError)
    }

    private inline fun tethering(block: () -> String?): String? = try {
        block()
    } catch (e: ReflectiveOperationException) {
        AppLog.w(TAG, "tethering call failed", e)
        (e.cause ?: e).message ?: e.javaClass.simpleName
    } catch (e: RuntimeException) {
        // Hidden APIs called by reflection through a remote binder: a missing service, a refused call, a changed
        // signature or a dead Shizuku all end up here, and each just means "tethering did not work".
        AppLog.w(TAG, "tethering unavailable", e)
        e.message ?: e.javaClass.simpleName
    }

    private fun stationInterfaces(): Set<String> = WifiTracker.interfaces(context)

    /** Gateways of the Wi-Fi networks the phone is a client of (see [WifiTracker.gateways]). */
    fun stationGateways(): List<String> {
        WifiTracker.interfaces(context)
        return WifiTracker.gateways()
    }

    /** Devices on the hotspot, from the kernel neighbour table. Needs Shizuku; empty without it. */
    fun clients(net: LocalNet): List<HotspotClient> {
        if (ShizukuShell.status() != ShizukuStatus.READY) return emptyList()
        val result = ShizukuShell.run("ip neigh show dev ${ShizukuShell.quote(net.iface)}")
        return if (result.ok) IpParsing.neighbours(result.stdout) else emptyList()
    }

    /**
     * Android hides tethering interfaces (the hotspot's wlanN/apN) from NetworkInterface for normal apps, so they
     * are read through Shizuku when it is available; without it only the app-visible interfaces are known.
     */
    private fun ipv4Interfaces(): List<LocalNet> {
        if (ShizukuShell.status() == ShizukuStatus.READY) {
            val result = ShizukuShell.run("ip -4 -o addr show")
            if (result.ok) return IpParsing.addresses(result.stdout).filter { it.iface != "lo" }
        }
        return visibleInterfaces()
    }

    private fun visibleInterfaces(): List<LocalNet> = try {
        // Null when the device has no interfaces at all.
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.flatMap { nif ->
            nif.interfaceAddresses.mapNotNull { a ->
                (a.address as? Inet4Address)?.let { LocalNet(nif.name, it, a.networkPrefixLength.toInt()) }
            }
        }
    } catch (e: java.net.SocketException) {
        AppLog.w(TAG, "cannot list network interfaces", e)
        emptyList()
    }

    companion object {
        private const val TAG = "ESPHomeHotspot"

        /** WPA2-PSK passphrase length limits. */
        const val MIN_WPA2_LEN = 8
        const val MAX_WPA2_LEN = 63
        private val HOTSPOT_IFACE = Regex("^(ap|swlan|softap|wlan)\\d+$")
    }
}

/**
 * Interfaces of the Wi-Fi networks the device is a client of. The default network is no use here: with a VPN
 * (Tailscale) it is the tunnel, which even reports the Wi-Fi transport of its underlying network.
 */
internal object WifiTracker {
    private val ifaces = java.util.concurrent.ConcurrentHashMap<Network, String>()
    private val links = java.util.concurrent.ConcurrentHashMap<Network, LinkProperties>()
    private val localOnly: MutableSet<Network> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Networks Android validated (reached the internet through): a home router there is never a device. */
    private val validated: MutableSet<Network> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var registered = false
    private val primed = java.util.concurrent.CountDownLatch(1)

    fun interfaces(context: Context): Set<String> {
        if (!registered) register(context.applicationContext)
        return ifaces.filterKeys { it !in localOnly }.values.toSet()
    }

    /**
     * Networks are reported asynchronously after registering. Without this one-time wait the first answer is
     * empty, the home Wi-Fi's wlan0 is then taken for the hotspot, and its neighbours get probed as "clients".
     * With no Wi-Fi network at all there is nothing to report, and the wait runs its full [PRIME_MS] once.
     */
    private fun awaitFirstReport() {
        if (primed.await(PRIME_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            // A second Wi-Fi network (station plus the device's own hotspot) follows within milliseconds.
            Thread.sleep(SETTLE_MS)
        }
    }

    /**
     * A device access point the app requested itself ([io.esphome.app.service.ApWatcher]). It carries no INTERNET
     * capability, so the general callback never reports it; sockets to its subnet must still be bound to it.
     */
    fun addRequested(network: Network, lp: LinkProperties) {
        links[network] = lp
    }

    fun removeRequested(network: Network) {
        links.remove(network)
        // Whatever refused binding to it is gone with it; the next refused bind raises the warning again.
        SocketRouting.blockedByVpn.value = false
    }

    /** The Wi-Fi network whose subnet holds [host] (an IPv4 literal), if any. */
    fun networkFor(host: String): Network? {
        val ip = IpParsing.ipv4(host) ?: return null
        return links.entries.firstOrNull { (_, lp) ->
            lp.linkAddresses.any { la ->
                val a = la.address as? Inet4Address ?: return@any false
                IpParsing.sameSubnet(a.address, ip, la.prefixLength)
            }
        }?.key ?: if (IpParsing.isPrivate(ip)) routedWifi() else null
    }

    /**
     * A private address in no Wi-Fi subnet is usually another subnet of the same home (IoT and main LAN behind
     * one router): reach it through the Wi-Fi's router, not mobile data, which can never get there. Only a
     * Wi-Fi with a default route qualifies; device access points the app requested are local-only and left out.
     */
    private fun routedWifi(): Network? = links.entries.firstOrNull { (n, lp) ->
        n !in localOnly && lp.routes.any { it.isDefaultRoute && it.gateway is Inet4Address }
    }?.key

    /**
     * IPv4 gateways of Wi-Fi client networks without internet: on an ESPHome fallback access point that is the
     * device itself. Validated networks (home Wi-Fi) are left out, so the home router is not tried as a device.
     */
    fun gateways(): List<String> = links.filterKeys { it !in localOnly && it !in validated }.values.flatMap { lp ->
        lp.routes.filter { it.isDefaultRoute }.mapNotNull { (it.gateway as? Inet4Address)?.hostAddress }
    }.distinct()

    private fun bind(socket: java.net.Socket, host: String): String {
        val network = networkFor(host) ?: return "default route (no Wi-Fi subnet holds $host)"
        val iface = links[network]?.interfaceName ?: "?"
        return try {
            network.bindSocket(socket)
            SocketRouting.blockedByVpn.value = false
            "$iface (network $network)"
        } catch (e: java.io.IOException) {
            // EPERM: this app is inside a VPN that is not bypassable, which forbids picking another network.
            // bindSocket wraps every errno in an ErrnoException, so its presence alone says nothing.
            if (SocketRouting.vpnRefusal((e.cause as? android.system.ErrnoException)?.errno, e.message)) SocketRouting.blockedByVpn.value = true
            // The network went away in between; the unbound socket still gets its chance.
            AppLog.d("ESPHomeHotspot", "cannot bind to the Wi-Fi network: ${e.message}")
            "default route (binding to $iface refused: ${e.message})"
        }
    }

    private const val PRIME_MS = 1_500L
    private const val SETTLE_MS = 200L

    private fun isLocalOnly(caps: NetworkCapabilities): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK)

    @Synchronized
    private fun register(context: Context) {
        if (registered) return
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // A default NetworkRequest carries NOT_VPN, so tunnels are never reported.
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                // From Android 15 the device's own hotspot is a Wi-Fi network too, marked LOCAL_NETWORK.
                if (isLocalOnly(caps)) localOnly.add(network) else localOnly.remove(network)
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) validated.add(network) else validated.remove(network)
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                lp.interfaceName?.let { ifaces[network] = it }
                links[network] = lp
                primed.countDown()
            }

            override fun onLost(network: Network) {
                ifaces.remove(network)
                links.remove(network)
                localOnly.remove(network)
                validated.remove(network)
                SocketRouting.blockedByVpn.value = false
            }
        })
        SocketRouting.binder = ::bind
        awaitFirstReport()
        registered = true
    }
}
