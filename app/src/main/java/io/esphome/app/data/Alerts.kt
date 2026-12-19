package io.esphome.app.data

import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState

/** When an entity's change should notify. */
enum class AlertTrigger(val label: String) {
    ANY_CHANGE("Any change"),
    TURNS_ON("Turns on"),
    TURNS_OFF("Turns off"),
    ABOVE("Rises above"),
    BELOW("Falls below"),
    ;

    companion object {
        private val ON_OFF = setOf(EntityKind.BINARY_SENSOR, EntityKind.SWITCH, EntityKind.LIGHT, EntityKind.FAN, EntityKind.SIREN)
        private val NUMERIC = setOf(EntityKind.SENSOR, EntityKind.NUMBER)

        /**
         * The triggers that can ever fire for an entity of [kind], the default first; empty for kinds that report
         * no state (buttons). Offering "Turns on" for a select or an event would save a rule that stays silent.
         */
        fun forKind(kind: EntityKind): List<AlertTrigger> = when (kind) {
            EntityKind.BUTTON -> emptyList()
            in ON_OFF -> listOf(TURNS_ON, TURNS_OFF, ANY_CHANGE)
            in NUMERIC -> listOf(ANY_CHANGE, ABOVE, BELOW)
            else -> listOf(ANY_CHANGE)
        }
    }
}

/**
 * "Alert when state changes" for one entity. [onlyWhile] names a switch (object id) on the same device that must be
 * on for the alert to fire, e.g. a "Theft Alarm Armed" switch. [alarm] rings insistently on the alarm channel; otherwise
 * a normal notification is posted.
 */
data class AlertRule(
    val device: String,
    val objectId: String,
    val trigger: AlertTrigger,
    val threshold: Float = 0f,
    val onlyWhile: String? = null,
    val alarm: Boolean = false,
)

data class AlertEvent(val rule: AlertRule, val entityName: String, val text: String)

object DefaultAlerts {
    /** The suitcase's former built-in behaviour, applied once to a device that has these entities and no rules yet. */
    fun forDevice(device: String, entities: Collection<EntityInfo>): List<AlertRule> {
        // A switch, as the engine only takes a switch's state for a condition; firmware may also have e.g. a
        // binary sensor with a matching id, and it is listed first.
        val armed = entities.firstOrNull { it.kind == EntityKind.SWITCH && it.objectId.contains("alarm_armed") }?.objectId
            ?: return emptyList()
        return listOfNotNull(
            entities.firstOrNull { it.objectId.contains("shock") }?.let {
                AlertRule(device, it.objectId, AlertTrigger.TURNS_ON, onlyWhile = armed, alarm = true)
            },
            entities.firstOrNull { it.objectId == "buzzer" }?.let {
                AlertRule(device, it.objectId, AlertTrigger.TURNS_ON, onlyWhile = armed, alarm = true)
            },
        )
    }
}

/**
 * Turns one device's state updates into alert events for its rules.
 *
 * The first value seen for an entity only primes it (starting next to an already-on sensor does not fire). Values are
 * kept across reconnects, so a change that happened while the link was down fires on the first update of the new
 * session, and one already reported does not fire again. A rule with [AlertRule.onlyWhile] is not judged until that
 * switch has reported (a switch missing from the firmware is ignored), so a change arriving before the switch in a fresh session is held back instead of dropped.
 *
 * Event entities have no lasting value: every report is an occurrence, so with [AlertTrigger.ANY_CHANGE] each one
 * fires, also when it repeats the previous event type. That needs the key of the entity that just reported.
 */
class AlertEngine {
    private val last = HashMap<String, String>()

    @Synchronized
    fun update(
        rules: List<AlertRule>,
        entities: Map<Int, EntityInfo>,
        states: Map<Int, EntityState>,
        /** Key of the entity whose report caused this update; null when unknown (then events only fire on a new type). */
        reported: Int? = null,
    ): List<AlertEvent> {
        val byObject = entities.values.associateBy { it.objectId }
        val events = mutableListOf<AlertEvent>()
        val held = HashSet<String>()
        for (rule in rules) {
            val entity = byObject[rule.objectId] ?: continue
            val state = states[entity.key] ?: continue
            // A condition switch the firmware no longer has, or no longer has as a switch, is ignored (fail open):
            // a silent alarm is worse. Waiting for a switch state from something else would hold the rule forever.
            val conditionEntity = rule.onlyWhile?.let { byObject[it] }?.takeIf { it.kind == EntityKind.SWITCH }
            val condition = conditionEntity?.let { states[it.key] as? EntityState.Switch }
            if (conditionEntity != null && condition == null) {
                held += rule.objectId
                continue
            }
            val value = valueOf(state) ?: continue
            val previous = last[rule.objectId]
            if (condition?.on == false) continue
            if (entity.kind == EntityKind.EVENT && entity.key == reported) {
                if (rule.trigger == AlertTrigger.ANY_CHANGE) events += AlertEvent(rule, entity.name, "${entity.name}: $value")
            } else if (previous != null && previous != value && matches(rule, previous, value)) {
                events += AlertEvent(rule, entity.name, describe(entity, previous, value))
            }
        }
        // Remember every reported value (also of entities without rules, so a rule added later starts primed).
        for ((key, state) in states) {
            val id = entities[key]?.objectId ?: continue
            // A held-back value must stay unseen, or the change it carries would be lost once the condition reports.
            if (id in held) continue
            valueOf(state)?.let { last[id] = it }
        }
        return events
    }

    private fun matches(rule: AlertRule, previous: String, value: String): Boolean = when (rule.trigger) {
        AlertTrigger.ANY_CHANGE -> true
        AlertTrigger.TURNS_ON -> value == ON
        AlertTrigger.TURNS_OFF -> value == OFF
        AlertTrigger.ABOVE -> crossed(previous, value) { p, v -> p <= rule.threshold && v > rule.threshold }
        AlertTrigger.BELOW -> crossed(previous, value) { p, v -> p >= rule.threshold && v < rule.threshold }
    }

    private inline fun crossed(previous: String, value: String, test: (Float, Float) -> Boolean): Boolean {
        val p = previous.toFloatOrNull() ?: return false
        val v = value.toFloatOrNull() ?: return false
        return test(p, v)
    }

    private fun describe(entity: EntityInfo, previous: String, value: String): String = when {
        // A password-mode text is write-only in the app; its content must not appear in a notification either.
        entity.kind == EntityKind.TEXT && "password" in entity.features -> "${entity.name} changed"
        value == ON -> "${entity.name} turned on"
        value == OFF -> "${entity.name} turned off"
        else -> "${entity.name}: $previous → $value${entity.unit.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""}"
    }

    /** Comparable string form of a state; null while it carries no value (missing). */
    private fun valueOf(state: EntityState): String? = when (state) {
        is EntityState.Binary -> if (state.missing) null else if (state.on) ON else OFF
        is EntityState.Switch -> if (state.on) ON else OFF
        is EntityState.Light -> if (state.on) ON else OFF
        is EntityState.Sensor -> if (state.missing || state.value.isNaN()) null else state.value.toString()
        is EntityState.Text -> if (state.missing) null else state.value
        // The headline value of richer types: on/off where it has one, otherwise their main value.
        is EntityState.Generic -> if (state.missing) {
            null
        } else {
            state["on"]?.let { if (it == "true") ON else OFF } ?: state["value"] ?: state["state"] ?: state["position"] ?: state["mode"]
        }
    }

    private companion object {
        const val ON = "on"
        const val OFF = "off"
    }
}
