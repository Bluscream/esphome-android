package io.esphome.app.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import io.esphome.app.data.AppLog
import io.esphome.app.data.AlertEngine
import io.esphome.app.data.Commands
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.Repeats
import io.esphome.app.data.Repository
import io.esphome.app.discovery.DeviceFinder
import io.esphome.app.logs.LogBook
import io.esphome.app.discovery.Found
import io.esphome.app.discovery.SearchPolicy
import io.esphome.app.esphome.EspHomeClient
import io.esphome.app.esphome.InvalidKeyException
import io.esphome.app.esphome.NoiseInitiator
import io.esphome.app.esphome.ProtocolException
import io.esphome.app.hotspot.BatteryExemptions
import io.esphome.app.hotspot.Hotspot
import io.esphome.app.hotspot.LocalNet
import io.esphome.app.hotspot.ShizukuShell
import io.esphome.app.hotspot.ShizukuStatus
import io.esphome.app.settings.AppSettings
import io.esphome.app.settings.Config
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Addresses worth probing directly: hotspot clients (Espressif MACs first), last known addresses and the fixed
 * address from the settings, which is the only one that can carry a port of its own.
 */
internal fun searchCandidates(
    clients: List<ClientInfo>,
    known: Collection<KnownDevice>,
    manual: Found?,
    gateways: List<String> = emptyList(),
): List<Found> =
    // A Wi-Fi gateway first: on an ESPHome fallback access point (192.168.4.1) it is the device itself.
    gateways.map { Found(it, "Wi-Fi gateway") } +
    clients.sortedBy { !it.client.looksLikeEsp }.map { Found(it.client.ip, "hotspot client") } +
        known.filter { it.lastIp.isNotBlank() }.map { Found(it.lastIp, it.foundVia.ifBlank { "last address" }, it.port) } +
        listOfNotNull(manual)

/** Keeps the hotspot up, finds every ESPHome device in reach, stays connected to all of them, raises notifications. */
class GuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private lateinit var notifier: Notifier
    private lateinit var hotspot: Hotspot
    private lateinit var finder: DeviceFinder
    private lateinit var settings: AppSettings
    private val apWatcher by lazy { ApWatcher(this) }
    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * One alert engine per device for the life of the service, not per session: it has to remember the last values
     * across a reconnect to report a change that happened while the link was down.
     */
    private val alertEngines = java.util.concurrent.ConcurrentHashMap<String, AlertEngine>()

    /**
     * Failed session attempts by device and address. An offline device is tried at every Wi-Fi gateway (at home:
     * the router) each round, which fails the same way each time; logged every time, that alone would push the
     * device's whole capped log out within half an hour.
     */
    private val attempts = Repeats()

    override fun onCreate() {
        super.onCreate()
        notifier = Notifier(this)
        hotspot = Hotspot(this)
        finder = DeviceFinder(this)
        settings = AppSettings(this)
        Repository.init(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // The guard is meant to run until the user stops it; the wake lock is released in onDestroy.
    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(Notifier.STATUS_ID, notifier.status("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (API 31+): a sticky restart while the app is in the
            // background and not battery-exempt. Guarding without the foreground status beats crashing.
            AppLog.w(TAG, "cannot enter the foreground", e)
        }
        // A dropped socket must be noticed and an alarm delivered with the screen off.
        wakeLock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "esphome:connections")
            .apply { acquire() }
        if (job == null) {
            scope.launch(Dispatchers.IO) { BatteryExemptions.apply(packageName) }
            // IO: the loops make blocking Shizuku and socket calls, which would starve the small Default pool.
            job = scope.launch(Dispatchers.IO) {
                settings.config.map { it.forGuard() }.distinctUntilChanged().collectLatest { supervise(it) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        notifier.shutDown()
        GuardState.clients.values.forEach { it.close() }
        GuardState.clients.clear()
        GuardState.update { Status() }
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private suspend fun supervise(config: Config) = coroutineScope {
        launch { keepHotspot(config) }
        if (!config.complete) {
            setLink(Link.NEEDS_SETUP, "Set the default API key in Settings")
            return@coroutineScope
        }
        manageDevices(config)
    }

    /** Lists hotspot clients and names the ESPHome ones (see [ProbeCache]). */
    private suspend fun listClients(net: LocalNet, probes: ProbeCache): List<ClientInfo> {
        val clients = hotspot.clients(net)
        probes.retain(clients.mapTo(HashSet()) { it.mac })
        return clients.map { c ->
            if (probes.shouldProbe(c.mac)) probes.record(c.mac, finder.probe(c.ip))
            val name = probes.name(c.mac)
            if (name != null) Repository.seen(name, c.ip, c.mac, "hotspot client")
            ClientInfo(c, name)
        }
    }

    private suspend fun keepHotspot(config: Config) {
        val probes = ProbeCache()
        var wasUp: Boolean? = null
        var downChecks = 0
        while (true) {
            try {
                if (config.hotspotUntil > 0 && System.currentTimeMillis() >= config.hotspotUntil) {
                    // Timed hotspot over: stop it and keep-alive. The settings change restarts this loop.
                    AppLog.i(TAG, "hotspot time is up, stopping it")
                    AppLog.i(TAG, "hotspot stop: ${hotspot.stop().message}")
                    // Not save(config): this is the guard's normalised copy, which would switch the Logs tab off.
                    settings.endTimedHotspot()
                    return
                }
                val up = checkHotspot(probes)
                if (up) {
                    downChecks = 0
                    if (wasUp == false) notifier.clearHotspotDown()
                } else {
                    downChecks++
                    if (wasUp == true) notifier.hotspotDown(if (config.keepHotspot) "Restarting it" else "Turn it back on")
                    // Two misses in a row: right after a (re)start the Wi-Fi tracker is still empty and one
                    // check can misread; restarting tethering then would kick the ESP off a working hotspot.
                    if (config.keepHotspot && downChecks >= 2 && ShizukuShell.status() == ShizukuStatus.READY) {
                        AppLog.i(TAG, "hotspot down, starting it")
                        val r = hotspot.start(config.ssid, config.password)
                        AppLog.i(TAG, "hotspot start: ${r.message}")
                        if (!r.ok) GuardState.update { s -> s.copy(message = "Hotspot: ${r.message}") }
                        // Give this attempt two checks to show up before trying again.
                        downChecks = 0
                    }
                }
                wasUp = up
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // One bad round (a Shizuku hiccup, a system API change) must not take the guard down.
                AppLog.w(TAG, "hotspot check failed", e)
            }
            // Each check runs Shizuku shell commands; with the hotspot up and every device online it can wait longer.
            delay(if (wasUp == true && allOnline()) HOTSPOT_IDLE_CHECK_MS else HOTSPOT_CHECK_MS)
        }
    }

    /** Refreshes hotspot, Wi-Fi and client state; returns whether the hotspot is up. */
    private suspend fun checkHotspot(probes: ProbeCache): Boolean {
        val shizuku = ShizukuShell.status()
        val up = hotspot.current()
        GuardState.update { it.copy(hotspot = up, station = hotspot.station(), shizuku = shizuku) }
        val clients = if (up != null) listClients(up, probes) else emptyList()
        GuardState.update { it.copy(clients = clients) }
        return up != null
    }

    /**
     * Finds every ESPHome device in reach and keeps one session per device. A device is tried with its own key if
     * one was set, else the default key; one that refuses it is marked as needing a key and left alone until the
     * user enters one. Dropped sessions end and are restarted by the next discovery round.
     */
    private suspend fun manageDevices(config: Config) = coroutineScope {
        Repository.defaultKeyInUse(config.apiKey)
        val sessions = HashMap<String, Job>()
        // One session per device; called from discovery's I/O threads and from this loop.
        val connect: (String, Found) -> Unit = { name, where ->
            if (name in Repository.forgotten.value) {
                // Forgotten by the user: left alone until restored in Settings.
            } else if (name in Repository.needsKey.value) {
                GuardState.setDevice(DeviceLink(name, Link.NEEDS_KEY, where.host, where.via, "Needs its API key"))
            } else {
                synchronized(sessions) {
                    if (sessions[name]?.isActive != true) sessions[name] = launch { runDeviceGuarded(config, name, where) }
                }
            }
        }
        // A device that discovery just heard from.
        val start: (String, Found) -> Unit = { name, where ->
            Repository.seen(name, where.host, "", where.via, where.port)
            connect(name, where)
        }
        launch { watchDeviceAps(config, connect) }
        // Known devices first, straight at their last address: the session's own handshake checks the name, so a
        // reused address just fails and discovery takes over. Reconnects in about a second instead of a full round.
        // Only an attempt, not a sighting: "last seen" must not jump to now for a device that is away.
        val manual = Found.manual(config.manualAddress)
        for (d in Repository.devices.value.values) {
            if (d.lastIp.isNotBlank()) connect(d.name, Found(d.lastIp, d.foundVia.ifBlank { "last address" }, d.port))
        }
        val rounds = SearchPolicy.Rounds()
        val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        launch {
            for (name in GuardState.reconnects) {
                AppLog.i(TAG, "reconnect asked for", device = name)
                GuardState.endSession(name)
                // A session still retrying on its own schedule would otherwise keep the slot and swallow the attempt.
                synchronized(sessions) { sessions[name]?.takeIf { GuardState.status.value.online(name).not() }?.cancel() }
                Repository.devices.value[name]?.takeIf { it.lastIp.isNotBlank() }?.let { d ->
                    connect(name, Found(d.lastIp, d.foundVia.ifBlank { "last address" }, d.port))
                }
                rounds.restart()
                wake.trySend(Unit)
            }
        }
        // The pause between rounds, cut short by a reconnect request.
        suspend fun pause() {
            kotlinx.coroutines.withTimeoutOrNull(DISCOVERY_MS) { wake.receive() }
        }
        while (true) {
            try {
                val sweep = rounds.next(allOnline())
                if (sweep == null) {
                    setLink(Link.SEARCHING, summary())
                    pause()
                    continue
                }
                val nets = listOfNotNull(hotspot.current(), hotspot.station())
                val candidates = searchCandidates(GuardState.status.value.clients, Repository.devices.value.values, manual, hotspot.stationGateways())
                // Devices with a live session are not probed again: the probe's dummy handshake makes the
                // firmware log a HANDSHAKESTATE_READ_FAILED warning every round.
                // By address and port: two devices behind one host on different ports must not hide each other.
                val busy = synchronized(sessions) {
                    GuardState.status.value.devices.values.filter { sessions[it.name]?.isActive == true }
                        .mapTo(HashSet()) { it.host to (Repository.devices.value[it.name]?.port ?: EspHomeClient.DEFAULT_PORT) }
                }
                // The sweep only probes the default port, so only sessions there make a host not worth sweeping.
                val busyHosts = busy.filter { it.second == EspHomeClient.DEFAULT_PORT }.mapTo(HashSet()) { it.first }
                finder.discover(nets, candidates.filter { (it.host to it.port) !in busy }, sweep = sweep, skip = busyHosts, onFound = start)
                tryGateways(busy, connect)
                setLink(Link.SEARCHING, summary())
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // Discovery leans on NSD and Shizuku, which fail in undocumented ways; the service must outlive them.
                AppLog.w(TAG, "discovery round failed", e)
            }
            pause()
        }
    }

    /**
     * A full session attempt at the gateway of every Wi-Fi the phone is a client of (and of a joined device access
     * point) for each offline device, not only the quick name probe: on a device's own access point the gateway is
     * the device, and a firmware that drops the probe may still take a real session. The session's handshake
     * checks the name, so trying a device that is not there just fails and is logged with how far it got.
     */
    private fun tryGateways(busy: Set<Pair<String, Int>>, connect: (String, Found) -> Unit) {
        val gateways = (hotspot.stationGateways() + listOfNotNull(apWatcher.gateway)).distinct()
            .filter { (it to EspHomeClient.DEFAULT_PORT) !in busy }
        if (gateways.isEmpty()) return
        val status = GuardState.status.value
        val offline = reachableNames().filter { !status.online(it) }.sorted().take(MAX_GATEWAY_TRIES)
        for (gw in gateways) {
            for (name in offline) {
                // The session logs its own "connecting to … (Wi-Fi gateway)".
                connect(name, Found(gw, "Wi-Fi gateway"))
            }
        }
    }

    /**
     * Devices worth an attempt elsewhere than where they were found. One that needs its key gets no session, so
     * an attempt would only overwrite the address shown for it with the gateway's.
     */
    private fun allOnline(): Boolean {
        val names = reachableNames()
        val status = GuardState.status.value
        return names.isNotEmpty() && names.all { status.online(it) }
    }

    private fun reachableNames(): Set<String> = Repository.devices.value.keys - Repository.forgotten.value - Repository.needsKey.value

    /**
     * Joins the fallback access point of an offline device when one is in range (see [ApWatcher]), one device at a
     * time in turn, and connects to the device on it. Released once every device is online or the guard stops.
     */
    private suspend fun watchDeviceAps(config: Config, connect: (String, Found) -> Unit) {
        if (config.apPassword.isBlank()) return
        var turn = 0
        var asked: String? = null
        var askedAt = 0L
        try {
            while (true) {
                val status = GuardState.status.value
                val names = reachableNames()
                val request = GuardState.joinAp.value
                if (request != asked) {
                    asked = request
                    askedAt = System.currentTimeMillis()
                }
                // Given up after a while, or the request (and the screen's button) would wait forever.
                if (request != null && System.currentTimeMillis() - askedAt > GuardState.JOIN_AP_MS) GuardState.joinAp.compareAndSet(request, null)
                val wanted = GuardState.joinAp.value?.takeIf { it in names && !status.online(it) }
                val held = apWatcher.requested?.let { ssid -> names.firstOrNull { ApWatcher.ssidFor(it) == ssid } }
                val gateway = apWatcher.gateway
                if (held != null && held == wanted && (gateway != null || apWatcher.unavailable)) GuardState.joinAp.value = null
                when {
                    // On its access point: (re)connect there whenever the session is down.
                    held != null && gateway != null -> if (!status.online(held)) connect(held, Found(gateway, "device access point"))
                    // Asked for by the user: request it now, approved or not (Android then asks once).
                    wanted != null && held != wanted -> apWatcher.hold(ApWatcher.ssidFor(wanted), config.apPassword)
                    // Still searching for this one.
                    held != null && !apWatcher.unavailable && !status.online(held) -> Unit
                    else -> {
                        // Only access points approved before: any other request pops Android's dialog every round.
                        val offline = names.filter { !status.online(it) && apWatcher.approved(ApWatcher.ssidFor(it)) }.sorted()
                        if (offline.isEmpty()) apWatcher.release() else apWatcher.hold(ApWatcher.ssidFor(offline[turn++ % offline.size]), config.apPassword)
                    }
                }
                delay(AP_CHECK_MS)
            }
        } finally {
            apWatcher.release()
        }
    }

    private fun summary(): String {
        val s = GuardState.status.value
        val known = Repository.devices.value.size
        return "${s.onlineCount} of $known device${if (known == 1) "" else "s"} online"
    }

    /**
     * Keeps one device's trouble to itself: an unexpected failure must not cancel the other sessions through the
     * shared scope, and a session ended by a restart (new settings) must not leave the device shown as connected.
     */
    private suspend fun runDeviceGuarded(config: Config, name: String, found: Found) {
        try {
            // A session the app ended on purpose (new key) starts again straight away; a forgotten device does not.
            do {
                val again = runDevice(config, name, found)
            } while (again && name in Repository.devices.value && name !in Repository.forgotten.value)
            // Its alert memory goes with it; a device found again later starts fresh.
            if (name in Repository.forgotten.value) alertEngines.remove(name)
        } catch (e: CancellationException) {
            markDisconnected(name, found)
            throw e
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "handling $name failed", e, device = name)
            markDisconnected(name, found)
        }
    }

    private fun markDisconnected(name: String, found: Found) {
        // After onDestroy the state was already reset; an unwinding coroutine must not write into it.
        if (!scope.isActive) return
        if (GuardState.status.value.devices[name]?.link == Link.NEEDS_KEY) return
        GuardState.setDevice(DeviceLink(name, Link.RETRYING, found.host, found.via, "Disconnected"))
    }

    /**
     * One device's session from connect to disconnect, with its alerts, queue flush and notifications. Returns true
     * when the app ended it on purpose and it should be started again.
     */
    private suspend fun runDevice(config: Config, name: String, found: Found): Boolean {
        val key = Repository.keyFor(name) ?: config.apiKey
        val psk = try {
            NoiseInitiator.decodePsk(key)
        } catch (_: ProtocolException) {
            Repository.markNeedsKey(name)
            GuardState.setDevice(DeviceLink(name, Link.NEEDS_KEY, found.host, found.via, "Stored key is invalid"))
            return false
        }
        GuardState.setDevice(DeviceLink(name, Link.CONNECTING, found.host, found.via, "Connecting"))
        val started = System.currentTimeMillis()
        // This address already failed: say nothing more about it until it connects or fails in another way.
        val target = "$name@${found.host}:${found.port}"
        val repeat = attempts.known(target)
        val connecting = "connecting to ${found.host}:${found.port} (${found.via})"
        if (repeat) AppLog.d(TAG, "$name: $connecting") else AppLog.i(TAG, connecting, device = name)
        var connected = false
        var stage = "not started"
        val onStage: (String) -> Unit = {
            stage = it
            if (repeat && !connected) AppLog.d("ESPHomeApi", "$name: $it") else AppLog.i("ESPHomeApi", it, device = name)
        }
        val failure = session(name, psk, found, onStage) {
            if (!connected) {
                GuardState.setDevice(DeviceLink(name, Link.CONNECTED, found.host, found.via, "Connected"))
                attempts.forget(target)
                AppLog.i(TAG, "connected to ${found.host}:${found.port} in ${System.currentTimeMillis() - started} ms", device = name)
            }
            connected = true
            setLink(Link.SEARCHING, summary())
        }
        if (failure != null) logSessionEnd(name, found, connected, repeat, stage, failure)
        if (GuardState.endedOnPurpose(name)) return true
        when {
            failure is InvalidKeyException -> {
                Repository.markNeedsKey(name)
                GuardState.setDevice(DeviceLink(name, Link.NEEDS_KEY, found.host, found.via, "Refused the API key"))
                notifier.needsKey(name)
            }
            else -> {
                if (connected) notifier.connectionLost(name, failure?.message ?: "closed the connection")
                GuardState.setDevice(DeviceLink(name, Link.RETRYING, found.host, found.via, failure?.message ?: "Disconnected"))
            }
        }
        setLink(Link.SEARCHING, summary())
        return false
    }

    /** Logs why a session ended; an attempt that never connected and failed like the one before it only to logcat. */
    private fun logSessionEnd(name: String, found: Found, connected: Boolean, repeat: Boolean, stage: String, failure: Exception) {
        val text = "session ended: ${failure.javaClass.simpleName}: ${failure.message}"
        // Digits are left out of the outcome: the stage names the local port, which differs on every try.
        val outcome = "${failure.javaClass.simpleName} after ${stage.filterNot(Char::isDigit)}"
        when {
            connected -> AppLog.i(TAG, text, device = name)
            !attempts.isNew("$name@${found.host}:${found.port}", outcome) -> AppLog.d(TAG, "$name: $text")
            // Its stages were not logged; the last one says how far this attempt got.
            repeat -> AppLog.i(TAG, "${found.host}:${found.port} (${found.via}) fails differently now, after \"$stage\": ${failure.javaClass.simpleName}: ${failure.message}", device = name)
            else -> AppLog.i(TAG, text, device = name)
        }
    }

    /** Runs one session; returns the error that ended it, or null for a clean disconnect. */
    private suspend fun session(name: String, psk: ByteArray, found: Found, onStage: (String) -> Unit, onReady: () -> Unit): Exception? {
        val host = found.host
        val deviceTag = "ESP/$name".take(MAX_TAG)
        val alerts = alertEngines.getOrPut(name) { AlertEngine() }
        val client = EspHomeClient(
            host, psk, "ESPHome (${android.os.Build.MODEL})", found.port,
            // Not every state: with several devices that chatter evicts everything else from a small log buffer.
            log = { msg ->
                when {
                    // Connection steps go to the device's own log, so a failure shows how far it got.
                    msg.startsWith("stage ") -> onStage(msg.removePrefix("stage "))
                    !msg.startsWith("state ") -> Log.d("ESPHomeApi", "$name: $msg")
                }
            },
            deviceLog = { level, text ->
                Log.println(logPriority(level), deviceTag, text)
                LogBook.add(name, "device: $text")
            },
            // Straight from the reader, not through the conflated flows below: a pulse shorter than one pass of the
            // mirror would otherwise never reach the alert engine.
            onStates = { entities, states, reported ->
                val rules = Repository.alerts.value.filter { it.device == name }
                alerts.update(rules, entities, states, reported).forEach { notifier.alert(it) }
            },
        )
        GuardState.startSession(name, client)
        return try {
            coroutineScope {
                var recorded = false
                val mirror = launch {
                    combine(client.ready, client.device, client.entities, client.states) { ready, device, entities, states ->
                        if (ready && device != null) {
                            if (!recorded) {
                                // Remember the device, then apply whatever was changed while it was away.
                                recorded = true
                                Repository.sessionDevice(device, host, found.via, found.port)
                                Repository.sessionEntities(device.name, entities)
                                Repository.initAlerts(device.name, entities.values)
                                Commands.flush(device.name, client)
                                onReady()
                            }
                            Repository.sessionStates(device.name, states)
                        }
                    }.collect {}
                }
                client.run(name)
                mirror.cancel()
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            e
        } catch (e: RuntimeException) {
            // Returned like a link failure so the loss is still reported and the device is retried.
            AppLog.w(TAG, "session failed", e, device = name)
            e
        } finally {
            client.close()
            GuardState.clients.remove(name, client)
            Repository.flushState()
        }
    }

    private fun logPriority(espLevel: Int): Int = when (espLevel) {
        1 -> Log.ERROR
        2 -> Log.WARN
        3, 4 -> Log.INFO
        else -> Log.DEBUG
    }

    private fun setLink(link: Link, message: String) {
        // Coroutines still unwinding after onDestroy must not write a stale state over the reset one.
        if (!scope.isActive) return
        val previous = GuardState.status.value
        if (previous.link == link && previous.message == message) return
        GuardState.update { it.copy(link = link, message = message) }
        notifier.updateStatus(message)
    }

    companion object {
        private const val TAG = "ESPHomeGuard"
        private const val MAX_TAG = 23
        private const val ACTION_STOP = "io.esphome.app.STOP"
        private const val HOTSPOT_CHECK_MS = 10_000L
        private const val HOTSPOT_IDLE_CHECK_MS = 30_000L
        private const val DISCOVERY_MS = 15_000L
        private const val AP_CHECK_MS = 10_000L
        private const val MAX_GATEWAY_TRIES = 3

        fun start(context: Context) = context.startForegroundService(Intent(context, GuardService::class.java))

        fun stop(context: Context) = context.startService(Intent(context, GuardService::class.java).setAction(ACTION_STOP))
    }
}
