package io.esphome.app.esphome

import io.esphome.app.data.AlertEngine
import io.esphome.app.data.DefaultAlerts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EspHomeClientTest {
    private val psk = ByteArray(32) { (it * 3).toByte() }

    private fun entity(objectId: String, key: Int) = ProtoWriter().string(1, objectId).fixed32(2, key).string(3, objectId).toByteArray()

    private fun state(key: Int, on: Boolean) = ProtoWriter().fixed32(1, key).bool(2, on).toByteArray()

    /** Lists the suitcase entities, then plays [states] in one burst once the client subscribes. */
    private fun suitcase(states: List<Pair<Int, ByteArray>>) = FakeDevice(psk) { link ->
        while (true) {
            when (link.receive()) {
                MsgType.DEVICE_INFO_REQUEST -> link.send(MsgType.DEVICE_INFO_RESPONSE, ProtoWriter().string(2, "esphome-suitcase").toByteArray())
                MsgType.LIST_ENTITIES_REQUEST -> {
                    link.send(MsgType.LIST_SWITCH, entity("theft_alarm_armed", ARMED))
                    link.send(MsgType.LIST_SWITCH, entity("buzzer", BUZZER))
                    link.send(MsgType.LIST_BINARY_SENSOR, entity("shock_sensor", SHOCK))
                    link.send(MsgType.LIST_ENTITIES_DONE)
                }
                MsgType.SUBSCRIBE_STATES -> {
                    states.forEach { (type, data) -> link.send(type, data) }
                    link.send(MsgType.DISCONNECT_REQUEST)
                }
            }
        }
    }

    /**
     * Regression: alarms were derived from the conflated state flow, so a shock that went on and off again
     * before the collector ran was never seen. The callback must deliver every state message.
     */
    @Test
    fun shortShockPulseReachesTheWatcher() {
        val burst = listOf(
            MsgType.SWITCH_STATE to state(ARMED, true),
            MsgType.SWITCH_STATE to state(BUZZER, false),
            MsgType.BINARY_SENSOR_STATE to state(SHOCK, false),
            MsgType.BINARY_SENSOR_STATE to state(SHOCK, true),
            MsgType.BINARY_SENSOR_STATE to state(SHOCK, false),
        )
        val watcher = AlertEngine()
        val alarms = Collections.synchronizedList(mutableListOf<String>())
        suitcase(burst).use { device ->
            val client = EspHomeClient(
                "127.0.0.1", psk, "test", device.port,
                onStates = { entities, states, _ ->
                    val rules = DefaultAlerts.forDevice("esphome-suitcase", entities.values)
                    alarms += watcher.update(rules, entities, states).map { it.rule.objectId }
                },
            )
            runBlocking { withTimeout(TIMEOUT_MS) { client.run("esphome-suitcase") } }
            assertEquals(1, alarms.size)
            assert(alarms.single().contains("shock")) { "expected the shock rule, got $alarms" }
            // The flow, by contrast, only keeps the end of the pulse.
            assertEquals(EntityState.Binary(SHOCK, on = false, missing = false), client.states.value[SHOCK])
            assertEquals("esphome-suitcase", client.device.value?.name)
        }
    }

    /**
     * Regression: a blocking socket read ignores thread interrupts, so cancelling a session (a settings change)
     * used to hang until the device's next message or the 65 s read timeout.
     */
    @Test
    fun cancellationEndsASilentSessionPromptly() {
        val connected = CountDownLatch(1)
        FakeDevice(psk) { link ->
            link.receive()
            connected.countDown()
            while (true) link.receive() // never answers anything
        }.use { device ->
            val client = EspHomeClient("127.0.0.1", psk, "test", device.port)
            runBlocking {
                val job = launch(Dispatchers.Default) { client.run(null) }
                assertTrue("client never connected", connected.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                withTimeout(TIMEOUT_MS) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
            }
        }
    }

    @Test
    fun wrongKeyEndsTheSessionWithAnIoFailure() {
        FakeDevice(ByteArray(32)) { }.use { device ->
            val client = EspHomeClient("127.0.0.1", psk, "test", device.port)
            val failure = runCatching { runBlocking { withTimeout(TIMEOUT_MS) { client.run(null) } } }.exceptionOrNull()
            assertTrue("expected an I/O failure, got $failure", failure is IOException)
        }
    }

    @Test
    fun refusesADeviceWithAnotherName() {
        FakeDevice(psk, name = "someone-else") { link -> while (true) link.receive() }.use { device ->
            val client = EspHomeClient("127.0.0.1", psk, "test", device.port)
            val failure = runCatching { runBlocking { withTimeout(TIMEOUT_MS) { client.run("esphome-suitcase") } } }.exceptionOrNull()
            assertTrue("expected ProtocolException, got $failure", failure is ProtocolException)
        }
    }

    private companion object {
        const val ARMED = 1
        const val BUZZER = 2
        const val SHOCK = 3
        const val TIMEOUT_MS = 5_000L
    }
}
