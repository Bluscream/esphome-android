package io.esphome.app.data

import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.Rgb

/** Everything remembered about an ESPHome device, kept across disconnects and app restarts. */
data class KnownDevice(
    /** ESPHome `name:`; the registry key. */
    val name: String,
    val friendlyName: String = "",
    val mac: String = "",
    val model: String = "",
    val version: String = "",
    val lastIp: String = "",
    /** Epoch millis of the last contact (session data or a probe answer); 0 = never. */
    val lastSeen: Long = 0,
    val webPort: Int = 0,
    /** How it was last found: "mDNS", "hotspot client", "manual address", … */
    val foundVia: String = "",
    /** Native API port it was last reached on (`api: port:`). */
    val port: Int = io.esphome.app.esphome.EspHomeClient.DEFAULT_PORT,
    val entities: Map<Int, EntityInfo> = emptyMap(),
    val states: Map<Int, EntityState> = emptyMap(),
) {
    val title: String get() = friendlyName.ifBlank { name }
    fun entity(objectId: String): EntityInfo? = entities.values.firstOrNull { it.objectId == objectId }
}

/** A change made while the device was unreachable, applied once when it is back. */
sealed interface PendingCommand {
    val device: String
    val objectId: String
    val createdAt: Long

    data class SetSwitch(
        override val device: String,
        override val objectId: String,
        val on: Boolean,
        override val createdAt: Long,
    ) : PendingCommand

    data class Press(override val device: String, override val objectId: String, override val createdAt: Long) : PendingCommand

    /** Any richer entity command (see ExtendedEntities.command): latest per entity and action wins in the queue. */
    data class Generic(
        override val device: String,
        override val objectId: String,
        val action: String,
        val args: Map<String, String>,
        override val createdAt: Long,
    ) : PendingCommand {
        /** Commands are logged; argument values can be secrets (the content of a password-mode text entity). */
        override fun toString(): String = "Generic(device=$device, objectId=$objectId, action=$action, args=${args.keys})"
    }

    data class SetLight(
        override val device: String,
        override val objectId: String,
        val on: Boolean? = null,
        val brightness: Float? = null,
        val rgb: Rgb? = null,
        val effect: String? = null,
        override val createdAt: Long,
    ) : PendingCommand
}

object QueueLogic {
    /**
     * Adds [cmd] to [queue]: a switch keeps only its latest wanted state, light changes merge field by field
     * (a later colour keeps an earlier brightness), and button presses are kept individually in order.
     */
    fun enqueue(queue: List<PendingCommand>, cmd: PendingCommand): List<PendingCommand> = when (cmd) {
        is PendingCommand.Press -> queue + cmd
        is PendingCommand.SetSwitch -> queue.filterNot { it is PendingCommand.SetSwitch && it.same(cmd) } + cmd
        is PendingCommand.Generic -> queue.filterNot { it is PendingCommand.Generic && it.same(cmd) && it.action == cmd.action } + cmd
        is PendingCommand.SetLight -> {
            val previous = queue.filterIsInstance<PendingCommand.SetLight>().firstOrNull { it.same(cmd) }
            val merged = if (previous == null) {
                cmd
            } else {
                cmd.copy(
                    on = cmd.on ?: previous.on,
                    brightness = cmd.brightness ?: previous.brightness,
                    rgb = cmd.rgb ?: previous.rgb,
                    effect = cmd.effect ?: previous.effect,
                )
            }
            queue.filterNot { it === previous } + merged
        }
    }

    fun forDevice(queue: List<PendingCommand>, device: String): List<PendingCommand> = queue.filter { it.device == device }

    private fun PendingCommand.same(other: PendingCommand) = device == other.device && objectId == other.objectId
}
