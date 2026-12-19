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
    @Volatile
    var binder: (Socket, String) -> Unit = { _, _ -> }

    /**
     * Set while a VPN that does not allow bypassing keeps sockets off a local Wi-Fi without internet (Android
     * answers the bind with EPERM): the device is then unreachable until the app is excluded from that VPN.
     */
    val blockedByVpn = MutableStateFlow(false)

    /** Call before `connect`; [host] is the address about to be connected to. */
    fun prepare(socket: Socket, host: String) = binder(socket, host)
}
