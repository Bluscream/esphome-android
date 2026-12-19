package io.esphome.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.PendingCommand
import io.esphome.app.data.Repository
import io.esphome.app.esphome.EntityInfo
import io.esphome.app.hotspot.BatteryExemptions
import io.esphome.app.settings.AppSettings
import io.esphome.app.settings.Config
import io.esphome.app.settings.SettingsCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsTab(config: Config, settings: AppSettings, queue: List<PendingCommand>, devices: Map<String, KnownDevice>) {
    val scope = rememberCoroutineScope()
    ConnectionSettings(config) { updated -> scope.launch { settings.save(updated) } }
    QueueSection(queue, devices)
    ForgottenSection()
    Section("App") {
        LabeledSwitch("Show Logs tab", config.logsTab) { on -> scope.launch { settings.save(config.copy(logsTab = on)) } }
        BatteryButton()
    }
}

@Composable
private fun ConnectionSettings(initial: Config, onSave: (Config) -> Unit) {
    // Keyed on the stored values so an ADB provisioning push refreshes the form.
    var ssid by remember(initial.ssid) { mutableStateOf(initial.ssid) }
    val password = remember(initial.password) { TextFieldState(initial.password) }
    val key = remember(initial.apiKey) { TextFieldState(initial.apiKey) }
    val ota = remember(initial.otaPassword) { TextFieldState(initial.otaPassword) }
    val ap = remember(initial.apPassword) { TextFieldState(initial.apPassword) }
    var webUser by remember(initial.webUser) { mutableStateOf(initial.webUser) }
    val webPassword = remember(initial.webPassword) { TextFieldState(initial.webPassword) }
    var keep by remember(initial.keepHotspot) { mutableStateOf(initial.keepHotspot) }
    var address by remember(initial.manualAddress) { mutableStateOf(initial.manualAddress) }
    var saved by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    Section("Connection") {
        OutlinedTextField(ssid, { ssid = it; saved = false }, Modifier.fillMaxWidth(), label = { Text("Hotspot SSID") }, singleLine = true)
        OutlinedSecureTextField(password, Modifier.fillMaxWidth(), label = { Text("Hotspot password") })
        OutlinedSecureTextField(key, Modifier.fillMaxWidth(), label = { Text("Default API encryption key (base64)") })
        Text(
            "Tried on every device first; a device that refuses it asks for its own key on its page.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            address, { address = it; saved = false }, Modifier.fillMaxWidth(),
            label = { Text("Fixed address (optional, host[:port])") }, singleLine = true,
        )
        LabeledSwitch("Keep hotspot running (Shizuku)", keep) { keep = it; saved = false }
        OutlinedSecureTextField(ota, Modifier.fillMaxWidth(), label = { Text("Default OTA password") })
        OutlinedTextField(
            webUser, { webUser = it; saved = false }, Modifier.fillMaxWidth(),
            label = { Text("Web interface user (optional)") }, singleLine = true,
        )
        OutlinedSecureTextField(webPassword, Modifier.fillMaxWidth(), label = { Text("Web interface password") })
        Text(
            "Default `web_server: auth:` login. \"Web interface\" links then open as user:password@device, so the " +
                "browser logs in by itself. The browser may keep that address in its history.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedSecureTextField(ap, Modifier.fillMaxWidth(), label = { Text("Device access point password") })
        Text(
            "The `wifi: ap: password:` of your devices. When a device is offline and its own access point (named " +
                "like the device) is in range, the app joins it as a private network, without leaving your Wi-Fi.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                problem = SettingsCheck.problem(key.text.toString(), password.text.toString())
                saved = problem == null
                if (saved) {
                    onSave(
                        initial.copy(
                            ssid = ssid, password = password.text.toString(), otaPassword = ota.text.toString(), apPassword = ap.text.toString(),
                            webUser = webUser, webPassword = webPassword.text.toString(),
                            apiKey = key.text.toString(), keepHotspot = keep, manualAddress = address,
                        ),
                    )
                }
            }) { Text("Save") }
            if (saved) Text("Saved", style = MaterialTheme.typography.bodySmall)
        }
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

/** Devices the user forgot; discovery leaves them alone until they are allowed back here. */
@Composable
private fun ForgottenSection() {
    val forgotten by Repository.forgotten.collectAsState()
    if (forgotten.isEmpty()) return
    Section("Forgotten devices") {
        Text("Not searched for or connected to. Allow one back and it is found again on the next search.", style = MaterialTheme.typography.bodySmall)
        forgotten.sorted().forEach { name ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                OutlinedButton(onClick = { Repository.unforget(name) }) { Text("Allow again") }
            }
        }
    }
}

@Composable
private fun QueueSection(queue: List<PendingCommand>, devices: Map<String, KnownDevice>) {
    Section("Queued changes (${queue.size})") {
        if (queue.isEmpty()) {
            Text("Nothing queued. Changes made while a device is offline wait here until it is back.", style = MaterialTheme.typography.bodySmall)
            return@Section
        }
        queue.forEach { cmd -> InfoRow("${cmd.device} · ${cmd.objectId}", describe(cmd, devices[cmd.device]?.entity(cmd.objectId))) }
        OutlinedButton(onClick = { Repository.clearQueue() }) { Text("Clear queue") }
    }
}

@Composable
private fun BatteryButton() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    OutlinedButton(onClick = {
        scope.launch {
            val n = withContext(Dispatchers.IO) { BatteryExemptions.apply(context.packageName) }
            result = "$n/${BatteryExemptions.commands(context.packageName).size} battery exemptions applied (needs Shizuku)"
        }
    }) { Text("Re-apply battery exemptions") }
    result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

/**
 * One queued change in words. [entity] is its target when still known. A lock code and the new content of a
 * password-mode text entity were typed into masked fields; they are named here, never shown.
 */
internal fun describe(cmd: PendingCommand, entity: EntityInfo?): String = when (cmd) {
    is PendingCommand.SetSwitch -> if (cmd.on) "turn on" else "turn off"
    is PendingCommand.Press -> "press"
    is PendingCommand.Generic -> {
        val password = entity != null && "password" in entity.features
        (listOf(cmd.action.replace('_', ' ')) + cmd.args.map { (k, v) -> "$k ${if (k == "code" || password) HIDDEN else v}" }).joinToString(" ")
    }
    is PendingCommand.SetLight -> listOfNotNull(
        cmd.on?.let { if (it) "on" else "off" },
        cmd.brightness?.let { "${(it * PERCENT).toInt()}%" },
        cmd.rgb?.let { "colour" },
        cmd.effect?.let { "effect $it" },
    ).joinToString(", ")
}

private const val PERCENT = 100
private const val HIDDEN = "••••••"
