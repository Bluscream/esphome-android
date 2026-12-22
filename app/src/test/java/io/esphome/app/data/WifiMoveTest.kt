package io.esphome.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class WifiMoveTest {
    @Test
    fun `portal path percent-encodes both values`() {
        assertEquals("/wifisave?ssid=My%20Net%26Co&psk=p%2Bw%3D%C3%A4", WifiMove.portalPath("My Net&Co", "p+w=ä"))
    }
}
