package io.esphome.app.hotspot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IpParsingTest {
    /** Regression: the hotspot (wlan2) is invisible to NetworkInterface for apps; it is read from `ip addr` instead. */
    @Test
    fun parsesIpAddrOutputFromRedmi() {
        val out = """
            1: lo    inet 127.0.0.1/8 scope host lo\       valid_lft forever preferred_lft forever
            30: wlan0    inet 192.168.2.155/24 brd 192.168.2.255 scope global wlan0\       valid_lft forever
            41: tun1    inet 100.100.1.56/32 scope global tun1\       valid_lft forever preferred_lft forever
            44: wlan2    inet 10.42.93.201/24 brd 10.42.93.255 scope global wlan2\       valid_lft forever
        """.trimIndent()
        val nets = IpParsing.addresses(out)
        assertEquals(listOf("lo", "wlan0", "tun1", "wlan2"), nets.map { it.iface })
        assertEquals("10.42.93.201", nets[3].address.hostAddress)
        assertEquals(24, nets[3].prefix)
    }

    @Test
    fun parsesNeighboursAndDropsFailed() {
        val out = """
            10.42.93.50 lladdr ec:64:c9:c3:d8:19 REACHABLE
            10.42.93.77 lladdr 9c:54:d3:21:ae:3d STALE
            10.42.93.80  FAILED
            10.42.93.81 lladdr 11:22:33:44:55:66 FAILED
        """.trimIndent()
        val clients = IpParsing.neighbours(out)
        assertEquals(listOf("10.42.93.50", "10.42.93.77"), clients.map { it.ip })
        assertEquals("EC:64:C9:C3:D8:19", clients[0].mac)
        assertTrue(clients[0].looksLikeEsp)
        assertEquals(false, clients[1].looksLikeEsp)
    }

    @Test
    fun parsesNeighbourWithDevColumn() {
        val clients = IpParsing.neighbours("10.42.93.9 dev wlan2 lladdr b0:cb:d8:c1:4d:7c DELAY")
        assertEquals(HotspotClient("10.42.93.9", "B0:CB:D8:C1:4D:7C", "DELAY"), clients.single())
    }

    @Test
    fun subnetMatchingForSocketRouting() {
        val ap = IpParsing.ipv4("192.168.4.2")!!
        assertTrue(IpParsing.sameSubnet(ap, IpParsing.ipv4("192.168.4.1")!!, 24))
        assertTrue(!IpParsing.sameSubnet(ap, IpParsing.ipv4("192.168.5.1")!!, 24))
        assertTrue(IpParsing.sameSubnet(ap, IpParsing.ipv4("10.0.0.1")!!, 0))
        assertEquals(null, IpParsing.ipv4("esphome.local"))
        assertEquals(null, IpParsing.ipv4("1.2.3.256"))
    }

    @Test
    fun privateRanges() {
        fun p(h: String) = IpParsing.isPrivate(IpParsing.ipv4(h)!!)
        org.junit.Assert.assertTrue(p("192.168.2.128") && p("10.1.2.3") && p("172.16.0.1") && p("172.31.255.1"))
        org.junit.Assert.assertFalse(p("172.32.0.1") || p("8.8.8.8") || p("100.100.1.56"))
    }
}
