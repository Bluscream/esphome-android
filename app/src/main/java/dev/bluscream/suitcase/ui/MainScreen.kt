package dev.bluscream.suitcase.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.bluscream.suitcase.hotspot.Hotspot
import dev.bluscream.suitcase.hotspot.ShizukuShell
import dev.bluscream.suitcase.hotspot.ShizukuStatus
import dev.bluscream.suitcase.service.GuardState
import dev.bluscream.suitcase.service.Link
import dev.bluscream.suitcase.service.Status
import dev.bluscream.suitcase.settings.AppSettings
import dev.bluscream.suitcase.settings.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MainScreen(settings: AppSettings, onGuardChange: (Boolean) -> Unit) {
    val status by GuardState.status.collectAsState()
    val config by settings.config.collectAsState(initial = null)
    var editing by remember { mutableStateOf(false) }
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Suitcase Guard", style = MaterialTheme.typography.headlineMedium)
            val c = config ?: return@Column
            GuardCard(status, c, onGuardChange, onEdit = { editing = true })
            HotspotCard(status, c)
            if (status.hotspot != null) ClientsCard(status, c)
            if (status.link == Link.CONNECTED) ControlsCard(status) else DeviceHint(status)
            if (status.entities.isNotEmpty()) SensorsCard(status)
        }
    }
    val c = config
    if (editing && c != null) {
        val scope = rememberCoroutineScope()
        SettingsDialog(c, onDismiss = { editing = false }) { updated ->
            scope.launch { settings.save(updated) }
            editing = false
        }
    }
}

@Composable
private fun GuardCard(status: Status, config: Config, onGuardChange: (Boolean) -> Unit, onEdit: () -> Unit) {
    Section("Guard") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(linkLabel(status.link), fontWeight = FontWeight.Bold, color = linkColor(status.link))
                if (status.message.isNotBlank()) Text(status.message, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = config.serviceEnabled, onCheckedChange = onGuardChange)
        }
        val device = status.device
        if (device != null) Text("${device.friendlyName.ifBlank { device.name }} · ${device.model} · ${device.version}")
        status.host?.let { Text("IP $it${status.foundVia?.let { v -> " (via $v)" } ?: ""}") }
        Text("Device: ${config.deviceName}  ·  key ${if (config.apiKey.isBlank()) "missing" else "set"}")
        TextButton(onClick = onEdit) { Text("Settings") }
    }
}

@Composable
private fun HotspotCard(status: Status, config: Config) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    // Polled here too: the service only refreshes it while the guard runs.
    val shizuku by produceState(status.shizuku) {
        while (true) {
            value = ShizukuShell.status()
            delay(SHIZUKU_POLL_MS)
        }
    }
    Section("Hotspot") {
        val hs = status.hotspot
        Text(if (hs != null) "On (${hs.iface}, ${hs.address.hostAddress})" else "Off", fontWeight = FontWeight.Bold)
        Text("SSID ${config.ssid} · keep alive ${if (config.keepHotspot) "on" else "off"}")
        status.station?.let { Text("Wi-Fi client: ${it.iface} ${it.address.hostAddress}") }
        when (shizuku) {
            ShizukuStatus.NOT_RUNNING -> Text("Shizuku is not running: the hotspot can only be watched, not started.")
            ShizukuStatus.NO_PERMISSION -> Button(onClick = { ShizukuShell.requestPermission() }) { Text("Grant Shizuku access") }
            ShizukuStatus.READY -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch {
                        result = withContext(Dispatchers.IO) {
                            Hotspot(context).start(config.ssid, config.password).message
                        }
                    }
                }) { Text("Start") }
                OutlinedButton(onClick = {
                    scope.launch {
                        result = withContext(Dispatchers.IO) {
                            Hotspot(context).stop().message
                        }
                    }
                }) { Text("Stop") }
            }
        }
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun DeviceHint(status: Status) {
    Section("Suitcase") {
        Text(
            when (status.link) {
                Link.STOPPED -> "Turn the guard on to connect."
                Link.NEEDS_SETUP -> "Open Settings and enter the API key."
                else -> "Waiting for the suitcase to join ${status.hotspot?.iface ?: "a network"}…"
            },
        )
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun LabeledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private const val SHIZUKU_POLL_MS = 2_000L

private fun linkLabel(link: Link) = when (link) {
    Link.STOPPED -> "Stopped"
    Link.NEEDS_SETUP -> "Needs setup"
    Link.SEARCHING -> "Searching"
    Link.CONNECTING -> "Connecting"
    Link.CONNECTED -> "Connected"
    Link.RETRYING -> "Reconnecting"
}

@Composable
private fun linkColor(link: Link) = when (link) {
    Link.CONNECTED -> MaterialTheme.colorScheme.primary
    Link.NEEDS_SETUP, Link.RETRYING -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurface
}
