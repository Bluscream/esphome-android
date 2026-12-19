package io.esphome.app.data

import android.content.Context
import android.util.Log
import io.esphome.app.esphome.DeviceInfo
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException

/**
 * Process-wide device registry and command queue, persisted as small JSON files in the app's private storage.
 * Writes are synchronous and tiny; the registry's state map is rewritten at most every [STATE_SAVE_MS].
 */
object Repository {
    private const val TAG = "ESPHomeRepo"
    private const val STATE_SAVE_MS = 5_000L
    private const val SEEN_SAVE_MS = 60_000L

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
    val needsKey: StateFlow<Set<String>> = _needsKey.asStateFlow()
    @Volatile private var defaultKeyTag = ""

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
        _devices.value = JsonCodec.devices(read(File(d, DEVICES))).associateBy { it.name }
        _queue.value = JsonCodec.queue(read(File(d, QUEUE)))
        val (rules, init) = JsonCodec.alerts(read(File(d, ALERTS)).ifBlank { "{}" })
        _alerts.value = rules
        alertsInitialized = init
        val keys = runCatching { org.json.JSONObject(read(File(d, KEYS)).let { if (it.startsWith("{")) it else "{}" }) }.getOrNull()
        // Keys are sealed with a Keystore key; a file from before that still has them in plain text ("keys").
        val sealed = keys?.optString("sealed").orEmpty()
        val plain = keys?.optJSONObject("keys")
        val keyJson = if (sealed.isNotEmpty()) SecretBox.open(sealed)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } else plain
        _keys.value = keyJson?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } } ?: emptyMap()
        _needsKey.value = keys?.optJSONArray("needsKey")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        defaultKeyTag = keys?.optString("defaultKeyTag").orEmpty()
        if (plain != null && sealed.isEmpty()) saveKeys()
        Log.i(TAG, "loaded ${_devices.value.size} devices, ${_queue.value.size} queued commands")
    }

    /** A live session told us who the device is. */
    fun sessionDevice(info: DeviceInfo, host: String, foundVia: String) = edit(info.name) {
        it.copy(
            friendlyName = info.friendlyName, mac = info.mac, model = info.model, version = info.version,
            lastIp = host, lastSeen = now(), webPort = info.webPort, foundVia = foundVia,
        )
    }

    /** The firmware's current entity list; states of entities it no longer has are dropped with it. */
    fun sessionEntities(name: String, entities: Map<Int, EntityInfo>) = edit(name) {
        it.copy(entities = entities, states = it.states.filterKeys { k -> k in entities }, lastSeen = now())
    }

    fun sessionStates(name: String, states: Map<Int, EntityState>) {
        _devices.update { all ->
            val d = all[name] ?: KnownDevice(name)
            all + (name to d.copy(states = d.states + states, lastSeen = now()))
        }
        if (now() - lastStateSave >= STATE_SAVE_MS) saveDevices()
    }

    /** A hotspot probe found an ESPHome device. */
    fun seen(name: String, ip: String, mac: String, via: String) {
        var changed = false
        _devices.update { all ->
            val old = all[name] ?: KnownDevice(name)
            val new = old.copy(lastIp = ip, mac = mac.ifBlank { old.mac }, lastSeen = now(), foundVia = old.foundVia.ifBlank { via })
            changed = new != old.copy(lastSeen = new.lastSeen)
            all + (name to new)
        }
        // Called on every hotspot check; a bare "still there" is not worth a flash write each time.
        if (changed || now() - lastStateSave >= SEEN_SAVE_MS) saveDevices()
    }

    /** Drops everything stored about a device: registry entry, its API key, alert rules and queued changes. */
    fun forget(name: String) {
        _devices.update { it - name }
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

    fun enqueue(cmd: PendingCommand) {
        _queue.update { QueueLogic.enqueue(it, cmd) }
        saveQueue()
        Log.i(TAG, "queued $cmd")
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
            Log.w(TAG, "the Keystore is unavailable, device keys not saved")
            return@write null
        }
        org.json.JSONObject()
            .put("sealed", sealed)
            .put("needsKey", org.json.JSONArray(_needsKey.value.sorted()))
            .put("defaultKeyTag", defaultKeyTag)
            .toString()
    }

    private fun saveAlerts() = write(ALERTS) { JsonCodec.alerts(_alerts.value, alertsInitialized) }

    private fun edit(name: String, change: (KnownDevice) -> KnownDevice) {
        _devices.update { all -> all + (name to change(all[name] ?: KnownDevice(name))) }
        saveDevices()
    }

    private fun saveDevices() {
        lastStateSave = now()
        write(DEVICES) { JsonCodec.devices(_devices.value.values) }
    }

    private fun saveQueue() = write(QUEUE) { JsonCodec.queue(_queue.value) }

    private fun read(file: File): String = try {
        if (file.exists()) file.readText() else "[]"
    } catch (e: IOException) {
        Log.w(TAG, "cannot read ${file.name}", e)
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
            if (!tmp.renameTo(File(d, name))) Log.w(TAG, "cannot replace $name")
        } catch (e: IOException) {
            Log.w(TAG, "cannot write $name", e)
        }
    }

    private fun now() = System.currentTimeMillis()

    private const val DEVICES = "devices.json"
    private const val QUEUE = "queue.json"
    private const val ALERTS = "alerts.json"
    private const val KEYS = "keys.json"
}
