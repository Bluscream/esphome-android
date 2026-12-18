package dev.bluscream.suitcase.esphome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoTest {
    @Test
    fun roundTripsScalars() {
        val bytes = ProtoWriter()
            .uint(1, 300)
            .bool(2, true)
            .fixed32(3, -123456)
            .float(4, 0.5f)
            .string(5, "suitcase")
            .toByteArray()
        val f = ProtoFields(bytes)
        assertEquals(300L, f.uint(1))
        assertTrue(f.bool(2))
        assertEquals(-123456, f.fixed32(3))
        assertEquals(0.5f, f.float(4))
        assertEquals("suitcase", f.string(5))
    }

    @Test
    fun omitsDefaultsButAlwaysWritesKey() {
        assertEquals(0, ProtoWriter().uint(1, 0).bool(2, false).float(3, 0f).string(4, "").toByteArray().size)
        // tag (field 1, wire 5) + 4 bytes
        assertEquals(5, ProtoWriter().fixed32(1, 0).toByteArray().size)
    }

    @Test
    fun encodesVarintLikeProtobuf() {
        // field 1 = 300 -> 08 AC 02 (the example from the protobuf encoding guide)
        assertEquals(listOf(0x08, 0xAC, 0x02), ProtoWriter().uint(1, 300).toByteArray().map { it.toInt() and 0xFF })
    }

    @Test
    fun keepsRepeatedStrings() {
        val bytes = ProtoWriter().string(11, "Strobe").string(11, "Rainbow").toByteArray()
        assertEquals(listOf("Strobe", "Rainbow"), ProtoFields(bytes).strings(11))
    }

    @Test(expected = ProtocolException::class)
    fun rejectsTruncatedInput() {
        ProtoFields(byteArrayOf(0x12, 0x05, 0x61))
    }

    /** Regression: a length near Int.MAX_VALUE overflowed the bounds check and escaped as IllegalArgumentException. */
    @Test(expected = ProtocolException::class)
    fun rejectsHugeDeclaredLength() {
        // field 2, length-delimited, length 0x7FFFFFFF, one byte of data
        ProtoFields(byteArrayOf(0x12, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x07, 0x61))
    }

    /** Regression: accuracy_decimals is signed; -1 reached String.format as "%.-1f" and crashed the readings list. */
    @Test
    fun clampsSensorDecimals() {
        fun sensor(decimals: Long) = Messages.entity(
            MsgType.LIST_SENSOR,
            ProtoWriter().fixed32(2, 1).string(3, "Uptime").uint(7, decimals).toByteArray(),
        )!!.decimals
        assertEquals(2, sensor(2))
        assertEquals(0, sensor(-1))
        assertEquals(6, sensor(40))
    }

    @Test
    fun decodesSwitchCommandFields() {
        val f = ProtoFields(Messages.switchCommand(key = 0x1234, on = true))
        assertEquals(0x1234, f.fixed32(1))
        assertTrue(f.bool(2))
    }

    @Test
    fun lightCommandSetsHasFlags() {
        val f = ProtoFields(Messages.lightCommand(7, on = false, brightness = null, rgb = Rgb(1f, 0f, 0.25f), effect = "Strobe"))
        assertTrue(f.bool(2))
        assertEquals(false, f.bool(3))
        assertEquals(false, f.bool(4))
        assertTrue(f.bool(6))
        assertEquals(1f, f.float(7))
        assertEquals(0.25f, f.float(9))
        assertTrue(f.bool(18))
        assertEquals("Strobe", f.string(19))
    }

    /** Regression: firmware 2026.12 sends an empty object_id; matching must fall back to the name. */
    @Test
    fun derivesObjectIdWhenFirmwareOmitsIt() {
        val list = ProtoWriter().fixed32(2, 9).string(3, "ESPHome (Suitcase) Shock Sensor").toByteArray()
        assertEquals("esphome__suitcase__shock_sensor", Messages.entity(MsgType.LIST_BINARY_SENSOR, list)!!.objectId)
        assertEquals("theft_alarm_armed", Messages.objectIdFromName("Theft Alarm Armed"))
        assertEquals("rgb_led_strip", Messages.objectIdFromName("RGB LED Strip"))
        assertEquals("status_led__d4_", Messages.objectIdFromName("Status LED (D4)"))
        assertEquals("buzz", Messages.objectIdFromName("Buzz"))
    }

    @Test
    fun decodesEntityAndState() {
        val list = ProtoWriter().string(1, "theft_alarm_armed").fixed32(2, 42).string(3, "Theft Alarm Armed").toByteArray()
        val e = Messages.entity(MsgType.LIST_SWITCH, list)!!
        assertEquals(EntityKind.SWITCH, e.kind)
        assertEquals(42, e.key)
        assertEquals("theft_alarm_armed", e.objectId)
        val state = Messages.state(MsgType.SWITCH_STATE, ProtoWriter().fixed32(1, 42).bool(2, true).toByteArray())
        assertEquals(EntityState.Switch(42, true), state)
    }
}
