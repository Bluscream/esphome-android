package dev.bluscream.suitcase.service

import dev.bluscream.suitcase.esphome.DeviceInfo
import dev.bluscream.suitcase.esphome.EntityInfo
import dev.bluscream.suitcase.esphome.EntityState
import dev.bluscream.suitcase.esphome.EspHomeClient
import dev.bluscream.suitcase.hotspot.HotspotClient
import dev.bluscream.suitcase.hotspot.LocalNet
import dev.bluscream.suitcase.hotspot.ShizukuStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ClientInfo(val client: HotspotClient, val espName: String?)

enum class Link { STOPPED, NEEDS_SETUP, SEARCHING, CONNECTING, CONNECTED, RETRYING }

data class Status(
    val link: Link = Link.STOPPED,
    val message: String = "",
    val hotspot: LocalNet? = null,
    val station: LocalNet? = null,
    /** Devices on the hotspot; `espName` is set for ESPHome devices (from their Noise hello). */
    val clients: List<ClientInfo> = emptyList(),
    val shizuku: ShizukuStatus = ShizukuStatus.NOT_RUNNING,
    val host: String? = null,
    val foundVia: String? = null,
    val device: DeviceInfo? = null,
    val entities: Map<Int, EntityInfo> = emptyMap(),
    val states: Map<Int, EntityState> = emptyMap(),
)

/** Process-wide state shared by the service (writer) and the UI (reader). */
object GuardState {
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** The live session, for sending commands from the UI; null when not connected. */
    @Volatile var client: EspHomeClient? = null

    fun update(change: (Status) -> Status) = _status.update(change)
}
