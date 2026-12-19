package io.esphome.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLoginTest {
    @Test
    fun noLoginKeepsThePlainLink() {
        assertEquals("http://10.0.0.5/", WebLogin().url("10.0.0.5", 80))
        assertEquals("http://10.0.0.5:8080/", WebLogin().url("10.0.0.5", 8080))
    }

    @Test
    fun loginIsPercentEncodedIntoTheLink() {
        assertEquals("http://admin:p%40ss%3Aw%2Fo%20rd@10.0.0.5/", WebLogin("admin", "p@ss:w/o rd").url("10.0.0.5", 80))
        assertEquals("http://admin@10.0.0.5:81/", WebLogin("admin", "").url("10.0.0.5", 81))
        assertEquals("http://b%C3%A4r:x@h/", WebLogin("bär", "x").url("h", 80))
    }

    @Test
    fun passwordNeverInToString() {
        assertTrue("secret" !in WebLogin("admin", "secret").toString())
    }
}
