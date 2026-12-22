package io.esphome.app.esphome

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

open class OtaException(message: String) : IOException(message)

/** The connection failed, as opposed to the device answering with an error code. */
class OtaLinkException(message: String) : OtaException(message)

/**
 * ESPHome's native OTA upload (esphome/espota2.py, OTA protocol 2): magic → version → client features → optional
 * SHA256 (or MD5) challenge auth → size → MD5 → 8 KiB chunks with per-chunk acks → receive/end OK → our end ack.
 *
 * Only what this client implements is announced (gzip compression and SHA256 auth), so the device never switches
 * to the extended/Noise/UDP/deflate paths. Blocking; run on an I/O thread.
 */
class EspOta(
    private val host: String,
    private val password: String?,
    private val port: Int = DEFAULT_PORT,
    private val timeoutMs: Int = TIMEOUT_MS,
) {
    @Volatile private var socket: Socket? = null
    @Volatile private var cancelled = false

    /** Wakes a connect retry that is waiting out its delay, so a cancel takes effect at once. */
    private val cancelSignal = java.util.concurrent.CountDownLatch(1)

    fun upload(firmware: ByteArray, progress: (Float) -> Unit = {}) {
        if (firmware.isEmpty()) throw OtaException("the firmware file is empty")
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        try {
            connect().use { s ->
                transfer(s, firmware, progress, WriteWatchdog(s, watchdog))
            }
        } catch (e: IOException) {
            throw if (cancelled) OtaLinkException("cancelled by the user") else e
        } finally {
            socket = null
            watchdog.shutdownNow()
        }
    }

    /** Aborts a running [upload] from another thread by closing its socket; it then throws. */
    fun cancel() {
        cancelled = true
        cancelSignal.countDown()
        try {
            socket?.close()
        } catch (_: IOException) {
            // Closed either way.
        }
    }

    /**
     * Connects, retrying a few times: a device that just rebooted or roamed often refuses the first attempts. Only
     * the connect is retried; once bytes were sent, a failure ends the upload (the device may be mid-update). Each
     * socket is published before it connects, so [cancel] can close one that is still connecting.
     */
    private fun connect(): Socket {
        var last: IOException? = null
        repeat(CONNECT_ATTEMPTS) { attempt ->
            if (attempt > 0) cancelSignal.await(RETRY_DELAY_MS, TimeUnit.MILLISECONDS)
            val s = Socket()
            socket = s
            // After publishing: a cancel that came before sees this check, one after it closes the socket.
            if (cancelled) {
                s.close()
                throw OtaLinkException("cancelled")
            }
            try {
                SocketRouting.prepare(s, host)
                s.connect(InetSocketAddress(host, port), timeoutMs)
                return s
            } catch (e: IOException) {
                s.close()
                last = e
            }
        }
        throw OtaLinkException("could not connect to $host:$port after $CONNECT_ATTEMPTS attempts (${last?.message})")
    }

    private fun transfer(s: Socket, firmware: ByteArray, progress: (Float) -> Unit, output: WriteWatchdog) {
        run {
            // espota2 waits up to 60 s for setup answers; slow devices erase flash during "prepare".
            s.soTimeout = SETUP_TIMEOUT_MS
            s.tcpNoDelay = true
            val input = DataInputStream(s.getInputStream())
            output.send(MAGIC)
            val (ok, version) = input.read(2, "version")
            check(ok, RESPONSE_OK, "version")
            if (version.toInt() !in 1..2) throw OtaException("device speaks OTA version $version, this app supports 1–2")
            output.send(byteArrayOf((FEATURE_COMPRESSION or FEATURE_SHA256_AUTH).toByte()))
            val features = input.read(1, "features")[0].toUByte().toInt()
            // Like espota2's check_error: a device that refuses here (e.g. it requires encrypted OTA) says why.
            if (features in ERRORS) throw OtaException(errorText(features))
            val gzip = features == RESPONSE_SUPPORTS_COMPRESSION
            authenticate(input, output)
            val payload = if (gzip) gzip(firmware) else firmware
            s.soTimeout = DATA_TIMEOUT_MS
            output.send(byteArrayOf((payload.size ushr 24).toByte(), (payload.size ushr 16).toByte(), (payload.size ushr 8).toByte(), payload.size.toByte()))
            check(input.read(1, "prepare")[0], RESPONSE_UPDATE_PREPARE_OK, "prepare")
            output.send(hex(MessageDigest.getInstance("MD5").digest(payload)).encodeToByteArray())
            check(input.read(1, "checksum")[0], RESPONSE_BIN_MD5_OK, "checksum")
            var offset = 0
            while (offset < payload.size) {
                val end = minOf(offset + BLOCK, payload.size)
                output.send(payload.copyOfRange(offset, end))
                offset = end
                if (version >= 2) {
                    try {
                        check(input.read(1, "chunk")[0], RESPONSE_CHUNK_OK, "chunk")
                    } catch (e: OtaLinkException) {
                        throw if (offset < payload.size) e else committed(e)
                    }
                }
                progress(offset.toFloat() / payload.size)
            }
            try {
                check(input.read(1, "receive")[0], RESPONSE_RECEIVE_OK, "receive")
                check(input.read(1, "end")[0], RESPONSE_UPDATE_END_OK, "end")
            } catch (e: OtaLinkException) {
                throw committed(e)
            }
            // The device reboots into the new firmware either way; the ack only tells it we got the result.
            try {
                output.send(byteArrayOf(RESPONSE_OK.toByte()))
            } catch (_: IOException) {
                // Not fatal: the update is already committed.
            }
        }
    }

    private fun authenticate(input: DataInputStream, output: WriteWatchdog) {
        val method = input.read(1, "auth")[0].toUByte().toInt()
        val (algorithm, nonceSize) = when (method) {
            RESPONSE_AUTH_OK -> return
            RESPONSE_REQUEST_SHA256_AUTH -> "SHA-256" to SHA256_HEX
            RESPONSE_REQUEST_AUTH -> "MD5" to MD5_HEX
            else -> throw OtaException(errorText(method))
        }
        val pw = password ?: throw OtaException("the device needs its OTA password")
        val nonce = input.read(nonceSize, "auth nonce").decodeToString()
        val cnonce = hex(ByteArray(nonceSize / 2).also { SecureRandom().nextBytes(it) })
        output.send(cnonce.encodeToByteArray())
        val digest = MessageDigest.getInstance(algorithm).digest((pw + nonce + cnonce).encodeToByteArray())
        output.send(hex(digest).encodeToByteArray())
        val result = input.read(1, "auth result")[0].toUByte().toInt()
        if (result != RESPONSE_AUTH_OK) throw OtaException(errorText(result))
    }

    /**
     * A link failure once the device has the whole image: it commits and reboots on its own from there, so this
     * must not read like an invitation to upload again (espota2 `_committed_error`).
     */
    private fun committed(e: OtaLinkException) =
        OtaException("${e.message}. The device had the complete firmware and may be installing it; check before uploading again")

    private fun check(got: Byte, expected: Int, step: String) {
        val v = got.toUByte().toInt()
        if (v != expected) throw OtaException("$step: ${errorText(v)}")
    }

    private fun DataInputStream.read(n: Int, step: String): ByteArray = try {
        ByteArray(n).also { readFully(it) }
    } catch (e: IOException) {
        throw OtaLinkException("$step: connection lost (${e.message})")
    }

    /**
     * Socket writes have no timeout of their own: a device that stops reading would block forever once the send
     * buffer is full. Each write closes the socket if it takes longer than [DATA_TIMEOUT_MS].
     */
    private class WriteWatchdog(private val socket: Socket, private val timer: java.util.concurrent.ScheduledExecutorService) {
        private val out: OutputStream by lazy { socket.getOutputStream() }

        private fun closeQuietly() {
            try {
                socket.close()
            } catch (_: IOException) {
                // Closing is the point; a failure to close changes nothing.
            }
        }

        fun send(bytes: ByteArray) {
            val alarm = timer.schedule(::closeQuietly, DATA_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            try {
                out.write(bytes)
                out.flush()
            } catch (e: IOException) {
                throw OtaLinkException("sending: connection lost (${e.message})")
            } finally {
                alarm.cancel(false)
            }
        }
    }

    companion object {
        const val DEFAULT_PORT_ESP8266 = 8266
        const val DEFAULT_PORT_ESP32 = 3232
        const val DEFAULT_PORT = DEFAULT_PORT_ESP8266
        private const val TIMEOUT_MS = 20_000
        private const val SETUP_TIMEOUT_MS = 60_000
        private const val CONNECT_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 2_000L
        private const val DATA_TIMEOUT_MS = 160_000
        private const val BLOCK = 8192
        private const val SHA256_HEX = 64
        private const val MD5_HEX = 32
        private val MAGIC = byteArrayOf(0x6C, 0x26, 0xF7.toByte(), 0x5C, 0x45)
        private const val FEATURE_COMPRESSION = 0x01
        private const val FEATURE_SHA256_AUTH = 0x02
        private const val RESPONSE_OK = 0x00
        private const val RESPONSE_REQUEST_AUTH = 0x01
        private const val RESPONSE_REQUEST_SHA256_AUTH = 0x02
        private const val RESPONSE_AUTH_OK = 0x41
        private const val RESPONSE_UPDATE_PREPARE_OK = 0x42
        private const val RESPONSE_BIN_MD5_OK = 0x43
        private const val RESPONSE_RECEIVE_OK = 0x44
        private const val RESPONSE_UPDATE_END_OK = 0x45
        private const val RESPONSE_SUPPORTS_COMPRESSION = 0x46
        private const val RESPONSE_CHUNK_OK = 0x47

        private val ERRORS = mapOf(
            0x80 to "wrong magic bytes", 0x81 to "the device could not prepare the update",
            0x82 to "wrong OTA password", 0x83 to "writing flash failed", 0x84 to "finishing the update failed",
            0x85 to "invalid bootstrapping (reset the device by hand after a serial flash)",
            0x86 to "flash config mismatch", 0x87 to "the new firmware's flash config does not fit",
            0x88 to "not enough space (ESP8266)", 0x89 to "not enough space (ESP32)", 0x8A to "no update partition",
            0x8B to "checksum mismatch", 0x8C to "not enough space (RP2040)", 0x8D to "invalid firmware signature",
            0x8E to "the device does not support this kind of update", 0x8F to "partition table check failed",
            0x90 to "partition table update failed", 0x91 to "bootloader check failed", 0x92 to "bootloader update failed",
            0x93 to "version downgrade refused", 0x94 to "the device requires encrypted OTA",
            0x95 to "another update is already running", 0xFF to "unknown device error",
        )

        fun errorText(code: Int): String = ERRORS[code] ?: "unexpected response 0x%02X".format(code)

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        fun gzip(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            // Level 9 like espota2; GZIPOutputStream has no level parameter.
            object : GZIPOutputStream(out) {
                init {
                    def.setLevel(Deflater.BEST_COMPRESSION)
                }
            }.use { it.write(data) }
            return out.toByteArray()
        }
    }
}
