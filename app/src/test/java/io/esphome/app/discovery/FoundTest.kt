package io.esphome.app.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoundTest {
    @Test
    fun sweepsEagerlyAtFirstThenOnlyNowAndThen() {
        assertEquals(listOf(0, 1, 2, 6, 12, 18), (0..20).filter { SearchPolicy.sweep(it) })
    }

    /** Regression (audit 2): the search ran at full cost with every device online, and its count never restarted. */
    @Test
    fun roundsIdleWhileAllOnlineAndStartOverWhenOneDrops() {
        val r = SearchPolicy.Rounds()
        assertEquals(listOf(true, true, true, false), List(4) { r.next(allOnline = false) })
        val idle = List(16) { r.next(allOnline = true) }
        assertEquals(listOf(7, 15), idle.indices.filter { idle[it] != null })
        assertEquals(false, idle[7])
        // A device dropped: eager again from the start.
        assertEquals(listOf(true, true, true), List(3) { r.next(allOnline = false) })
    }

    @Test
    fun blankMeansDiscover() {
        assertNull(Found.manual("  "))
    }

    @Test
    fun hostOnlyUsesDefaultPort() {
        assertEquals(Found("192.168.179.20", "manual address", 6053), Found.manual(" 192.168.179.20 "))
    }

    @Test
    fun hostAndPort() {
        assertEquals(Found("192.168.2.4", "manual address", 16053), Found.manual("192.168.2.4:16053"))
    }

    /** Regression: probes always went to port 6053, so a device on another port was never found. */
    @Test
    fun probeReadsTheNameOnTheGivenPort() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val device = kotlin.concurrent.thread(isDaemon = true) {
                server.accept().use { socket ->
                    val hello = byteArrayOf(1) + "esphome-suitcase\u0000AA:BB:CC:DD:EE:FF\u0000".encodeToByteArray()
                    socket.getOutputStream().write(byteArrayOf(1, 0, hello.size.toByte()) + hello)
                    socket.getOutputStream().flush()
                    // Until the probe hangs up.
                    val input = socket.getInputStream()
                    while (true) {
                        if (input.read() < 0) break
                    }
                }
            }
            val name = kotlinx.coroutines.runBlocking { probeName("127.0.0.1", server.localPort, PROBE_TIMEOUT_MS) }
            device.join(PROBE_TIMEOUT_MS.toLong())
            assertEquals("esphome-suitcase", name)
        }
    }

    @Test
    fun rejectsBadPort() {
        assertNull(Found.manual("host:abc"))
        assertNull(Found.manual("host:70000"))
    }

    private companion object {
        const val PROBE_TIMEOUT_MS = 2_000
    }
}
