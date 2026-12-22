package io.esphome.app.esphome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ServicesTest {
    private fun listed(): ByteArray = ProtoWriter()
        .string(1, "set_wifi")
        .fixed32(2, 0x1234)
        .message(3, ProtoWriter().string(1, "ssid").uint(2, 3))
        .message(3, ProtoWriter().string(1, "password").uint(2, 3))
        .toByteArray()

    @Test
    fun `parses an action with its arguments in order`() {
        val s = Messages.service(listed())
        assertEquals(ServiceInfo(0x1234, "set_wifi", listOf(ServiceArg("ssid", 3), ServiceArg("password", 3))), s)
    }

    @Test
    fun `execute writes the key and one string argument per declared argument, in declared order`() {
        val s = Messages.service(listed())
        val f = ProtoFields(Messages.executeService(s, mapOf("password" to "", "ssid" to "Net")))
        assertEquals(0x1234, f.fixed32(1))
        val args = f.bytesList(2).map { ProtoFields(it).string(4) }
        // An empty password is still sent as an (empty) argument; the firmware needs the full count.
        assertEquals(listOf("Net", ""), args)
    }

    @Test
    fun `missing or non-string arguments are refused`() {
        val s = Messages.service(listed())
        assertThrows(IllegalArgumentException::class.java) { Messages.executeService(s, mapOf("ssid" to "x")) }
        val list = s.copy(args = listOf(ServiceArg("n", 7)))
        assertThrows(IllegalArgumentException::class.java) { Messages.executeService(list, mapOf("n" to "a")) }
        val int = s.copy(args = listOf(ServiceArg("n", 1)))
        assertThrows(IllegalArgumentException::class.java) { Messages.executeService(int, mapOf("n" to "x")) }
    }

    @Test
    fun `bool, signed int and float arguments`() {
        val s = ServiceInfo(1, "a", listOf(ServiceArg("b", 0), ServiceArg("i", 1), ServiceArg("f", 2)))
        val args = ProtoFields(Messages.executeService(s, mapOf("b" to "true", "i" to "-3", "f" to "1.5"))).bytesList(2).map(::ProtoFields)
        assertEquals(true, args[0].bool(1))
        assertEquals(5L, args[1].uint(5)) // zigzag(-3)
        assertEquals(1.5f, args[2].float(3))
    }
}
