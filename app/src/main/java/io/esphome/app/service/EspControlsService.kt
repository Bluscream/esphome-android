package io.esphome.app.service

import io.esphome.app.data.AppLog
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
import io.esphome.app.data.Commands
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.Repository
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
        subscriber.onSubscribe(object : Flow.Subscription {
            private var index = 0
            private var finished = false

            // request and cancel arrive on binder threads; nothing may be signalled after cancel or onComplete.
            @Synchronized
            override fun request(n: Long) {
                var left = n
                while (!finished && left-- > 0 && index < controls.size) subscriber.onNext(controls[index++])
                if (!finished && index >= controls.size) {
                    finished = true
                    subscriber.onComplete()
                }
            }

            @Synchronized
            override fun cancel() {
                finished = true
            }
        })
    }

    /**
     * Streams the requested controls for as long as the panel is open. A control is sent again only when what it
     * shows changed: the registry updates with every sensor reading of every device, and repeating all controls
     * each time floods System UI. Ids that no longer resolve are answered as "not found" instead of never.
     */
    override fun createPublisherFor(controlIds: List<String>): Flow.Publisher<Control> = Flow.Publisher { subscriber ->
        val online = GuardState.status.map { s -> s.devices.values.filter { it.link == Link.CONNECTED }.mapTo(HashSet()) { it.name } }
            .distinctUntilChanged()
        // Lazy: started by the first request, and cancel works whether or not it ever started.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val sent = HashMap<String, Any>()
            combine(Repository.devices, online) { devices, up -> devices to up }.collect { (devices, up) ->
                for (id in controlIds) {
                    val found = find(devices, id)
                    val shown: Any = found?.let { (d, e) -> Shown(d.title, e, d.states[e.key], d.name in up) } ?: MISSING
                    if (sent.put(id, shown) == shown) continue
                    subscriber.onNext(if (found == null) missing(id) else stateful(found.first, found.second, found.first.name in up))
                }
            }
        }
        subscriber.onSubscribe(object : Flow.Subscription {
            override fun request(n: Long) {
                job.start()
            }

            override fun cancel() = job.cancel()
        })
    }

    /** Everything a stateful control is built from; equal means the control would look the same. */
    private data class Shown(val title: String, val entity: EntityInfo, val state: EntityState?, val online: Boolean)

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
                EntityKind.COVER -> Commands.action(name, id, if (action.newState) "open" else "close")
                EntityKind.VALVE -> Commands.action(name, id, "set_position", mapOf("position" to if (action.newState) "1" else "0"))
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
        AppLog.d(TAG, "control action on $controlId")
        consumer.accept(ControlAction.RESPONSE_OK)
    }

    private val factory by lazy { ControlFactory(this) }

    private fun stateless(d: KnownDevice, e: EntityInfo) = factory.stateless(d, e)

    private fun stateful(d: KnownDevice, e: EntityInfo, online: Boolean) = factory.stateful(d, e, online)

    private fun missing(controlId: String) = factory.missing(controlId)

    private companion object {
        const val TAG = "ESPHomeControls"
        const val PERCENT = 100f
        val MISSING = Any()
        fun kindOf(e: EntityInfo) = ControlFactory.kindOf(e)
        fun find(devices: Map<String, KnownDevice>, controlId: String) = ControlFactory.find(devices, controlId)
    }
}

/**
 * Numbers a RangeTemplate accepts. It throws unless min <= value <= max and step > 0, and a device can report
 * anything: NaN or infinite limits, max below min, a state outside its own range, a zero step.
 */
internal data class RangeValues(val min: Float, val max: Float, val value: Float, val step: Float) {
    companion object {
        fun of(min: Float, max: Float, value: Float, step: Float): RangeValues {
            val lo = if (min.isFinite()) min else 0f
            val hi = if (max.isFinite() && max > lo) max else lo + 1f
            return RangeValues(lo, hi, if (value.isFinite()) value.coerceIn(lo, hi) else lo, if (step.isFinite() && step > 0f) step else 1f)
        }

        /** Format string for a value with [unit]; the unit is literal text, so its `%` (the usual one) is escaped. */
        fun format(unit: String): String = "%.1f ${unit.replace("%", "%%")}".trim()
    }
}
