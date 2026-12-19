package io.esphome.app.esphome

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * A scripted ESPHome device on a loopback port: does the Noise handshake with the independent [Responder], then
 * hands the encrypted link to [script]. Accepts a single connection.
 */
internal class FakeDevice(
    private val psk: ByteArray,
    private val name: String = "esphome-suitcase",
    private val script: (Link) -> Unit,
) : AutoCloseable {
    class Link(private val input: DataInputStream, private val output: OutputStream, private val tx: CipherState, private val rx: CipherState) {
        fun send(type: Int, data: ByteArray = ByteArray(0)) {
            val header = byteArrayOf((type shr 8).toByte(), type.toByte(), (data.size shr 8).toByte(), data.size.toByte())
            writeFrame(output, tx.encrypt(ByteArray(0), header + data))
        }

        /** Blocks for the next message from the client and returns its type. */
        fun receive(): Int = receiveMessage().first

        /** Blocks for the next message from the client: its type and payload. */
        fun receiveMessage(): Pair<Int, ByteArray> {
            val plain = rx.decrypt(ByteArray(0), readFrame(input))
            val type = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
            return type to plain.copyOfRange(HEADER, plain.size)
        }
    }

    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    private val worker = thread(isDaemon = true) {
        try {
            server.accept().use { socket ->
                val input = DataInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                readFrame(input) // client hello: empty
                val responder = Responder(psk)
                responder.readMessage1(readFrame(input).drop(1).toByteArray())
                writeFrame(output, byteArrayOf(1) + "$name\u0000AA:BB:CC:DD:EE:FF\u0000".encodeToByteArray())
                val (message2, keys) = responder.writeMessage2()
                writeFrame(output, byteArrayOf(0) + message2)
                script(Link(input, output, keys.first, keys.second))
            }
        } catch (_: IOException) {
            // The client went away; that ends the script.
        }
    }

    override fun close() {
        server.close()
        worker.join(JOIN_MS)
    }

    private companion object {
        const val JOIN_MS = 2_000L
        const val HEADER = 4

        fun readFrame(input: DataInputStream): ByteArray {
            input.readUnsignedByte()
            return ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
        }

        fun writeFrame(output: OutputStream, payload: ByteArray) {
            output.write(byteArrayOf(1, (payload.size shr 8).toByte(), payload.size.toByte()) + payload)
            output.flush()
        }
    }
}
