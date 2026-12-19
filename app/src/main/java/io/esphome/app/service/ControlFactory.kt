package io.esphome.app.service

import io.esphome.app.data.AppLog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.service.controls.Control
import android.service.controls.ControlsProviderService
import android.service.controls.DeviceTypes
import android.service.controls.actions.BooleanAction
import android.service.controls.actions.CommandAction
import android.service.controls.actions.ControlAction
import android.service.controls.actions.FloatAction
import android.service.controls.templates.ControlButton
import android.service.controls.templates.ControlTemplate
import android.service.controls.templates.RangeTemplate
import android.service.controls.templates.StatelessTemplate
import android.service.controls.templates.ToggleRangeTemplate
import android.service.controls.templates.ToggleTemplate
import io.esphome.app.data.KnownDevice
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.ExtendedEntities
import io.esphome.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.Flow
import java.util.function.Consumer

/** Builds the Device Controls shown for known devices' entities; separate from the service so it can be tested. */
class ControlFactory(private val context: Context) {
    fun stateless(d: KnownDevice, e: EntityInfo): Control =
        Control.StatelessBuilder(controlId(d, e), openApp())
            .setTitle(e.name).setSubtitle(d.title).setZone(d.title).setDeviceType(kindOf(e) ?: DeviceTypes.TYPE_GENERIC_ON_OFF)
            .build()

    fun stateful(d: KnownDevice, e: EntityInfo, online: Boolean): Control {
        val state = d.states[e.key]
        val builder = Control.StatefulBuilder(controlId(d, e), openApp())
            .setTitle(e.name).setSubtitle(d.title).setZone(d.title)
            .setDeviceType(kindOf(e) ?: DeviceTypes.TYPE_GENERIC_ON_OFF)
        return try {
            builder
                // Buttons never report a state; anything else without one has simply not been heard from yet.
                .setStatus(if (state != null || e.kind == EntityKind.BUTTON) Control.STATUS_OK else Control.STATUS_UNKNOWN)
                .setStatusText(if (online) describe(e, state) else "Offline · ${describe(e, state)}")
                .setControlTemplate(template(e, state))
                .build()
        } catch (invalid: IllegalArgumentException) {
            // The templates validate their numbers; this runs in a coroutine, where an escaping exception would
            // take the whole app down over one odd entity.
            AppLog.w(TAG, "cannot build the control for ${d.name}", invalid)
            builder.setStatus(Control.STATUS_ERROR).build()
        }
    }

    fun missing(controlId: String): Control = Control.StatefulBuilder(controlId, openApp())
        .setTitle(controlId.substringAfter(SEPARATOR)).setSubtitle(controlId.substringBefore(SEPARATOR))
        .setStatus(Control.STATUS_NOT_FOUND)
        .build()

    private fun range(id: String, bounds: RangeValues, format: String) =
        RangeTemplate(id, bounds.min, bounds.max, bounds.value, bounds.step, format)

    private fun template(e: EntityInfo, state: EntityState?): ControlTemplate {
        val id = e.objectId
        val on = when (state) {
            is EntityState.Switch -> state.on
            is EntityState.Light -> state.on
            is EntityState.Generic -> state["on"] == "true" || state["state"] == "locked" ||
                (state["position"]?.toFloatOrNull() ?: 0f) > 0f
            else -> false
        }
        return when (e.kind) {
            EntityKind.LIGHT -> ToggleRangeTemplate(
                id, ControlButton(on, "Toggle"),
                range("$id.brightness", RangeValues.of(0f, PERCENT, ((state as? EntityState.Light)?.brightness ?: 1f) * PERCENT, 1f), "%.0f%%"),
            )
            EntityKind.NUMBER -> {
                val v = (state as? EntityState.Generic)?.get("value")?.toFloatOrNull() ?: e.min
                range(id, RangeValues.of(e.min, e.max, v, e.step), RangeValues.format(e.unit))
            }
            // Without position support the device only knows open and closed; a range would send positions it ignores.
            EntityKind.COVER, EntityKind.VALVE -> if ("position" !in e.features) ToggleTemplate(id, ControlButton(on, "Toggle")) else {
                val pos = ((state as? EntityState.Generic)?.get("position")?.toFloatOrNull() ?: 0f) * PERCENT
                range(id, RangeValues.of(0f, PERCENT, pos, 1f), "%.0f%%")
            }
            EntityKind.BUTTON -> StatelessTemplate(id)
            else -> ToggleTemplate(id, ControlButton(on, "Toggle"))
        }
    }

    private fun describe(e: EntityInfo, s: EntityState?): String = io.esphome.app.ui.formatState(e, s)

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val TAG = "ESPHomeControls"
        const val SEPARATOR = "/"
        private const val PERCENT = 100f

        fun find(devices: Map<String, KnownDevice>, controlId: String): Pair<KnownDevice, EntityInfo>? {
            val (device, objectId) = controlId.split(SEPARATOR, limit = 2).takeIf { it.size == 2 } ?: return null
            val d = devices[device] ?: return null
            return d.entities.values.firstOrNull { it.objectId == objectId }?.let { d to it }
        }

        fun controlId(d: KnownDevice, e: EntityInfo) = "${d.name}$SEPARATOR${e.objectId}"

        /** Device Controls type for the entities offered there; null = not offered (sensors, text, …). */
        fun kindOf(e: EntityInfo): Int? = when (e.kind) {
            EntityKind.LIGHT -> DeviceTypes.TYPE_LIGHT
            EntityKind.SWITCH -> DeviceTypes.TYPE_SWITCH
            EntityKind.FAN -> DeviceTypes.TYPE_FAN
            EntityKind.LOCK -> DeviceTypes.TYPE_LOCK
            EntityKind.COVER -> DeviceTypes.TYPE_BLINDS
            EntityKind.VALVE -> DeviceTypes.TYPE_VALVE
            EntityKind.SIREN -> DeviceTypes.TYPE_SECURITY_SYSTEM
            EntityKind.NUMBER -> DeviceTypes.TYPE_GENERIC_TEMP_SETTING
            EntityKind.BUTTON -> if (e.diagnostic) null else DeviceTypes.TYPE_GENERIC_ON_OFF
            else -> null
        }
    }
}
