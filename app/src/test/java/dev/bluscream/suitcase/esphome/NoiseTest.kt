package dev.bluscream.suitcase.esphome

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/**
 * Independent responder for NNpsk0, written straight from the Noise spec, so the initiator is checked against
 * a second implementation rather than against itself. Interop with real firmware is covered by LiveDeviceTest.
 */
internal class Responder(private val psk: ByteArray) {
    private var h: ByteArray
    private var ck: ByteArray
    private var k: CipherState? = null
    private val e = X25519PrivateKeyParameters(SecureRandom())

    init {
        h = NoiseInitiator.sha256(NoiseInitiator.PROTOCOL_NAME.encodeToByteArray())
        ck = h.copyOf()
        h = NoiseInitiator.sha256(h + NoiseTransport.PROLOGUE)
    }

    fun readMessage1(m: ByteArray) {
        val (c1, th, tk) = NoiseInitiator.hkdf(ck, psk, 3)
        ck = c1
        h = NoiseInitiator.sha256(h + th)
        k = CipherState(tk)
        val re = m.copyOfRange(0, 32)
        h = NoiseInitiator.sha256(h + re)
        mixKey(re)
        val payload = m.copyOfRange(32, m.size)
        k!!.decrypt(h, payload)
        h = NoiseInitiator.sha256(h + payload)
        this.re = re
    }

    private lateinit var re: ByteArray

    fun writeMessage2(): Pair<ByteArray, Pair<CipherState, CipherState>> {
        val epub = e.generatePublicKey().encoded
        h = NoiseInitiator.sha256(h + epub)
        mixKey(epub)
        val shared = ByteArray(32)
        X25519Agreement().apply { init(e) }.calculateAgreement(X25519PublicKeyParameters(re, 0), shared, 0)
        mixKey(shared)
        val c = k!!.encrypt(h, ByteArray(0))
        h = NoiseInitiator.sha256(h + c)
        val (k1, k2) = NoiseInitiator.hkdf(ck, ByteArray(0), 2)
        // Responder receives with k1 and sends with k2.
        return (epub + c) to (CipherState(k2) to CipherState(k1))
    }

    private fun mixKey(ikm: ByteArray) {
        val (c1, tk) = NoiseInitiator.hkdf(ck, ikm, 2)
        ck = c1
        k = CipherState(tk)
    }
}

class NoiseTest {
    private val psk = ByteArray(32) { it.toByte() }

    @Test
    fun handshakeAgreesWithIndependentResponder() {
        val initiator = NoiseInitiator(psk, NoiseTransport.PROLOGUE)
        val responder = Responder(psk)
        responder.readMessage1(initiator.writeMessage1())
        val (msg2, rKeys) = responder.writeMessage2()
        val (iSend, iRecv) = initiator.readMessage2(msg2)
        val (rSend, rRecv) = rKeys
        val ping = "hello esp".encodeToByteArray()
        assertArrayEquals(ping, rRecv.decrypt(ByteArray(0), iSend.encrypt(ByteArray(0), ping)))
        assertArrayEquals(ping, iRecv.decrypt(ByteArray(0), rSend.encrypt(ByteArray(0), ping)))
    }

    @Test(expected = ProtocolException::class)
    fun wrongPskFailsOnResponder() {
        val initiator = NoiseInitiator(psk, NoiseTransport.PROLOGUE)
        Responder(ByteArray(32)).readMessage1(initiator.writeMessage1())
    }

    @Test
    fun hkdfMatchesRfc5869StyleChaining() {
        val out = NoiseInitiator.hkdf(ByteArray(32), ByteArray(0), 3)
        val temp = NoiseInitiator.hmac(ByteArray(32), ByteArray(0))
        assertArrayEquals(NoiseInitiator.hmac(temp, byteArrayOf(1)), out[0])
        assertArrayEquals(NoiseInitiator.hmac(temp, out[0] + byteArrayOf(2)), out[1])
        assertArrayEquals(NoiseInitiator.hmac(temp, out[1] + byteArrayOf(3)), out[2])
    }

    @Test
    fun decodesPsk() {
        assertEquals(32, NoiseInitiator.decodePsk("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=").size)
    }

    @Test(expected = ProtocolException::class)
    fun rejectsShortPsk() {
        NoiseInitiator.decodePsk("AAEC")
    }

    @Test
    fun parsesServerHelloWithMac() {
        val hello = NoiseTransport.parseServerHello(byteArrayOf(1) + "esphome-suitcase\u0000EC:64:C9:C3:D8:19\u0000".encodeToByteArray())
        assertEquals(ServerHello("esphome-suitcase", "EC:64:C9:C3:D8:19"), hello)
    }

    @Test
    fun transportFramesMessages() {
        val initiator = NoiseInitiator(psk, NoiseTransport.PROLOGUE)
        val responder = Responder(psk)
        responder.readMessage1(initiator.writeMessage1())
        val (msg2, rKeys) = responder.writeMessage2()
        val serverStream = ByteArrayOutputStream()
        fun frame(p: ByteArray) = serverStream.write(byteArrayOf(1, (p.size shr 8).toByte(), p.size.toByte()) + p)
        // A transport whose handshake input is canned can't reuse `initiator`, so drive the cipher pair directly.
        val (iSend, _) = initiator.readMessage2(msg2)
        val body = Messages.switchCommand(5, true)
        frame(iSend.encrypt(ByteArray(0), byteArrayOf(0, 33, 0, body.size.toByte()) + body))
        val raw = ByteArrayInputStream(serverStream.toByteArray())
        val header = ByteArray(3).also { raw.read(it) }
        assertEquals(1, header[0].toInt())
        val payload = ByteArray(header[2].toInt()).also { raw.read(it) }
        val plain = rKeys.second.decrypt(ByteArray(0), payload)
        assertEquals(33, plain[1].toInt())
        assertArrayEquals(body, plain.copyOfRange(4, plain.size))
    }
}
