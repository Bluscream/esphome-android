package io.esphome.app.discovery

import io.esphome.app.data.AppLog
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import io.esphome.app.esphome.EspHomeClient
import io.esphome.app.esphome.NoiseTransport
import io.esphome.app.esphome.SocketRouting
import io.esphome.app.hotspot.LocalNet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executor
import kotlin.coroutines.resume

data class Found(val host: String, val via: String, val port: Int = EspHomeClient.DEFAULT_PORT) {
    companion object {
        /** Parses a manual `host[:port]`; returns null when it is blank or the port is not a number. */
        fun manual(address: String): Found? {
            val trimmed = address.trim()
            if (trimmed.isEmpty()) return null
            val colon = trimmed.lastIndexOf(':')
            if (colon < 0) return Found(trimmed, "manual address")
            val port = trimmed.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..MAX_PORT } ?: return null
            return Found(trimmed.substring(0, colon), "manual address", port)
        }

        private const val MAX_PORT = 65535
    }
}

/**
 * How often the search does its expensive part. A suitcase that is away for hours would otherwise have the phone
 * open ~250 sockets per network every round, around the clock.
 */
object SearchPolicy {
    private const val EAGER_ROUNDS = 3
    private const val SWEEP_EVERY = 6

    /** While every device is online, only every this many rounds looks for new ones (mDNS and candidates). */
    private const val IDLE_EVERY = 8

    /** Whether search round [round] (0-based, counted since a device was last seen going offline) sweeps the subnets. */
    fun sweep(round: Int): Boolean = round < EAGER_ROUNDS || round % SWEEP_EVERY == 0

    /**
     * Counts the guard's discovery rounds. While every known device is online there is nothing to find but new
     * devices, so most rounds are skipped (no multicast lock, no probes, no sweep). Once one is offline the count
     * starts over, so the search for it is eager again.
     */
    class Rounds {
        private var round = 0
        private var idle = 0

        /** The next round: null to skip it, else whether it sweeps the subnets. */
        fun next(allOnline: Boolean): Boolean? {
            if (allOnline) {
                round = 0
                return if (idle++ % IDLE_EVERY == IDLE_EVERY - 1) false else null
            }
            idle = 0
            return sweep(round++)
        }

        /** The user asked to reconnect: the next rounds search eagerly again, sweep included. */
        fun restart() {
            round = 0
            idle = 0
        }
    }
}

/** Finds ESPHome devices: known addresses, mDNS, then a scan of the given /24 networks for port 6053. */
class DeviceFinder(private val context: Context) {
    /**
     * Every ESPHome device that answers: [candidates] (hotspot clients and last known addresses, probed with a long
     * timeout, because an ESP8266 behind a phone hotspot often needs well over a second to accept a connection),
     * mDNS browsing, and with [sweep] a full scan of [nets]. Keyed by ESPHome name; the first source wins.
     */
    suspend fun discover(
        nets: List<LocalNet>,
        candidates: List<Found>,
        sweep: Boolean,
        skip: Set<String> = emptySet(),
        onFound: (String, Found) -> Unit = { _, _ -> },
    ): Map<String, Found> = coroutineScope {
        val found = java.util.concurrent.ConcurrentHashMap<String, Found>()
        // Reported the moment a source sees a device, so its session need not wait for mDNS and the sweep.
        fun add(name: String, where: Found) {
            if (found.putIfAbsent(name, where) == null) onFound(name, where)
        }
        val gate = Semaphore(PARALLEL)
        candidates.distinctBy { it.host to it.port }.map { c ->
            async(Dispatchers.IO) { gate.withPermit { probe(c.host, CANDIDATE_TIMEOUT_MS, port = c.port)?.let { add(it, c) } } }
        }.awaitAll()
        for ((name, ip) in mdnsAll()) add(name, Found(ip, "mDNS"))
        if (sweep) {
            for (net in nets) scanAll(net, skip).forEach { (name, ip) -> add(name, Found(ip, "scan of ${net.iface}")) }
        }
        found
    }

    /** Browses `_esphomelib._tcp` for [BROWSE_MS] and resolves each service; returns name → IPv4. */
    private suspend fun mdnsAll(): Map<String, String> {
        val nsd = context.getSystemService(NsdManager::class.java)
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("esphome-mdns").apply { setReferenceCounted(false) }
        val names = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                names += info.serviceName
            }

            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        lock.acquire()
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            delay(BROWSE_MS)
        } finally {
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: IllegalArgumentException) {
                // Discovery never started (e.g. no network); nothing to stop.
            }
            lock.release()
        }
        suspend fun one(n: String) = withTimeoutOrNull(MDNS_TIMEOUT_MS) { resolve(n) }?.let { n to it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return resolveInTurn(names)
        return coroutineScope { names.map { n -> async { one(n) } }.awaitAll() }.filterNotNull().toMap()
    }

    /**
     * Before Android 14 NsdManager refuses a second resolve while one runs (FAILURE_ALREADY_ACTIVE), and a resolve
     * cannot be stopped (stopServiceResolution is API 34). After one times out it may still be running, so the rest
     * of this round is left for the next one instead of failing against it.
     */
    private suspend fun resolveInTurn(names: Set<String>): Map<String, String> {
        val resolved = HashMap<String, String>()
        for (n in names) {
            // "" marks a resolve that ended (failed) in time; null, one that timed out and may still run.
            val ip = withTimeoutOrNull(MDNS_TIMEOUT_MS) { resolve(n).orEmpty() } ?: break
            if (ip.isNotEmpty()) resolved[n] = ip
        }
        return resolved
    }

    /** Every address of a /24 around [net] that answers as an ESPHome device: name → IP. */
    private suspend fun scanAll(net: LocalNet, skip: Set<String>): Map<String, String> = coroutineScope {
        val base = net.address.address
        val own = base[3].toInt() and 0xFF
        val gate = Semaphore(PARALLEL)
        (1..LAST_HOST).filter { it != own }.map { last ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val ip = InetAddress.getByAddress(byteArrayOf(base[0], base[1], base[2], last.toByte())).hostAddress
                    ip?.takeIf { it !in skip }?.let { probe(it, SCAN_TIMEOUT_MS, quiet = true)?.let { name -> name to ip } }
                }
            }
        }.awaitAll().filterNotNull().toMap()
    }

    private suspend fun resolve(deviceName: String): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) resolveModern(deviceName) else resolveLegacy(deviceName)

    // resolveService is the only resolver below Android 14; it is deprecated from 14 on, where resolveModern is used.
    @Suppress("DEPRECATION")
    private suspend fun resolveLegacy(deviceName: String): String? = suspendCancellableCoroutine { cont ->
        val nsd = context.getSystemService(NsdManager::class.java)
        val service = NsdServiceInfo().apply {
            serviceName = deviceName
            serviceType = SERVICE_TYPE
        }
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                if (cont.isActive) cont.resume((info.host as? Inet4Address)?.hostAddress)
            }
        })
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun resolveModern(deviceName: String): String? {
        val nsd = context.getSystemService(NsdManager::class.java)
        val service = NsdServiceInfo().apply {
            serviceName = deviceName
            serviceType = SERVICE_TYPE
        }
        // Callbacks only resume a continuation, so they run inline. A private pool that is shut down after
        // unregistering crashes the app: Android still posts onServiceInfoCallbackUnregistered to it (seen on 14).
        val executor = Executor { it.run() }
        var registered: NsdManager.ServiceInfoCallback? = null
        try {
            return suspendCancellableCoroutine { cont ->
                val callback = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onServiceUpdated(info: NsdServiceInfo) {
                        val host = info.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
                        if (host != null && cont.isActive) cont.resume(host)
                    }

                    override fun onServiceLost() = Unit
                    override fun onServiceInfoCallbackUnregistered() = Unit
                }
                nsd.registerServiceInfoCallback(service, executor, callback)
                registered = callback
            }
        } finally {
            registered?.let {
                try {
                    nsd.unregisterServiceInfoCallback(it)
                } catch (_: IllegalArgumentException) {
                    // Already unregistered by the system after a registration failure.
                }
            }
        }
    }

    suspend fun probe(ip: String, timeoutMs: Int = CANDIDATE_TIMEOUT_MS, quiet: Boolean = false, port: Int = EspHomeClient.DEFAULT_PORT): String? =
        probeName(ip, port, timeoutMs, quiet)

    private companion object {
        const val SERVICE_TYPE = "_esphomelib._tcp"
        const val BROWSE_MS = 4_000L
        const val MDNS_TIMEOUT_MS = 6_000L
        const val CANDIDATE_TIMEOUT_MS = 2_500
        const val SCAN_TIMEOUT_MS = 1_200
        const val PARALLEL = 24
        const val LAST_HOST = 254
    }
}

/** Opens the API port and reads the Noise server hello, which carries the device name, without a key. */
internal suspend fun probeName(ip: String, port: Int, timeoutMs: Int, quiet: Boolean = false): String? = withContext(Dispatchers.IO) {
    var stage = "binding"
    runCatching {
        Socket().use { s ->
            val route = SocketRouting.prepare(s, ip)
            stage = "connecting via $route"
            s.connect(InetSocketAddress(ip, port), timeoutMs)
            stage = "connected from ${s.localAddress?.hostAddress}, waiting for the server hello"
            s.soTimeout = timeoutMs * 2
            s.getOutputStream().apply {
                // Client hello plus a dummy handshake frame: the device answers with its server hello first.
                write(byteArrayOf(1, 0, 0, 1, 0, 1, 0))
                flush()
            }
            val input = DataInputStream(s.getInputStream())
            val indicator = input.readUnsignedByte()
            if (indicator != 1) {
                stage = "answered with indicator byte $indicator (not ESPHome's encrypted API: plaintext API or another service)"
                if (!quiet) probeLog("$ip:$port", stage, "probe $ip:$port: $stage")
                return@runCatching null
            }
            stage = "reading the server hello"
            val payload = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
            NoiseTransport.parseServerHello(payload).name
        }
    }.onFailure { e ->
        // A sweep hits mostly empty addresses; only failures of real candidates are worth a log line.
        // The message is left out of the outcome: it carries the local port, which differs on every try.
        if (!quiet) probeLog("$ip:$port", "$stage: ${e.javaClass.simpleName}", "probe $ip:$port failed while $stage: ${e.javaClass.simpleName}: ${e.message}")
    }.getOrNull()?.also { probeOutcomes.forget("$ip:$port") }
}

private val probeOutcomes = io.esphome.app.data.Repeats()

/**
 * Candidates are probed every discovery round, and an offline device's last address or the home router fails the
 * same way each time: the app's own log gets that once per address, and again only when the outcome changes.
 */
private fun probeLog(target: String, outcome: String, text: String) =
    if (probeOutcomes.isNew(target, outcome)) AppLog.i("ESPHomeFinder", text) else AppLog.d("ESPHomeFinder", text)
