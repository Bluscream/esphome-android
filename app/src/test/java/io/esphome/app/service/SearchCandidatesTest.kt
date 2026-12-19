package io.esphome.app.service

import io.esphome.app.data.KnownDevice
import io.esphome.app.discovery.Found
import io.esphome.app.hotspot.HotspotClient
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchCandidatesTest {
    /** Regression: the fixed address was reduced to its host, so `host:port` was probed and connected on 6053. */
    @Test
    fun theFixedAddressKeepsItsPort() {
        val manual = Found.manual("192.168.2.4:16053")
        assertEquals(listOf(Found("192.168.2.4", "manual address", 16053)), searchCandidates(emptyList(), emptyList(), manual))
    }

    @Test
    fun espClientsComeFirstThenKnownAddresses() {
        val clients = listOf(
            ClientInfo(HotspotClient("10.0.0.7", "AA:AA:AA:00:00:01", "REACHABLE"), null),
            ClientInfo(HotspotClient("10.0.0.8", "EC:64:C9:00:00:02", "REACHABLE"), null),
        )
        val known = listOf(KnownDevice("a", lastIp = "10.0.0.9", foundVia = "mDNS"), KnownDevice("b"), KnownDevice("c", lastIp = "10.0.0.10"))
        assertEquals(
            listOf(
                Found("10.0.0.8", "hotspot client"), Found("10.0.0.7", "hotspot client"),
                Found("10.0.0.9", "mDNS"), Found("10.0.0.10", "last address"),
            ),
            searchCandidates(clients, known, null),
        )
    }
}
