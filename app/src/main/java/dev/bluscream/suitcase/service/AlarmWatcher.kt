package dev.bluscream.suitcase.service

import dev.bluscream.suitcase.esphome.EntityInfo
import dev.bluscream.suitcase.esphome.EntityKind
import dev.bluscream.suitcase.esphome.EntityState

/** Well-known entities of the suitcase firmware, matched by object id / name so both boards work. */
object SuitcaseEntities {
    fun armed(entities: Map<Int, EntityInfo>): EntityInfo? =
        entities.values.firstOrNull { it.kind == EntityKind.SWITCH && it.objectId.contains("alarm_armed") }

    fun buzzer(entities: Map<Int, EntityInfo>): EntityInfo? =
        entities.values.firstOrNull { it.kind == EntityKind.SWITCH && it.objectId == "buzzer" }

    fun shock(entities: Map<Int, EntityInfo>): EntityInfo? =
        entities.values.firstOrNull { it.kind == EntityKind.BINARY_SENSOR && it.objectId.contains("shock") }

    fun strip(entities: Map<Int, EntityInfo>): EntityInfo? =
        entities.values.firstOrNull { it.kind == EntityKind.LIGHT && it.objectId.contains("rgb") }

    fun buzzButton(entities: Map<Int, EntityInfo>): EntityInfo? =
        entities.values.firstOrNull { it.kind == EntityKind.BUTTON && it.objectId == "buzz" }
}

/**
 * Turns state updates into alarm events: the shock sensor going on, or the buzzer starting, while armed.
 * The first update after (re)connecting only primes the watcher, so a reconnect does not re-fire old alarms.
 */
class AlarmWatcher {
    private var lastShock: Boolean? = null
    private var lastBuzzer: Boolean? = null

    fun reset() {
        lastShock = null
        lastBuzzer = null
    }

    /** Returns the reasons for alarms that started with this update (usually empty). */
    fun update(entities: Map<Int, EntityInfo>, states: Map<Int, EntityState>): List<String> {
        val armed = SuitcaseEntities.armed(entities)?.let { (states[it.key] as? EntityState.Switch)?.on } ?: false
        val shock = SuitcaseEntities.shock(entities)?.let { (states[it.key] as? EntityState.Binary)?.on }
        val buzzer = SuitcaseEntities.buzzer(entities)?.let { (states[it.key] as? EntityState.Switch)?.on }
        val events = mutableListOf<String>()
        if (armed && shock == true && lastShock == false) events += "Shock detected"
        if (armed && buzzer == true && lastBuzzer == false) events += "Buzzer sounding"
        if (shock != null) lastShock = shock
        if (buzzer != null) lastBuzzer = buzzer
        return events
    }
}
