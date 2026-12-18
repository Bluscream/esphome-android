package dev.bluscream.suitcase.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.bluscream.suitcase.data.KnownDevice
import dev.bluscream.suitcase.data.PendingCommand
import dev.bluscream.suitcase.data.Repository
import dev.bluscream.suitcase.service.Link
import dev.bluscream.suitcase.service.Status
import java.text.DateFormat
import java.util.Date

@Composable
fun DevicesTab(
    status: Status,
    devices: Map<String, KnownDevice>,
    guardedName: String,
    onOpen: (String) -> Unit,
) {
    if (devices.isEmpty()) {
        Section("Devices") { Text("No devices seen yet. They appear once the guard connects or finds one on the hotspot.") }
        return
    }
    devices.values.sortedWith(compareBy({ it.name != guardedName }, { -it.lastSeen })).forEach { d ->
        val online = isOnline(status, d)
        Card(Modifier.fillMaxWidth().clickable { onOpen(d.name) }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d.title + if (d.name == guardedName) "  · guarded" else "", fontWeight = FontWeight.Bold)
                    Text(
                        listOf(d.model, d.version, d.lastIp).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("Last seen ${ago(d.lastSeen)}", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    if (online) "online" else "offline",
                    color = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

@Composable
fun DeviceDetail(status: Status, device: KnownDevice, queue: List<PendingCommand>, onBack: () -> Unit) {
    val online = isOnline(status, device)
    TextButton(onClick = onBack) { Text("‹ Devices") }
    Section(device.title) {
        InfoRow("Status", if (online) "online" else "offline")
        InfoRow("ESPHome name", device.name)
        InfoRow("Model", device.model.ifBlank { "—" })
        InfoRow("Firmware", device.version.ifBlank { "—" })
        InfoRow("MAC", device.mac.ifBlank { "—" })
        InfoRow("Last IP", device.lastIp.ifBlank { "—" })
        InfoRow("Found via", device.foundVia.ifBlank { "—" })
        InfoRow(
            "Last seen",
            if (device.lastSeen > 0) "${ago(device.lastSeen)} (${DateFormat.getDateTimeInstance().format(Date(device.lastSeen))})" else "never",
        )
        InfoRow("Web server", if (device.webPort > 0) "port ${device.webPort}" else "—")
        InfoRow("Entities", device.entities.size.toString())
        val pending = queue.filter { it.device == device.name }
        InfoRow("Queued changes", pending.size.toString())
        if (!online) {
            Text(
                "Showing the last known state. Changes are queued and applied when the device is back.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
    }
    if (device.entities.isEmpty()) {
        Section("Entities") {
            Text("Not known yet: entities are read when the guard connects to this device (set it as the device in Settings).")
        }
    } else {
        DeviceEntities(device, online, queue.filter { it.device == device.name })
    }
    OutlinedButton(onClick = {
        Repository.forget(device.name)
        onBack()
    }) { Text("Forget this device") }
}

private fun isOnline(status: Status, d: KnownDevice) = status.link == Link.CONNECTED && status.device?.name == d.name
