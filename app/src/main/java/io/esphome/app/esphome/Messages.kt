package io.esphome.app.esphome

/** Message type ids and field numbers from ESPHome's api.proto (aioesphomeapi v46.35.1). */
object MsgType {
    const val HELLO_REQUEST = 1
    const val HELLO_RESPONSE = 2
    const val AUTHENTICATION_REQUEST = 3
    const val DISCONNECT_REQUEST = 5
    const val DISCONNECT_RESPONSE = 6
    const val PING_REQUEST = 7
    const val PING_RESPONSE = 8
    const val DEVICE_INFO_REQUEST = 9
    const val DEVICE_INFO_RESPONSE = 10
    const val LIST_ENTITIES_REQUEST = 11
    const val LIST_BINARY_SENSOR = 12
    const val LIST_LIGHT = 15
    const val LIST_SENSOR = 16
    const val LIST_SWITCH = 17
    const val LIST_TEXT_SENSOR = 18
    const val LIST_ENTITIES_DONE = 19
    const val SUBSCRIBE_STATES = 20
    const val SUBSCRIBE_LOGS_REQUEST = 28
    const val SUBSCRIBE_LOGS_RESPONSE = 29
    const val BINARY_SENSOR_STATE = 21
    const val LIGHT_STATE = 24
    const val SENSOR_STATE = 25
    const val SWITCH_STATE = 26
    const val TEXT_SENSOR_STATE = 27
    const val SWITCH_COMMAND = 33
    const val LIGHT_COMMAND = 32
    const val GET_TIME_REQUEST = 36
    const val GET_TIME_RESPONSE = 37
    const val LIST_SERVICES = 41
    const val EXECUTE_SERVICE = 42
    const val LIST_BUTTON = 61
    const val BUTTON_COMMAND = 62
}

enum class EntityKind {
    BINARY_SENSOR, SWITCH, LIGHT, SENSOR, BUTTON, TEXT_SENSOR,
    NUMBER, SELECT, TEXT, FAN, COVER, VALVE, CLIMATE, LOCK, SIREN, DATE, TIME, DATETIME, EVENT, UPDATE,
}

/** One entity announced by the device during ListEntities. `key` addresses it in states and commands. */
data class EntityInfo(
    val key: Int,
    val kind: EntityKind,
    val objectId: String,
    val name: String,
    val diagnostic: Boolean,
    val unit: String = "",
    val decimals: Int = 0,
    val effects: List<String> = emptyList(),
    /** Select options, fan presets, siren tones, event types, climate presets. */
    val options: List<String> = emptyList(),
    /** Climate modes (names), cover/valve/fan/lock capabilities etc. */
    val modes: List<String> = emptyList(),
    val min: Float = 0f,
    val max: Float = 0f,
    val step: Float = 0f,
    /** Capability flags: position, tilt, stop, toggle, oscillation, direction, speed, open, code, password, slider, box. */
    val features: Set<String> = emptySet(),
)

sealed interface EntityState {
    val key: Int

    data class Binary(override val key: Int, val on: Boolean, val missing: Boolean) : EntityState

    /**
     * State of the richer entity types (number, select, text, fan, cover, valve, climate, lock, siren, date, time,
     * datetime, event, update) as named string values; see [ExtendedEntities] for the names per kind.
     */
    data class Generic(override val key: Int, val missing: Boolean, val values: Map<String, String>) : EntityState {
        operator fun get(name: String): String? = values[name]
    }
    data class Switch(override val key: Int, val on: Boolean) : EntityState
    data class Sensor(override val key: Int, val value: Float, val missing: Boolean) : EntityState
    data class Text(override val key: Int, val value: String, val missing: Boolean) : EntityState
    data class Light(
        override val key: Int,
        val on: Boolean,
        val brightness: Float,
        val red: Float,
        val green: Float,
        val blue: Float,
        val effect: String,
    ) : EntityState
}

data class DeviceInfo(
    val name: String,
    val friendlyName: String,
    val mac: String,
    val version: String,
    val model: String,
    /** Port of the device's `web_server`, 0 when it has none. */
    val webPort: Int = 0,
)

/** A user-defined action (`api: actions:`): called by name, arguments in the declared order. */
data class ServiceInfo(val key: Int, val name: String, val args: List<ServiceArg>)

/** One action argument; [type] is ESPHome's ServiceArgType (3 = string). */
data class ServiceArg(val name: String, val type: Int)

/** RGB colour with channels in 0..1, as the native API expects. */
data class Rgb(val red: Float, val green: Float, val blue: Float)

private const val CATEGORY_DIAGNOSTIC = 2L

object Messages {
    fun hello(clientInfo: String): ByteArray = ProtoWriter()
        .string(1, clientInfo)
        .uint(2, 1)
        .uint(3, API_MINOR)
        .toByteArray()

    fun switchCommand(key: Int, on: Boolean): ByteArray = ProtoWriter().fixed32(1, key).bool(2, on).toByteArray()

    fun buttonCommand(key: Int): ByteArray = ProtoWriter().fixed32(1, key).toByteArray()

    fun lightCommand(key: Int, on: Boolean?, brightness: Float?, rgb: Rgb?, effect: String?): ByteArray {
        val w = ProtoWriter().fixed32(1, key)
        if (on != null) w.bool(2, true).bool(3, on)
        if (brightness != null) w.bool(4, true).float(5, brightness)
        if (rgb != null) w.bool(6, true).float(7, rgb.red).float(8, rgb.green).float(9, rgb.blue)
        if (effect != null) w.bool(18, true).string(19, effect)
        return w.toByteArray()
    }

    /** LogLevel: 1 error, 2 warn, 3 info, 4 config, 5 debug. */
    fun service(bytes: ByteArray): ServiceInfo {
        val f = ProtoFields(bytes)
        val args = f.bytesList(3).map { ProtoFields(it).let { a -> ServiceArg(a.string(1), a.uint(2).toInt()) } }
        return ServiceInfo(f.fixed32(2), f.string(1), args)
    }

    /**
     * Runs [service] with [values] by argument name, as text (bool "true"/"false", numbers as written). Every
     * declared argument must be given, as the firmware requires; array arguments are not supported.
     */
    fun executeService(service: ServiceInfo, values: Map<String, String>): ByteArray {
        val w = ProtoWriter().fixed32(1, service.key)
        for (arg in service.args) {
            val value = requireNotNull(values[arg.name]) { "no value for argument '${arg.name}' of ${service.name}" }
            fun bad(): Nothing = throw IllegalArgumentException("'$value' is not valid for ${arg.name}")
            val a = ProtoWriter()
            when (arg.type) {
                SERVICE_ARG_BOOL -> a.bool(1, value.toBooleanStrictOrNull() ?: bad())
                SERVICE_ARG_INT -> (value.trim().toIntOrNull() ?: bad()).let { a.uint(5, zigzag(it)) }
                SERVICE_ARG_FLOAT -> a.float(3, value.trim().toFloatOrNull() ?: bad())
                SERVICE_ARG_STRING -> a.string(4, value)
                else -> throw IllegalArgumentException("argument '${arg.name}' of ${service.name} is a list, not supported")
            }
            w.message(2, a)
        }
        return w.toByteArray()
    }

    private fun zigzag(v: Int): Long = ((v shl 1) xor (v shr 31)).toLong() and 0xFFFFFFFFL

    fun subscribeLogs(level: Int): ByteArray = ProtoWriter().uint(1, level.toLong()).toByteArray()

    /** Decodes a SubscribeLogsResponse into (level, text without ANSI colour codes). */
    fun log(bytes: ByteArray): Pair<Int, String> {
        val f = ProtoFields(bytes)
        return f.uint(1).toInt() to f.string(3).replace(ANSI, "")
    }

    private val ANSI = Regex("\u001B\\[[0-9;]*m")

    fun timeResponse(epochSeconds: Long): ByteArray = ProtoWriter().fixed32(1, epochSeconds.toInt()).toByteArray()

    fun deviceInfo(bytes: ByteArray): DeviceInfo {
        val f = ProtoFields(bytes)
        return DeviceInfo(
            name = f.string(2),
            friendlyName = f.string(13),
            mac = f.string(3),
            version = f.string(4),
            model = f.string(6),
            webPort = f.uint(10).toInt(),
        )
    }

    /** Decodes a ListEntities*Response, or returns null for entity types the app does not handle. */
    fun entity(type: Int, bytes: ByteArray): EntityInfo? {
        val f = ProtoFields(bytes)
        fun base(kind: EntityKind, categoryField: Int) = EntityInfo(
            key = f.fixed32(2),
            kind = kind,
            // object_id is deprecated and empty on firmware 2026.x; clients derive it from the name.
            objectId = f.string(1).ifEmpty { objectIdFromName(f.string(3)) },
            name = f.string(3),
            diagnostic = f.uint(categoryField) == CATEGORY_DIAGNOSTIC,
        )
        return when (type) {
            MsgType.LIST_BINARY_SENSOR -> base(EntityKind.BINARY_SENSOR, 9)
            MsgType.LIST_SWITCH -> base(EntityKind.SWITCH, 8)
            MsgType.LIST_LIGHT -> base(EntityKind.LIGHT, 15).copy(effects = f.strings(11))
            MsgType.LIST_SENSOR -> base(EntityKind.SENSOR, 13)
                // accuracy_decimals is a signed int32; a negative or absurd value would break number formatting.
                .copy(unit = f.string(6), decimals = f.uint(7).toInt().coerceIn(0, MAX_DECIMALS))
            MsgType.LIST_BUTTON -> base(EntityKind.BUTTON, 7)
            MsgType.LIST_TEXT_SENSOR -> base(EntityKind.TEXT_SENSOR, 7)
            else -> ExtendedEntities.entity(type, f)?.let { (kind, categoryField, extend) -> extend(base(kind, categoryField)) }
        }
    }

    /** Decodes a *StateResponse, or returns null for message types that are not entity states. */
    fun state(type: Int, bytes: ByteArray): EntityState? {
        val f = ProtoFields(bytes)
        val key = f.fixed32(1)
        return when (type) {
            MsgType.BINARY_SENSOR_STATE -> EntityState.Binary(key, f.bool(2), f.bool(3))
            MsgType.SWITCH_STATE -> EntityState.Switch(key, f.bool(2))
            MsgType.SENSOR_STATE -> EntityState.Sensor(key, f.float(2), f.bool(3))
            MsgType.TEXT_SENSOR_STATE -> EntityState.Text(key, f.string(2), f.bool(3))
            MsgType.LIGHT_STATE -> EntityState.Light(
                key = key,
                on = f.bool(2),
                brightness = f.float(3),
                red = f.float(4),
                green = f.float(5),
                blue = f.float(6),
                effect = f.string(9),
            )
            else -> ExtendedEntities.state(type, key, f)
        }
    }

    /** ESPHome's object_id rule (aioesphomeapi `compute_object_id`): snake_case, then anything outside [a-z0-9_-] → '_'. */
    fun objectIdFromName(name: String): String = buildString(name.length) {
        for (c in name) {
            val snake = when (c) {
                ' ' -> '_'
                in 'A'..'Z' -> c.lowercaseChar()
                else -> c
            }
            append(if (snake in 'a'..'z' || snake in '0'..'9' || snake == '_' || snake == '-') snake else '_')
        }
    }

    private const val API_MINOR = 14L
    const val SERVICE_ARG_BOOL = 0
    const val SERVICE_ARG_INT = 1
    const val SERVICE_ARG_FLOAT = 2
    const val SERVICE_ARG_STRING = 3
    private const val MAX_DECIMALS = 6
}
