package io.esphome.app.data

import android.content.Context
import io.esphome.app.esphome.DeviceInfo
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.EspHomeClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException

/**
 * Process-wide device registry and command queue, persisted as small JSON files in the app's private storage.
 * Writes are synchronous and tiny; state-only changes rewrite the registry at most every [STATE_SAVE_MS].
 */
object Repository {
    private const val TAG = "ESPHomeRepo"
    private const val MAX_UNREADABLE = 3
    private const val STATE_SAVE_MS = 60_000L
    
    private val _devices = MutableStateFlow<Map<String, KnownDevice>>(emptyMap())
    private val _queue = MutableStateFlow<List<PendingCommand>>(emptyList())
    val devices: StateFlow<Map<String, KnownDevice>> = _devices.asStateFlow()
    val queue: StateFlow<List<PendingCommand>> = _queue.asStateFlow()
    private val _alerts = MutableStateFlow<List<AlertRule>>(emptyList())
    val alerts: StateFlow<List<AlertRule>> = _alerts.asStateFlow()
    @Volatile private var alertsInitialized: Set<String> = emptySet()

    /** Device-specific API keys (secrets; never logged) for devices that refused the default key. */
    private val _keys = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _needsKey = MutableStateFlow<Set<String>>(emptySet())
    private val _forgotten = MutableStateFlow<Set<String>>(emptySet())

    /** Devices the user forgot: discovery and sessions leave them alone until [unforget]. */
    val forgotten: StateFlow<Set<String>> = _forgotten.asStateFlow()
    val needsKey: StateFlow<Set<String>> = _needsKey.asStateFlow()
    @Volatile private var defaultKeyTag = ""
    @Volatile private var unreadableKeys: List<String> = emptyList()

    @Volatile private var dir: File? = null
    @Volatile private var lastStateSave = 0L

    /** Drops what is in memory and reads the files again, as a fresh process would (on-device tests). */
    @androidx.annotation.VisibleForTesting
    @Synchronized
    fun reload(context: Context) {
        dir = null
        init(context)
    }

    @Synchronized
    fun init(context: Context) {
        if (dir != null) return
        val d = context.applicationContext.filesDir
        dir = d
        io.esphome.app.logs.LogBook.init(d)
        _devices.value = JsonCodec.devices(read(File(d, DEVICES))).associateBy { it.name }
        _queue.value = JsonCodec.queue(read(File(d, QUEUE)))
        _forgotten.value = runCatching { org.json.JSONArray(read(File(d, FORGOTTEN)).ifBlank { "[]" }) }.getOrNull()
            ?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        val (rules, init) = JsonCodec.alerts(read(File(d, ALERTS)).ifBlank { "{}" })
        _alerts.value = rules
        alertsInitialized = init
        val keys = runCatching { org.json.JSONObject(read(File(d, KEYS)).let { if (it.startsWith("{")) it else "{}" }) }.getOrNull()
        // Keys are sealed with a Keystore key; a file from before that still has them in plain text ("keys").
        val sealed = keys?.optString("sealed").orEmpty()
        val plain = keys?.optJSONObject("keys")
        // Blobs the Keystore could not open (a transient failure) are kept and tried again on every start, instead
        // of being overwritten by the next save; keys from them never replace ones set since.
        val blobs = listOf(sealed).filter { it.isNotEmpty() } +
            (keys?.optJSONArray("unreadable")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList())
        val loaded = HashMap<String, String>()
        val failed = mutableListOf<String>()
        for (blob in blobs) {
            val o = SecretBox.open(blob)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
            if (o == null) failed += blob else o.keys().forEach { k -> loaded.putIfAbsent(k, o.getString(k)) }
        }
        plain?.keys()?.forEach { k -> loaded.putIfAbsent(k, plain.getString(k)) }
        _keys.value = loaded
        unreadableKeys = failed.take(MAX_UNREADABLE)
        if (failed.isNotEmpty()) AppLog.w(TAG, "${failed.size} sealed key set(s) could not be opened; kept for a later start")
        _needsKey.value = keys?.optJSONArray("needsKey")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        defaultKeyTag = keys?.optString("defaultKeyTag").orEmpty()
        // Rewrite after migrating plain keys, or once a kept blob opened again (it is merged and dropped).
        val keptBlobs = blobs.size - (if (sealed.isNotEmpty()) 1 else 0)
        if (plain != null && sealed.isEmpty() || keptBlobs > 0 && failed.size < blobs.size) saveKeys()
        AppLog.i(TAG, "loaded ${_devices.value.size} devices, ${_queue.value.size} queued commands")
    }

    /** A live session told us who the device is. */
    fun sessionDevice(info: DeviceInfo, host: String, foundVia: String, port: Int = EspHomeClient.DEFAULT_PORT) {
        if (info.name in _forgotten.value) return
        edit(info.name) {
            it.copy(
                friendlyName = info.friendlyName, mac = info.mac, model = info.model, version = info.version,
                lastIp = host, lastSeen = now(), webPort = info.webPort, foundVia = foundVia, port = port,
            )
        }
    }

    /** The firmware's current entity list; states of entities it no longer has are dropped with it. */
    fun sessionEntities(name: String, entities: Map<Int, EntityInfo>) {
        if (name in _forgotten.value) return
        edit(name) { it.copy(entities = entities, states = it.states.filterKeys { k -> k in entities }, lastSeen = now()) }
    }

    fun sessionStates(name: String, states: Map<Int, EntityState>) {
        if (name in _forgotten.value) return
        val before = _devices.value[name]?.states.orEmpty()
        val at = now()
        for ((k, v) in states) if (before[k] != v || receivedAt["$name/$k"] == null) receivedAt["$name/$k"] = at
        upsert(name) { it.copy(states = it.states + states, lastSeen = now()) }
        // State only: the file is rewritten at most once a minute, and at the session's end (flushState).
        if (now() - lastStateSave >= STATE_SAVE_MS) saveDevices()
    }

    /**
     * When each state (by "device/key") last arrived from a live session in this process; not persisted. Counting
     * on from it (the uptime display) must not start at the time the screen was drawn.
     */
    private val receivedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** When [key]'s state of [device] last changed in a live session; null if not received since the app started. */
    fun receivedAt(device: String, key: Int): Long? = receivedAt["$device/$key"]

    /**
     * A hotspot probe or mDNS found an ESPHome device. Those answers are unauthenticated: while a Noise session runs
     * the session's address is the one proven to be the device, so a sighting elsewhere does not replace it (OTA and
     * the web link would otherwise go to whoever answered with the name).
     */
    fun seen(name: String, ip: String, mac: String, via: String, port: Int = EspHomeClient.DEFAULT_PORT) {
        if (name in _forgotten.value) return
        val connected = io.esphome.app.service.GuardState.status.value.online(name)
        var changed = false
        upsert(name) { old ->
            val new = if (connected) old.copy(lastSeen = now()) else
                old.copy(lastIp = ip, mac = mac.ifBlank { old.mac }, lastSeen = now(), foundVia = old.foundVia.ifBlank { via }, port = port)
            changed = new != old.copy(lastSeen = new.lastSeen)
            new
        }
        // Called on every hotspot check; a bare "still there" is not worth a flash write each time.
        if (changed || now() - lastStateSave >= STATE_SAVE_MS) saveDevices()
    }

    /** Drops everything stored about a device: registry entry, its API key, alert rules and queued changes. */
    fun forget(name: String) {
        // Remembered as forgotten, or discovery would add it straight back while it is still in reach.
        _forgotten.update { it + name }
        saveForgotten()
        io.esphome.app.logs.LogBook.clear(name)
        _devices.update { it - name }
        receivedAt.keys.removeIf { it.startsWith("$name/") }
        saveDevices()
        _keys.update { it - name }
        _needsKey.update { it - name }
        saveKeys()
        synchronized(this) { alertsInitialized = alertsInitialized - name }
        _alerts.update { all -> all.filterNot { it.device == name } }
        saveAlerts()
        _queue.update { q -> q.filterNot { it.device == name } }
        saveQueue()
    }

    /** Lets discovery find a forgotten device again (Settings → Forgotten devices). */
    fun unforget(name: String) {
        _forgotten.update { it - name }
        saveForgotten()
    }

    private fun saveForgotten() = write(FORGOTTEN) { org.json.JSONArray(_forgotten.value.sorted()).toString() }

    fun enqueue(cmd: PendingCommand) {
        _queue.update { QueueLogic.enqueue(it, cmd) }
        saveQueue()
        AppLog.i(TAG, "queued $cmd")
    }

    fun remove(cmd: PendingCommand) {
        _queue.update { q -> q.filterNot { it === cmd } }
        saveQueue()
    }

    fun clearQueue() {
        _queue.value = emptyList()
        saveQueue()
    }

    fun flushState() = saveDevices()

    /** Sets (or with null, removes) the rule for one entity. */
    fun setAlert(device: String, objectId: String, rule: AlertRule?) {
        _alerts.update { all -> all.filterNot { it.device == device && it.objectId == objectId } + listOfNotNull(rule) }
        saveAlerts()
    }

    /** Gives a device its default rules the first time its entities are known; never again after that. */
    @Synchronized
    fun initAlerts(device: String, entities: Collection<EntityInfo>) {
        if (device in alertsInitialized) return
        alertsInitialized = alertsInitialized + device
        _alerts.update { it + DefaultAlerts.forDevice(device, entities).filterNot { d -> it.any { r -> r.device == d.device && r.objectId == d.objectId } } }
        saveAlerts()
    }

    /** The key to try for [device]: its own if one was set, else null (use the default). */
    fun keyFor(device: String): String? = _keys.value[device]?.takeIf { it.isNotBlank() }

    fun setDeviceKey(device: String, key: String) {
        _keys.update { it + (device to key.trim()) }
        _needsKey.update { it - device }
        saveKeys()
    }

    /** Goes back to the default key for [device]. */
    fun clearDeviceKey(device: String) {
        _keys.update { it - device }
        _needsKey.update { it - device }
        saveKeys()
    }

    /**
     * Tells the registry which default key the service is about to use. When it differs from the one devices last
     * refused, those without a key of their own are tried again: otherwise a typo in the default key would leave
     * every device marked "needs its API key" for good, even after the typo is fixed.
     */
    fun defaultKeyInUse(apiKey: String) {
        val tag = keyTag(apiKey)
        if (tag == defaultKeyTag) return
        defaultKeyTag = tag
        _needsKey.update { marked -> marked.filterTo(HashSet()) { keyFor(it) != null } }
        saveKeys()
    }

    /** SHA-256 of the key: enough to notice a change without keeping a second copy of the secret. */
    private fun keyTag(apiKey: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(apiKey.trim().encodeToByteArray()).joinToString("") { "%02x".format(it) }

    /** The device refused the key it was offered; it stays unconnected until a key is entered. */
    fun markNeedsKey(device: String) {
        _needsKey.update { it + device }
        saveKeys()
    }

    private fun saveKeys() = write(KEYS) {
        val sealed = SecretBox.seal(org.json.JSONObject(_keys.value).toString())
        if (sealed == null) {
            // The keys stay in memory and the file as it was: never written in plain text instead.
            AppLog.w(TAG, "the Keystore is unavailable, device keys not saved")
            return@write null
        }
        org.json.JSONObject()
            .put("sealed", sealed)
            .put("unreadable", org.json.JSONArray(unreadableKeys))
            .put("needsKey", org.json.JSONArray(_needsKey.value.sorted()))
            .put("defaultKeyTag", defaultKeyTag)
            .toString()
    }

    private fun saveAlerts() = write(ALERTS) { JsonCodec.alerts(_alerts.value, alertsInitialized) }

    private fun edit(name: String, change: (KnownDevice) -> KnownDevice) {
        upsert(name, change)
        saveDevices()
    }

    /**
     * Adds or changes a device unless it is forgotten. The check sits inside the update: [forget] marks the name
     * before it removes the entry, so a session still reporting while the user forgets its device either sees the
     * mark or has its write redone after the removal, and can never put the device back.
     */
    private fun upsert(name: String, change: (KnownDevice) -> KnownDevice) =
        _devices.update { all -> if (name in _forgotten.value) all else all + (name to change(all[name] ?: KnownDevice(name))) }

    private fun saveDevices() {
        lastStateSave = now()
        write(DEVICES) { JsonCodec.devices(_devices.value.values) }
    }

    private fun saveQueue() = write(QUEUE) { JsonCodec.queue(_queue.value, _devices.value) }

    private fun read(file: File): String = try {
        if (file.exists()) file.readText() else "[]"
    } catch (e: IOException) {
        AppLog.w(TAG, "cannot read ${file.name}", e)
        "[]"
    }

    /**
     * [json] is evaluated under the lock: two concurrent saves then always leave the newer snapshot on disk, so a
     * command that was already sent cannot reappear in the queue file and be sent again after a restart. Null
     * leaves the file as it is.
     */
    @Synchronized
    private fun write(name: String, json: () -> String?) {
        val d = dir ?: return
        try {
            val text = json() ?: return
            val tmp = File(d, "$name.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(File(d, name))) AppLog.w(TAG, "cannot replace $name")
        } catch (e: IOException) {
            AppLog.w(TAG, "cannot write $name", e)
        }
    }

    private fun now() = System.currentTimeMillis()

    private const val DEVICES = "devices.json"
    private const val QUEUE = "queue.json"
    private const val ALERTS = "alerts.json"
    private const val KEYS = "keys.json"
    private const val FORGOTTEN = "forgotten.json"
}
