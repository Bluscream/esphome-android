package io.esphome.app.service

import io.esphome.app.esphome.EspHomeClient
import io.esphome.app.hotspot.HotspotClient
import io.esphome.app.hotspot.LocalNet
import io.esphome.app.hotspot.ShizukuStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ClientInfo(val client: HotspotClient, val espName: String?)

enum class Link { STOPPED, NEEDS_SETUP, SEARCHING, CONNECTING, CONNECTED, RETRYING, NEEDS_KEY }

/** One device's connection as the service sees it. */
data class DeviceLink(val name: String, val link: Link, val host: String = "", val via: String = "", val message: String = "")

data class Status(
    /** The background service as a whole: STOPPED, NEEDS_SETUP (no default key) or SEARCHING (running). */
    val link: Link = Link.STOPPED,
    val message: String = "",
    val hotspot: LocalNet? = null,
    val station: LocalNet? = null,
    /** Devices on the hotspot; `espName` is set for ESPHome devices (from their Noise hello). */
    val clients: List<ClientInfo> = emptyList(),
    val shizuku: ShizukuStatus = ShizukuStatus.NOT_RUNNING,
    /** Every device the service has found or is talking to, by ESPHome name. */
    val devices: Map<String, DeviceLink> = emptyMap(),
) {
    fun online(name: String): Boolean = devices[name]?.link == Link.CONNECTED
    val onlineCount: Int get() = devices.values.count { it.link == Link.CONNECTED }
}

/** Process-wide state shared by the service (writer) and the UI (reader). */
object GuardState {
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Live sessions by device name, for sending commands from the UI. */
    val clients: MutableMap<String, EspHomeClient> = java.util.concurrent.ConcurrentHashMap()

    /** Devices whose session the app itself is ending (key change, forget): not reported as a lost connection. */
    private val closing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Ends [name]'s live session on purpose. The service reconnects at once if the device is still known. */
    fun endSession(name: String) {
        closing += name
        val client = clients.remove(name)
        if (client == null) closing.remove(name) else client.close()
    }

    /** True once for a session ended through [endSession]. */
    fun endedOnPurpose(name: String): Boolean = closing.remove(name)

    fun update(change: (Status) -> Status) = _status.update(change)

    fun setDevice(link: DeviceLink) = update { it.copy(devices = it.devices + (link.name to link)) }
}
