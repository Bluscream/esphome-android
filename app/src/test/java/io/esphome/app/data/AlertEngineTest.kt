package io.esphome.app.data

import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertEngineTest {
    private val dev = "esphome-suitcase"
    private val entities = mapOf(
        1 to EntityInfo(1, EntityKind.SWITCH, "theft_alarm_armed", "Theft Alarm Armed", false),
        2 to EntityInfo(2, EntityKind.SWITCH, "buzzer", "Buzzer", false),
        3 to EntityInfo(3, EntityKind.BINARY_SENSOR, "esphome__suitcase__shock_sensor", "Shock Sensor", false),
        4 to EntityInfo(4, EntityKind.SENSOR, "temperature", "Temperature", false, unit = "°C"),
    )
    private val rules = DefaultAlerts.forDevice(dev, entities.values)

    private fun states(armed: Boolean, buzzer: Boolean, shock: Boolean) = mapOf(
        1 to EntityState.Switch(1, armed),
        2 to EntityState.Switch(2, buzzer),
        3 to EntityState.Binary(3, shock, false),
    )

    @Test
    fun defaultsReproduceTheSuitcaseAlarm() {
        assertEquals(2, rules.size)
        assertTrue(rules.all { it.alarm && it.onlyWhile == "theft_alarm_armed" && it.trigger == AlertTrigger.TURNS_ON })
    }

    @Test
    fun firesOnShockWhileArmed() {
        val e = AlertEngine()
        assertEquals(0, e.update(rules, entities, states(armed = true, buzzer = false, shock = false)).size)
        val events = e.update(rules, entities, states(armed = true, buzzer = false, shock = true))
        assertEquals(listOf("Shock Sensor turned on"), events.map { it.text })
    }

    @Test
    fun quietWhileDisarmed() {
        val e = AlertEngine()
        e.update(rules, entities, states(armed = false, buzzer = false, shock = false))
        assertEquals(0, e.update(rules, entities, states(armed = false, buzzer = true, shock = true)).size)
    }

    @Test
    fun firstSnapshotOnlyPrimes() {
        assertEquals(0, AlertEngine().update(rules, entities, states(armed = true, buzzer = true, shock = true)).size)
    }

    /** Regression (from the audit): a change during a link gap must fire on the next session, once. */
    @Test
    fun changeDuringLinkGapFiresOnceAfterReconnect() {
        val e = AlertEngine()
        e.update(rules, entities, states(armed = true, buzzer = false, shock = false))
        // New session: buzzer reported before the armed switch; held back, not swallowed.
        assertEquals(0, e.update(rules, entities, mapOf(2 to EntityState.Switch(2, true))).size)
        assertEquals(1, e.update(rules, entities, states(armed = true, buzzer = true, shock = false)).size)
        assertEquals(0, e.update(rules, entities, states(armed = true, buzzer = true, shock = false)).size)
    }

    @Test
    fun thresholdCrossingFiresOnlyWhenCrossing() {
        val rule = AlertRule(dev, "temperature", AlertTrigger.ABOVE, threshold = 30f)
        val e = AlertEngine()
        fun t(v: Float) = e.update(listOf(rule), entities, mapOf(4 to EntityState.Sensor(4, v, false))).size
        assertEquals(0, t(25f))
        assertEquals(0, t(29f))
        assertEquals(1, t(31f))
        assertEquals(0, t(35f))
        assertEquals(0, t(28f))
        assertEquals(1, t(32f))
    }

    @Test
    fun anyChangeDescribesValues() {
        val rule = AlertRule(dev, "temperature", AlertTrigger.ANY_CHANGE)
        val e = AlertEngine()
        e.update(listOf(rule), entities, mapOf(4 to EntityState.Sensor(4, 20f, false)))
        val events = e.update(listOf(rule), entities, mapOf(4 to EntityState.Sensor(4, 21.5f, false)))
        assertEquals(listOf("Temperature: 20.0 → 21.5 °C"), events.map { it.text })
    }

    /** Regression: two identical events in a row ("press", "press") only alerted once, as their value did not change. */
    @Test
    fun everyEventOccurrenceFires() {
        val doorbell = mapOf(5 to EntityInfo(5, EntityKind.EVENT, "doorbell", "Doorbell", false))
        val rule = AlertRule(dev, "doorbell", AlertTrigger.ANY_CHANGE)
        val press = mapOf(5 to EntityState.Generic(5, false, mapOf("value" to "press")))
        val e = AlertEngine()
        assertEquals(listOf("Doorbell: press"), e.update(listOf(rule), doorbell, press, reported = 5).map { it.text })
        assertEquals(1, e.update(listOf(rule), doorbell, press, reported = 5).size)
        // Another entity reporting must not replay the last event.
        assertEquals(0, e.update(listOf(rule), doorbell, press, reported = 4).size)
    }

    /** Regression: "Turns on" was the default for every non-sensor, although it can never fire for e.g. a select. */
    @Test
    fun triggersOfferedMatchWhatCanFire() {
        assertEquals(AlertTrigger.TURNS_ON, AlertTrigger.forKind(EntityKind.BINARY_SENSOR).first())
        assertEquals(listOf(AlertTrigger.ANY_CHANGE), AlertTrigger.forKind(EntityKind.SELECT))
        assertEquals(listOf(AlertTrigger.ANY_CHANGE), AlertTrigger.forKind(EntityKind.EVENT))
        assertTrue(AlertTrigger.ABOVE in AlertTrigger.forKind(EntityKind.NUMBER))
        assertTrue(AlertTrigger.forKind(EntityKind.BUTTON).isEmpty())
    }

    @Test
    fun turnsOffTrigger() {
        val rule = AlertRule(dev, "buzzer", AlertTrigger.TURNS_OFF)
        val e = AlertEngine()
        e.update(listOf(rule), entities, mapOf(2 to EntityState.Switch(2, true)))
        assertEquals(1, e.update(listOf(rule), entities, mapOf(2 to EntityState.Switch(2, false))).size)
    }

    @Test
    fun conditionMissingFromFirmwareIsIgnored() {
        val withoutArm = entities - 1
        val e = AlertEngine()
        e.update(rules, withoutArm, mapOf(2 to EntityState.Switch(2, false), 3 to EntityState.Binary(3, false, false)))
        assertEquals(1, e.update(rules, withoutArm, mapOf(2 to EntityState.Switch(2, false), 3 to EntityState.Binary(3, true, false))).size)
    }

    /**
     * Regression: a condition that exists but is not a switch never reports a switch state, so the rule was held
     * back for good and the alarm stayed silent.
     */
    @Test
    fun conditionThatIsNotASwitchIsIgnored() {
        val asSensor = entities + (1 to EntityInfo(1, EntityKind.BINARY_SENSOR, "theft_alarm_armed", "Theft Alarm Armed", false))
        fun states(shock: Boolean) = mapOf(1 to EntityState.Binary(1, false, false), 3 to EntityState.Binary(3, shock, false))
        val e = AlertEngine()
        e.update(rules, asSensor, states(shock = false))
        assertEquals(listOf("Shock Sensor turned on"), e.update(rules, asSensor, states(shock = true)).map { it.text })
    }

    /** Regression: the default rules took the first entity with a matching id as their condition, whatever its kind. */
    @Test
    fun defaultsTakeTheArmedSwitchNotALookalike() {
        val lookalike = mapOf(9 to EntityInfo(9, EntityKind.BINARY_SENSOR, "alarm_armed_status", "Alarm Armed Status", false))
        val found = DefaultAlerts.forDevice(dev, (lookalike + entities).values)
        assertEquals(2, found.size)
        assertTrue(found.all { it.onlyWhile == "theft_alarm_armed" })
        assertTrue(DefaultAlerts.forDevice(dev, lookalike.values).isEmpty())
    }

    @Test
    fun passwordTextChangeDoesNotShowTheValue() {
        val secret = mapOf(7 to EntityInfo(7, EntityKind.TEXT, "wifi_pw", "Wi-Fi password", false, features = setOf("password")))
        val rule = AlertRule(dev, "wifi_pw", AlertTrigger.ANY_CHANGE)
        val e = AlertEngine()
        e.update(listOf(rule), secret, mapOf(7 to EntityState.Text(7, "old-secret", false)))
        val text = e.update(listOf(rule), secret, mapOf(7 to EntityState.Text(7, "new-secret", false))).single().text
        assertEquals("Wi-Fi password changed", text)
    }
}
