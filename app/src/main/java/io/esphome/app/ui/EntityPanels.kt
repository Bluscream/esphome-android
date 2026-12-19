package io.esphome.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.esphome.app.data.Commands
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.ExtendedEntities
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Sheet controls for the richer entity types. Every change goes through [Commands] (sent live or queued). */
@Composable
fun GenericPanel(device: String, e: EntityInfo, state: EntityState.Generic?) {
    val act = { action: String, args: Map<String, String> -> Commands.action(device, e.objectId, action, args) }
    when (e.kind) {
        EntityKind.NUMBER -> NumberPanel(e, state, act)
        EntityKind.SELECT -> Choices("Option", e.options, state?.get("value")) { act("set", mapOf("value" to it)) }
        EntityKind.TEXT, EntityKind.DATE, EntityKind.TIME -> TextPanel(e, state, act)
        EntityKind.DATETIME -> TextPanel(e, state, act)
        EntityKind.FAN -> FanPanel(e, state, act)
        EntityKind.COVER, EntityKind.VALVE -> PositionPanel(e, state, act)
        EntityKind.CLIMATE -> ClimatePanel(e, state, act)
        EntityKind.LOCK -> LockPanel(e, act)
        EntityKind.SIREN -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { act("turn_on", emptyMap()) }) { Text("Sound") }
            OutlinedButton(onClick = { act("turn_off", emptyMap()) }) { Text("Silence") }
        }
        EntityKind.UPDATE -> UpdatePanel(state, act)
        EntityKind.EVENT -> if (e.options.isNotEmpty()) {
            Text("Event types: ${e.options.joinToString()}", style = MaterialTheme.typography.bodySmall)
        }
        else -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NumberPanel(e: EntityInfo, state: EntityState.Generic?, act: (String, Map<String, String>) -> Unit) {
    val current = state?.get("value")?.toFloatOrNull() ?: e.min
    if ("box" !in e.features && e.max > e.min) {
        val steps = if (e.step > 0f) ((e.max - e.min) / e.step).toInt() - 1 else 0
        // Past MAX_STEPS the slider is continuous: clamping the count would put its stops off the device's grid.
        val slider = remember(current) { SliderState(current.coerceIn(e.min, e.max), steps.takeIf { it in 0..MAX_STEPS } ?: 0, e.min..e.max) }
        Text("${ExtendedEntities.num(slider.value)} ${e.unit}".trim(), style = MaterialTheme.typography.titleMedium)
        Slider(
            state = slider,
            onValueChange = { slider.value = it },
            onValueChangeFinished = { act("set", mapOf("value" to ExtendedEntities.num(slider.value))) },
        )
    } else {
        var text by remember(current) { mutableStateOf(ExtendedEntities.num(current)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(text, { text = it }, Modifier.weight(1f), label = { Text("Value ${e.unit}".trim()) }, singleLine = true)
            Button(onClick = { act("set", mapOf("value" to text)) }) { Text("Set") }
        }
    }
}

@Composable
private fun TextPanel(e: EntityInfo, state: EntityState.Generic?, act: (String, Map<String, String>) -> Unit) {
    val hint = when (e.kind) {
        EntityKind.DATE -> "yyyy-mm-dd"
        EntityKind.TIME -> "hh:mm:ss"
        EntityKind.DATETIME -> "epoch seconds"
        else -> "text"
    }
    // A password-mode text entity is write-only here: its current content is not put on screen.
    var text by remember(state) { mutableStateOf(if ("password" in e.features) "" else state?.get("value") ?: "") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { text = it }, Modifier.weight(1f), label = { Text(hint) }, singleLine = true)
        Button(onClick = { act("set", mapOf("value" to text.trim())) }) { Text("Set") }
    }
}

@Composable
private fun LockPanel(e: EntityInfo, act: (String, Map<String, String>) -> Unit) {
    val codeField = rememberTextFieldState()
    if ("code" in e.features) {
        OutlinedSecureTextField(
            codeField, Modifier.fillMaxWidth(), label = { Text("Code") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        )
    }
    val code = codeField.text.toString()
    val args = if (code.isEmpty()) emptyMap() else mapOf("code" to code)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { act("lock", args) }) { Text("Lock") }
        OutlinedButton(onClick = { act("unlock", args) }) { Text("Unlock") }
        if ("open" in e.features) OutlinedButton(onClick = { act("open", args) }) { Text("Open") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FanPanel(e: EntityInfo, state: EntityState.Generic?, act: (String, Map<String, String>) -> Unit) {
    LabeledSwitch("On", state?.get("on") == "true") { act(if (it) "turn_on" else "turn_off", emptyMap()) }
    if ("speed" in e.features && e.max > 0f) {
        val count = e.max.toInt()
        if (count <= MAX_SPEED_CHIPS) {
            Choices("Speed", (1..count).map { it.toString() }, state?.get("speed")) { act("set_speed", mapOf("speed" to it)) }
        } else {
            // ESPHome's default speed_count is 100: far too many for one chip each.
            val speed = state?.get("speed")?.toFloatOrNull() ?: 1f
            val slider = remember(speed, count) { SliderState(speed.coerceIn(1f, count.toFloat()), 0, 1f..count.toFloat()) }
            Text("Speed ${slider.value.roundToInt()}", style = MaterialTheme.typography.labelLarge)
            Slider(
                state = slider,
                onValueChange = { slider.value = it },
                onValueChangeFinished = { act("set_speed", mapOf("speed" to slider.value.roundToInt().toString())) },
            )
        }
    }
    if ("oscillation" in e.features) {
        LabeledSwitch("Oscillating", state?.get("oscillating") == "true") { act("set_oscillating", mapOf("value" to it.toString())) }
    }
    if ("direction" in e.features) {
        Choices("Direction", listOf("forward", "reverse"), state?.get("direction")) { act("set_direction", mapOf("value" to it)) }
    }
    if (e.options.isNotEmpty()) Choices("Preset", e.options, state?.get("preset")) { act("set_preset", mapOf("value" to it)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PositionPanel(e: EntityInfo, state: EntityState.Generic?, act: (String, Map<String, String>) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (e.kind == EntityKind.COVER) {
            Button(onClick = { act("open", emptyMap()) }) { Text("Open") }
            OutlinedButton(onClick = { act("close", emptyMap()) }) { Text("Close") }
        } else {
            Button(onClick = { act("set_position", mapOf("position" to "1")) }) { Text("Open") }
            OutlinedButton(onClick = { act("set_position", mapOf("position" to "0")) }) { Text("Close") }
        }
        if ("stop" in e.features) OutlinedButton(onClick = { act("stop", emptyMap()) }) { Text("Stop") }
    }
    if ("position" in e.features) {
        val pos = state?.get("position")?.toFloatOrNull()?.takeIf { !it.isNaN() } ?: 0f
        val slider = remember(pos) { SliderState(pos, 0, 0f..1f) }
        Text("Position ${(slider.value * PERCENT).toInt()}%", style = MaterialTheme.typography.labelLarge)
        Slider(
            state = slider,
            onValueChange = { slider.value = it },
            onValueChangeFinished = { act("set_position", mapOf("position" to ExtendedEntities.num(slider.value))) },
        )
    }
    if ("tilt" in e.features) {
        val tilt = state?.get("tilt")?.toFloatOrNull()?.takeIf { !it.isNaN() } ?: 0f
        val slider = remember(tilt) { SliderState(tilt, 0, 0f..1f) }
        Text("Tilt ${(slider.value * PERCENT).toInt()}%", style = MaterialTheme.typography.labelLarge)
        Slider(
            state = slider,
            onValueChange = { slider.value = it },
            onValueChangeFinished = { act("set_tilt", mapOf("tilt" to ExtendedEntities.num(slider.value))) },
        )
    }
}

@Composable
private fun ClimatePanel(e: EntityInfo, state: EntityState.Generic?, act: (String, Map<String, String>) -> Unit) {
    if ("current" in e.features) InfoRow("Current", "${state?.get("current") ?: "—"} °")
    state?.get("action")?.let { InfoRow("Action", it) }
    if (e.modes.isNotEmpty()) Choices("Mode", e.modes, state?.get("mode")) { act("set_mode", mapOf("value" to it)) }
    val step = if (e.step > 0f) e.step else HALF
    if ("two_point" in e.features) {
        TargetStepper("Low", state?.get("target_low"), step) { act("set_target", mapOf("target_low" to it)) }
        TargetStepper("High", state?.get("target_high"), step) { act("set_target", mapOf("target_high" to it)) }
    } else {
        TargetStepper("Target", state?.get("target"), step) { act("set_target", mapOf("target" to it)) }
    }
    if (e.options.isNotEmpty()) Choices("Preset", e.options, state?.get("preset")) { act("set_preset", mapOf("value" to it)) }
}

@Composable
private fun TargetStepper(label: String, value: String?, step: Float, onSet: (String) -> Unit) {
    val v = value?.toFloatOrNull()?.takeIf { !it.isNaN() } ?: return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$label ${ExtendedEntities.num(v)} °", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = { onSet(ExtendedEntities.num(v - step)) }) { Text("−") }
        OutlinedButton(onClick = { onSet(ExtendedEntities.num(v + step)) }) { Text("+") }
    }
}

@Composable
private fun UpdatePanel(state: EntityState.Generic?, act: (String, Map<String, String>) -> Unit) {
    InfoRow("Installed", state?.get("current")?.ifBlank { "—" } ?: "—")
    InfoRow("Latest", state?.get("latest")?.ifBlank { "—" } ?: "—")
    state?.get("title")?.takeIf { it.isNotBlank() }?.let { InfoRow("Release", it) }
    state?.get("summary")?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (state?.get("in_progress") == "true") Text("Installing… ${state["progress"].orEmpty()}%")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { act("check", emptyMap()) }) { Text("Check") }
        if (state != null && state["latest"] != state["current"] && !state["latest"].isNullOrBlank()) {
            Button(onClick = { act("install", emptyMap()) }) { Text("Install") }
        }
    }
}

@Composable
private fun Choices(label: String, options: List<String>, selected: String?, onPick: (String) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, onClick = { onPick(o) }, label = { Text(o.replace('_', ' ')) }) }
    }
}

/** Row label for a richer entity's state. */
internal fun formatGeneric(e: EntityInfo, s: EntityState.Generic): String {
    if (s.missing) return "—"
    return when (e.kind) {
        EntityKind.NUMBER -> "${s["value"]} ${e.unit}".trim()
        EntityKind.FAN, EntityKind.SIREN -> if (s["on"] == "true") "On" else "Off"
        EntityKind.COVER, EntityKind.VALVE -> s["operation"]?.takeIf { it != "idle" }
            ?: s["position"]?.toFloatOrNull()?.let { if (it <= 0f) "Closed" else if (it >= 1f) "Open" else "${(it * PERCENT).toInt()}%" }
            ?: "—"
        EntityKind.CLIMATE -> listOfNotNull(s["mode"], s["target"]?.takeIf { it != "nan" }?.let { "$it °" }).joinToString(" · ")
        EntityKind.LOCK -> s["state"].orEmpty()
        EntityKind.UPDATE -> if (!s["latest"].isNullOrBlank() && s["latest"] != s["current"]) "Update available" else "Up to date"
        EntityKind.TEXT -> if ("password" in e.features) HIDDEN else shortLabel(s["value"].orEmpty())
        EntityKind.DATETIME -> s["value"]?.toLongOrNull()?.let {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault()).format(Date(it * MILLIS))
        } ?: "—"
        else -> s["value"].orEmpty()
    }
}

private const val PERCENT = 100
private const val HALF = 0.5f
private const val MAX_STEPS = 1000
private const val MAX_SPEED_CHIPS = 10
private const val HIDDEN = "••••••"
private const val MILLIS = 1000L
