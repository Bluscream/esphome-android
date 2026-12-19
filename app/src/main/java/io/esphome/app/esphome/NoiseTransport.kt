package io.esphome.app.esphome

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream

/** What the device announced in its Noise server hello. `mac` is empty on firmware older than 2025.4. */
data class ServerHello(val name: String, val mac: String)

class InvalidKeyException(message: String) : java.io.IOException(message)

/**
 * ESPHome's Noise framing: every frame is `0x01, len_hi, len_lo, payload`. After the handshake, the payload
 * is ciphertext of `type_hi, type_lo, len_hi, len_lo, protobuf`.
 */
class NoiseTransport(input: InputStream, private val output: OutputStream) {
    private val input = DataInputStream(input)
    private var send: CipherState? = null
    private var receive: CipherState? = null

    /**
     * Runs the handshake; throws [InvalidKeyException] when the device rejects the PSK. [onHello] sees the device's
     * name before the key is judged and may throw: a refusal by some other device that took over the address says
     * nothing about the key of the device that was expected there.
     */
    fun handshake(psk: ByteArray, onHello: (ServerHello) -> Unit = {}): ServerHello {
        val noise = NoiseInitiator(psk, PROLOGUE)
        val message1 = noise.writeMessage1()
        synchronized(output) {
            output.write(byteArrayOf(PREAMBLE, 0, 0)) // client hello: empty frame
            writeFrameLocked(byteArrayOf(0) + message1)
            output.flush()
        }
        val hello = parseServerHello(readFrame())
        onHello(hello)
        val response = readFrame()
        if (response.isEmpty()) throw ProtocolException("empty handshake response")
        if (response[0] != 0.toByte()) {
            val reason = response.copyOfRange(1, response.size).decodeToString()
            if (reason == "Handshake MAC failure") throw InvalidKeyException("device rejected the API key")
            throw ProtocolException("handshake refused: $reason")
        }
        val (tx, rx) = try {
            noise.readMessage2(response.copyOfRange(1, response.size))
        } catch (e: ProtocolException) {
            throw InvalidKeyException("handshake failed, wrong API key? (${e.message})")
        }
        send = tx
        receive = rx
        return hello
    }

    fun send(type: Int, data: ByteArray) {
        val cipher = send ?: throw IllegalStateException("handshake not done")
        val header = byteArrayOf((type shr 8).toByte(), type.toByte(), (data.size shr 8).toByte(), data.size.toByte())
        synchronized(output) {
            writeFrameLocked(cipher.encrypt(EMPTY, header + data))
            output.flush()
        }
    }

    /** Blocks until the next message arrives and returns (type, protobuf bytes). */
    fun receive(): Pair<Int, ByteArray> {
        val cipher = receive ?: throw IllegalStateException("handshake not done")
        val plain = cipher.decrypt(EMPTY, readFrame())
        if (plain.size < 4) throw ProtocolException("short message")
        val type = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
        val len = ((plain[2].toInt() and 0xFF) shl 8) or (plain[3].toInt() and 0xFF)
        if (len != plain.size - 4) throw ProtocolException("length mismatch")
        return type to plain.copyOfRange(4, plain.size)
    }

    private fun readFrame(): ByteArray {
        val preamble = input.readUnsignedByte()
        if (preamble != PREAMBLE.toInt()) {
            throw ProtocolException("unexpected preamble $preamble, device may not use encryption")
        }
        val len = input.readUnsignedShort()
        return ByteArray(len).also { input.readFully(it) }
    }

    private fun writeFrameLocked(payload: ByteArray) {
        output.write(byteArrayOf(PREAMBLE, (payload.size shr 8).toByte(), payload.size.toByte()))
        output.write(payload)
    }

    companion object {
        private const val PREAMBLE: Byte = 0x01
        private val EMPTY = ByteArray(0)
        val PROLOGUE = "NoiseAPIInit".encodeToByteArray() + byteArrayOf(0, 0)

        fun parseServerHello(payload: ByteArray): ServerHello {
            if (payload.isEmpty() || payload[0] != PREAMBLE) throw ProtocolException("unsupported Noise protocol")
            val parts = payload.copyOfRange(1, payload.size).decodeToString().split('\u0000')
            return ServerHello(name = parts.getOrElse(0) { "" }, mac = parts.getOrElse(1) { "" })
        }
    }
}
