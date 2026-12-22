package io.esphome.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UptimeAndLogTest {
    @Test
    fun `durations`() {
        assertEquals("0m 09s", formatDuration(9))
        assertEquals("1h 01m 01s", formatDuration(3661))
        assertEquals("2d 3h 04m", formatDuration(2 * 86_400 + 3 * 3600 + 4 * 60 + 5))
    }

    @Test
    fun `log lines split into date, time and text, old lines without a year too`() {
        assertEquals(Triple("2026-12-22 16:01:02", "16:01:02", "esp hello"), splitLogLine("2026-12-22 16:01:02 esp hello"))
        assertEquals(Triple("12-22 16:01:02", "16:01:02", "x"), splitLogLine("12-22 16:01:02 x"))
        assertEquals(Triple("", "", "no stamp"), splitLogLine("no stamp"))
    }
}
