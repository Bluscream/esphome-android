package dev.bluscream.suitcase.esphome

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** ChaCha20-Poly1305 with the Noise nonce layout: 4 zero bytes followed by a little-endian 64-bit counter. */
class CipherState(private val key: ByteArray) {
    private var nonce = 0L

    fun encrypt(ad: ByteArray, plaintext: ByteArray): ByteArray = run(true, ad, plaintext)

    fun decrypt(ad: ByteArray, ciphertext: ByteArray): ByteArray = run(false, ad, ciphertext)

    private fun run(encrypt: Boolean, ad: ByteArray, input: ByteArray): ByteArray {
        val iv = ByteArray(NONCE_LEN)
        for (i in 0 until 8) iv[4 + i] = (nonce ushr (8 * i)).toByte()
        val cipher = ChaCha20Poly1305()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), TAG_BITS, iv, ad))
        val out = ByteArray(cipher.getOutputSize(input.size))
        val n = cipher.processBytes(input, 0, input.size, out, 0)
        try {
            cipher.doFinal(out, n)
        } catch (e: org.bouncycastle.crypto.InvalidCipherTextException) {
            throw ProtocolException("decryption failed: ${e.message}")
        }
        nonce++
        return out
    }

    private companion object {
        const val NONCE_LEN = 12
        const val TAG_BITS = 128
    }
}

/**
 * Initiator side of Noise_NNpsk0_25519_ChaChaPoly_SHA256, the handshake the ESPHome native API uses:
 *   -> psk, e
 *   <- e, ee
 */
class NoiseInitiator(
    private val psk: ByteArray,
    prologue: ByteArray,
    private val ephemeral: X25519PrivateKeyParameters = X25519PrivateKeyParameters(SecureRandom()),
) {
    private var h: ByteArray
    private var ck: ByteArray
    private var cipher: CipherState? = null

    init {
        require(psk.size == KEY_LEN) { "PSK must be 32 bytes" }
        val name = PROTOCOL_NAME.encodeToByteArray()
        h = if (name.size <= HASH_LEN) name.copyOf(HASH_LEN) else sha256(name)
        ck = h.copyOf()
        mixHash(prologue)
    }

    fun writeMessage1(): ByteArray {
        mixKeyAndHash(psk)
        val e = ephemeral.generatePublicKey().encoded
        mixHash(e)
        mixKey(e)
        return e + encryptAndHash(ByteArray(0))
    }

    /** Reads the responder's message and returns (send, receive) cipher states. */
    fun readMessage2(message: ByteArray): Pair<CipherState, CipherState> {
        if (message.size < KEY_LEN) throw ProtocolException("handshake response too short")
        val re = message.copyOfRange(0, KEY_LEN)
        mixHash(re)
        mixKey(re)
        val shared = ByteArray(KEY_LEN)
        X25519Agreement().apply { init(ephemeral) }.calculateAgreement(X25519PublicKeyParameters(re, 0), shared, 0)
        mixKey(shared)
        decryptAndHash(message.copyOfRange(KEY_LEN, message.size))
        val (k1, k2) = hkdf(ck, ByteArray(0), 2)
        return CipherState(k1) to CipherState(k2)
    }

    private fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val c = cipher?.encrypt(h, plaintext) ?: plaintext
        mixHash(c)
        return c
    }

    private fun decryptAndHash(ciphertext: ByteArray): ByteArray {
        val p = cipher?.decrypt(h, ciphertext) ?: ciphertext
        mixHash(ciphertext)
        return p
    }

    private fun mixHash(data: ByteArray) {
        h = sha256(h + data)
    }

    private fun mixKey(ikm: ByteArray) {
        val (newCk, k) = hkdf(ck, ikm, 2)
        ck = newCk
        cipher = CipherState(k)
    }

    private fun mixKeyAndHash(ikm: ByteArray) {
        val (newCk, tempH, k) = hkdf(ck, ikm, 3)
        ck = newCk
        mixHash(tempH)
        cipher = CipherState(k)
    }

    companion object {
        const val PROTOCOL_NAME = "Noise_NNpsk0_25519_ChaChaPoly_SHA256"
        const val KEY_LEN = 32
        private const val HASH_LEN = 32

        fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

        fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

        /** Noise HKDF: up to three 32-byte outputs chained from HMAC-SHA256. */
        fun hkdf(chainingKey: ByteArray, ikm: ByteArray, outputs: Int): List<ByteArray> {
            val temp = hmac(chainingKey, ikm)
            val result = mutableListOf<ByteArray>()
            var previous = ByteArray(0)
            for (i in 1..outputs) {
                previous = hmac(temp, previous + byteArrayOf(i.toByte()))
                result += previous
            }
            return result
        }

        /** Decodes the base64 `api: encryption: key:` value into the 32-byte PSK. */
        fun decodePsk(base64: String): ByteArray {
            val raw = try {
                Base64.getDecoder().decode(base64.trim())
            } catch (e: IllegalArgumentException) {
                throw ProtocolException("API key is not valid base64: ${e.message}")
            }
            if (raw.size != KEY_LEN) throw ProtocolException("API key must decode to 32 bytes, got ${raw.size}")
            return raw
        }
    }
}
