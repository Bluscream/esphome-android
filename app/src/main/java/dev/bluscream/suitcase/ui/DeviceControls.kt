package dev.bluscream.suitcase.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.bluscream.suitcase.data.Commands
import dev.bluscream.suitcase.data.KnownDevice
import dev.bluscream.suitcase.data.PendingCommand
import dev.bluscream.suitcase.esphome.EntityInfo
import dev.bluscream.suitcase.esphome.EntityKind
import dev.bluscream.suitcase.esphome.EntityState
import dev.bluscream.suitcase.esphome.Rgb
import dev.bluscream.suitcase.service.SuitcaseEntities
import java.util.Locale

/** Suitcase quick controls (arm, shock, buzz) on top of [DeviceEntities]; works offline through the queue. */
@Composable
fun SuitcaseControls(device: KnownDevice, live: Boolean, pending: List<PendingCommand>) {
    val e = device.entities
    val s = device.states
    Section(device.title) {
        if (!live) OfflineNote(device, pending)
        SuitcaseEntities.armed(e)?.let { armed ->
            LabeledSwitch("Alarm armed" + queuedMark(pending, armed), (s[armed.key] as? EntityState.Switch)?.on == true) { on ->
                Commands.setSwitch(device.name, armed.objectId, on)
            }
        }
        SuitcaseEntities.shock(e)?.let { shock ->
            val on = (s[shock.key] as? EntityState.Binary)?.on == true
            Text(
                if (on) "Shock sensor: TRIGGERED" else "Shock sensor: calm",
                color = if (on) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SuitcaseEntities.buzzButton(e)?.let { b ->
                Button(onClick = { Commands.press(device.name, b.objectId) }) { Text("Buzz" + queuedMark(pending, b)) }
            }
            SuitcaseEntities.buzzer(e)?.let { b ->
                val on = (s[b.key] as? EntityState.Switch)?.on == true
                OutlinedButton(onClick = { Commands.setSwitch(device.name, b.objectId, !on) }) {
                    Text((if (on) "Silence buzzer" else "Buzzer on") + queuedMark(pending, b))
                }
            }
        }
        WebButton(device, live)
    }
}

/** Every entity of a device: switches, buttons, lights and readings. */
@Composable
fun DeviceEntities(device: KnownDevice, live: Boolean, pending: List<PendingCommand>) {
    val all = device.entities.values.sortedBy { it.name }
    val s = device.states
    val switches = all.filter { it.kind == EntityKind.SWITCH }
    val buttons = all.filter { it.kind == EntityKind.BUTTON }
    val lights = all.filter { it.kind == EntityKind.LIGHT }
    if (switches.isNotEmpty() || buttons.isNotEmpty()) {
        Section("Controls") {
            switches.forEach { sw ->
                LabeledSwitch(sw.name + queuedMark(pending, sw), (s[sw.key] as? EntityState.Switch)?.on == true) { on ->
                    Commands.setSwitch(device.name, sw.objectId, on)
                }
            }
            var confirm by remember { mutableStateOf<EntityInfo?>(null) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons.forEach { b ->
                    OutlinedButton(onClick = { if (isDangerous(b)) confirm = b else Commands.press(device.name, b.objectId) }) {
                        Text(b.name + queuedMark(pending, b))
                    }
                }
            }
            confirm?.let { b -> ConfirmPress(device, b, live) { confirm = null } }
        }
    }
    if (lights.isNotEmpty()) {
        Section("Lights") {
            lights.sortedBy { it.effects.isEmpty() }.forEach { light ->
                LightControls(device.name, light, s[light.key] as? EntityState.Light, pending)
            }
        }
    }
    Readings(device)
}

/** Restart/shutdown/factory reset: confirmed first and only sent live, never queued for later. */
@Composable
private fun ConfirmPress(device: KnownDevice, button: EntityInfo, live: Boolean, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("${button.name}?") },
        text = {
            Text(
                if (live) {
                    "This is sent to ${device.title} right away."
                } else {
                    "${device.title} is offline. This action is never queued; try again when it is online."
                },
            )
        },
        confirmButton = {
            if (live) {
                TextButton(onClick = {
                    Commands.pressNow(device.name, button.objectId)
                    onDone()
                }) { Text(button.name) }
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

private fun isDangerous(b: EntityInfo): Boolean = DANGEROUS.any { b.objectId.contains(it) }

private val DANGEROUS = listOf("restart", "shutdown", "factory_reset", "safe_mode")

@Composable
private fun OfflineNote(device: KnownDevice, pending: List<PendingCommand>) {
    val queued = pending.count { it.device == device.name }
    Text(
        "Offline (last seen ${ago(device.lastSeen)}). Changes are queued and applied when it is back" +
            if (queued > 0) " — $queued queued." else ".",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.tertiary,
    )
}

@Composable
private fun WebButton(device: KnownDevice, live: Boolean) {
    val context = LocalContext.current
    if (!live || device.webPort == 0 || device.lastIp.isBlank() || device.foundVia == "manual address") return
    val url = if (device.webPort == HTTP_PORT) "http://${device.lastIp}/" else "http://${device.lastIp}:${device.webPort}/"
    OutlinedButton(onClick = {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser is installed to open $url.", Toast.LENGTH_LONG).show()
        }
    }) { Text("Open web interface") }
}

@Composable
private fun LightControls(device: String, light: EntityInfo, state: EntityState.Light?, pending: List<PendingCommand>) {
    val id = light.objectId
    LabeledSwitch(light.name + queuedMark(pending, light), state?.on == true) { on -> Commands.setLight(device, id, on = on) }
    if (light.effects.isEmpty()) return
    if (state?.on == true) {
        Text(
            "Now: ${(state.brightness * PERCENT).toInt()}%" +
                (state.effect.takeIf { it.isNotBlank() && it != NO_EFFECT }?.let { ", effect $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BRIGHTNESS.forEach { level ->
            OutlinedButton(onClick = { Commands.setLight(device, id, on = true, brightness = level) }) {
                Text("${(level * PERCENT).toInt()}%")
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PRESETS.forEach { (rgb, color) ->
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(color)
                    .clickable { Commands.setLight(device, id, on = true, rgb = rgb, effect = NO_EFFECT) },
            )
        }
    }
    Text("Effects", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        (listOf(NO_EFFECT) + light.effects).distinct().forEach { fx ->
            FilterChip(
                selected = (state?.effect ?: "").ifBlank { NO_EFFECT } == fx,
                onClick = { Commands.setLight(device, id, on = true, effect = fx) },
                label = { Text(fx) },
            )
        }
    }
}

@Composable
private fun Readings(device: KnownDevice) {
    val readable = device.entities.values
        .filter { it.kind == EntityKind.SENSOR || it.kind == EntityKind.TEXT_SENSOR || it.kind == EntityKind.BINARY_SENSOR }
        .sortedWith(compareBy({ it.diagnostic }, { it.name }))
    if (readable.isEmpty()) return
    Section("Readings") {
        readable.forEach { e ->
            val value = when (val st = device.states[e.key]) {
                is EntityState.Sensor -> if (st.missing) "—" else String.format(Locale.ROOT, "%.${e.decimals}f %s", st.value, e.unit).trim()
                is EntityState.Text -> if (st.missing) "—" else st.value
                is EntityState.Binary -> if (st.missing) "—" else if (st.on) "on" else "off"
                else -> "—"
            }
            InfoRow(e.name, value)
        }
    }
}

/** " (queued)" when a change for this entity is waiting for the device. */
private fun queuedMark(pending: List<PendingCommand>, entity: EntityInfo): String =
    if (pending.any { it.objectId == entity.objectId }) " (queued)" else ""


private const val HTTP_PORT = 80
private const val PERCENT = 100
private const val NO_EFFECT = "None"
private val BRIGHTNESS = listOf(0.1f, 0.25f, 0.5f, 1f)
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
