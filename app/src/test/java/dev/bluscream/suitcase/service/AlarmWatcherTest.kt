package dev.bluscream.suitcase.service

import dev.bluscream.suitcase.esphome.EntityInfo
import dev.bluscream.suitcase.esphome.EntityKind
import dev.bluscream.suitcase.esphome.EntityState
import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmWatcherTest {
    private val entities = mapOf(
        1 to EntityInfo(1, EntityKind.SWITCH, "theft_alarm_armed", "Theft Alarm Armed", false),
        2 to EntityInfo(2, EntityKind.SWITCH, "buzzer", "Buzzer", false),
        3 to EntityInfo(3, EntityKind.BINARY_SENSOR, "esphome__suitcase__shock_sensor", "Shock Sensor", false),
    )

    private fun states(armed: Boolean, buzzer: Boolean, shock: Boolean) = mapOf(
        1 to EntityState.Switch(1, armed),
        2 to EntityState.Switch(2, buzzer),
        3 to EntityState.Binary(3, shock, false),
    )

    @Test
    fun firesOnShockWhileArmed() {
        val w = AlarmWatcher()
        assertEquals(emptyList<String>(), w.update(entities, states(armed = true, buzzer = false, shock = false)))
        assertEquals(listOf("Shock detected"), w.update(entities, states(armed = true, buzzer = false, shock = true)))
    }

    @Test
    fun staysQuietWhenDisarmed() {
        val w = AlarmWatcher()
        w.update(entities, states(armed = false, buzzer = false, shock = false))
        assertEquals(emptyList<String>(), w.update(entities, states(armed = false, buzzer = false, shock = true)))
    }

    @Test
    fun firstSnapshotOnlyPrimes() {
        val w = AlarmWatcher()
        assertEquals(emptyList<String>(), w.update(entities, states(armed = true, buzzer = true, shock = true)))
    }

    /** Regression: the watcher used to be reset per session, so an alarm that began during a link gap was never reported. */
    @Test
    fun firesForAlarmThatStartedWhileDisconnected() {
        val w = AlarmWatcher()
        w.update(entities, states(armed = true, buzzer = false, shock = false))
        // Reconnect: the new session delivers states one at a time, buzzer before the armed switch.
        assertEquals(emptyList<String>(), w.update(entities, mapOf(2 to EntityState.Switch(2, true))))
        assertEquals(
            listOf("Buzzer sounding"),
            w.update(entities, mapOf(2 to EntityState.Switch(2, true), 1 to EntityState.Switch(1, true))),
        )
    }

    @Test
    fun doesNotRefireOnReconnectWithAlarmAlreadyReported() {
        val w = AlarmWatcher()
        w.update(entities, states(armed = true, buzzer = false, shock = false))
        assertEquals(listOf("Buzzer sounding"), w.update(entities, states(armed = true, buzzer = true, shock = false)))
        // Same picture again from a fresh session: nothing new.
        assertEquals(emptyList<String>(), w.update(entities, mapOf(1 to EntityState.Switch(1, true))))
        assertEquals(emptyList<String>(), w.update(entities, states(armed = true, buzzer = true, shock = false)))
    }

    @Test
    fun firesAgainForEachNewShock() {
        val w = AlarmWatcher()
        w.update(entities, states(armed = true, buzzer = false, shock = false))
        assertEquals(listOf("Shock detected"), w.update(entities, states(armed = true, buzzer = false, shock = true)))
        assertEquals(emptyList<String>(), w.update(entities, states(armed = true, buzzer = false, shock = false)))
        assertEquals(listOf("Shock detected"), w.update(entities, states(armed = true, buzzer = false, shock = true)))
    }

    @Test
    fun firesOnBuzzerStart() {
        val w = AlarmWatcher()
        w.update(entities, states(armed = true, buzzer = false, shock = false))
        assertEquals(listOf("Buzzer sounding"), w.update(entities, states(armed = true, buzzer = true, shock = false)))
    }

    @Test
    fun ignoresStatesBeforeTheyArrive() {
        val w = AlarmWatcher()
        assertEquals(emptyList<String>(), w.update(entities, emptyMap()))
        assertEquals(emptyList<String>(), w.update(entities, states(armed = true, buzzer = false, shock = true)))
    }
}
