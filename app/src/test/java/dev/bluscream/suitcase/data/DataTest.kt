package dev.bluscream.suitcase.data

import dev.bluscream.suitcase.esphome.EntityInfo
import dev.bluscream.suitcase.esphome.EntityKind
import dev.bluscream.suitcase.esphome.EntityState
import dev.bluscream.suitcase.esphome.Rgb
import org.junit.Assert.assertEquals
import org.junit.Test

class DataTest {
    private val dev = "esphome-suitcase"

    @Test
    fun switchKeepsOnlyLatest() {
        var q = emptyList<PendingCommand>()
        q = QueueLogic.enqueue(q, PendingCommand.SetSwitch(dev, "theft_alarm_armed", true, 1))
        q = QueueLogic.enqueue(q, PendingCommand.SetSwitch(dev, "theft_alarm_armed", false, 2))
        assertEquals(listOf(PendingCommand.SetSwitch(dev, "theft_alarm_armed", false, 2)), q)
    }

    @Test
    fun pressesAreKeptIndividually() {
        var q = emptyList<PendingCommand>()
        q = QueueLogic.enqueue(q, PendingCommand.Press(dev, "buzz", 1))
        q = QueueLogic.enqueue(q, PendingCommand.Press(dev, "buzz", 2))
        assertEquals(2, q.size)
    }

    @Test
    fun lightChangesMergeFieldByField() {
        var q = emptyList<PendingCommand>()
        q = QueueLogic.enqueue(q, PendingCommand.SetLight(dev, "rgb_led_strip", on = true, brightness = 0.5f, createdAt = 1))
        q = QueueLogic.enqueue(q, PendingCommand.SetLight(dev, "rgb_led_strip", rgb = Rgb(1f, 0f, 0f), createdAt = 2))
        assertEquals(
            listOf(PendingCommand.SetLight(dev, "rgb_led_strip", on = true, brightness = 0.5f, rgb = Rgb(1f, 0f, 0f), createdAt = 2)),
            q,
        )
    }

    @Test
    fun sameEntityOnOtherDeviceIsSeparate() {
        var q = emptyList<PendingCommand>()
        q = QueueLogic.enqueue(q, PendingCommand.SetSwitch(dev, "buzzer", true, 1))
        q = QueueLogic.enqueue(q, PendingCommand.SetSwitch("other", "buzzer", true, 1))
        assertEquals(2, q.size)
        assertEquals(1, QueueLogic.forDevice(q, dev).size)
    }

    @Test
    fun queueRoundTripsThroughJson() {
        val q = listOf(
            PendingCommand.SetSwitch(dev, "buzzer", true, 10),
            PendingCommand.Press(dev, "buzz", 11),
            PendingCommand.SetLight(dev, "rgb_led_strip", on = true, brightness = 0.25f, rgb = Rgb(0f, 1f, 0.5f), effect = "None", createdAt = 12),
            PendingCommand.SetLight(dev, "status_led__d4_", on = false, createdAt = 13),
        )
        assertEquals(q, JsonCodec.queue(JsonCodec.queue(q)))
    }

    @Test
    fun devicesRoundTripThroughJson() {
        val d = KnownDevice(
            name = dev, friendlyName = "ESPHome (Suitcase)", mac = "EC:64:C9:C3:D8:19", model = "d1_mini",
            version = "2026.12.1", lastIp = "10.42.93.205", lastSeen = 123, webPort = 80, foundVia = "hotspot client",
            entities = mapOf(
                1 to EntityInfo(1, EntityKind.SWITCH, "theft_alarm_armed", "Theft Alarm Armed", false),
                2 to EntityInfo(2, EntityKind.LIGHT, "rgb_led_strip", "RGB LED Strip", false, effects = listOf("Strobe")),
                3 to EntityInfo(3, EntityKind.SENSOR, "uptime", "Uptime", true, unit = "s", decimals = 0),
            ),
            states = mapOf(
                1 to EntityState.Switch(1, true),
                2 to EntityState.Light(2, true, 0.5f, 1f, 0f, 0f, "Strobe"),
                3 to EntityState.Sensor(3, 42f, false),
            ),
        )
        assertEquals(listOf(d), JsonCodec.devices(JsonCodec.devices(listOf(d))))
    }

    /** Regression: org.json throws on NaN, which a sensor without a reading reports; saving the registry crashed. */
    @Test
    fun nonFiniteReadingsSurviveJson() {
        val d = KnownDevice(
            name = dev,
            states = mapOf(
                1 to EntityState.Sensor(1, Float.NaN, false),
                2 to EntityState.Sensor(2, Float.POSITIVE_INFINITY, false),
                3 to EntityState.Light(3, true, Float.NaN, 1f, 0f, 0f, ""),
            ),
        )
        val back = JsonCodec.devices(JsonCodec.devices(listOf(d))).single()
        assertEquals(EntityState.Sensor(1, Float.NaN, false), back.states[1])
        assertEquals(EntityState.Sensor(2, Float.NaN, false), back.states[2])
        assertEquals(EntityState.Light(3, true, 1f, 1f, 0f, 0f, ""), back.states[3])
    }

    @Test
    fun brokenJsonIsSkippedNotFatal() {
        assertEquals(emptyList<PendingCommand>(), JsonCodec.queue("not json"))
        assertEquals(1, JsonCodec.queue("""[{"t":"press","device":"d","objectId":"b"},{"t":"nope","device":"d","objectId":"x"}]""").size)
    }
}
