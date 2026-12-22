package io.esphome.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small secrets (per-device API keys, the passwords in the settings) with an AES-GCM key that lives in the Android Keystore and never
 * leaves it, so the file on disk (and any backup of it) holds only ciphertext. Format: base64(iv) ":" base64(data).
 */
object SecretBox {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "esphome-device-keys"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    /**
     * Null when the Keystore cannot be used. It fails in ways no caller can do anything about (a key lost in an OS
     * update, a busy or broken keymaster), and none of them may take the app down.
     */
    fun seal(plain: String): String? = try {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        b64(c.iv) + ":" + b64(c.doFinal(plain.encodeToByteArray()))
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: ProviderException) {
        null
    }

    /** Null when the text is not ours or the Keystore key is gone (e.g. after a restore onto another phone). */
    fun open(sealed: String): String? {
        val parts = sealed.split(':')
        if (parts.size != 2) return null
        return try {
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, Base64.decode(parts[0], Base64.NO_WRAP)))
            c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)).decodeToString()
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            // How the Android Keystore reports most of its own failures.
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(STORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
}
