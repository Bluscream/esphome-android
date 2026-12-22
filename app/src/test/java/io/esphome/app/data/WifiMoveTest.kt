package io.esphome.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class WifiMoveTest {
    @Test
    fun `portal path percent-encodes both values`() {
        assertEquals("/wifisave?ssid=My%20Net%26Co&psk=p%2Bw%3D%C3%A4", WifiMove.portalPath("My Net&Co", "p+w=ä"))
    }

    /** Regression (audit 13): a portal answering the save with a redirect was reported as a failure. */
    @Test
    fun `portal accepts ok and redirects only`() {
        assertEquals(listOf(true, true, true, false, false, false), listOf(200, 302, 303, 401, 500, null).map { WifiMove.portalAccepted(it) })
    }
}
