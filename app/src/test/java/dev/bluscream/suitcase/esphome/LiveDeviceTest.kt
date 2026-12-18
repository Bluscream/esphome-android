package dev.bluscream.suitcase.esphome

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Read-only interop check against a real device: handshake, device info, entity list, initial states.
 * Excluded from the normal gate; run with `./gradlew testDebugUnitTest -Plive` and
 * ESPHOME_HOST / ESPHOME_PORT / ESPHOME_KEY / ESPHOME_NAME in the environment.
 */
class LiveDeviceTest {
    @Test
    fun listsEntitiesAndStates() = runBlocking {
        val host = System.getenv("ESPHOME_HOST") ?: error("ESPHOME_HOST not set")
        val port = System.getenv("ESPHOME_PORT")?.toInt() ?: EspHomeClient.DEFAULT_PORT
        val key = System.getenv("ESPHOME_KEY") ?: error("ESPHOME_KEY not set")
        val client = EspHomeClient(host, NoiseInitiator.decodePsk(key), "suitcase-guard-test", port)
        val job = launch { client.run(System.getenv("ESPHOME_NAME")) }
        withTimeout(TIMEOUT_MS) { client.ready.first { it } }
        withTimeout(TIMEOUT_MS) { client.states.first { it.size >= client.entities.value.count { e -> e.value.kind != EntityKind.BUTTON } / 2 } }
        val device = client.device.value
        println("device: $device")
        client.entities.value.values.sortedBy { it.kind }.forEach { e ->
            println("  ${e.kind} ${e.objectId} '${e.name}' -> ${client.states.value[e.key]}")
        }
        assertTrue("no entities listed", client.entities.value.isNotEmpty())
        assertTrue("device info missing", device != null && device.mac.isNotEmpty())
        // close() must end run() cleanly, not with "Socket closed".
        client.close()
        withTimeout(TIMEOUT_MS) { job.join() }
        assertTrue("run() failed after close()", !job.isCancelled)
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}
