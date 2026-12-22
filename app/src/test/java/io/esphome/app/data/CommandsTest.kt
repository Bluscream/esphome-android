package io.esphome.app.data

import io.esphome.app.esphome.EspHomeClient
import io.esphome.app.esphome.FakeDevice
import io.esphome.app.esphome.MsgType
import io.esphome.app.esphome.ProtoFields
import io.esphome.app.esphome.ProtoWriter
import io.esphome.app.service.DeviceLink
import io.esphome.app.service.GuardState
import io.esphome.app.service.Link
import io.esphome.app.service.Status
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** [Commands] on the JVM: logging goes to a list instead of android.util.Log (see [AppLog]). */
class CommandsTest {
    private val dev = "commands-test"
    private val psk = ByteArray(32) { (it * 7).toByte() }
    private val logged = Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        AppLog.sink = AppLog.Sink { _, tag, message, _, _ -> logged += "$tag: $message" }
        Repository.clearQueue()
    }

    @After
    fun tearDown() {
        GuardState.clients.remove(dev)
        GuardState.update { Status() }
        Repository.clearQueue()
    }

    @Test
    fun offlineCommandsAreQueuedLatestPerEntity() {
        Commands.setSwitch(dev, "relay", true)
        Commands.setSwitch(dev, "relay", false)
        Commands.press(dev, "ring")
        val q = Repository.queue.value.filter { it.device == dev }
        assertEquals(2, q.size)
        assertEquals(false, (q.single { it.objectId == "relay" } as PendingCommand.SetSwitch).on)
        assertTrue(logged.any { "queued" in it })
    }

    /** Regression (audit 3): live commands went out in parallel and could reach the device in reverse order. */
    @Test
    fun liveCommandsReachTheDeviceInTheOrderGiven() {
        val received = Collections.synchronizedList(mutableListOf<Boolean>())
        val ready = CountDownLatch(1)
        val all = CountDownLatch(COUNT)
        val device = FakeDevice(psk, name = dev) { link ->
            while (true) {
                val (type, data) = link.receiveMessage()
                when (type) {
                    MsgType.DEVICE_INFO_REQUEST -> link.send(MsgType.DEVICE_INFO_RESPONSE, ProtoWriter().string(2, dev).toByteArray())
                    MsgType.LIST_ENTITIES_REQUEST -> {
                        link.send(MsgType.LIST_SWITCH, ProtoWriter().string(1, "relay").fixed32(2, KEY).string(3, "Relay").toByteArray())
                        link.send(MsgType.LIST_ENTITIES_DONE)
                    }
                    MsgType.SWITCH_COMMAND -> {
                        received += ProtoFields(data).bool(2)
                        all.countDown()
                    }
                }
            }
        }
        device.use {
            val client = EspHomeClient("127.0.0.1", psk, "test", device.port)
            val session = thread(isDaemon = true) {
                try {
                    runBlocking { withTimeout(SESSION_MS) { client.run(dev) } }
                } catch (_: Exception) {
                    // Ended by close() at the end of the test.
                }
            }
            thread(isDaemon = true) {
                while (!client.ready.value) Thread.sleep(POLL_MS)
                ready.countDown()
            }
            assertTrue("session never became ready", ready.await(WAIT_S, TimeUnit.SECONDS))
            GuardState.clients[dev] = client
            GuardState.setDevice(DeviceLink(dev, Link.CONNECTED))
            val sent = List(COUNT) { it % 2 == 0 }
            sent.forEach { Commands.setSwitch(dev, "relay", it) }
            assertTrue("only ${received.size} of $COUNT commands arrived", all.await(WAIT_S, TimeUnit.SECONDS))
            assertEquals(sent, received.toList())
            client.close()
            session.join(JOIN_MS)
        }
    }

    /** Regression (audit 8): one lane for all devices let a stalled device hold up commands to every other one. */
    @Test
    fun aStalledDeviceDoesNotBlockAnother() {
        val release = CountDownLatch(1)
        val otherRan = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<Int>())
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        try {
            scope.launch(Commands.lane("stalled-a")) { release.await() }
            scope.launch(Commands.lane("other-b")) { otherRan.countDown() }
            assertTrue("device b waited for device a", otherRan.await(WAIT_S, TimeUnit.SECONDS))
            // Still in order within one device.
            repeat(COUNT) { i -> scope.launch(Commands.lane("ordered-c")) { order += i } }
            val done = CountDownLatch(1)
            scope.launch(Commands.lane("ordered-c")) { done.countDown() }
            assertTrue(done.await(WAIT_S, TimeUnit.SECONDS))
            assertEquals(List(COUNT) { it }, order.toList())
        } finally {
            release.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    private companion object {
        const val KEY = 42
        const val COUNT = 40
        const val SESSION_MS = 20_000L
        const val WAIT_S = 10L
        const val POLL_MS = 10L
        const val JOIN_MS = 2_000L
    }
}
