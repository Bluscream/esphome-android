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
        val bad = s.copy(args = listOf(ServiceArg("n", 1)))
        assertThrows(IllegalArgumentException::class.java) { Messages.executeService(bad, mapOf("n" to "1")) }
    }
}
