package io.esphome.app.ui

import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextLabelTest {
    @Test
    fun rowLabelIsTheFirstLineWithAnEllipsis() {
        assertEquals("short", shortLabel("short"))
        assertEquals("Chip: ESP8266…", shortLabel("Chip: ESP8266\nFlash: 4 MB"))
        assertEquals("abcdefghijklmnopqrstuvwx…", shortLabel("abcdefghijklmnopqrstuvwxyz"))
        assertEquals("trailing", shortLabel("trailing\n"))
    }

    @Test
    fun sheetGetsTheWholeTextButNeverAPassword() {
        val info = "Chip: ESP8266\nFlash: 4 MB\nReset: Hardware WDT"
        val sensor = EntityInfo(1, EntityKind.TEXT_SENSOR, "device_info", "Device Info", false)
        assertEquals(info, fullText(sensor, EntityState.Text(1, info, false)))
        val pw = EntityInfo(2, EntityKind.TEXT, "pw", "PW", false, features = setOf("password"))
        assertNull(fullText(pw, EntityState.Generic(2, false, mapOf("value" to "hunter2"))))
    }
}
