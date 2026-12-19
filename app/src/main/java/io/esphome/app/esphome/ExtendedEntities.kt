package io.esphome.app.esphome

import java.util.Locale

/**
 * Decoding and commands for the richer ESPHome entity types (api.proto of aioesphomeapi v46.35.1). States are kept as
 * named string values ([EntityState.Generic]); the names per kind:
 *
 * - number: value · select/text: value · event: value (last event type) · siren: on
 * - fan: on, oscillating, direction (forward/reverse), speed (level), preset
 * - cover: position (0..1), tilt, operation (idle/opening/closing) · valve: position, operation
 * - climate: mode, current, target, target_low, target_high, action, fan_mode, preset, humidity
 * - lock: state (locked/unlocked/jammed/locking/unlocking/opening/open)
 * - date: value (yyyy-mm-dd) · time: value (hh:mm:ss) · datetime: value (epoch seconds)
 * - update: current, latest, title, summary, url, in_progress, progress
 */
object ExtendedEntities {
    private object T {
        const val LIST_COVER = 13
        const val LIST_FAN = 14
        const val COVER_STATE = 22
        const val FAN_STATE = 23
        const val COVER_COMMAND = 30
        const val FAN_COMMAND = 31
        const val LIST_CLIMATE = 46
        const val CLIMATE_STATE = 47
        const val CLIMATE_COMMAND = 48
        const val LIST_NUMBER = 49
        const val NUMBER_STATE = 50
        const val NUMBER_COMMAND = 51
        const val LIST_SELECT = 52
        const val SELECT_STATE = 53
        const val SELECT_COMMAND = 54
        const val LIST_SIREN = 55
        const val SIREN_STATE = 56
        const val SIREN_COMMAND = 57
        const val LIST_LOCK = 58
        const val LOCK_STATE = 59
        const val LOCK_COMMAND = 60
        const val LIST_TEXT = 97
        const val TEXT_STATE = 98
        const val TEXT_COMMAND = 99
        const val LIST_DATE = 100
        const val DATE_STATE = 101
        const val DATE_COMMAND = 102
        const val LIST_TIME = 103
        const val TIME_STATE = 104
        const val TIME_COMMAND = 105
        const val LIST_EVENT = 107
        const val EVENT = 108
        const val LIST_VALVE = 109
        const val VALVE_STATE = 110
        const val VALVE_COMMAND = 111
        const val LIST_DATETIME = 112
        const val DATETIME_STATE = 113
        const val DATETIME_COMMAND = 114
        const val LIST_UPDATE = 116
        const val UPDATE_STATE = 117
        const val UPDATE_COMMAND = 118
    }

    val CLIMATE_MODES = listOf("off", "heat_cool", "cool", "heat", "fan_only", "dry", "auto")
    private val CLIMATE_ACTIONS = mapOf(0 to "off", 2 to "cooling", 3 to "heating", 4 to "idle", 5 to "drying", 6 to "fan", 7 to "defrosting")
    private val CLIMATE_FAN = listOf("on", "off", "auto", "low", "medium", "high", "middle", "focus", "diffuse", "quiet")
    private val CLIMATE_PRESETS = listOf("none", "home", "away", "boost", "comfort", "eco", "sleep", "activity")
    private val LOCK_STATES = listOf("none", "locked", "unlocked", "jammed", "locking", "unlocking", "opening", "open")
    private val OPERATIONS = listOf("idle", "opening", "closing")
    private const val FEATURE_CURRENT_TEMPERATURE = 1L
    // CLIMATE_SUPPORTS_TWO_POINT_TARGET_TEMPERATURE (bit 1) or CLIMATE_REQUIRES_TWO_POINT_TARGET_TEMPERATURE (bit 2).
    private const val FEATURE_TWO_POINT = 6L

    /** Recognised list message: its kind, the field of entity_category, and how to add kind-specific details. */
    fun entity(type: Int, f: ProtoFields): Triple<EntityKind, Int, (EntityInfo) -> EntityInfo>? = when (type) {
        T.LIST_NUMBER -> Triple(EntityKind.NUMBER, 10) { e: EntityInfo ->
            e.copy(min = f.float(6), max = f.float(7), step = f.float(8), unit = f.string(11),
                features = setOfNotNull(if (f.uint(12) == 1L) "box" else "slider"))
        }
        T.LIST_SELECT -> Triple(EntityKind.SELECT, 8) { e: EntityInfo -> e.copy(options = f.strings(6)) }
        T.LIST_TEXT -> Triple(EntityKind.TEXT, 7) { e: EntityInfo ->
            e.copy(min = f.uint(8).toFloat(), max = f.uint(9).toFloat(), features = setOfNotNull("password".takeIf { f.uint(11) == 1L }))
        }
        T.LIST_FAN -> Triple(EntityKind.FAN, 11) { e: EntityInfo ->
            e.copy(options = f.strings(12), max = f.uint(8).toFloat(), features = setOfNotNull(
                "oscillation".takeIf { f.bool(5) }, "speed".takeIf { f.bool(6) }, "direction".takeIf { f.bool(7) },
            ))
        }
        T.LIST_COVER -> Triple(EntityKind.COVER, 11) { e: EntityInfo ->
            e.copy(features = setOfNotNull(
                "position".takeIf { f.bool(6) }, "tilt".takeIf { f.bool(7) }, "stop".takeIf { f.bool(12) }, "toggle".takeIf { f.bool(15) },
            ))
        }
        T.LIST_VALVE -> Triple(EntityKind.VALVE, 7) { e: EntityInfo ->
            e.copy(features = setOfNotNull("position".takeIf { f.bool(10) }, "stop".takeIf { f.bool(11) }))
        }
        T.LIST_CLIMATE -> Triple(EntityKind.CLIMATE, 20) { e: EntityInfo ->
            val flags = f.uint(27)
            e.copy(
                modes = f.varintList(7).mapNotNull { CLIMATE_MODES.getOrNull(it.toInt()) },
                options = f.varintList(16).mapNotNull { CLIMATE_PRESETS.getOrNull(it.toInt()) } + f.strings(17),
                min = f.float(8), max = f.float(9), step = f.float(10).takeIf { it > 0f } ?: HALF_DEGREE,
                features = setOfNotNull(
                    "current".takeIf { flags and FEATURE_CURRENT_TEMPERATURE != 0L || f.bool(5) },
                    "two_point".takeIf { flags and FEATURE_TWO_POINT != 0L || f.bool(6) },
                ),
            )
        }
        T.LIST_LOCK -> Triple(EntityKind.LOCK, 7) { e: EntityInfo ->
            e.copy(features = setOfNotNull("open".takeIf { f.bool(9) }, "code".takeIf { f.bool(10) }))
        }
        T.LIST_SIREN -> Triple(EntityKind.SIREN, 10) { e: EntityInfo -> e.copy(options = f.strings(7)) }
        T.LIST_DATE -> Triple(EntityKind.DATE, 7) { e: EntityInfo -> e }
        T.LIST_TIME -> Triple(EntityKind.TIME, 7) { e: EntityInfo -> e }
        T.LIST_DATETIME -> Triple(EntityKind.DATETIME, 7) { e: EntityInfo -> e }
        T.LIST_EVENT -> Triple(EntityKind.EVENT, 7) { e: EntityInfo -> e.copy(options = f.strings(9)) }
        T.LIST_UPDATE -> Triple(EntityKind.UPDATE, 7) { e: EntityInfo -> e }
        else -> null
    }

    fun state(type: Int, key: Int, f: ProtoFields): EntityState? {
        fun g(missing: Boolean, vararg values: Pair<String, String>) = EntityState.Generic(key, missing, mapOf(*values))
        return when (type) {
            T.NUMBER_STATE -> g(f.bool(3), "value" to num(f.float(2)))
            T.SELECT_STATE -> g(f.bool(3), "value" to f.string(2))
            T.TEXT_STATE -> g(f.bool(3), "value" to f.string(2))
            T.SIREN_STATE -> g(false, "on" to f.bool(2).toString())
            T.FAN_STATE -> g(
                false, "on" to f.bool(2).toString(), "oscillating" to f.bool(3).toString(),
                "direction" to if (f.uint(5) == 1L) "reverse" else "forward", "speed" to f.uint(6).toString(), "preset" to f.string(7),
            )
            T.COVER_STATE -> g(false, "position" to num(f.float(3)), "tilt" to num(f.float(4)), "operation" to op(f.uint(5)))
            T.VALVE_STATE -> g(false, "position" to num(f.float(2)), "operation" to op(f.uint(3)))
            T.CLIMATE_STATE -> g(
                f.bool(17),
                "mode" to (CLIMATE_MODES.getOrNull(f.uint(2).toInt()) ?: "off"),
                "current" to num(f.float(3)), "target" to num(f.float(4)),
                "target_low" to num(f.float(5)), "target_high" to num(f.float(6)),
                "action" to (CLIMATE_ACTIONS[f.uint(8).toInt()] ?: "off"),
                // Enum 0 is "on"; reading an absent field as 0 would give fan-less devices a fan mode.
                "fan_mode" to (f.string(11).ifEmpty { if (f.has(9)) CLIMATE_FAN.getOrNull(f.uint(9).toInt()) ?: "" else "" }),
                "preset" to (f.string(13).ifEmpty { CLIMATE_PRESETS.getOrNull(f.uint(12).toInt()) ?: "" }),
                "humidity" to num(f.float(14)),
            )
            T.LOCK_STATE -> g(false, "state" to (LOCK_STATES.getOrNull(f.uint(2).toInt()) ?: "none"))
            T.DATE_STATE -> g(f.bool(2), "value" to String.format(Locale.ROOT, "%04d-%02d-%02d", f.uint(3), f.uint(4), f.uint(5)))
            T.TIME_STATE -> g(f.bool(2), "value" to String.format(Locale.ROOT, "%02d:%02d:%02d", f.uint(3), f.uint(4), f.uint(5)))
            T.DATETIME_STATE -> g(f.bool(2), "value" to (f.fixed32(3).toLong() and UINT32).toString())
            T.EVENT -> g(false, "value" to f.string(2))
            T.UPDATE_STATE -> g(
                f.bool(2),
                "current" to f.string(6), "latest" to f.string(7), "title" to f.string(8),
                "summary" to f.string(9), "url" to f.string(10), "in_progress" to f.bool(3).toString(),
                "progress" to if (f.bool(4)) num(f.float(5)) else "",
            )
            else -> null
        }
    }

    /**
     * Builds the command for [action] on an entity of [kind] (message type, payload), or null if the action does not
     * apply. Actions: set (value), turn_on/turn_off, set_position, set_tilt, stop, toggle, set_speed, set_oscillating,
     * set_direction, set_preset, set_mode, set_target (target / target_low / target_high), lock, unlock, open,
     * install, check.
     */
    fun command(kind: EntityKind, key: Int, action: String, args: Map<String, String>): Pair<Int, ByteArray>? {
        val w = ProtoWriter().fixed32(1, key)
        fun float(name: String) = args[name]?.toFloatOrNull()
        return when (kind) {
            EntityKind.NUMBER -> float("value")?.let { T.NUMBER_COMMAND to w.float(2, it).toByteArray() }
            EntityKind.SELECT -> args["value"]?.let { T.SELECT_COMMAND to w.string(2, it).toByteArray() }
            EntityKind.TEXT -> args["value"]?.let { T.TEXT_COMMAND to w.string(2, it).toByteArray() }
            EntityKind.SIREN -> T.SIREN_COMMAND to w.bool(2, true).bool(3, action == "turn_on").toByteArray()
            EntityKind.FAN -> fan(w, action, args)?.let { T.FAN_COMMAND to it }
            EntityKind.COVER -> cover(w, action, float("position"), float("tilt"))?.let { T.COVER_COMMAND to it }
            EntityKind.VALVE -> when (action) {
                "set_position" -> float("position")?.let { w.bool(2, true).float(3, it) }
                "stop" -> w.bool(4, true)
                else -> null
            }?.let { T.VALVE_COMMAND to it.toByteArray() }
            EntityKind.CLIMATE -> climate(w, action, args)?.let { T.CLIMATE_COMMAND to it }
            EntityKind.LOCK -> LOCK_COMMANDS[action]?.let { cmd ->
                w.uint(2, cmd)
                args["code"]?.takeIf { it.isNotEmpty() }?.let { w.bool(3, true).string(4, it) }
                T.LOCK_COMMAND to w.toByteArray()
            }
            EntityKind.DATE -> parts(args["value"], '-')?.let { (y, m, d) ->
                T.DATE_COMMAND to w.uint(2, y).uint(3, m).uint(4, d).toByteArray()
            }
            EntityKind.TIME -> parts(args["value"], ':')?.let { (h, m, s) ->
                T.TIME_COMMAND to w.uint(2, h).uint(3, m).uint(4, s).toByteArray()
            }
            EntityKind.DATETIME -> args["value"]?.toLongOrNull()?.let { T.DATETIME_COMMAND to w.fixed32(2, it.toInt()).toByteArray() }
            EntityKind.UPDATE -> UPDATE_COMMANDS[action]?.let { T.UPDATE_COMMAND to w.uint(2, it).toByteArray() }
            else -> null
        }
    }

    private fun fan(w: ProtoWriter, action: String, args: Map<String, String>): ByteArray? = when (action) {
        "turn_on" -> w.bool(2, true).bool(3, true)
        "turn_off" -> w.bool(2, true).bool(3, false)
        "set_speed" -> args["speed"]?.toLongOrNull()?.let { w.bool(2, true).bool(3, it > 0).bool(10, true).uint(11, it) }
        "set_oscillating" -> w.bool(6, true).bool(7, args["value"] == "true")
        "set_direction" -> w.bool(8, true).uint(9, if (args["value"] == "reverse") 1L else 0L)
        "set_preset" -> args["value"]?.let { w.bool(12, true).string(13, it) }
        else -> null
    }?.toByteArray()

    private fun cover(w: ProtoWriter, action: String, position: Float?, tilt: Float?): ByteArray? = when (action) {
        "open" -> w.bool(4, true).float(5, 1f)
        "close" -> w.bool(4, true).float(5, 0f)
        "set_position" -> position?.let { w.bool(4, true).float(5, it) }
        "set_tilt" -> tilt?.let { w.bool(6, true).float(7, it) }
        "stop" -> w.bool(8, true)
        "toggle" -> w.bool(11, true)
        else -> null
    }?.toByteArray()

    private fun climate(w: ProtoWriter, action: String, args: Map<String, String>): ByteArray? = when (action) {
        "set_mode" -> CLIMATE_MODES.indexOf(args["value"]).takeIf { it >= 0 }?.let { w.bool(2, true).uint(3, it.toLong()) }
        "set_target" -> {
            args["target"]?.toFloatOrNull()?.let { w.bool(4, true).float(5, it) }
            args["target_low"]?.toFloatOrNull()?.let { w.bool(6, true).float(7, it) }
            args["target_high"]?.toFloatOrNull()?.let { w.bool(8, true).float(9, it) }
            w
        }
        "set_preset" -> args["value"]?.let { p ->
            val i = CLIMATE_PRESETS.indexOf(p)
            if (i >= 0) w.bool(18, true).uint(19, i.toLong()) else w.bool(20, true).string(21, p)
        }
        else -> null
    }?.toByteArray()

    private fun parts(value: String?, sep: Char): Triple<Long, Long, Long>? {
        val p = value?.split(sep)?.mapNotNull { it.trim().toLongOrNull() } ?: return null
        return if (p.size == 3) Triple(p[0], p[1], p[2]) else null
    }

    private fun op(v: Long) = OPERATIONS.getOrElse(v.toInt()) { "idle" }

    /** Compact decimal: "21.5", "1", no trailing zeros; "nan" for missing readings, "inf"/"-inf" for infinities. */
    fun num(v: Float): String = when {
        v.isNaN() -> "nan"
        // BigDecimal has no infinity and would throw, ending the session of a device that reports one.
        v.isInfinite() -> if (v > 0f) "inf" else "-inf"
        else -> java.math.BigDecimal(v.toString()).stripTrailingZeros().toPlainString()
    }

    private val LOCK_COMMANDS = mapOf("unlock" to 0L, "lock" to 1L, "open" to 2L)
    private val UPDATE_COMMANDS = mapOf("install" to 1L, "check" to 2L)
    private const val HALF_DEGREE = 0.5f
    private const val UINT32 = 0xFFFFFFFFL
}
