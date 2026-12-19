package io.esphome.app.service

import io.esphome.app.esphome.EspHomeClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardStateTest {
    private fun client() = EspHomeClient("127.0.0.1", ByteArray(32), "test")

    @Test
    fun aSessionEndedOnPurposeIsReportedOnce() {
        GuardState.startSession("once", client())
        GuardState.endSession("once")
        assertTrue(GuardState.endedOnPurpose("once"))
        assertFalse(GuardState.endedOnPurpose("once"))
        assertFalse("once" in GuardState.clients)
    }

    @Test
    fun endingWithoutASessionLeavesNoMark() {
        GuardState.endSession("idle")
        assertFalse(GuardState.endedOnPurpose("idle"))
    }

    /**
     * Regression: a session that was cancelled (new settings) right after being ended on purpose never read its
     * mark, so the device's next session took it over and its real connection loss went unreported.
     */
    @Test
    fun aMarkNobodyReadDoesNotPassToTheNextSession() {
        GuardState.startSession("stale", client())
        GuardState.endSession("stale")
        GuardState.startSession("stale", client())
        assertFalse(GuardState.endedOnPurpose("stale"))
        GuardState.endSession("stale")
    }

    /** Regression: a forgotten device kept its "connected" link and was still counted as online. */
    @Test
    fun forgetDropsTheLink() {
        GuardState.startSession("gone", client())
        GuardState.setDevice(DeviceLink("gone", Link.CONNECTED))
        GuardState.forget("gone")
        assertFalse("gone" in GuardState.status.value.devices)
        assertFalse("gone" in GuardState.clients)
        GuardState.endedOnPurpose("gone")
    }
}
