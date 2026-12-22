package io.esphome.app.ui

import androidx.compose.ui.draw.scale
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Language
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Blinds
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SmartButton
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.esphome.app.data.Commands
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.PendingCommand
import io.esphome.app.data.Repository
import io.esphome.app.data.WifiMove
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.esphome.EntityKind
import io.esphome.app.esphome.EntityState
import io.esphome.app.service.GuardState
import io.esphome.app.service.Link
import io.esphome.app.service.Status
import java.util.Locale

/** One device: a compact info header, then its entities as Home-Assistant-style rows with quick actions. */
@Composable
fun DeviceScreen(
    status: Status,
    device: KnownDevice,
    queue: List<PendingCommand>,
    otaPassword: String = "",
    web: WebLogin = WebLogin(),
    hotspot: Pair<String, String>? = null,
    apPasswordSet: Boolean = false,
) {
    val online = isOnline(status, device)
    val pending = queue.filter { it.device == device.name }
    val alerts by Repository.alerts.collectAsState()
    var open by remember { mutableStateOf<Int?>(null) }
    var changingKey by remember(device.name) { mutableStateOf(false) }
    DeviceHeader(device, online, pending.size, web, hotspot, apPasswordSet) { changingKey = true }
    val needsKey by Repository.needsKey.collectAsState()
    if (device.name in needsKey || changingKey) KeyPrompt(device, changing = device.name !in needsKey) { changingKey = false }
    if (device.entities.isEmpty()) {
        Section("Entities") {
            Text("Not known yet: entities are read when the app connects to this device (set it as the device in Settings).")
        }
        return
    }
    // Restart, safe mode, shutdown, factory reset live in the header's menu (with a confirmation), not in the list.
    val all = device.entities.values.filterNot { isDangerous(it) }.sortedBy { it.name.lowercase() }
    val (diagnostic, normal) = all.partition { it.diagnostic }
    val (controls, readings) = normal.partition { it.kind in CONTROL_KINDS }
    val hasAlert = { e: EntityInfo -> alerts.any { it.device == device.name && it.objectId == e.objectId } }
    val group = @Composable { title: String, list: List<EntityInfo> ->
        EntityGroup(title, list, device, pending, hasAlert) { open = it.key }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= TWO_COLUMNS_DP.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    group("Controls", controls)
                    group("Diagnostic", diagnostic)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { group("Sensors", readings) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                group("Controls", controls)
                group("Sensors", readings)
                group("Diagnostic", diagnostic)
            }
        }
    }
    ActionsSection(status, device.name)
    FirmwareUpdate(device, status.sessionHost(device.name), otaPassword)
    DeviceLog(device.name)
    open?.let { key ->
        device.entities[key]?.let { e -> EntitySheet(device, e, online, pending) { open = null } }
    }
}

/** Shown when the device refused the default key: its own key, stored and used from now on. */
@Composable
private fun KeyPrompt(device: KnownDevice, changing: Boolean, done: () -> Unit) {
    val key = rememberTextFieldState()
    var problem by remember { mutableStateOf<String?>(null) }
    Section(if (changing) "Change this device's API key" else "This device needs its own API key") {
        val why = if (changing) "Enter the new" else "It refused the default key. Enter the"
        Text("$why `api: encryption: key:` from its YAML.", style = MaterialTheme.typography.bodySmall)
        SecretField(key, "API key (base64)", Modifier.fillMaxWidth())
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Button(onClick = {
            val entered = key.text.toString().trim()
            // SettingsCheck reads blank as "not set", which is fine for a setting but not for the key asked for here.
            problem = if (entered.isEmpty()) "Enter the key." else io.esphome.app.settings.SettingsCheck.problem(entered, "")
            if (problem == null) {
                Repository.setDeviceKey(device.name, entered)
                reconnect(device.name)
                done()
            }
        }) { Text("Save and connect") }
        if (changing) TextButton(onClick = done) { Text("Cancel") }
    }
}

/** Ends the live session so the next one uses the key just set (the service starts it again). */
private fun reconnect(device: String) {
    GuardState.endSession(device)
}

@Composable
private fun DeviceHeader(
    device: KnownDevice,
    online: Boolean,
    queued: Int,
    web: WebLogin,
    hotspot: Pair<String, String>?,
    apPasswordSet: Boolean,
    changeKey: () -> Unit,
) {
    val context = LocalContext.current
    var details by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<WifiMove.Route?>(null) }
    val status by GuardState.status.collectAsState()
    val joining by GuardState.joinAp.collectAsState()
    val route = remember(status, online) { WifiMove.route(device.name) }
    moving?.let { r -> WifiMoveDialog(device.name, r, web, hotspot) { moving = null } }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<EntityInfo?>(null) }
    val host = status.sessionHost(device.name)
    val system = device.entities.values.filter { isDangerous(it) }.sortedBy { it.name }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OnlineDot(online)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (online) "Online" else "Offline · ${ago(device.lastSeen)}", fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(
                        listOf(device.lastIp, device.model, device.version).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (host != null && device.webPort > 0 && device.foundVia != "manual address") {
                    IconButton(onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, web.url(host, device.webPort).toUri()))
                        } catch (_: android.content.ActivityNotFoundException) {
                            Toast.makeText(context, "No browser installed", Toast.LENGTH_SHORT).show()
                        }
                    }) { Icon(Icons.Filled.Language, "Web interface") }
                }
                if (route != null) IconButton(onClick = { moving = route }) { Icon(Icons.Filled.Wifi, "Move Wi-Fi") }
                IconButton(onClick = { GuardState.reconnects.trySend(device.name) }) { Icon(Icons.Filled.Refresh, "Reconnect") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(if (details) "Hide details" else "Details") }, onClick = {
                            details = !details
                            menu = false
                        })
                        system.forEach { b ->
                            DropdownMenuItem(enabled = online, text = { Text(b.name) }, onClick = {
                                confirm = b
                                menu = false
                            })
                        }
                    }
                }
            }
            if (!online) {
                Text(
                    "Last known state. Changes are queued for when it is back" + if (queued > 0) " ($queued queued)." else ".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            if (!online && route == null) JoinApButton(device.name, joining, apPasswordSet, status.link == Link.STOPPED)
            if (details) {
                InfoRow("ESPHome name", device.name)
                InfoRow("MAC", device.mac.ifBlank { "—" })
                InfoRow("Found via", device.foundVia.ifBlank { "—" })
                InfoRow("Last seen", if (device.lastSeen > 0) ago(device.lastSeen) else "never")
                InfoRow("Web server", if (device.webPort > 0) "port ${device.webPort}" else "—")
                InfoRow("Entities", device.entities.size.toString())
                val ownKey = Repository.keyFor(device.name) != null
                InfoRow("API key", if (ownKey) "its own" else "the default")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = changeKey) { Text(if (ownKey) "Change key" else "Set own key") }
                    if (ownKey) {
                        TextButton(onClick = {
                            Repository.clearDeviceKey(device.name)
                            reconnect(device.name)
                        }) { Text("Use default key") }
                    }
                }
                TextButton(onClick = {
                    // Marked forgotten first: the session ended next must not be restarted, and its last updates
                    // must not write the device back (Repository checks the mark).
                    Repository.forget(device.name)
                    GuardState.forget(device.name)
                }) { Text("Forget this device") }
            }
        }
    }
    confirm?.let { b ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("${b.name}?") },
            text = { Text("${device.title} will ${if ("factory_reset" in b.objectId) "erase its saved settings and restart" else "be unavailable for a moment"}.") },
            confirmButton = {
                TextButton(onClick = {
                    Commands.pressNow(device.name, b.objectId)
                    confirm = null
                }) { Text(b.name) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/**
 * Asks the service to join the device's fallback access point. Android asks once to allow it; after that the app
 * joins it by itself whenever the device is offline. The request is given up after [GuardState.JOIN_AP_MS] (the service
 * clears it sooner once joined or not found), so the button never stays disabled.
 */
@Composable
private fun JoinApButton(name: String, joining: String?, apPasswordSet: Boolean, stopped: Boolean) {
    val why = when {
        !apPasswordSet -> "To join its access point, set the devices' access point password in Settings."
        stopped -> "To join its access point, start the background service."
        else -> null
    }
    if (why != null) {
        Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    androidx.compose.runtime.LaunchedEffect(joining) {
        if (joining == name) {
            kotlinx.coroutines.delay(GuardState.JOIN_AP_MS)
            GuardState.joinAp.compareAndSet(name, null)
        }
    }
    TextButton(enabled = joining != name, onClick = { GuardState.joinAp.value = name }) {
        Text(if (joining == name) "Looking for its access point…" else "Join its access point")
    }
}

@Composable
private fun EntityGroup(
    title: String,
    entities: List<EntityInfo>,
    device: KnownDevice,
    pending: List<PendingCommand>,
    hasAlert: (EntityInfo) -> Boolean,
    onOpen: (EntityInfo) -> Unit,
) {
    if (entities.isEmpty()) return
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Card(Modifier.fillMaxWidth()) {
        entities.forEachIndexed { i, e ->
            if (i > 0) HorizontalDivider()
            EntityRow(device, e, device.states[e.key], pending.any { it.objectId == e.objectId }, hasAlert(e)) { onOpen(e) }
        }
    }
}

@Composable
private fun EntityRow(device: KnownDevice, e: EntityInfo, state: EntityState?, queued: Boolean, alert: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ROW_DP.dp).clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(iconFor(e), contentDescription = null, Modifier.size(ICON_DP.dp), tint = tintFor(state))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull("queued".takeIf { queued }, "alert".takeIf { alert }).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        }
        if (alert) Icon(Icons.Filled.NotificationsActive, contentDescription = "Has an alert", Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        QuickAction(device, e, state)
    }
}

/** The right-hand side of a row: a toggle for things that switch, a press for buttons, the value for readings. */
@Composable
private fun QuickAction(device: KnownDevice, e: EntityInfo, state: EntityState?) {
    when (e.kind) {
        EntityKind.SWITCH -> SmallSwitch(
            checked = (state as? EntityState.Switch)?.on == true,
            onCheckedChange = { Commands.setSwitch(device.name, e.objectId, it) },
        )
        EntityKind.LIGHT -> SmallSwitch(
            checked = (state as? EntityState.Light)?.on == true,
            onCheckedChange = { Commands.setLight(device.name, e.objectId, on = it) },
        )
        EntityKind.BUTTON -> if (!isDangerous(e)) {
            TextButton(onClick = { Commands.press(device.name, e.objectId) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Press") }
        }
        EntityKind.FAN, EntityKind.SIREN -> SmallSwitch(
            checked = (state as? EntityState.Generic)?.get("on") == "true",
            onCheckedChange = { Commands.action(device.name, e.objectId, if (it) "turn_on" else "turn_off") },
        )
        EntityKind.LOCK -> {
            val locked = (state as? EntityState.Generic)?.get("state") == "locked"
            TextButton(onClick = { Commands.action(device.name, e.objectId, if (locked) "unlock" else "lock") }) {
                Text(if (locked) "Unlock" else "Lock")
            }
        }
        else -> Text(
            if (state is EntityState.Sensor && isUptime(e)) liveUptime(device.name, e.key, state) else formatState(e, state),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** A switch at row height: the full-size one makes every row of the dense list twice as tall. */
@Composable
private fun SmallSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) =
    Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.scale(SWITCH_SCALE))

/** ESPHome's uptime sensor: seconds, reported only every update_interval (often an hour). */
internal fun isUptime(e: EntityInfo): Boolean =
    e.kind == EntityKind.SENSOR && e.unit == "s" && e.objectId.contains("uptime")

/**
 * The uptime counted on from when the last report arrived, ticking every second while shown: the device only
 * sends it every update_interval, which made it look frozen. Online or not is not checked: a device that went away
 * shows the last value counted on, which the header's "Offline" already qualifies. A value only read from storage
 * (not received in this process) has no arrival time and is shown as it is.
 */
@Composable
internal fun liveUptime(device: String, key: Int, state: EntityState.Sensor): String {
    if (state.missing || state.value.isNaN()) return "—"
    val received = Repository.receivedAt(device, key) ?: return formatDuration(state.value.toLong())
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(TICK_MS)
        }
    }
    return formatDuration(uptimeAt(state.value, received, now))
}

/** Uptime seconds now, from a reported [value] that arrived at [receivedAt] (both clocks in millis). */
internal fun uptimeAt(value: Float, receivedAt: Long, now: Long): Long = value.toLong() + (now - receivedAt).coerceAtLeast(0) / MS

/** "3d 4h 05m", "4h 05m 09s", "5m 09s". */
internal fun formatDuration(seconds: Long): String {
    val d = seconds / DAY
    val h = seconds % DAY / HOUR
    val m = seconds % HOUR / MINUTE
    val sec = seconds % MINUTE
    return when {
        d > 0 -> String.format(Locale.ROOT, "%dd %dh %02dm", d, h, m)
        h > 0 -> String.format(Locale.ROOT, "%dh %02dm %02ds", h, m, sec)
        else -> String.format(Locale.ROOT, "%dm %02ds", m, sec)
    }
}

private const val TICK_MS = 1000L
private const val MS = 1000L
private const val MINUTE = 60L
private const val HOUR = 3600L
private const val DAY = 86_400L

internal fun formatState(e: EntityInfo, state: EntityState?): String = when (state) {
    is EntityState.Sensor -> if (state.missing || state.value.isNaN()) "—" else
        String.format(Locale.ROOT, "%.${e.decimals}f %s", state.value, e.unit).trim()
    is EntityState.Text -> if (state.missing) "—" else shortLabel(state.value)
    is EntityState.Binary -> if (state.missing) "—" else if (state.on) "On" else "Off"
    is EntityState.Switch -> if (state.on) "On" else "Off"
    is EntityState.Light -> if (state.on) "On · ${(state.brightness * PERCENT).toInt()}%" else "Off"
    is EntityState.Generic -> formatGeneric(e, state)
    null -> "—"
}

internal fun isDangerous(b: EntityInfo): Boolean = b.kind == EntityKind.BUTTON && DANGEROUS.any { b.objectId.contains(it) }

private fun iconFor(e: EntityInfo): ImageVector = when (e.kind) {
    EntityKind.LIGHT -> Icons.Filled.Lightbulb
    EntityKind.SWITCH -> Icons.Filled.ToggleOn
    EntityKind.BUTTON -> Icons.Filled.SmartButton
    EntityKind.BINARY_SENSOR -> Icons.Filled.RadioButtonChecked
    EntityKind.SENSOR -> Icons.Filled.Sensors
    EntityKind.TEXT_SENSOR, EntityKind.TEXT -> Icons.Filled.TextFields
    EntityKind.NUMBER -> Icons.Filled.Tune
    EntityKind.SELECT -> Icons.AutoMirrored.Filled.List
    EntityKind.FAN -> Icons.Filled.Air
    EntityKind.COVER -> Icons.Filled.Blinds
    EntityKind.VALVE -> Icons.Filled.WaterDrop
    EntityKind.CLIMATE -> Icons.Filled.Thermostat
    EntityKind.LOCK -> Icons.Filled.Lock
    EntityKind.SIREN -> Icons.Filled.Campaign
    EntityKind.DATE -> Icons.Filled.CalendarToday
    EntityKind.TIME -> Icons.Filled.Schedule
    EntityKind.DATETIME -> Icons.Filled.Event
    EntityKind.EVENT -> Icons.Filled.Bolt
    EntityKind.UPDATE -> Icons.Filled.SystemUpdate
}

@Composable
private fun tintFor(state: EntityState?) = when {
    state is EntityState.Light && state.on -> MaterialTheme.colorScheme.primary
    state is EntityState.Switch && state.on -> MaterialTheme.colorScheme.primary
    state is EntityState.Binary && state.on -> MaterialTheme.colorScheme.primary
    state is EntityState.Generic && (state["on"] == "true" || state["state"] == "locked") -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private const val TWO_COLUMNS_DP = 600
private const val ROW_DP = 40
private const val ICON_DP = 20
private const val SWITCH_SCALE = 0.75f
private val CONTROL_KINDS = EntityKind.entries.toSet() - setOf(EntityKind.SENSOR, EntityKind.BINARY_SENSOR, EntityKind.TEXT_SENSOR, EntityKind.EVENT)
private val DANGEROUS = listOf("restart", "shutdown", "factory_reset", "safe_mode")
private const val PERCENT = 100
private const val MAX_LABEL = 24

/** A row label for a text value: its first line, cut with an ellipsis; the sheet shows all of it. */
internal fun shortLabel(text: String): String {
    val first = text.lineSequence().firstOrNull().orEmpty()
    val cut = first.length > MAX_LABEL || first.length < text.trimEnd().length
    return if (cut) first.take(MAX_LABEL).trimEnd() + "…" else first
}

/** The whole text of a text entity (text sensor, or a text that is not password-mode); null for other kinds. */
internal fun fullText(e: EntityInfo, state: EntityState?): String? = when {
    state is EntityState.Text -> if (state.missing) null else state.value
    state is EntityState.Generic && e.kind == EntityKind.TEXT && "password" !in e.features -> state["value"]
    else -> null
}
