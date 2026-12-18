package dev.bluscream.suitcase.ui

import android.content.Intent
import android.util.Log
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.bluscream.suitcase.esphome.EntityKind
import dev.bluscream.suitcase.esphome.EntityState
import dev.bluscream.suitcase.esphome.Rgb
import dev.bluscream.suitcase.service.GuardState
import dev.bluscream.suitcase.service.Status
import dev.bluscream.suitcase.service.SuitcaseEntities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

/** Sends a command off the main thread; failures surface as the next state update (or a disconnect). */
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
private fun command(block: (dev.bluscream.suitcase.esphome.EspHomeClient) -> Unit) {
    val client = GuardState.client
    if (client == null) {
        Log.w(TAG, "command dropped: not connected")
        return
    }
    GlobalScope.launch(Dispatchers.IO) {
        try {
            block(client)
            Log.d(TAG, "command sent")
        } catch (e: java.io.IOException) {
            // The session's read loop sees the same broken socket and reports the disconnect.
            Log.w(TAG, "command failed", e)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "command failed: disconnected", e)
        }
    }
}

@Composable
fun ControlsCard(status: Status) {
    val e = status.entities
    val s = status.states
    val context = LocalContext.current
    Section("Suitcase") {
        SuitcaseEntities.armed(e)?.let { armed ->
            LabeledSwitch("Alarm armed", (s[armed.key] as? EntityState.Switch)?.on == true) { on ->
                command { it.setSwitch(armed.key, on) }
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
            SuitcaseEntities.buzzButton(e)?.let { b -> Button(onClick = { command { it.pressButton(b.key) } }) { Text("Buzz") } }
            SuitcaseEntities.buzzer(e)?.let { b ->
                val on = (s[b.key] as? EntityState.Switch)?.on == true
                OutlinedButton(onClick = { command { it.setSwitch(b.key, !on) } }) { Text(if (on) "Silence buzzer" else "Buzzer on") }
            }
        }
        val web = webUrl(status)
        if (web != null) {
            OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, web.toUri())) }) {
                Text("Open web interface")
            }
        }
        // Anything else the firmware exposes (extra switches) stays reachable without app changes.
        e.values.filter { it.kind == EntityKind.SWITCH && it != SuitcaseEntities.armed(e) && it != SuitcaseEntities.buzzer(e) && !it.diagnostic }
            .forEach { sw -> LabeledSwitch(sw.name, (s[sw.key] as? EntityState.Switch)?.on == true) { on -> command { it.setSwitch(sw.key, on) } } }
    }
    val lights = e.values.filter { it.kind == EntityKind.LIGHT && !it.diagnostic }.sortedBy { it != SuitcaseEntities.strip(e) }
    if (lights.isNotEmpty()) {
        Section("Lights") {
            lights.forEach { light ->
                val state = s[light.key] as? EntityState.Light
                if (light.effects.isEmpty() && light != SuitcaseEntities.strip(e)) {
                    LabeledSwitch(light.name, state?.on == true) { on -> command { it.setLight(light.key, on = on) } }
                } else {
                    LightControls(light.name, light.key, state, light.effects)
                }
            }
        }
    }
}

/** The device's own web UI; null without a web_server or when reached through a manual address (a relay). */
private fun webUrl(status: Status): String? {
    val port = status.device?.webPort ?: 0
    val host = status.host ?: return null
    if (port == 0 || status.foundVia == "manual address") return null
    return if (port == HTTP_PORT) "http://$host/" else "http://$host:$port/"
}

private const val TAG = "SuitcaseUi"
private const val HTTP_PORT = 80
private val BRIGHTNESS = listOf(0.1f, 0.25f, 0.5f, 1f)
private const val PERCENT = 100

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

@Composable
private fun LightControls(name: String, key: Int, state: EntityState.Light?, effects: List<String>) {
    LabeledSwitch(name, state?.on == true) { on -> command { it.setLight(key, on = on) } }
    if (state?.on == true) {
        val current = Color(state.red, state.green, state.blue)
        Text(
            "Now: ${(state.brightness * PERCENT).toInt()}%" + (state.effect.takeIf { it.isNotBlank() && it != NO_EFFECT }?.let { ", effect $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = if (current.luminance() > MIN_VISIBLE_LUMINANCE) current else Color.Unspecified,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BRIGHTNESS.forEach { level ->
            OutlinedButton(onClick = { command { it.setLight(key, on = true, brightness = level) } }) {
                Text("${(level * PERCENT).toInt()}%")
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PRESETS.forEach { (rgb, color) ->
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(color)
                    .clickable { command { it.setLight(key, on = true, rgb = rgb, effect = NO_EFFECT) } },
            )
        }
    }
    if (effects.isNotEmpty()) {
        Text("Effects", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            (listOf(NO_EFFECT) + effects).distinct().forEach { fx ->
                val active = (state?.effect ?: "").ifBlank { NO_EFFECT } == fx
                FilterChip(
                    selected = active,
                    onClick = { command { it.setLight(key, on = true, effect = fx) } },
                    label = { Text(fx) },
                )
            }
        }
    }
}

private const val NO_EFFECT = "None"
private const val MIN_VISIBLE_LUMINANCE = 0.15f
