package io.esphome.app.data

import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.Rgb
import org.json.JSONArray
import org.json.JSONObject

/** JSON (de)serialisation of the registry and queue; unknown or broken entries are skipped, never fatal. */
object JsonCodec {
    /** Password-mode text values are left out: the app never shows them, so they need not sit in a file either. */
    fun devices(list: Collection<KnownDevice>): String =
        JSONArray(list.map { d -> device(d.copy(states = d.states.filterKeys { k -> d.entities[k]?.let(::isSecret) != true })) }).toString()

    /** An entity whose value is a secret (a password-mode text). */
    fun isSecret(e: EntityInfo): Boolean = e.kind == EntityKind.TEXT && "password" in e.features

    fun devices(json: String): List<KnownDevice> = array(json).mapNotNull { runCatchingJson { device(it) } }

    /**
     * Commands carrying a lock code, and changes to a password-mode text of a device in [devices], are left out:
     * they stay in memory only, so they are lost on a restart instead of the secret sitting in a file.
     */
    fun queue(list: List<PendingCommand>, devices: Map<String, KnownDevice> = emptyMap()): String =
        JSONArray(list.filterNot { it is PendingCommand.Generic && ("code" in it.args || secretTarget(it, devices)) }.map { command(it) }).toString()

    private fun secretTarget(c: PendingCommand, devices: Map<String, KnownDevice>): Boolean =
        devices[c.device]?.entity(c.objectId)?.let(::isSecret) == true

    fun queue(json: String): List<PendingCommand> = array(json).mapNotNull { runCatchingJson { command(it) } }

    /** Alert rules plus the devices whose rules were already set up (so defaults are applied only once). */
    fun alerts(rules: List<AlertRule>, initialized: Set<String>): String = JSONObject()
        .put("initialized", JSONArray(initialized.sorted()))
        .put("rules", JSONArray(rules.map { rule(it) }))
        .toString()

    fun alerts(json: String): Pair<List<AlertRule>, Set<String>> {
        val o = runCatchingJson { JSONObject(json) } ?: return emptyList<AlertRule>() to emptySet()
        val rules = o.optJSONArray("rules").objects().mapNotNull { runCatchingJson { rule(it) } }
        val init = o.optJSONArray("initialized")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        return rules to init
    }

    private fun rule(r: AlertRule) = JSONObject()
        .put("device", r.device).put("objectId", r.objectId).put("trigger", r.trigger.name)
        .put("threshold", number(r.threshold)).put("alarm", r.alarm)
        .apply { r.onlyWhile?.let { put("onlyWhile", it) } }

    private fun rule(o: JSONObject) = AlertRule(
        device = o.getString("device"),
        objectId = o.getString("objectId"),
        trigger = AlertTrigger.valueOf(o.getString("trigger")),
        threshold = o.optDouble("threshold", 0.0).toFloat(),
        onlyWhile = if (o.has("onlyWhile")) o.getString("onlyWhile") else null,
        alarm = o.optBoolean("alarm"),
    )

    private fun device(d: KnownDevice) = JSONObject()
        .put("name", d.name).put("friendlyName", d.friendlyName).put("mac", d.mac).put("model", d.model)
        .put("version", d.version).put("lastIp", d.lastIp).put("lastSeen", d.lastSeen).put("webPort", d.webPort)
        .put("foundVia", d.foundVia).put("port", d.port)
        .put("entities", JSONArray(d.entities.values.map { entity(it) }))
        .put("states", JSONArray(d.states.values.map { state(it) }))

    private fun device(o: JSONObject): KnownDevice {
        val entities = o.optJSONArray("entities").objects().mapNotNull { runCatchingJson { entity(it) } }
        val states = o.optJSONArray("states").objects().mapNotNull { runCatchingJson { state(it) } }
        return KnownDevice(
            name = o.getString("name"),
            friendlyName = o.optString("friendlyName"),
            mac = o.optString("mac"),
            model = o.optString("model"),
            version = o.optString("version"),
            lastIp = o.optString("lastIp"),
            lastSeen = o.optLong("lastSeen"),
            webPort = o.optInt("webPort"),
            foundVia = o.optString("foundVia"),
            port = o.optInt("port", io.esphome.app.esphome.EspHomeClient.DEFAULT_PORT),
            entities = entities.associateBy { it.key },
            states = states.associateBy { it.key },
        )
    }

    private fun entity(e: EntityInfo) = JSONObject()
        .put("key", e.key).put("kind", e.kind.name).put("objectId", e.objectId).put("name", e.name)
        .put("diagnostic", e.diagnostic).put("unit", e.unit).put("decimals", e.decimals)
        .put("effects", JSONArray(e.effects))
        .put("options", JSONArray(e.options)).put("modes", JSONArray(e.modes))
        .put("min", number(e.min)).put("max", number(e.max)).put("step", number(e.step))
        .put("features", JSONArray(e.features.sorted()))

    private fun entity(o: JSONObject) = EntityInfo(
        key = o.getInt("key"),
        kind = EntityKind.valueOf(o.getString("kind")),
        objectId = o.getString("objectId"),
        name = o.optString("name"),
        diagnostic = o.optBoolean("diagnostic"),
        unit = o.optString("unit"),
        decimals = o.optInt("decimals"),
        effects = o.optJSONArray("effects").strings(),
        options = o.optJSONArray("options").strings(),
        modes = o.optJSONArray("modes").strings(),
        min = o.optDouble("min", 0.0).toFloat(),
        max = o.optDouble("max", 0.0).toFloat(),
        step = o.optDouble("step", 0.0).toFloat(),
        features = o.optJSONArray("features").strings().toSet(),
    )

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }

    private fun state(s: EntityState): JSONObject = JSONObject().put("key", s.key).also { o ->
        when (s) {
            is EntityState.Binary -> o.put("t", "binary").put("on", s.on).put("missing", s.missing)
            is EntityState.Switch -> o.put("t", "switch").put("on", s.on)
            is EntityState.Sensor -> o.put("t", "sensor").put("value", number(s.value)).put("missing", s.missing)
            is EntityState.Text -> o.put("t", "text").put("value", s.value).put("missing", s.missing)
            is EntityState.Light -> o.put("t", "light").put("on", s.on).put("brightness", number(s.brightness))
                .put("red", number(s.red)).put("green", number(s.green)).put("blue", number(s.blue))
                .put("effect", s.effect)
            is EntityState.Generic -> o.put("t", "generic").put("missing", s.missing).put("values", JSONObject(s.values))
        }
    }

    private fun state(o: JSONObject): EntityState {
        val key = o.getInt("key")
        return when (o.getString("t")) {
            "binary" -> EntityState.Binary(key, o.getBoolean("on"), o.optBoolean("missing"))
            "switch" -> EntityState.Switch(key, o.getBoolean("on"))
            "sensor" -> EntityState.Sensor(key, if (o.isNull("value")) Float.NaN else o.getDouble("value").toFloat(), o.optBoolean("missing"))
            "text" -> EntityState.Text(key, o.optString("value"), o.optBoolean("missing"))
            "light" -> EntityState.Light(
                key = key,
                on = o.getBoolean("on"),
                brightness = o.optDouble("brightness", 1.0).toFloat(),
                red = o.optDouble("red", 1.0).toFloat(),
                green = o.optDouble("green", 1.0).toFloat(),
                blue = o.optDouble("blue", 1.0).toFloat(),
                effect = o.optString("effect"),
            )
            "generic" -> EntityState.Generic(key, o.optBoolean("missing"), o.optJSONObject("values").toStringMap())
            else -> throw org.json.JSONException("unknown state type")
        }
    }

    /** JSON has no NaN/Infinity and org.json refuses them; ESPHome sensors report NaN for "no reading". */
    private fun number(value: Float): Any = if (value.isFinite()) value.toDouble() else JSONObject.NULL

    private fun command(c: PendingCommand): JSONObject {
        val o = JSONObject().put("device", c.device).put("objectId", c.objectId).put("createdAt", c.createdAt)
        return when (c) {
            is PendingCommand.SetSwitch -> o.put("t", "switch").put("on", c.on)
            is PendingCommand.Press -> o.put("t", "press")
            is PendingCommand.SetLight -> o.put("t", "light").apply {
                c.on?.let { put("on", it) }
                c.brightness?.let { put("brightness", it.toDouble()) }
                c.rgb?.let { put("rgb", JSONArray(listOf(it.red.toDouble(), it.green.toDouble(), it.blue.toDouble()))) }
                c.effect?.let { put("effect", it) }
            }
            is PendingCommand.Generic -> o.put("t", "generic").put("action", c.action).put("args", JSONObject(c.args))
        }
    }

    private fun command(o: JSONObject): PendingCommand {
        val device = o.getString("device")
        val objectId = o.getString("objectId")
        val created = o.optLong("createdAt")
        return when (o.getString("t")) {
            "switch" -> PendingCommand.SetSwitch(device, objectId, o.getBoolean("on"), created)
            "press" -> PendingCommand.Press(device, objectId, created)
            "light" -> PendingCommand.SetLight(
                device = device,
                objectId = objectId,
                on = if (o.has("on")) o.getBoolean("on") else null,
                brightness = if (o.has("brightness")) o.getDouble("brightness").toFloat() else null,
                rgb = o.optJSONArray("rgb")?.let { Rgb(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat()) },
                effect = if (o.has("effect")) o.getString("effect") else null,
                createdAt = created,
            )
            "generic" -> PendingCommand.Generic(device, objectId, o.getString("action"), o.optJSONObject("args").toStringMap(), created)
            else -> throw org.json.JSONException("unknown command type")
        }
    }

    private fun JSONObject?.toStringMap(): Map<String, String> =
        if (this == null) emptyMap() else keys().asSequence().associateWith { optString(it) }

    private fun array(json: String): List<JSONObject> =
        runCatchingJson { JSONArray(json) }?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private inline fun <T> runCatchingJson(block: () -> T): T? = try {
        block()
    } catch (_: org.json.JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
