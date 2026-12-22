package io.esphome.app.data

import io.esphome.app.esphome.EntityState
import io.esphome.app.service.DeviceLink
import io.esphome.app.service.GuardState
import io.esphome.app.service.Link
import io.esphome.app.service.Status
import io.esphome.app.ui.uptimeAt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [Repository] without files (never initialised, so nothing is written). */
class RepositorySessionTest {
    private val dev = "repo-session-test"

    @Before
    fun setUp() {
        AppLog.sink = AppLog.Sink { _, _, _, _, _ -> }
    }

    @After
    fun tearDown() {
        GuardState.update { Status() }
    }

    /** Regression (audit 1): an unauthenticated sighting replaced the address of a device with a live session. */
    @Test
    fun aSightingDoesNotMoveAConnectedDevice() {
        Repository.seen(dev, "10.0.0.5", "", "mDNS")
        GuardState.setDevice(DeviceLink(dev, Link.CONNECTED, host = "10.0.0.5"))
        Repository.seen(dev, "10.0.0.66", "", "mDNS", port = 1234)
        assertEquals("10.0.0.5", Repository.devices.value.getValue(dev).lastIp)
        assertEquals("10.0.0.5", GuardState.status.value.sessionHost(dev))

        GuardState.setDevice(DeviceLink(dev, Link.RETRYING, host = "10.0.0.5"))
        assertNull(GuardState.status.value.sessionHost(dev))
        Repository.seen(dev, "10.0.0.66", "", "mDNS")
        assertEquals("10.0.0.66", Repository.devices.value.getValue(dev).lastIp)
    }

    /** Regression (audit 5): live uptime counted from when the screen was drawn instead of when the value came in. */
    @Test
    fun statesRecordWhenTheyArrived() {
        assertNull(Repository.receivedAt(dev, KEY))
        val before = System.currentTimeMillis()
        Repository.sessionStates(dev, mapOf(KEY to EntityState.Sensor(KEY, 100f, false)))
        val first = Repository.receivedAt(dev, KEY)
        assertNotNull(first)
        assertTrue(first!! >= before)
        // The same value again (conflated flow re-emitting the map) is not a new arrival.
        Thread.sleep(SLEEP_MS)
        Repository.sessionStates(dev, mapOf(KEY to EntityState.Sensor(KEY, 100f, false)))
        assertEquals(first, Repository.receivedAt(dev, KEY))
    }

    @Test
    fun uptimeCountsOnFromArrival() {
        assertEquals(105L, uptimeAt(100f, receivedAt = 1_000, now = 6_000))
        // A clock that moved back never counts down.
        assertEquals(100L, uptimeAt(100f, receivedAt = 6_000, now = 1_000))
    }

    private companion object {
        const val KEY = 7
        const val SLEEP_MS = 5L
    }
}
