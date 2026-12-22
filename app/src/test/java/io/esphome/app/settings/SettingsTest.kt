package io.esphome.app.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    private val key = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
    private val config = Config(
        ssid = "blu-phone", password = "correct horse", apiKey = key,
        keepHotspot = true, serviceEnabled = true,
    )

    /** Regression: toggling the Logs tab restarted the guard and dropped the device session. */
    @Test
    fun uiOnlySwitchesDoNotChangeTheGuardConfig() {
        assertEquals(config.forGuard(), config.copy(logsTab = true).forGuard())
        assertEquals(config.forGuard(), config.copy(serviceEnabled = false).forGuard())
        assertNotEquals(config.forGuard(), config.copy(apiKey = "other").forGuard())
        assertNotEquals(config.forGuard(), config.copy(manualAddress = "10.0.0.5").forGuard())
    }

    /**
     * Regression: when the timed hotspot ran out the guard saved its own normalised copy of the settings, which
     * switched the Logs tab off and the service flag on.
     */
    @Test
    fun endingTheTimedHotspotLeavesOtherSettingsAlone() {
        val dir = java.nio.file.Files.createTempDirectory("settings").toFile()
        try {
            val settings = AppSettings(PreferenceDataStoreFactory.create { java.io.File(dir, "test.preferences_pb") }, FakeSealer)
            val stored = config.copy(logsTab = true, serviceEnabled = false, hotspotUntil = 1_000, otaPassword = "ota", manualAddress = "10.0.0.5:6054")
            runBlocking {
                settings.save(stored)
                settings.endTimedHotspot()
                assertEquals(stored.copy(keepHotspot = false, hotspotUntil = 0), settings.current())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Regression (audit 7): saving the web or OTA login restarted every device session. */
    @Test
    fun screenOnlyLoginsDoNotChangeTheGuardConfig() {
        assertEquals(config.forGuard(), config.copy(otaPassword = "o", webUser = "u", webPassword = "w").forGuard())
        assertNotEquals(config.forGuard(), config.copy(apPassword = "ap-secret").forGuard())
        assertNotEquals(config.forGuard(), config.copy(password = "other horse").forGuard())
    }

    /** Regression (audit 6): secrets were stored in plain text; old plain values are sealed on first read. */
    @Test
    fun secretsAreSealedAndPlainOnesMigrated() {
        val dir = java.nio.file.Files.createTempDirectory("settings").toFile()
        try {
            val store = PreferenceDataStoreFactory.create { java.io.File(dir, "test.preferences_pb") }
            runBlocking {
                // What an older version left behind.
                store.edit {
                    // Build.MODEL (the default SSID) is null on the JVM.
                    it[stringPreferencesKey("ssid")] = "blu-phone"
                    it[stringPreferencesKey("api_key")] = key
                    it[stringPreferencesKey("password")] = "correct horse"
                    it[stringPreferencesKey("web_password")] = "web-secret"
                }
                val settings = AppSettings(store, FakeSealer)
                val read = settings.current()
                assertEquals(key, read.apiKey)
                assertEquals("correct horse", read.password)
                assertEquals("web-secret", read.webPassword)
                val raw = store.data.first { stringPreferencesKey("api_key") !in it }
                assertNull(raw[stringPreferencesKey("password")])
                assertNull(raw[stringPreferencesKey("web_password")])
                assertEquals(FakeSealer.seal(key), raw[stringPreferencesKey("api_key_sealed")])
                assertEquals(key, settings.current().apiKey)

                settings.save(read.copy(otaPassword = "ota-secret"))
                val saved = store.data.first()
                assertTrue(saved.asMap().values.none { it == "ota-secret" || it == key })
                assertEquals("ota-secret", settings.current().otaPassword)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Reversible and obviously not plain text; the Keystore is not available on the JVM. */
    private object FakeSealer : Sealer {
        override fun seal(plain: String) = "sealed:" + plain.reversed()
        override fun open(sealed: String) = sealed.removePrefix("sealed:").reversed()
    }

    @Test
    fun acceptsWorkingAndUnsetValues() {
        assertNull(SettingsCheck.problem(key, "correct horse"))
        assertNull(SettingsCheck.problem("", ""))
        assertNull(SettingsCheck.problem("  $key\n", "12345678"))
    }

    @Test
    fun refusesValuesThatCannotWork() {
        assertTrue(SettingsCheck.problem("AAEC", "correct horse")!!.contains("32 bytes"))
        assertTrue(SettingsCheck.problem("not base64!", "")!!.contains("base64"))
        assertTrue(SettingsCheck.problem(key, "short")!!.contains("8 to 63"))
        assertTrue(SettingsCheck.problem(key, "x".repeat(64))!!.contains("8 to 63"))
    }

    /** The reason shown to the user (and returned over ADB) must never echo the key itself. */
    @Test
    fun problemTextDoesNotContainTheKey() {
        val bad = "c2VjcmV0LWtleS1tYXRlcmlhbA=="
        assertTrue(bad !in SettingsCheck.problem(bad, "")!!)
        assertTrue("not-base64-secret" !in SettingsCheck.problem("not-base64-secret!", "")!!)
    }
}
