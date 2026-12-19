package io.esphome.app.esphome

import kotlinx.coroutines.flow.MutableStateFlow
import java.net.Socket

/**
 * Sends a socket out through the network that actually holds its target. Android routes an unbound socket over the
 * default network: on a Wi-Fi without internet (an ESPHome fallback access point, a travel router) that is still
 * mobile data or a VPN, and a connection to 192.168.4.1 then leaves through the wrong interface and times out.
 *
 * [binder] is installed by the app (it needs Android's ConnectivityManager); the default does nothing, so this
 * package stays plain JVM code for the unit tests.
 */
object SocketRouting {
    /** Binds and returns how the socket will leave (for the logs): "wlan0 (network 110)", "default route", … */
    @Volatile
    var binder: (Socket, String) -> String = { _, _ -> "default route" }

    /**
     * Set while a VPN that does not allow bypassing keeps sockets off a local Wi-Fi without internet (Android
     * answers the bind with EPERM): the device is then unreachable until the app is excluded from that VPN.
     */
    val blockedByVpn = MutableStateFlow(false)

    /**
     * Whether a refused bind means "a VPN forbids it" (EPERM). Every other errno, such as ENONET for a network
     * that just went away, is an ordinary failure and must not raise the VPN warning. [errno] is null when the
     * platform gave none; only then is the [message] searched.
     */
    fun vpnRefusal(errno: Int?, message: String?): Boolean = if (errno != null) errno == EPERM else "EPERM" in message.orEmpty()

    /** Linux `EPERM`; android.system.OsConstants is not usable in the JVM unit tests. */
    private const val EPERM = 1

    /** Call before `connect`; [host] is the address about to be connected to. */
    fun prepare(socket: Socket, host: String): String = binder(socket, host)
}
