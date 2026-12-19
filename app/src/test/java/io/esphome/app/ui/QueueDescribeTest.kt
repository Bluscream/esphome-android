package io.esphome.app.ui

import io.esphome.app.data.PendingCommand
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QueueDescribeTest {
    private val dev = "esphome-suitcase"

    /** Regression: Settings listed queued changes with every argument, so a lock code typed into a masked field was shown in clear. */
    @Test
    fun aQueuedLockCodeIsNotShown() {
        val text = describe(PendingCommand.Generic(dev, "door", "unlock", mapOf("code" to "4711"), 1), EntityInfo(1, EntityKind.LOCK, "door", "Door", false))
        assertFalse(text, "4711" in text)
        assertEquals("unlock code ••••••", text)
    }

    @Test
    fun aQueuedPasswordTextIsNotShown() {
        val entity = EntityInfo(2, EntityKind.TEXT, "wifi_password", "Wi-Fi Password", false, features = setOf("password"))
        val text = describe(PendingCommand.Generic(dev, "wifi_password", "set", mapOf("value" to "hunter2-secret"), 1), entity)
        assertFalse(text, "hunter2-secret" in text)
    }

    @Test
    fun ordinaryValuesAreShown() {
        val number = EntityInfo(3, EntityKind.NUMBER, "volume", "Volume", false)
        assertEquals("set value 7", describe(PendingCommand.Generic(dev, "volume", "set", mapOf("value" to "7"), 1), number))
        assertEquals("set position position 0.5", describe(PendingCommand.Generic(dev, "blind", "set_position", mapOf("position" to "0.5"), 1), null))
        assertEquals("turn on", describe(PendingCommand.SetSwitch(dev, "buzzer", true, 1), null))
    }
}
