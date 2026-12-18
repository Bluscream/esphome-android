package dev.bluscream.suitcase.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeCacheTest {
    private val mac = "EC:64:C9:C3:D8:19"

    @Test
    fun namedClientIsProbedOnce() {
        val cache = ProbeCache()
        assertTrue(cache.shouldProbe(mac))
        cache.record(mac, "esphome-suitcase")
        assertFalse(cache.shouldProbe(mac))
        assertEquals("esphome-suitcase", cache.name(mac))
    }

    /** Regression: one unanswered probe (the ESP's API was not listening yet) used to hide its name for good. */
    @Test
    fun silentClientIsAskedAgainBeforeGivingUp() {
        val cache = ProbeCache(maxMisses = 3)
        cache.record(mac, null)
        assertTrue(cache.shouldProbe(mac))
        cache.record(mac, "esphome-suitcase")
        assertEquals("esphome-suitcase", cache.name(mac))

        val other = "AA:BB:CC:00:00:01"
        repeat(3) { cache.record(other, null) }
        assertFalse(cache.shouldProbe(other))
        assertNull(cache.name(other))
    }

    @Test
    fun clientThatLeftIsProbedAfreshOnReturn() {
        val cache = ProbeCache(maxMisses = 1)
        cache.record(mac, "esphome-suitcase")
        cache.record("AA:BB:CC:00:00:01", null)
        cache.retain(emptySet())
        assertNull(cache.name(mac))
        assertTrue(cache.shouldProbe(mac))
        assertTrue(cache.shouldProbe("AA:BB:CC:00:00:01"))
    }
}
