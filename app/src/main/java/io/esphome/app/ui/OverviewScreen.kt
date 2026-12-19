package io.esphome.app.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.PendingCommand
import io.esphome.app.hotspot.Hotspot
import io.esphome.app.hotspot.ShizukuShell
import io.esphome.app.hotspot.ShizukuStatus
import io.esphome.app.service.Link
import io.esphome.app.service.Notifier
import io.esphome.app.service.Status
import io.esphome.app.settings.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun OverviewScreen(
    status: Status,
    config: Config,
    devices: Map<String, KnownDevice>,
    queue: List<PendingCommand>,
    onGuardChange: (Boolean) -> Unit,
    onOpenDevice: (String) -> Unit,
) {
    GuardCard(status, config, onGuardChange)
    val vpnBlocks by io.esphome.app.esphome.SocketRouting.blockedByVpn.collectAsState()
    if (vpnBlocks) {
        Section("A VPN blocks this Wi-Fi") {
            Text(
                "This Wi-Fi has no internet, so Android sends traffic over mobile data, and your VPN (e.g. Tailscale) " +
                    "does not let the app use the Wi-Fi instead. Exclude ESPHome in the VPN app's split tunneling " +
                    "(\"Excluded apps\") or turn the VPN off while connected to a device's own access point.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    DevicesCard(status, devices, onOpenDevice)
    HotspotCard(status, config)
    if (status.hotspot != null) ClientsCard(status, config)
    OverviewCard(status, devices, queue)
}

@Composable
private fun DevicesCard(status: Status, devices: Map<String, KnownDevice>, onOpenDevice: (String) -> Unit) {
    if (devices.isEmpty()) return
    Section("Devices") {
        devices.values.sortedBy { it.title.lowercase() }.forEach { d ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpenDevice(d.name) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OnlineDot(isOnline(status, d))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.title, fontWeight = FontWeight.Medium)
                    Text(
                        listOf(d.lastIp, "seen ${ago(d.lastSeen)}").filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("${d.entities.size} entities", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun GuardCard(status: Status, config: Config, onGuardChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    // Re-checked whenever the status changes, so the warning clears soon after the permission is granted.
    val alarmsEnabled by produceState(true, status) { value = Notifier.alarmsEnabled(context) }
    Section("Background service") {
        if (!alarmsEnabled) {
            Text(
                "Notifications are off for this app or its alarm channel: an alarm would not reach you.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(linkLabel(status.link), fontWeight = FontWeight.Bold, color = linkColor(status.link))
                if (status.message.isNotBlank()) Text(status.message, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = config.serviceEnabled, onCheckedChange = onGuardChange)
        }

    }
}

@Composable
private fun HotspotCard(status: Status, config: Config) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    val shizuku by shizukuStatus(status.shizuku)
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
                    scope.launch { result = withContext(Dispatchers.IO) { Hotspot(context).start(config.ssid, config.password).message } }
                }) { Text("Start") }
                OutlinedButton(onClick = {
                    scope.launch { result = withContext(Dispatchers.IO) { Hotspot(context).stop().message } }
                }) { Text("Stop") }
            }
        }
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun OverviewCard(status: Status, devices: Map<String, KnownDevice>, queue: List<PendingCommand>) {
    val shizuku by shizukuStatus(status.shizuku)
    val shizukuInfo by produceState("…", shizuku) { value = withContext(Dispatchers.IO) { ShizukuShell.describe() } }
    Section("Overview") {
        InfoRow("Known devices", devices.size.toString())
        InfoRow("Online now", status.onlineCount.toString())
        InfoRow("On the hotspot", status.clients.size.toString())
        InfoRow("Queued changes", queue.size.toString())
        InfoRow("Shizuku", shizukuInfo)
        InfoRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
    }
}

/** Polled here too: the service only refreshes it while the guard runs. */
@Composable
private fun shizukuStatus(initial: ShizukuStatus) = produceState(initial) {
    while (true) {
        value = withContext(Dispatchers.IO) { ShizukuShell.status() }
        delay(SHIZUKU_POLL_MS)
    }
}

private const val SHIZUKU_POLL_MS = 2_000L

private fun linkLabel(link: Link) = when (link) {
    Link.STOPPED -> "Stopped"
    Link.NEEDS_SETUP -> "Needs setup"
    Link.SEARCHING -> "Running"
    Link.CONNECTING -> "Connecting"
    Link.CONNECTED -> "Connected"
    Link.RETRYING -> "Reconnecting"
    Link.NEEDS_KEY -> "Needs a key"
}

@Composable
private fun linkColor(link: Link) = when (link) {
    Link.CONNECTED -> MaterialTheme.colorScheme.primary
    Link.NEEDS_SETUP, Link.RETRYING, Link.NEEDS_KEY -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurface
}
