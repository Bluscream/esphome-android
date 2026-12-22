package io.esphome.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.esphome.app.data.AlertRule
import io.esphome.app.data.AlertTrigger
import io.esphome.app.data.Commands
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.PendingCommand
import io.esphome.app.data.Repository
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import io.esphome.app.esphome.Rgb

/** Tapping an entity row: its full controls plus "Alert when state changes", like Home Assistant's more-info dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntitySheet(device: KnownDevice, e: EntityInfo, online: Boolean, pending: List<PendingCommand>, onDismiss: () -> Unit) {
    val state = device.states[e.key]
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(e.name, style = MaterialTheme.typography.headlineSmall)
            val text = fullText(e, state)
            if (text != null && (text.contains('\n') || text.length > LONG_TEXT)) {
                // Multi-line or long values (device info, version strings): all of it, selectable for copying.
                SelectionContainer { Text(text, style = MaterialTheme.typography.bodyLarge) }
            } else {
                Text(if (state is EntityState.Sensor && isUptime(e)) liveUptime(device.name, e.key, state) else formatState(e, state), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Light)
            }
            if (pending.any { it.objectId == e.objectId }) {
                Text("A change is queued for when the device is back.", color = MaterialTheme.colorScheme.tertiary)
            }
            when (e.kind) {
                EntityKind.SWITCH -> LabeledSwitch("On", (state as? EntityState.Switch)?.on == true) {
                    Commands.setSwitch(device.name, e.objectId, it)
                }
                EntityKind.LIGHT -> LightPanel(device.name, e, state as? EntityState.Light)
                EntityKind.BUTTON -> PressPanel(device, e, online)
                EntityKind.SENSOR, EntityKind.BINARY_SENSOR, EntityKind.TEXT_SENSOR -> Unit
                else -> GenericPanel(device.name, e, state as? EntityState.Generic)
            }
            HorizontalDivider()
            if (AlertTrigger.forKind(e.kind).isNotEmpty()) {
                AlertEditor(device, e)
                HorizontalDivider()
            }
            InfoRow("Entity ID", e.objectId)
            InfoRow("Type", e.kind.name.lowercase().replace('_', ' '))
            if (e.unit.isNotBlank()) InfoRow("Unit", e.unit)
            if (e.diagnostic) InfoRow("Category", "diagnostic")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LightPanel(device: String, e: EntityInfo, state: EntityState.Light?) {
    LabeledSwitch("On", state?.on == true) { Commands.setLight(device, e.objectId, on = it) }
    if (e.effects.isEmpty() && e.objectId.contains("status")) return
    Text("Brightness", style = MaterialTheme.typography.labelLarge)
    val slider = remember(state?.brightness) {
        SliderState(state?.brightness?.takeIf { !it.isNaN() } ?: 1f, 0, MIN_BRIGHTNESS..1f)
    }
    Slider(
        state = slider,
        onValueChange = { slider.value = it },
        onValueChangeFinished = { Commands.setLight(device, e.objectId, on = true, brightness = slider.value) },
    )
    Text("Colour", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PRESETS.forEach { (rgb, color) ->
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(color)
                    .clickable { Commands.setLight(device, e.objectId, on = true, rgb = rgb, effect = NO_EFFECT) },
            )
        }
    }
    if (e.effects.isNotEmpty()) {
        Text("Effect", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf(NO_EFFECT) + e.effects).distinct().forEach { fx ->
                FilterChip(
                    selected = (state?.effect ?: "").ifBlank { NO_EFFECT } == fx,
                    onClick = { Commands.setLight(device, e.objectId, on = true, effect = fx) },
                    label = { Text(fx) },
                )
            }
        }
    }
}

/** Restart/shutdown/factory reset are confirmed and only sent live; other buttons press (or queue) directly. */
@Composable
private fun PressPanel(device: KnownDevice, e: EntityInfo, online: Boolean) {
    var confirm by remember { mutableStateOf(false) }
    Button(onClick = { if (isDangerous(e)) confirm = true else Commands.press(device.name, e.objectId) }) { Text("Press") }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("${e.name}?") },
            text = {
                Text(if (online) "This is sent to ${device.title} right away." else "${device.title} is offline; this is never queued.")
            },
            confirmButton = {
                if (online) {
                    TextButton(onClick = {
                        Commands.pressNow(device.name, e.objectId)
                        confirm = false
                    }) { Text(e.name) }
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AlertEditor(device: KnownDevice, e: EntityInfo) {
    // Collected, not read once: the Remove button and the saved values must follow the stored rule.
    val rules by Repository.alerts.collectAsState()
    val existing = rules.firstOrNull { it.device == device.name && it.objectId == e.objectId }
    val triggers = AlertTrigger.forKind(e.kind)
    var enabled by remember(existing) { mutableStateOf(existing != null) }
    var trigger by remember(existing) { mutableStateOf(existing?.trigger?.takeIf { it in triggers } ?: triggers.first()) }
    var threshold by remember(existing) { mutableStateOf(existing?.threshold?.toString() ?: "0") }
    var onlyWhile by remember(existing) { mutableStateOf(existing?.onlyWhile) }
    var alarm by remember(existing) { mutableStateOf(existing?.alarm ?: false) }
    LabeledSwitch("Alert when state changes", enabled) { on ->
        enabled = on
        if (!on) Repository.setAlert(device.name, e.objectId, null)
    }
    if (!enabled) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        triggers.forEach { t -> FilterChip(selected = trigger == t, onClick = { trigger = t }, label = { Text(t.label) }) }
    }
    if (trigger == AlertTrigger.ABOVE || trigger == AlertTrigger.BELOW) {
        OutlinedTextField(threshold, { threshold = it }, label = { Text("Threshold ${e.unit}".trim()) }, singleLine = true)
    }
    val switches = device.entities.values.filter { it.kind == EntityKind.SWITCH && it.objectId != e.objectId }
    if (switches.isNotEmpty()) {
        Text("Only while this switch is on", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = onlyWhile == null, onClick = { onlyWhile = null }, label = { Text("Always") })
            switches.forEach { s -> FilterChip(selected = onlyWhile == s.objectId, onClick = { onlyWhile = s.objectId }, label = { Text(s.name) }) }
        }
    }
    LabeledSwitch("Ring as an alarm (insistent)", alarm) { alarm = it }
    if (alarm) {
        val context = androidx.compose.ui.platform.LocalContext.current
        Text(
            "Do Not Disturb lets alarms through only if it allows alarms. To ring in any mode, allow this app's " +
                "Alarms to override Do Not Disturb.",
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = { context.startActivity(io.esphome.app.service.Notifier.alarmSettings(context)) }) {
            Text("Alarm notification settings")
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            Repository.setAlert(
                device.name,
                e.objectId,
                // "NaN" and "1e40" parse too, but a threshold that is not a number can never be crossed.
                AlertRule(device.name, e.objectId, trigger, threshold.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f, onlyWhile, alarm),
            )
        }) { Text("Save alert") }
        if (existing != null) {
            OutlinedButton(onClick = {
                Repository.setAlert(device.name, e.objectId, null)
                enabled = false
            }) { Text("Remove") }
        }
    }
}

private const val NO_EFFECT = "None"
private const val MIN_BRIGHTNESS = 0.01f
private val PRESETS = listOf(
    Rgb(1f, 0f, 0f) to Color.Red,
    Rgb(1f, 0.6f, 0f) to Color(0xFFFF9900),
    Rgb(1f, 1f, 0f) to Color.Yellow,
    Rgb(0f, 1f, 0f) to Color.Green,
    Rgb(0f, 1f, 1f) to Color.Cyan,
    Rgb(0f, 0f, 1f) to Color.Blue,
    Rgb(1f, 0f, 1f) to Color.Magenta,
    Rgb(1f, 1f, 1f) to Color.White,
)

/** Longer than this a text value is shown in body size instead of the large headline. */
private const val LONG_TEXT = 24
