package io.esphome.app.esphome

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/** A scripted ESPHome OTA server (protocol 2, SHA256 auth, gzip) checks the whole exchange byte for byte. */
class EspOtaTest {
    private val password = "fc0de6e7"

    private class Received {
        var firmware: ByteArray? = null
        var acked = false
        var error: Throwable? = null
    }

    private fun device(expectPassword: String, received: Received): ServerSocket {
        val server = ServerSocket(0)
        thread {
            try {
                server.accept().use { s ->
                    val i = DataInputStream(s.getInputStream())
                    val o = s.getOutputStream()
                    val magic = ByteArray(5).also { i.readFully(it) }
                    assertArrayEquals(byteArrayOf(0x6C, 0x26, 0xF7.toByte(), 0x5C, 0x45), magic)
                    o.write(byteArrayOf(0x00, 0x02))
                    val features = i.readUnsignedByte()
                    assertEquals(0x03, features)
                    o.write(0x46) // supports compression
                    o.write(0x02) // SHA256 auth
                    val nonce = "a".repeat(64)
                    o.write(nonce.encodeToByteArray())
                    val cnonce = ByteArray(64).also { i.readFully(it) }.decodeToString()
                    val result = ByteArray(64).also { i.readFully(it) }.decodeToString()
                    val want = EspOta.hex(MessageDigest.getInstance("SHA-256").digest((expectPassword + nonce + cnonce).encodeToByteArray()))
                    if (result != want) {
                        o.write(0x82)
                        return@use
                    }
                    o.write(0x41)
                    val size = i.readInt()
                    o.write(0x42)
                    val md5 = ByteArray(32).also { i.readFully(it) }.decodeToString()
                    o.write(0x43)
                    val payload = ByteArray(size)
                    var got = 0
                    while (got < size) {
                        val n = minOf(8192, size - got)
                        i.readFully(payload, got, n)
                        got += n
                        o.write(0x47)
                    }
                    assertEquals(EspOta.hex(MessageDigest.getInstance("MD5").digest(payload)), md5)
                    received.firmware = GZIPInputStream(payload.inputStream()).readBytes()
                    o.write(0x44)
                    o.write(0x45)
                    received.acked = i.readUnsignedByte() == 0
                }
            } catch (e: Throwable) {
                received.error = e
            }
        }
        return server
    }

    @Test
    fun uploadsCompressedFirmwareWithSha256Auth() {
        val firmware = ByteArray(50_000) { (it % 251).toByte() }
        val received = Received()
        device(password, received).use { server ->
            val progress = mutableListOf<Float>()
            EspOta("127.0.0.1", password, server.localPort).upload(firmware) { progress += it }
            Thread.sleep(200)
            received.error?.let { throw it }
            assertArrayEquals(firmware, received.firmware)
            assertTrue(received.acked)
            assertEquals(1f, progress.last())
        }
    }

    @Test
    fun wrongPasswordIsReported() {
        val received = Received()
        device(password, received).use { server ->
            val e = runCatching { EspOta("127.0.0.1", "nope", server.localPort).upload(byteArrayOf(1, 2, 3)) }.exceptionOrNull()
            assertTrue("expected OtaException, got $e", e is OtaException && e.message!!.contains("wrong OTA password"))
        }
    }
}
