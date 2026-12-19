package io.esphome.app.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
            val settings = AppSettings(PreferenceDataStoreFactory.create { java.io.File(dir, "test.preferences_pb") })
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
