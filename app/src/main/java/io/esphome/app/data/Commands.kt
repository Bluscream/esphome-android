package io.esphome.app.data

import io.esphome.app.esphome.EspHomeClient
import io.esphome.app.esphome.Rgb
import io.esphome.app.service.GuardState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * What the UI calls to change a device: sent right away when that device has a live session, otherwise queued
 * and applied once by [flush] when it is back. The queue never repeats itself; once applied, the device's own
 * state is the truth again.
 */
object Commands {
    private const val TAG = "ESPHomeCmd"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // One lane per device, each one at a time in the order given: on the shared pool two quick changes to one
    // entity (on, then off; the steps of a dragged slider) could reach the device the other way round and leave it
    // in the earlier state. Per device, so one device with a stalled socket does not hold up the others.
    private val lanes = java.util.concurrent.ConcurrentHashMap<String, CoroutineDispatcher>()

    internal fun lane(device: String): CoroutineDispatcher = lanes.getOrPut(device) { Dispatchers.IO.limitedParallelism(1) }
    private val flushLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun setSwitch(device: String, objectId: String, on: Boolean) =
        submit(PendingCommand.SetSwitch(device, objectId, on, System.currentTimeMillis()))

    /** Any action of a richer entity type: set, turn_on, set_position, set_mode, lock, install, … */
    fun action(device: String, objectId: String, action: String, args: Map<String, String> = emptyMap()) =
        submit(PendingCommand.Generic(device, objectId, action, args, System.currentTimeMillis()))

    fun press(device: String, objectId: String) = submit(PendingCommand.Press(device, objectId, System.currentTimeMillis()))

    fun setLight(device: String, objectId: String, on: Boolean? = null, brightness: Float? = null, rgb: Rgb? = null, effect: String? = null) =
        submit(PendingCommand.SetLight(device, objectId, on, brightness, rgb, effect, System.currentTimeMillis()))

    /** Sends a press only if the device is live; never queued (used for restart, shutdown, factory reset). */
    fun pressNow(device: String, objectId: String) {
        val client = liveClient(device) ?: return
        scope.launch(lane(device)) { send(client, PendingCommand.Press(device, objectId, System.currentTimeMillis())) }
    }

    private fun submit(cmd: PendingCommand) {
        val client = liveClient(cmd.device)
        if (client == null) {
            Repository.enqueue(cmd)
            // The device may have come up in between, after its session already flushed the queue; without this
            // the command would sit there until the next reconnect.
            liveClient(cmd.device)?.let { live -> scope.launch(lane(cmd.device)) { flush(cmd.device, live) } }
            return
        }
        scope.launch(lane(cmd.device)) {
            if (!send(client, cmd)) Repository.enqueue(cmd)
        }
    }

    /**
     * Applies every queued command for [device] over [client]; failed ones stay queued. Returns how many went out.
     * Locked per device so two flushes cannot both send the same queued command, while a stalled device does not
     * hold up the flush of another.
     */
    fun flush(device: String, client: EspHomeClient): Int = synchronized(flushLocks.getOrPut(device) { Any() }) {
        val pending = QueueLogic.forDevice(Repository.queue.value, device)
        var sent = 0
        for (cmd in pending) {
            if (send(client, cmd)) {
                Repository.remove(cmd)
                sent++
            } else {
                break
            }
        }
        if (pending.isNotEmpty()) AppLog.i(TAG, "flushed $sent/${pending.size} queued commands to $device")
        sent
    }

    private fun liveClient(device: String): EspHomeClient? {
        val status = GuardState.status.value
        return GuardState.clients[device]?.takeIf { it.ready.value && status.online(device) }
    }

    /** Resolves the entity by object id (keys change between firmware builds) and sends; false if it could not. */
    private fun send(client: EspHomeClient, cmd: PendingCommand): Boolean {
        val entity = client.entities.value.values.firstOrNull { it.objectId == cmd.objectId }
        if (entity == null) {
            // The firmware no longer has it; drop rather than retry forever.
            AppLog.w(TAG, "dropping $cmd: no such entity on ${cmd.device}")
            return true
        }
        return try {
            when (cmd) {
                is PendingCommand.SetSwitch -> client.setSwitch(entity.key, cmd.on)
                is PendingCommand.Press -> client.pressButton(entity.key)
                is PendingCommand.SetLight -> client.setLight(entity.key, cmd.on, cmd.brightness, cmd.rgb, cmd.effect)
                is PendingCommand.Generic -> client.command(entity, cmd.action, cmd.args)
            }
            AppLog.d(TAG, "sent $cmd")
            true
        } catch (e: IOException) {
            AppLog.w(TAG, "send failed, queueing $cmd", e)
            false
        } catch (e: IllegalArgumentException) {
            // Stale or impossible action for this entity type (e.g. firmware changed): drop it, never retry.
            AppLog.w(TAG, "dropping $cmd: ${e.message}")
            true
        } catch (e: IllegalStateException) {
            AppLog.w(TAG, "not connected, queueing $cmd", e)
            false
        }
    }
}
