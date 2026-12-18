package dev.bluscream.suitcase.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WifiQrTest {
    @Test
    fun buildsStandardPayload() {
        assertEquals("WIFI:T:WPA;S:blu-phone;P:secret123;;", wifiQrPayload("blu-phone", "secret123"))
    }

    @Test
    fun escapesSpecialCharacters() {
        assertEquals("""WIFI:T:WPA;S:a\;b;P:p\:w\,\"x\\;;""", wifiQrPayload("a;b", """p:w,"x\"""))
    }
}
