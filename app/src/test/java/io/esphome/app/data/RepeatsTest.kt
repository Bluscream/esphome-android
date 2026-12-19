package io.esphome.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression (audit 4): every discovery round logged the same failed probe, gateway attempt and access point
 * request again, which pushed everything else out of the capped app log within hours.
 */
class RepeatsTest {
    @Test
    fun sameOutcomeIsNewsOnlyOnce() {
        val r = Repeats()
        assertFalse(r.known("192.168.2.1:6053"))
        assertTrue(r.isNew("192.168.2.1:6053", "refused"))
        assertFalse(r.isNew("192.168.2.1:6053", "refused"))
        assertTrue(r.known("192.168.2.1:6053"))
        // Another address, and another way of failing, are both news.
        assertTrue(r.isNew("192.168.2.7:6053", "refused"))
        assertTrue(r.isNew("192.168.2.1:6053", "timed out"))
        assertFalse(r.isNew("192.168.2.1:6053", "timed out"))
    }

    @Test
    fun aSuccessMakesTheNextFailureNewsAgain() {
        val r = Repeats()
        r.isNew("kitchen", "not joined")
        r.forget("kitchen")
        assertFalse(r.known("kitchen"))
        assertTrue(r.isNew("kitchen", "not joined"))
    }

    @Test
    fun staysBounded() {
        val r = Repeats(capacity = 4)
        repeat(100) { r.isNew("host-$it", "refused") }
        assertEquals(4, (0 until 100).count { r.known("host-$it") })
        // A key that is already recorded does not empty the others.
        assertFalse(r.isNew("host-99", "refused"))
        assertTrue(r.known("host-98"))
    }
}
