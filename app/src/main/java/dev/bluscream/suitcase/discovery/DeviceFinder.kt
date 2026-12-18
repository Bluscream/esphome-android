package dev.bluscream.suitcase.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import dev.bluscream.suitcase.esphome.EspHomeClient
import dev.bluscream.suitcase.esphome.NoiseTransport
import dev.bluscream.suitcase.hotspot.LocalNet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

    /** Whether search round [round] (0-based, counted since the device was last connected) sweeps the subnets. */
    fun sweep(round: Int): Boolean = round < EAGER_ROUNDS || round % SWEEP_EVERY == 0
}

/** Locates the ESP by name: mDNS first, then a scan of the given /24 networks for port 6053. */
class DeviceFinder(private val context: Context) {
    /**
     * [candidates] are addresses known to be on the network (hotspot clients, ESP MACs first); they are probed
     * with a long timeout before mDNS and the slow full sweep, because an ESP8266 behind a phone hotspot often
     * needs well over a second to accept a connection.
     */
    suspend fun find(deviceName: String, nets: List<LocalNet>, candidates: List<String> = emptyList(), sweep: Boolean = true): Found? {
        for (ip in candidates) {
            if (probe(ip, CANDIDATE_TIMEOUT_MS) == deviceName) return Found(ip, "hotspot client")
        }
        mdns(deviceName)?.let { return Found(it, "mDNS") }
        if (!sweep) return null
        for (net in nets) {
            scan(deviceName, net)?.let { return Found(it, "scan of ${net.iface}") }
        }
        return null
    }

    private suspend fun mdns(deviceName: String): String? {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("suitcase-mdns").apply { setReferenceCounted(false) }
        lock.acquire()
        try {
            return withTimeoutOrNull(MDNS_TIMEOUT_MS) { resolve(deviceName) }
        } finally {
            lock.release()
        }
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

    /** Tries every address of a /24 around [net] (prefixes longer than /24 are scanned as /24 too). */
    private suspend fun scan(deviceName: String, net: LocalNet): String? = coroutineScope {
        val base = net.address.address
        val own = base[3].toInt() and 0xFF
        val gate = Semaphore(PARALLEL)
        val candidates = (1..LAST_HOST).filter { it != own }.map { last ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val ip = InetAddress.getByAddress(byteArrayOf(base[0], base[1], base[2], last.toByte())).hostAddress
                    ip?.takeIf { probe(it, SCAN_TIMEOUT_MS, quiet = true) == deviceName }
                }
            }
        }
        candidates.awaitAll().firstNotNullOfOrNull { it }
    }

    /** Opens port 6053 and reads the Noise server hello, which carries the device name, without a key. */
    suspend fun probe(ip: String, timeoutMs: Int = CANDIDATE_TIMEOUT_MS, quiet: Boolean = false): String? = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, EspHomeClient.DEFAULT_PORT), timeoutMs)
                s.soTimeout = timeoutMs * 2
                s.getOutputStream().apply {
                    // Client hello plus a dummy handshake frame: the device answers with its server hello first.
                    write(byteArrayOf(1, 0, 0, 1, 0, 1, 0))
                    flush()
                }
                val input = DataInputStream(s.getInputStream())
                if (input.readUnsignedByte() != 1) return@runCatching null
                val payload = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
                NoiseTransport.parseServerHello(payload).name
            }
        }.onFailure { e ->
            // A sweep hits mostly empty addresses; only failures of real candidates are worth a log line.
            if (!quiet) android.util.Log.d("SuitcaseFinder", "probe $ip: ${e.javaClass.simpleName}: ${e.message}")
        }.getOrNull()
    }

    private companion object {
        const val SERVICE_TYPE = "_esphomelib._tcp"
        const val MDNS_TIMEOUT_MS = 6_000L
        const val CANDIDATE_TIMEOUT_MS = 2_500
        const val SCAN_TIMEOUT_MS = 1_200
        const val PARALLEL = 24
        const val LAST_HOST = 254
    }
}
