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
 *
 * The very first update only primes the watcher, so starting the guard next to an already sounding suitcase does
 * not fire. What it has seen is kept across reconnects: an alarm that started while the link was down fires on
 * the first complete update of the new session, and one that was already reported does not fire again.
 */
class AlarmWatcher {
    private var lastShock: Boolean? = null
    private var lastBuzzer: Boolean? = null

    /** Returns the reasons for alarms that started with this update (usually empty). Safe to call from any thread. */
    @Synchronized
    fun update(entities: Map<Int, EntityInfo>, states: Map<Int, EntityState>): List<String> {
        val armedEntity = SuitcaseEntities.armed(entities)
        // States arrive one by one after connecting. Until the armed switch has reported, a shock or buzzer state
        // can neither be judged nor remembered, or an alarm raised during a link gap would be swallowed.
        val armed = if (armedEntity == null) false else (states[armedEntity.key] as? EntityState.Switch)?.on ?: return emptyList()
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
