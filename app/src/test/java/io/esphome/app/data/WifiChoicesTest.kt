package io.esphome.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class WifiChoicesTest {
    @Test
    fun `each network once, in source order, a known password filled in from a later source`() {
        val merged = WifiChoices.merge(
            listOf(WifiChoice("Home", "pw1", "last entered")),
            listOf(WifiChoice("Phone", "pw2", "settings")),
            listOf(WifiChoice("Cafe", null, "nearby"), WifiChoice("Home", null, "nearby")),
        )
        assertEquals(listOf("Home", "Phone", "Cafe"), merged.map { it.ssid })
        assertEquals("pw1", merged[0].password)
        val filled = WifiChoices.merge(listOf(WifiChoice("Phone", null, "nearby")), listOf(WifiChoice("Phone", "pw", "settings")))
        assertEquals(WifiChoice("Phone", "pw", "nearby, settings"), filled.single())
    }

    @Test
    fun `passwords never appear in toString`() =
        assertEquals("WifiChoice(ssid=Home, password=set, source=x)", WifiChoice("Home", "secret", "x").toString())
}
