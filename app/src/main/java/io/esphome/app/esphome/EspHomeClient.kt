package io.esphome.app.esphome

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.net.InetSocketAddress
import java.net.Socket

/**
 * One native-API session with an ESPHome device over Noise. [run] connects, lists entities, subscribes to states
 * and returns (or throws) when the connection ends. Commands may be sent from any thread while it runs. A client
 * serves one session: after [close] it stays closed.
 */
class EspHomeClient(
    private val host: String,
    private val psk: ByteArray,
    private val clientInfo: String,
    private val port: Int = DEFAULT_PORT,
    /** Optional diagnostics sink (logcat on Android); never receives key material. */
    private val log: ((String) -> Unit)? = null,
    /** Receives the device's own log lines (level, text) when set; subscribes at INFO. */
    private val deviceLog: ((Int, String) -> Unit)? = null,
    /**
     * Called on the reader thread after every state message with the entities and states known so far and the key
     * of the entity that just reported. Unlike [states], which is conflated, this sees each change, so a short
     * pulse (a shock sensor) is never skipped and a repeated event is told apart from no event.
     */
    private val onStates: ((Map<Int, EntityInfo>, Map<Int, EntityState>, Int) -> Unit)? = null,
) {
    private val _device = MutableStateFlow<DeviceInfo?>(null)
    private val _entities = MutableStateFlow<Map<Int, EntityInfo>>(emptyMap())
    private val _states = MutableStateFlow<Map<Int, EntityState>>(emptyMap())
    private val _ready = MutableStateFlow(false)
    private val _services = MutableStateFlow<Map<String, ServiceInfo>>(emptyMap())

    val device: StateFlow<DeviceInfo?> = _device.asStateFlow()
    val entities: StateFlow<Map<Int, EntityInfo>> = _entities.asStateFlow()
    val states: StateFlow<Map<Int, EntityState>> = _states.asStateFlow()

    /** User-defined actions (`api: actions:`) by name. */
    val services: StateFlow<Map<String, ServiceInfo>> = _services.asStateFlow()

    /** True once entities are listed and states are subscribed. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    @Volatile private var transport: NoiseTransport? = null
    @Volatile private var socket: Socket? = null

    @Volatile private var closeRequested = false

    /**
     * Connects and serves the session until the device disconnects, the link dies, or the caller is cancelled.
     * Throws IOException when the link fails; returns normally after [close] or a device-initiated disconnect.
     */
    /** How far the current/last session got, for the logs: "connecting", "connected …", "handshake ok", … */
    @Volatile var stage: String = "not started"
        private set

    private fun stage(text: String) {
        stage = text
        log?.invoke("stage $text")
    }

    suspend fun run(expectedName: String?) {
        try {
            session(expectedName)
        } catch (e: java.io.IOException) {
            // A cancelled session closes its socket to unblock the reader; that is a cancellation, not a link failure.
            currentCoroutineContext().ensureActive()
            if (!closeRequested) throw e
        }
    }

    private suspend fun session(expectedName: String?) = coroutineScope {
        val s = Socket()
        socket = s
        // close() can come before the socket exists (the client is published before it runs); it must still win,
        // or the session it was meant to end would connect and live on unnoticed.
        if (closeRequested) {
            closeSocket()
            return@coroutineScope
        }
        // Blocking socket calls ignore thread interrupts, so cancellation (a settings change, a failed ping) would
        // otherwise wait for the next message or the read timeout. Undispatched: registered before any I/O starts.
        launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                closeSocket()
            }
        }
        try {
            runInterruptible(Dispatchers.IO) {
                val route = SocketRouting.prepare(s, host)
                stage("connecting to $host:$port via $route")
                s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                stage("TCP connected from ${s.localAddress?.hostAddress}:${s.localPort}, starting the Noise handshake")
                // A device that accepts but never answers must not stall the guard for the full read timeout.
                s.soTimeout = HANDSHAKE_TIMEOUT_MS
                s.tcpNoDelay = true
            }
            val t = NoiseTransport(s.getInputStream(), s.getOutputStream())
            runInterruptible(Dispatchers.IO) {
                t.handshake(psk) { hello ->
                    stage("server hello from '${hello.name}' (${hello.mac.ifBlank { "no MAC" }})")
                    if (expectedName != null && hello.name.isNotEmpty() && hello.name != expectedName) {
                        throw ProtocolException("found '${hello.name}' at $host, expected '$expectedName'")
                    }
                }
            }
            stage("handshake ok, key accepted")
            s.soTimeout = READ_TIMEOUT_MS
            transport = t
            t.send(MsgType.HELLO_REQUEST, Messages.hello(clientInfo))
            // Same as aioesphomeapi: an empty login, never answered by firmware without a password.
            t.send(MsgType.AUTHENTICATION_REQUEST, ByteArray(0))
            t.send(MsgType.DEVICE_INFO_REQUEST, ByteArray(0))
            t.send(MsgType.LIST_ENTITIES_REQUEST, ByteArray(0))
            launch {
                while (isActive) {
                    delay(PING_INTERVAL_MS)
                    runInterruptible(Dispatchers.IO) { t.send(MsgType.PING_REQUEST, ByteArray(0)) }
                }
            }
            runInterruptible(Dispatchers.IO) { readLoop(t) }
            coroutineContext.cancelChildren()
        } finally {
            closeSocket()
        }
    }

    fun setSwitch(key: Int, on: Boolean) = send(MsgType.SWITCH_COMMAND, Messages.switchCommand(key, on))

    /** Sends an action of a richer entity type; throws IllegalArgumentException if it does not apply to [entity]. */
    fun command(entity: EntityInfo, action: String, args: Map<String, String>) {
        val (type, payload) = ExtendedEntities.command(entity.kind, entity.key, action, args)
            ?: throw IllegalArgumentException("'$action' does not apply to ${entity.kind}")
        send(type, payload)
    }

    /** Runs the user-defined action [name]; IllegalArgumentException if the device has none by that name. */
    fun execute(name: String, args: Map<String, String>) {
        val service = _services.value[name] ?: throw IllegalArgumentException("the device has no action '$name'")
        // Through the transport directly: send() logs, and these arguments can be secrets (a Wi-Fi password).
        val t = transport ?: throw IllegalStateException("not connected")
        log?.invoke("execute action $name (${args.keys})")
        t.send(MsgType.EXECUTE_SERVICE, Messages.executeService(service, args))
    }

    fun pressButton(key: Int) = send(MsgType.BUTTON_COMMAND, Messages.buttonCommand(key))

    fun setLight(key: Int, on: Boolean? = null, brightness: Float? = null, rgb: Rgb? = null, effect: String? = null) =
        send(MsgType.LIGHT_COMMAND, Messages.lightCommand(key, on, brightness, rgb, effect))

    /** Ends the session on purpose; [run] then returns instead of throwing, also when it had not started yet. */
    fun close() {
        closeRequested = true
        closeSocket()
    }

    private fun closeSocket() {
        _ready.value = false
        transport = null
        try {
            socket?.close()
        } catch (_: java.io.IOException) {
            // Closing a broken socket can fail; it is discarded either way.
        }
        socket = null
    }

    private fun send(type: Int, data: ByteArray) {
        val t = transport ?: throw IllegalStateException("not connected")
        log?.invoke("send type $type (${data.size} bytes)")
        t.send(type, data)
    }

    private fun readLoop(t: NoiseTransport) {
        while (true) {
            val (type, data) = t.receive()
            when (type) {
                MsgType.HELLO_RESPONSE, MsgType.PING_RESPONSE -> Unit
                MsgType.DEVICE_INFO_RESPONSE -> _device.value = Messages.deviceInfo(data)
                MsgType.LIST_SERVICES -> Messages.service(data).let { sv -> _services.update { it + (sv.name to sv) } }
                MsgType.LIST_ENTITIES_DONE -> {
                    stage("entities listed (${_entities.value.size}), subscribing")
                    t.send(MsgType.SUBSCRIBE_STATES, ByteArray(0))
                    if (deviceLog != null) t.send(MsgType.SUBSCRIBE_LOGS_REQUEST, Messages.subscribeLogs(LOG_LEVEL_INFO))
                    _ready.value = true
                }
                MsgType.PING_REQUEST -> t.send(MsgType.PING_RESPONSE, ByteArray(0))
                MsgType.SUBSCRIBE_LOGS_RESPONSE -> Messages.log(data).let { (level, text) -> deviceLog?.invoke(level, text) }
                MsgType.GET_TIME_REQUEST ->
                    t.send(MsgType.GET_TIME_RESPONSE, Messages.timeResponse(System.currentTimeMillis() / MILLIS))
                MsgType.DISCONNECT_REQUEST -> {
                    t.send(MsgType.DISCONNECT_RESPONSE, ByteArray(0))
                    return
                }
                else -> handleEntityMessage(type, data)
            }
        }
    }

    private fun handleEntityMessage(type: Int, data: ByteArray) {
        val entity = Messages.entity(type, data)
        if (entity != null) {
            _entities.update { it + (entity.key to entity) }
            return
        }
        val state = Messages.state(type, data)
        if (state == null) {
            log?.invoke("ignored message type $type (${data.size} bytes)")
            return
        }
        val info = _entities.value[state.key]
        // A text entity in password mode reports its content as state; that never belongs in a log.
        log?.invoke("state ${info?.objectId ?: state.key}: ${if (info != null && "password" in info.features) "(hidden)" else state}")
        _states.update { it + (state.key to state) }
        onStates?.invoke(_entities.value, _states.value, state.key)
    }

    companion object {
        const val DEFAULT_PORT = 6053
        private const val LOG_LEVEL_INFO = 3
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private const val PING_INTERVAL_MS = 20_000L
        // Three missed pings and the link counts as dead.
        private const val READ_TIMEOUT_MS = 65_000
        private const val MILLIS = 1000L
    }
}
