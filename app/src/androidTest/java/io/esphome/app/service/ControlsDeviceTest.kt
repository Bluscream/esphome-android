package io.esphome.app.service

import android.content.Context
import android.service.controls.Control
import android.service.controls.DeviceTypes
import android.service.controls.actions.BooleanAction
import android.service.controls.actions.CommandAction
import android.service.controls.actions.ControlAction
import android.service.controls.actions.FloatAction
import android.service.controls.templates.ControlTemplate
import android.service.controls.templates.RangeTemplate
import android.service.controls.templates.StatelessTemplate
import android.service.controls.templates.ToggleRangeTemplate
import android.service.controls.templates.ToggleTemplate
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.PendingCommand
import io.esphome.app.data.Repository
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Device Controls built with the real Android classes, which validate their arguments and throw on bad ones. */
@RunWith(AndroidJUnit4::class)
class ControlsDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val factory = ControlFactory(context)
    private val dev = "test-device"

    private fun device(vararg entities: Pair<EntityInfo, EntityState?>) = KnownDevice(
        dev, friendlyName = "Test",
        entities = entities.associate { it.first.key to it.first },
        states = entities.mapNotNull { (e, s) -> s?.let { e.key to it } }.toMap(),
    )

    private fun template(e: EntityInfo, s: EntityState?): ControlTemplate {
        val c = factory.stateful(device(e to s), e, online = true)
        assertEquals("built with an error for $e", Control.STATUS_OK, c.status)
        return c.controlTemplate
    }

    @Before
    fun clean() {
        listOf("devices.json", "queue.json", "alerts.json", "keys.json", "forgotten.json").forEach { File(context.filesDir, it).delete() }
        Repository.reload(context)
    }

    @After
    fun tearDown() = clean()

    @Test
    fun switchIsAToggle() {
        val e = EntityInfo(1, EntityKind.SWITCH, "relay", "Relay", false)
        val t = template(e, EntityState.Switch(1, true)) as ToggleTemplate
        assertTrue(t.isChecked)
        assertEquals(DeviceTypes.TYPE_SWITCH, ControlFactory.kindOf(e))
    }

    @Test
    fun lightIsAToggleWithBrightness() {
        val e = EntityInfo(1, EntityKind.LIGHT, "strip", "Strip", false)
        val t = template(e, EntityState.Light(1, on = true, brightness = 0.4f, red = 1f, green = 1f, blue = 1f, effect = "")) as ToggleRangeTemplate
        assertTrue(t.isChecked)
        assertEquals(40f, t.range.currentValue, 0.01f)
    }

    @Test
    fun numberWithBrokenLimitsStillBuilds() {
        val e = EntityInfo(1, EntityKind.NUMBER, "level", "Level", false, unit = "%", min = Float.NaN, max = -5f, step = 0f)
        val t = template(e, EntityState.Generic(1, false, mapOf("value" to "inf"))) as RangeTemplate
        assertTrue(t.minValue < t.maxValue)
        assertTrue(t.stepValue > 0f)
    }

    @Test
    fun coverWithPositionIsARange() {
        val e = EntityInfo(1, EntityKind.COVER, "blind", "Blind", false, features = setOf("position"))
        val t = template(e, EntityState.Generic(1, false, mapOf("position" to "0.25"))) as RangeTemplate
        assertEquals(25f, t.currentValue, 0.01f)
    }

    @Test
    fun coverWithoutPositionIsAToggle() {
        val e = EntityInfo(1, EntityKind.COVER, "gate", "Gate", false)
        val t = template(e, EntityState.Generic(1, false, mapOf("position" to "1"))) as ToggleTemplate
        assertTrue(t.isChecked)
    }

    @Test
    fun lockShowsLocked() {
        val e = EntityInfo(1, EntityKind.LOCK, "door", "Door", false)
        assertTrue((template(e, EntityState.Generic(1, false, mapOf("state" to "locked"))) as ToggleTemplate).isChecked)
    }

    @Test
    fun buttonIsStatelessAndDiagnosticButtonsAreHidden() {
        val e = EntityInfo(1, EntityKind.BUTTON, "ring", "Ring", false)
        assertTrue(template(e, null) is StatelessTemplate)
        assertNull(ControlFactory.kindOf(e.copy(diagnostic = true)))
        assertNull(ControlFactory.kindOf(EntityInfo(2, EntityKind.SENSOR, "temp", "Temp", false)))
    }

    @Test
    fun entityWithoutStateIsUnknownAndOfflineIsSaid() {
        val e = EntityInfo(1, EntityKind.SWITCH, "relay", "Relay", false)
        val c = factory.stateful(device(e to null), e, online = false)
        assertEquals(Control.STATUS_UNKNOWN, c.status)
        assertTrue(c.statusText.toString().startsWith("Offline"))
    }

    @Test
    fun idsRoundTripAndUnknownIdsAreNotFound() {
        val e = EntityInfo(1, EntityKind.SWITCH, "relay", "Relay", false)
        val d = device(e to null)
        val id = ControlFactory.controlId(d, e)
        assertEquals(d to e, ControlFactory.find(mapOf(dev to d), id))
        assertNull(ControlFactory.find(mapOf(dev to d), "$dev/nope"))
        assertNull(ControlFactory.find(mapOf(dev to d), "no-separator"))
        assertEquals(Control.STATUS_NOT_FOUND, factory.missing("$dev/nope").status)
    }

    @Test
    fun publisherListsOfferedEntitiesOnly() {
        val sw = EntityInfo(1, EntityKind.SWITCH, "relay", "Relay", false)
        val temp = EntityInfo(2, EntityKind.SENSOR, "temp", "Temp", false)
        val d = device(sw to null, temp to null)
        val offered = d.entities.values.filter { ControlFactory.kindOf(it) != null }.map { factory.stateless(d, it) }
        assertEquals(listOf("$dev/relay"), offered.map { it.controlId })
    }

    /** Actions on an offline device are queued, so the queue shows what the panel asked for. */
    @Test
    fun actionsBecomeQueuedCommands() {
        val entities = listOf(
            EntityInfo(1, EntityKind.SWITCH, "relay", "Relay", false),
            EntityInfo(2, EntityKind.COVER, "gate", "Gate", false),
            EntityInfo(3, EntityKind.NUMBER, "level", "Level", false, min = 0f, max = 10f, step = 1f),
            EntityInfo(4, EntityKind.BUTTON, "ring", "Ring", false),
            EntityInfo(5, EntityKind.LOCK, "door", "Door", false),
        )
        Repository.sessionEntities(dev, entities.associateBy { it.key })
        val service = EspControlsService()
        val results = mutableListOf<Int>()
        service.performControlAction("$dev/relay", BooleanAction("relay", true)) { results += it }
        service.performControlAction("$dev/gate", BooleanAction("gate", false)) { results += it }
        service.performControlAction("$dev/level", FloatAction("level", 7f)) { results += it }
        service.performControlAction("$dev/ring", CommandAction("ring")) { results += it }
        service.performControlAction("$dev/door", BooleanAction("door", true)) { results += it }
        service.performControlAction("$dev/missing", BooleanAction("missing", true)) { results += it }
        assertEquals(List(5) { ControlAction.RESPONSE_OK } + ControlAction.RESPONSE_FAIL, results)
        val q = Repository.queue.value
        assertTrue((q.single { it.objectId == "relay" } as PendingCommand.SetSwitch).on)
        val generic = q.filterIsInstance<PendingCommand.Generic>().associateBy { it.objectId }
        assertEquals("close", generic.getValue("gate").action)
        assertEquals("set" to "7", generic.getValue("level").action to generic.getValue("level").args["value"])
        assertEquals("lock", generic.getValue("door").action)
        assertTrue(q.any { it is PendingCommand.Press && it.objectId == "ring" })
    }
}
