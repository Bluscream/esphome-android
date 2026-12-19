package io.esphome.app.esphome

import io.esphome.app.data.AlertEngine
import io.esphome.app.data.AlertRule
import io.esphome.app.data.AlertTrigger
import io.esphome.app.data.JsonCodec
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.PendingCommand
import io.esphome.app.data.QueueLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Field numbers from api.proto (aioesphomeapi v46.35.1); messages are built here the way the firmware sends them. */
class ExtendedEntitiesTest {
    private fun list(type: Int, w: ProtoWriter) = Messages.entity(type, w.fixed32(2, KEY).string(3, "Thing").toByteArray())!!
    private fun state(type: Int, w: ProtoWriter) = Messages.state(type, w.fixed32(1, KEY).toByteArray()) as EntityState.Generic

    @Test
    fun number() {
        val e = list(49, ProtoWriter().float(6, 10f).float(7, 30f).float(8, 0.5f).string(11, "°C").uint(12, 2))
        assertEquals(EntityKind.NUMBER, e.kind)
        assertEquals(10f, e.min)
        assertEquals(30f, e.max)
        assertEquals("°C", e.unit)
        assertTrue("slider" in e.features)
        assertEquals("21.5", state(50, ProtoWriter().float(2, 21.5f))["value"])
        val (type, payload) = ExtendedEntities.command(EntityKind.NUMBER, KEY, "set", mapOf("value" to "22"))!!
        assertEquals(51, type)
        assertEquals(22f, ProtoFields(payload).float(2))
        assertEquals(KEY, ProtoFields(payload).fixed32(1))
    }

    @Test
    fun selectAndText() {
        val e = list(52, ProtoWriter().string(6, "low").string(6, "high"))
        assertEquals(listOf("low", "high"), e.options)
        assertEquals("high", state(53, ProtoWriter().string(2, "high"))["value"])
        val (type, payload) = ExtendedEntities.command(EntityKind.SELECT, KEY, "set", mapOf("value" to "low"))!!
        assertEquals(54, type)
        assertEquals("low", ProtoFields(payload).string(2))
        assertEquals(99, ExtendedEntities.command(EntityKind.TEXT, KEY, "set", mapOf("value" to "hi"))!!.first)
    }

    /**
     * Regression: the firmware writes repeated enums unpacked, one tag per element (api_pb2.cpp encodes
     * supported_modes with encode_uint32_force in a loop). Only the last mode and preset used to survive.
     */
    @Test
    fun climateUnpackedModesAndPresets() {
        // field 7 (modes) as tag 0x38 + value, three times; field 16 (presets) as tag 0x80 0x01 + value, twice.
        val bytes = ProtoWriter().fixed32(2, KEY).string(3, "Thermostat").toByteArray() +
            byteArrayOf(0x38, 0, 0x38, 3, 0x38, 6, 0x80.toByte(), 1, 1, 0x80.toByte(), 1, 5)
        val e = Messages.entity(46, bytes)!!
        assertEquals(listOf("off", "heat", "auto"), e.modes)
        assertEquals(listOf("home", "eco"), e.options)
    }

    @Test
    fun climateTwoPointFromFeatureFlags() {
        assertTrue("two_point" in list(46, ProtoWriter().uint(27, 4)).features)
        assertTrue("two_point" in list(46, ProtoWriter().uint(27, 2)).features)
        assertTrue("two_point" !in list(46, ProtoWriter().uint(27, 1)).features)
    }

    /** Regression: an infinite value threw NumberFormatException on the reader thread and ended the session. */
    @Test
    fun nonFiniteNumbersDecode() {
        assertEquals("inf", state(50, ProtoWriter().float(2, Float.POSITIVE_INFINITY))["value"])
        assertEquals("-inf", ExtendedEntities.num(Float.NEGATIVE_INFINITY))
        assertEquals("nan", state(50, ProtoWriter().float(2, Float.NaN))["value"])
    }

    /** The packed form (what standard proto3 encoders send) stays supported. */
    @Test
    fun climatePackedModes() {
        // field 7, wire type 2, length 3, values off(0) heat(3) auto(6)
        val bytes = ProtoWriter().fixed32(2, KEY).string(3, "Thermostat").toByteArray() + byteArrayOf(0x3A, 3, 0, 3, 6)
        val e = Messages.entity(46, bytes)!!
        assertEquals(EntityKind.CLIMATE, e.kind)
        assertEquals(listOf("off", "heat", "auto"), e.modes)
        val s = state(47, ProtoWriter().uint(2, 3).float(3, 19.5f).float(4, 21f).uint(8, 3))
        assertEquals("heat", s["mode"])
        assertEquals("21", s["target"])
        assertEquals("heating", s["action"])
        val (type, payload) = ExtendedEntities.command(EntityKind.CLIMATE, KEY, "set_target", mapOf("target" to "22.5"))!!
        assertEquals(48, type)
        val f = ProtoFields(payload)
        assertTrue(f.bool(4))
        assertEquals(22.5f, f.float(5))
        val mode = ProtoFields(ExtendedEntities.command(EntityKind.CLIMATE, KEY, "set_mode", mapOf("value" to "cool"))!!.second)
        assertTrue(mode.bool(2))
        assertEquals(2L, mode.uint(3))
    }

    @Test
    fun fanCoverValveLock() {
        val fan = list(14, ProtoWriter().bool(5, true).bool(6, true).uint(8, 3).string(12, "sleep"))
        assertEquals(setOf("oscillation", "speed"), fan.features)
        assertEquals(3f, fan.max)
        val fs = state(23, ProtoWriter().bool(2, true).uint(6, 2))
        assertEquals("true", fs["on"])
        assertEquals("2", fs["speed"])
        val speed = ProtoFields(ExtendedEntities.command(EntityKind.FAN, KEY, "set_speed", mapOf("speed" to "2"))!!.second)
        assertTrue(speed.bool(10))
        assertEquals(2L, speed.uint(11))

        val cover = list(13, ProtoWriter().bool(6, true).bool(12, true))
        assertEquals(setOf("position", "stop"), cover.features)
        assertEquals("opening", state(22, ProtoWriter().float(3, 0.5f).uint(5, 1))["operation"])
        assertTrue(ProtoFields(ExtendedEntities.command(EntityKind.COVER, KEY, "stop", emptyMap())!!.second).bool(8))

        val valve = ProtoFields(ExtendedEntities.command(EntityKind.VALVE, KEY, "set_position", mapOf("position" to "0.3"))!!.second)
        assertTrue(valve.bool(2))
        assertEquals(0.3f, valve.float(3))

        assertEquals("locked", state(59, ProtoWriter().uint(2, 1))["state"])
        assertEquals(1L, ProtoFields(ExtendedEntities.command(EntityKind.LOCK, KEY, "lock", emptyMap())!!.second).uint(2))
        assertNull(ExtendedEntities.command(EntityKind.LOCK, KEY, "fly", emptyMap()))
    }

    @Test
    fun dateTimeUpdateEvent() {
        assertEquals("2026-12-18", state(101, ProtoWriter().uint(3, 2026).uint(4, 12).uint(5, 18))["value"])
        assertEquals("07:05:00", state(104, ProtoWriter().uint(3, 7).uint(4, 5))["value"])
        val d = ProtoFields(ExtendedEntities.command(EntityKind.DATE, KEY, "set", mapOf("value" to "2027-01-02"))!!.second)
        assertEquals(listOf(2027L, 1L, 2L), listOf(d.uint(2), d.uint(3), d.uint(4)))
        val u = state(117, ProtoWriter().string(6, "2026.12.1").string(7, "2027.1.0"))
        assertEquals("2027.1.0", u["latest"])
        assertEquals(1L, ProtoFields(ExtendedEntities.command(EntityKind.UPDATE, KEY, "install", emptyMap())!!.second).uint(2))
        assertEquals("pressed", state(108, ProtoWriter().string(2, "pressed"))["value"])
    }

    @Test
    fun genericStatesAndCommandsSurviveJsonAndQueue() {
        val e = list(49, ProtoWriter().float(6, 0f).float(7, 100f))
        val d = KnownDevice(name = "dev", entities = mapOf(KEY to e), states = mapOf(KEY to state(50, ProtoWriter().float(2, 42f))))
        assertEquals(listOf(d), JsonCodec.devices(JsonCodec.devices(listOf(d))))
        var q = emptyList<PendingCommand>()
        q = QueueLogic.enqueue(q, PendingCommand.Generic("dev", "thing", "set", mapOf("value" to "1"), 1))
        q = QueueLogic.enqueue(q, PendingCommand.Generic("dev", "thing", "set", mapOf("value" to "2"), 2))
        q = QueueLogic.enqueue(q, PendingCommand.Generic("dev", "thing", "check", emptyMap(), 3))
        assertEquals(2, q.size)
        assertEquals(q, JsonCodec.queue(JsonCodec.queue(q)))
    }

    @Test
    fun alertsWorkOnRicherTypes() {
        val e = list(49, ProtoWriter().float(6, 0f).float(7, 100f))
        val rule = AlertRule("dev", e.objectId, AlertTrigger.ABOVE, threshold = 50f)
        val engine = AlertEngine()
        fun v(x: Float) = engine.update(listOf(rule), mapOf(KEY to e), mapOf(KEY to state(50, ProtoWriter().float(2, x)))).size
        assertEquals(0, v(10f))
        assertEquals(1, v(60f))
    }

    private companion object {
        const val KEY = 77
    }

    @Test
    fun lockCodeIsSentOnlyWhenGiven() {
        val plain = ProtoFields(ExtendedEntities.command(EntityKind.LOCK, KEY, "unlock", emptyMap())!!.second)
        assertFalse(plain.has(3))
        val coded = ProtoFields(ExtendedEntities.command(EntityKind.LOCK, KEY, "unlock", mapOf("code" to "1234"))!!.second)
        assertTrue(coded.bool(3))
        assertEquals("1234", coded.string(4))
    }

    @Test
    fun climateWithoutFanModeHasNone() {
        assertEquals("", state(47, ProtoWriter().uint(2, 3))["fan_mode"])
        assertEquals("auto", state(47, ProtoWriter().uint(9, 2))["fan_mode"])
    }
}
