package io.esphome.app.service

import android.app.PendingIntent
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
import android.util.Log
import io.esphome.app.data.Commands
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.Repository
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.ExtendedEntities
import io.esphome.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.Flow
import java.util.function.Consumer

/**
 * Publishes the controllable entities of every known device to Android's Device Controls (the power-menu / quick
 * settings "Device controls" panel), like Home Assistant does. Actions go through [Commands]: sent right away
 * when the device is connected, otherwise queued.
 */
class EspControlsService : ControlsProviderService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        Repository.init(this)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun createPublisherForAllAvailable(): Flow.Publisher<Control> = Flow.Publisher { subscriber ->
        val controls = Repository.devices.value.values.flatMap { d ->
            d.entities.values.filter { kindOf(it) != null }.map { e -> stateless(d, e) }
        }
        var index = 0
        var done = false
        subscriber.onSubscribe(object : Flow.Subscription {
            override fun request(n: Long) {
                var left = n
                while (left-- > 0 && index < controls.size) subscriber.onNext(controls[index++])
                if (index >= controls.size && !done) {
                    done = true
                    subscriber.onComplete()
                }
            }

            override fun cancel() {
                done = true
            }
        })
    }

    override fun createPublisherFor(controlIds: List<String>): Flow.Publisher<Control> = Flow.Publisher { subscriber ->
        var job: Job? = null
        subscriber.onSubscribe(object : Flow.Subscription {
            override fun request(n: Long) {
                if (job != null) return
                // Streams every change of the requested entities for as long as the panel is open.
                job = scope.launch {
                    Repository.devices.collect { devices ->
                        controlIds.forEach { id -> find(devices, id)?.let { (d, e) -> subscriber.onNext(stateful(d, e)) } }
                    }
                }
            }

            override fun cancel() {
                job?.cancel()
            }
        })
    }

    override fun performControlAction(controlId: String, action: ControlAction, consumer: Consumer<Int>) {
        val (device, entity) = find(Repository.devices.value, controlId) ?: run {
            consumer.accept(ControlAction.RESPONSE_FAIL)
            return
        }
        val name = device.name
        val id = entity.objectId
        when {
            action is BooleanAction -> when (entity.kind) {
                EntityKind.SWITCH -> Commands.setSwitch(name, id, action.newState)
                EntityKind.LIGHT -> Commands.setLight(name, id, on = action.newState)
                EntityKind.LOCK -> Commands.action(name, id, if (action.newState) "lock" else "unlock")
                else -> Commands.action(name, id, if (action.newState) "turn_on" else "turn_off")
            }
            action is FloatAction -> when (entity.kind) {
                EntityKind.LIGHT -> Commands.setLight(name, id, on = action.newValue > 0f, brightness = action.newValue / PERCENT)
                EntityKind.NUMBER -> Commands.action(name, id, "set", mapOf("value" to ExtendedEntities.num(action.newValue)))
                else -> Commands.action(name, id, "set_position", mapOf("position" to ExtendedEntities.num(action.newValue / PERCENT)))
            }
            action is CommandAction && entity.kind == EntityKind.BUTTON -> Commands.press(name, id)
            else -> {
                consumer.accept(ControlAction.RESPONSE_FAIL)
                return
            }
        }
        Log.d(TAG, "control action on $controlId")
        consumer.accept(ControlAction.RESPONSE_OK)
    }

    private fun stateless(d: KnownDevice, e: EntityInfo): Control =
        Control.StatelessBuilder(controlId(d, e), openApp())
            .setTitle(e.name).setSubtitle(d.title).setZone(d.title).setDeviceType(kindOf(e) ?: DeviceTypes.TYPE_GENERIC_ON_OFF)
            .build()

    private fun stateful(d: KnownDevice, e: EntityInfo): Control {
        val state = d.states[e.key]
        val online = GuardState.status.value.let { it.link == Link.CONNECTED && it.device?.name == d.name }
        return Control.StatefulBuilder(controlId(d, e), openApp())
            .setTitle(e.name).setSubtitle(d.title).setZone(d.title)
            .setDeviceType(kindOf(e) ?: DeviceTypes.TYPE_GENERIC_ON_OFF)
            .setStatus(if (e.key in d.states) Control.STATUS_OK else Control.STATUS_NOT_FOUND)
            .setStatusText(if (online) describe(e, state) else "Offline · ${describe(e, state)}")
            .setControlTemplate(template(e, state))
            .build()
    }

    private fun template(e: EntityInfo, state: EntityState?): ControlTemplate {
        val id = e.objectId
        val on = when (state) {
            is EntityState.Switch -> state.on
            is EntityState.Light -> state.on
            is EntityState.Generic -> state["on"] == "true" || state["state"] == "locked"
            else -> false
        }
        return when (e.kind) {
            EntityKind.LIGHT -> ToggleRangeTemplate(
                id, ControlButton(on, "Toggle"),
                RangeTemplate(
                    "$id.brightness", 0f, PERCENT, (((state as? EntityState.Light)?.brightness ?: 1f) * PERCENT).coerceIn(0f, PERCENT),
                    1f, "%.0f%%",
                ),
            )
            EntityKind.NUMBER -> {
                val v = (state as? EntityState.Generic)?.get("value")?.toFloatOrNull() ?: e.min
                val max = if (e.max > e.min) e.max else e.min + 1f
                RangeTemplate(id, e.min, max, v.coerceIn(e.min, max), if (e.step > 0f) e.step else 1f, "%.1f ${e.unit}".trim())
            }
            EntityKind.COVER, EntityKind.VALVE -> {
                val pos = ((state as? EntityState.Generic)?.get("position")?.toFloatOrNull() ?: 0f) * PERCENT
                RangeTemplate(id, 0f, PERCENT, pos.coerceIn(0f, PERCENT), 1f, "%.0f%%")
            }
            EntityKind.BUTTON -> StatelessTemplate(id)
            else -> ToggleTemplate(id, ControlButton(on, "Toggle"))
        }
    }

    private fun describe(e: EntityInfo, s: EntityState?): String = io.esphome.app.ui.formatState(e, s)

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun find(devices: Map<String, KnownDevice>, controlId: String): Pair<KnownDevice, EntityInfo>? {
        val (device, objectId) = controlId.split(SEPARATOR, limit = 2).takeIf { it.size == 2 } ?: return null
        val d = devices[device] ?: return null
        return d.entities.values.firstOrNull { it.objectId == objectId }?.let { d to it }
    }

    private fun controlId(d: KnownDevice, e: EntityInfo) = "${d.name}$SEPARATOR${e.objectId}"

    private companion object {
        const val TAG = "ESPHomeControls"
        const val SEPARATOR = "/"
        const val PERCENT = 100f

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
