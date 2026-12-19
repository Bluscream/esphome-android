package io.esphome.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.esphome.app.esphome.DeviceInfo
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Storage on a real device: the files the registry writes, read back the way a fresh process would ([Repository.reload]).
 * Runs in the debug app (`io.esphome.app.debug`), so the release app's data is never touched.
 */
@RunWith(AndroidJUnit4::class)
class RepositoryDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val files = listOf("devices.json", "queue.json", "alerts.json", "keys.json", "forgotten.json")
    private val dev = "test-device"
    private val armed = EntityInfo(1, EntityKind.SWITCH, "alarm_armed", "Alarm Armed", false)
    private val shock = EntityInfo(2, EntityKind.BINARY_SENSOR, "shock_sensor", "Shock", false)
    private val door = EntityInfo(3, EntityKind.LOCK, "door", "Door", false)

    @Before
    fun clean() {
        files.forEach { File(context.filesDir, it).delete() }
        Repository.reload(context)
    }

    @After
    fun tearDown() = clean()

    private fun file(name: String) = File(context.filesDir, name).readText()

    @Test
    fun deviceAndEntitiesSurviveARestart() {
        Repository.sessionDevice(DeviceInfo(dev, "Test", "AA:BB", "2026.12.1", "esp8266"), "10.0.0.5", "mDNS")
        Repository.sessionEntities(dev, mapOf(1 to armed, 2 to shock))
        Repository.sessionStates(dev, mapOf(1 to EntityState.Switch(1, true)))
        Repository.flushState()
        Repository.reload(context)
        val d = Repository.devices.value[dev]
        assertNotNull(d)
        assertEquals("10.0.0.5", d!!.lastIp)
        assertEquals(setOf(1, 2), d.entities.keys)
        assertEquals(EntityState.Switch(1, true), d.states[1])
    }

    @Test
    fun statesOfRemovedEntitiesArePruned() {
        Repository.sessionEntities(dev, mapOf(1 to armed, 2 to shock))
        Repository.sessionStates(dev, mapOf(1 to EntityState.Switch(1, true), 2 to EntityState.Binary(2, false, false)))
        Repository.sessionEntities(dev, mapOf(1 to armed))
        assertEquals(setOf(1), Repository.devices.value[dev]!!.states.keys)
    }

    @Test
    fun deviceKeyIsStoredSealedAndReadBack() {
        val key = "dGVzdC1rZXktdGhhdC1pcy0zMi1ieXRlcy1sb25nISE="
        Repository.setDeviceKey(dev, key)
        val raw = file("keys.json")
        assertFalse("key in plain text: $raw", key in raw)
        assertTrue(raw.contains("\"sealed\""))
        Repository.reload(context)
        assertEquals(key, Repository.keyFor(dev))
        Repository.clearDeviceKey(dev)
        Repository.reload(context)
        assertNull(Repository.keyFor(dev))
    }

    @Test
    fun plainKeysFromAnOlderVersionAreMigrated() {
        val key = "b2xkLWtleS1mcm9tLWJlZm9yZS1zZWFsaW5nLWV4aXN0cw=="
        File(context.filesDir, "keys.json").writeText("""{"keys":{"$dev":"$key"},"needsKey":[],"defaultKeyTag":""}""")
        Repository.reload(context)
        assertEquals(key, Repository.keyFor(dev))
        assertFalse(key in file("keys.json"))
    }

    @Test
    fun needsKeySurvivesARestart() {
        Repository.markNeedsKey(dev)
        Repository.reload(context)
        assertTrue(dev in Repository.needsKey.value)
    }

    @Test
    fun queueSurvivesARestartButLockCodesDoNot() {
        Repository.enqueue(PendingCommand.SetSwitch(dev, "alarm_armed", true, 1))
        Repository.enqueue(PendingCommand.Generic(dev, "door", "unlock", mapOf("code" to "4711"), 2))
        assertEquals(2, Repository.queue.value.size)
        assertFalse("4711" in file("queue.json"))
        Repository.reload(context)
        assertEquals(listOf(PendingCommand.SetSwitch(dev, "alarm_armed", true, 1)), Repository.queue.value)
    }

    @Test
    fun defaultAlertsAreAppliedOnceAndSurviveARestart() {
        Repository.initAlerts(dev, listOf(armed, shock))
        assertEquals(1, Repository.alerts.value.count { it.device == dev })
        Repository.setAlert(dev, "shock_sensor", null)
        Repository.reload(context)
        Repository.initAlerts(dev, listOf(armed, shock))
        // Removed by the user: a restart must not bring the default back.
        assertEquals(0, Repository.alerts.value.count { it.device == dev })
    }

    @Test
    fun forgetDropsEverythingAboutTheDevice() {
        Repository.sessionEntities(dev, mapOf(1 to armed, 2 to shock, 3 to door))
        Repository.setDeviceKey(dev, "dGVzdC1rZXktdGhhdC1pcy0zMi1ieXRlcy1sb25nISE=")
        Repository.initAlerts(dev, listOf(armed, shock))
        Repository.enqueue(PendingCommand.SetSwitch(dev, "alarm_armed", true, 1))
        Repository.enqueue(PendingCommand.SetSwitch("other", "alarm_armed", true, 1))
        Repository.forget(dev)
        Repository.reload(context)
        assertNull(Repository.devices.value[dev])
        assertNull(Repository.keyFor(dev))
        assertTrue(Repository.alerts.value.none { it.device == dev })
        assertEquals(listOf("other"), Repository.queue.value.map { it.device })
        // Stays forgotten across a restart: a live session or discovery cannot write it back.
        assertTrue(dev in Repository.forgotten.value)
        Repository.sessionEntities(dev, mapOf(1 to armed))
        Repository.seen(dev, "10.0.0.9", "", "mDNS")
        assertNull(Repository.devices.value[dev])
        Repository.unforget(dev)
        Repository.reload(context)
        assertTrue(dev !in Repository.forgotten.value)
        // Allowed back and found again, it gets the default rules again.
        Repository.initAlerts(dev, listOf(armed, shock))
        assertEquals(1, Repository.alerts.value.count { it.device == dev })
    }

    @Test
    fun corruptFilesLoadAsEmpty() {
        files.forEach { File(context.filesDir, it).writeText("{not json") }
        Repository.reload(context)
        assertTrue(Repository.devices.value.isEmpty())
        assertTrue(Repository.queue.value.isEmpty())
        assertNull(Repository.keyFor(dev))
    }

    @Test
    fun secretBoxRejectsForeignText() {
        assertNull(SecretBox.open("not:sealed"))
        assertNull(SecretBox.open("garbage"))
        assertEquals("hello", SecretBox.seal("hello")?.let { SecretBox.open(it) })
    }
}
