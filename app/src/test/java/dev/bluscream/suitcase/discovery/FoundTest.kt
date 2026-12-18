package dev.bluscream.suitcase.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoundTest {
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

    @Test
    fun rejectsBadPort() {
        assertNull(Found.manual("host:abc"))
        assertNull(Found.manual("host:70000"))
    }
}
