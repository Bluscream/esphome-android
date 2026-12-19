package io.esphome.app.data

import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.Rgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    /** Regression: queued commands are logged, and a password-mode text entity's value is an argument. */
    @Test
    fun genericCommandHidesArgumentValuesWhenPrinted() {
        val cmd = PendingCommand.Generic("dev", "wifi_password", "set", mapOf("value" to "hunter2-secret"), 0)
        assertTrue("value" in cmd.toString())
        assertTrue("hunter2-secret" !in cmd.toString())
    }

    /** Regression: a device that refused a mistyped default key stayed "needs its API key" after the key was fixed. */
    @Test
    fun changedDefaultKeyRetriesDevicesWithoutTheirOwnKey() {
        Repository.defaultKeyInUse("typo")
        Repository.markNeedsKey("retry-me")
        Repository.markNeedsKey("has-own-key")
        Repository.setDeviceKey("has-own-key", "its-own")
        Repository.markNeedsKey("has-own-key")
        Repository.defaultKeyInUse("typo")
        assertTrue("retry-me" in Repository.needsKey.value)
        Repository.defaultKeyInUse("fixed")
        assertTrue("retry-me" !in Repository.needsKey.value)
        assertTrue("has-own-key" in Repository.needsKey.value)
    }

    /** Regression: "Forget this device" left its API key and alert rules behind. */
    @Test
    fun forgetRemovesKeyRulesAndQueue() {
        Repository.setDeviceKey("gone", "secret")
        Repository.setAlert("gone", "door", AlertRule("gone", "door", AlertTrigger.ANY_CHANGE))
        Repository.forget("gone")
        assertEquals(null, Repository.keyFor("gone"))
        assertTrue(Repository.alerts.value.none { it.device == "gone" })
    }

    /**
     * Regression: a threshold typed as "NaN" or "1e40" made org.json throw while saving the rules, on the main
     * thread, and again on every later save.
     */
    @Test
    fun nonFiniteThresholdSurvivesJson() {
        val rules = listOf(
            AlertRule(dev, "temperature", AlertTrigger.ABOVE, threshold = Float.NaN),
            AlertRule(dev, "humidity", AlertTrigger.BELOW, threshold = Float.POSITIVE_INFINITY),
            AlertRule(dev, "pressure", AlertTrigger.ABOVE, threshold = 30.5f),
        )
        val (back, _) = JsonCodec.alerts(JsonCodec.alerts(rules, emptySet()))
        assertEquals(listOf(0f, 0f, 30.5f), back.map { it.threshold })
        assertEquals(rules.map { it.objectId }, back.map { it.objectId })
    }

    /**
     * Regression: a Keystore failure escaped from sealing and from opening the device keys, which crashed the app
     * at start, in the settings UI or in the guard. A plain JVM has no AndroidKeyStore at all, the same failure.
     */
    @Test
    fun anUnusableKeystoreIsReportedNotThrown() {
        assertEquals(null, SecretBox.seal("secret"))
        assertEquals(null, SecretBox.open("aXY=:ZGF0YQ=="))
    }

    @Test
    fun brokenJsonIsSkippedNotFatal() {
        assertEquals(emptyList<PendingCommand>(), JsonCodec.queue("not json"))
        assertEquals(1, JsonCodec.queue("""[{"t":"press","device":"d","objectId":"b"},{"t":"nope","device":"d","objectId":"x"}]""").size)
    }

    @Test
    fun lockCodesNeverReachTheQueueFile() {
        val q = listOf(
            PendingCommand.Generic(dev, "door", "unlock", mapOf("code" to "1234"), 1),
            PendingCommand.Generic(dev, "door", "lock", emptyMap(), 2),
        )
        val json = JsonCodec.queue(q)
        assertTrue("1234" !in json)
        assertEquals(listOf(q[1]), JsonCodec.queue(json))
    }

    @Test
    fun passwordTextNeverReachesTheFiles() {
        val pw = EntityInfo(9, EntityKind.TEXT, "wifi_pw", "Wi-Fi password", false, features = setOf("password"))
        val plain = EntityInfo(10, EntityKind.TEXT, "label", "Label", false)
        val d = KnownDevice(
            dev, entities = mapOf(9 to pw, 10 to plain),
            states = mapOf(9 to EntityState.Generic(9, false, mapOf("value" to "hunter2")), 10 to EntityState.Generic(10, false, mapOf("value" to "hello"))),
        )
        val devicesJson = JsonCodec.devices(listOf(d))
        assertTrue("hunter2" !in devicesJson)
        assertTrue("hello" in devicesJson)
        val q = listOf(
            PendingCommand.Generic(dev, "wifi_pw", "set", mapOf("value" to "hunter3"), 1),
            PendingCommand.Generic(dev, "label", "set", mapOf("value" to "hi"), 2),
        )
        val queueJson = JsonCodec.queue(q, mapOf(dev to d))
        assertTrue("hunter3" !in queueJson)
        assertEquals(listOf(q[1]), JsonCodec.queue(queueJson))
    }
}
