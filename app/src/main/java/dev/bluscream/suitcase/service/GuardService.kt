package dev.bluscream.suitcase.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import dev.bluscream.suitcase.data.Commands
import dev.bluscream.suitcase.data.Repository
import dev.bluscream.suitcase.discovery.DeviceFinder
import dev.bluscream.suitcase.discovery.Found
import dev.bluscream.suitcase.esphome.EspHomeClient
import dev.bluscream.suitcase.esphome.InvalidKeyException
import dev.bluscream.suitcase.esphome.NoiseInitiator
import dev.bluscream.suitcase.esphome.ProtocolException
import dev.bluscream.suitcase.hotspot.BatteryExemptions
import dev.bluscream.suitcase.hotspot.Hotspot
import dev.bluscream.suitcase.hotspot.LocalNet
import dev.bluscream.suitcase.hotspot.ShizukuShell
import dev.bluscream.suitcase.hotspot.ShizukuStatus
import dev.bluscream.suitcase.settings.AppSettings
import dev.bluscream.suitcase.settings.Config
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
        startForeground(Notifier.STATUS_ID, notifier.status("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        // A dropped socket must be noticed and an alarm delivered with the screen off.
        wakeLock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "suitcase:guard")
            .apply { acquire() }
        if (job == null) {
            scope.launch(Dispatchers.IO) { BatteryExemptions.apply(packageName) }
            job = scope.launch { settings.config.distinctUntilChanged().collectLatest { supervise(it) } }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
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

    /** Lists hotspot clients and names the ESPHome ones; names are cached per MAC so each device is probed once. */
    private suspend fun listClients(net: LocalNet, espNames: MutableMap<String, String?>): List<ClientInfo> =
        hotspot.clients(net).map { c ->
            val name = if (espNames.containsKey(c.mac)) espNames[c.mac] else finder.probe(c.ip).also { espNames[c.mac] = it }
            if (name != null) Repository.seen(name, c.ip, c.mac, "hotspot client")
            ClientInfo(c, name)
        }

    private suspend fun keepHotspot(config: Config) {
        val espNames = HashMap<String, String?>()
        var wasUp: Boolean? = null
        var downChecks = 0
        while (true) {
            try {
                val up = checkHotspot(espNames)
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
    private suspend fun checkHotspot(espNames: MutableMap<String, String?>): Boolean {
        val shizuku = ShizukuShell.status()
        val up = hotspot.current()
        GuardState.update { it.copy(hotspot = up, station = hotspot.station(), shizuku = shizuku) }
        val clients = if (up != null) listClients(up, espNames) else emptyList()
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
        var wasConnected = false
        val watcher = AlarmWatcher()
        while (scope.isActive) {
            GuardState.update { it.copy(host = null, foundVia = null, device = null) }
            setLink(Link.SEARCHING, "Looking for ${config.deviceName}")
            val nets = listOfNotNull(hotspot.current(), hotspot.station())
            val candidates = GuardState.status.value.clients
                .sortedBy { !it.client.looksLikeEsp }
                .map { it.client.ip }
            val found = Found.manual(config.manualAddress) ?: finder.find(config.deviceName, nets, candidates)
            if (found == null) {
                setLink(Link.SEARCHING, "Not found on ${nets.joinToString { it.iface }.ifBlank { "any network" }}")
                delay(SEARCH_RETRY_MS)
                continue
            }
            GuardState.update { it.copy(host = found.host, foundVia = found.via) }
            setLink(Link.CONNECTING, "Connecting to ${found.host}")
            val failure = session(config, psk, found, watcher) { if (!wasConnected) notifier.connectionRestored(found.host); wasConnected = true }
            if (failure is InvalidKeyException) {
                setLink(Link.NEEDS_SETUP, "API key rejected by the device")
                return
            }
            if (wasConnected) notifier.connectionLost(failure?.message ?: "Device closed the connection")
            wasConnected = false
            setLink(Link.RETRYING, failure?.message ?: "Disconnected")
            delay(RECONNECT_DELAY_MS)
        }
    }

    /** Runs one session; returns the error that ended it, or null for a clean disconnect. */
    private suspend fun session(config: Config, psk: ByteArray, found: Found, watcher: AlarmWatcher, onReady: () -> Unit): Exception? {
        val host = found.host
        val deviceTag = "ESP/${config.deviceName}".take(MAX_TAG)
        val client = EspHomeClient(
            host, psk, "Suitcase Guard (${android.os.Build.MODEL})", found.port,
            log = { msg -> Log.d("SuitcaseApi", msg) },
            deviceLog = { level, text -> Log.println(logPriority(level), deviceTag, text) },
        )
        GuardState.client = client
        watcher.reset()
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
                                Commands.flush(device.name, client)
                            }
                            Repository.sessionStates(device.name, states)
                            setLink(Link.CONNECTED, "Connected to ${device.friendlyName.ifBlank { host }}")
                            onReady()
                            watcher.update(entities, states).forEach { notifier.alarm(it) }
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
        val previous = GuardState.status.value
        if (previous.link == link && previous.message == message) return
        GuardState.update { it.copy(link = link, message = message) }
        notifier.updateStatus(message)
    }

    companion object {
        private const val TAG = "SuitcaseGuard"
        private const val MAX_TAG = 23
        private const val ACTION_STOP = "dev.bluscream.suitcase.STOP"
        private const val HOTSPOT_CHECK_MS = 10_000L
        private const val SEARCH_RETRY_MS = 10_000L
        private const val RECONNECT_DELAY_MS = 3_000L

        fun start(context: Context) = context.startForegroundService(Intent(context, GuardService::class.java))

        fun stop(context: Context) = context.startService(Intent(context, GuardService::class.java).setAction(ACTION_STOP))
    }
}
