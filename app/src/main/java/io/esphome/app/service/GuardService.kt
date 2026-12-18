package io.esphome.app.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import io.esphome.app.data.AlertEngine
import io.esphome.app.data.Commands
import io.esphome.app.data.Repository
import io.esphome.app.discovery.DeviceFinder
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

/** Keeps the hotspot up, finds and stays connected to the suitcase ESP, and raises notifications. */
class GuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private lateinit var notifier: Notifier
    private lateinit var hotspot: Hotspot
    private lateinit var finder: DeviceFinder
    private lateinit var settings: AppSettings
    private var wakeLock: PowerManager.WakeLock? = null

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
            Log.w(TAG, "cannot enter the foreground", e)
        }
        // A dropped socket must be noticed and an alarm delivered with the screen off.
        wakeLock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "suitcase:guard")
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
        GuardState.client?.close()
        GuardState.client = null
        GuardState.update { Status() }
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private suspend fun supervise(config: Config) = coroutineScope {
        if (!config.complete) {
            setLink(Link.NEEDS_SETUP, "Set device name and API key")
            return@coroutineScope
        }
        launch { keepHotspot(config) }
        connectLoop(config)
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
                    Log.i(TAG, "hotspot time is up, stopping it")
                    Log.i(TAG, "hotspot stop: ${hotspot.stop().message}")
                    settings.save(config.copy(keepHotspot = false, hotspotUntil = 0))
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
                        Log.i(TAG, "hotspot down, starting it")
                        val r = hotspot.start(config.ssid, config.password)
                        Log.i(TAG, "hotspot start: ${r.message}")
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
                Log.w(TAG, "hotspot check failed", e)
            }
            delay(HOTSPOT_CHECK_MS)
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

    private suspend fun connectLoop(config: Config) {
        val psk = try {
            NoiseInitiator.decodePsk(config.apiKey)
        } catch (e: ProtocolException) {
            setLink(Link.NEEDS_SETUP, e.message ?: "Invalid API key")
            return
        }
        val watcher = AlertEngine()
        var wasConnected = false
        var searches = 0

        /** One search-and-session round; returns how long to wait before the next, or null to give up. */
        suspend fun round(): Long? {
            GuardState.update { it.copy(host = null, foundVia = null, device = null) }
            setLink(Link.SEARCHING, "Looking for ${config.deviceName}")
            val nets = listOfNotNull(hotspot.current(), hotspot.station())
            val candidates = GuardState.status.value.clients
                .sortedBy { !it.client.looksLikeEsp }
                .map { it.client.ip }
            val found = Found.manual(config.manualAddress)
                ?: finder.find(config.deviceName, nets, candidates, sweep = SearchPolicy.sweep(searches++))
            if (found == null) {
                setLink(Link.SEARCHING, "Not found on ${nets.joinToString { it.iface }.ifBlank { "any network" }}")
                return SEARCH_RETRY_MS
            }
            GuardState.update { it.copy(host = found.host, foundVia = found.via) }
            setLink(Link.CONNECTING, "Connecting to ${found.host}")
            val failure = session(config, psk, found, watcher) {
                if (!wasConnected) notifier.connectionRestored(found.host)
                wasConnected = true
                searches = 0
            }
            if (failure is InvalidKeyException) {
                setLink(Link.NEEDS_SETUP, "API key rejected by the device")
                return null
            }
            if (wasConnected) notifier.connectionLost(failure?.message ?: "Device closed the connection")
            wasConnected = false
            setLink(Link.RETRYING, failure?.message ?: "Disconnected")
            return RECONNECT_DELAY_MS
        }

        while (true) {
            val pause = try {
                round()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // Discovery leans on NSD and Shizuku, which fail in undocumented ways; the guard must outlive them.
                Log.w(TAG, "connect round failed", e)
                setLink(Link.RETRYING, e.message ?: e.javaClass.simpleName)
                RECONNECT_DELAY_MS
            }
            delay(pause ?: return)
        }
    }

    /** Runs one session; returns the error that ended it, or null for a clean disconnect. */
    private suspend fun session(config: Config, psk: ByteArray, found: Found, watcher: AlertEngine, onReady: () -> Unit): Exception? {
        val host = found.host
        val deviceTag = "ESP/${config.deviceName}".take(MAX_TAG)
        val client = EspHomeClient(
            host, psk, "ESPHome (${android.os.Build.MODEL})", found.port,
            log = { msg -> Log.d("ESPHomeApi", msg) },
            deviceLog = { level, text -> Log.println(logPriority(level), deviceTag, text) },
            // Straight from the reader, not through the conflated flows below: a shock pulse shorter than one
            // pass of the mirror would otherwise never reach the watcher.
            onStates = { entities, states ->
                val rules = Repository.alerts.value.filter { it.device == config.deviceName }
                watcher.update(rules, entities, states).forEach { notifier.alert(it) }
            },
        )
        GuardState.client = client
        return try {
            coroutineScope {
                var recorded = false
                val mirror = launch {
                    combine(client.ready, client.device, client.entities, client.states) { ready, device, entities, states ->
                        GuardState.update { it.copy(device = device, entities = entities, states = states) }
                        if (ready && device != null) {
                            if (!recorded) {
                                // Remember the device, then apply whatever was changed while it was away.
                                recorded = true
                                Repository.sessionDevice(device, host, found.via)
                                Repository.sessionEntities(device.name, entities)
                                Repository.initAlerts(device.name, entities.values)
                                Commands.flush(device.name, client)
                            }
                            Repository.sessionStates(device.name, states)
                            setLink(Link.CONNECTED, "Connected to ${device.friendlyName.ifBlank { host }}")
                            onReady()
                        }
                    }.collect {}
                }
                client.run(config.deviceName)
                mirror.cancel()
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            e
        } catch (e: RuntimeException) {
            // Returned like a link failure so the loss is still reported and the loop reconnects.
            Log.w(TAG, "session failed", e)
            e
        } finally {
            client.close()
            GuardState.client = null
            GuardState.update { it.copy(states = emptyMap()) }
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
        private const val SEARCH_RETRY_MS = 10_000L
        private const val RECONNECT_DELAY_MS = 3_000L

        fun start(context: Context) = context.startForegroundService(Intent(context, GuardService::class.java))

        fun stop(context: Context) = context.startService(Intent(context, GuardService::class.java).setAction(ACTION_STOP))
    }
}
