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

    /** The address of [name]'s live, authenticated session; null when it has none. */
    fun sessionHost(name: String): String? = devices[name]?.takeIf { it.link == Link.CONNECTED }?.host?.takeIf { it.isNotBlank() }
    val onlineCount: Int get() = devices.values.count { it.link == Link.CONNECTED }
}

/** Process-wide state shared by the service (writer) and the UI (reader). */
private const val RECONNECT_BUFFER = 16

object GuardState {
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /**
     * A device whose access point the user asked to join (Device screen): requested even though Android has not
     * approved it for the app yet, which shows Android's approval dialog. Cleared once joined or given up.
     */
    val joinAp = MutableStateFlow<String?>(null)

    /** How long a [joinAp] request stays open before it is given up. */
    const val JOIN_AP_MS = 60_000L

    /** Live sessions by device name, for sending commands from the UI. */
    val clients: MutableMap<String, EspHomeClient> = java.util.concurrent.ConcurrentHashMap()

    /** Devices whose session the app itself is ending (key change, forget): not reported as a lost connection. */
    private val closing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Publishes the client of [name]'s session that is about to run. A mark left by an earlier session that was
     * cancelled before it could read it is dropped: it would make this session's end look deliberate and swallow
     * the report of a lost connection.
     */
    @Synchronized
    fun startSession(name: String, client: EspHomeClient) {
        closing.remove(name)
        clients[name] = client
    }

    /**
     * Devices the user asked to reconnect (Device screen): the service ends a live session, tries the last address
     * at once and runs an eager search round without waiting for the usual pause.
     */
    val reconnects = kotlinx.coroutines.channels.Channel<String>(RECONNECT_BUFFER)

    /** Ends [name]'s live session on purpose. The service reconnects at once if the device is still known. */
    @Synchronized
    fun endSession(name: String) {
        val client = clients.remove(name) ?: return
        closing += name
        client.close()
    }

    /** True once for a session ended through [endSession]. */
    @Synchronized
    fun endedOnPurpose(name: String): Boolean = closing.remove(name)

    /** Ends [name]'s session and drops its link, which would otherwise keep counting a forgotten device as online. */
    fun forget(name: String) {
        endSession(name)
        update { it.copy(devices = it.devices - name) }
    }

    fun update(change: (Status) -> Status) = _status.update(change)

    fun setDevice(link: DeviceLink) = update { it.copy(devices = it.devices + (link.name to link)) }
}
