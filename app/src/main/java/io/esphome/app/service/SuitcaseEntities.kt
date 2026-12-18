package io.esphome.app.service

import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState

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
