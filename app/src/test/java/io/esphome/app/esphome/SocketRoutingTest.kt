package io.esphome.app.esphome

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocketRoutingTest {
    /**
     * Regression (audit 4): Android wraps every failed bind in an ErrnoException, and its mere presence was taken
     * for "a VPN blocks this Wi-Fi", so a network that had just gone away (ENONET) raised the VPN warning.
     */
    @Test
    fun onlyEpermIsAVpnRefusal() {
        assertTrue(SocketRouting.vpnRefusal(1, "Binding socket to network 110 failed: EPERM (Operation not permitted)"))
        assertFalse(SocketRouting.vpnRefusal(64, "Binding socket to network 110 failed: ENONET (Machine is not on the network)"))
        // With an errno the text is not consulted.
        assertFalse(SocketRouting.vpnRefusal(64, "EPERM"))
        assertTrue(SocketRouting.vpnRefusal(null, "bind failed: EPERM (Operation not permitted)"))
        assertFalse(SocketRouting.vpnRefusal(null, "Socket is connected"))
        assertFalse(SocketRouting.vpnRefusal(null, null))
    }
}
