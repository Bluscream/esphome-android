package dev.bluscream.suitcase.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.ui.unit.dp
import dev.bluscream.suitcase.esphome.EntityKind
import dev.bluscream.suitcase.esphome.EntityState
import dev.bluscream.suitcase.service.Status
import dev.bluscream.suitcase.settings.Config
import java.util.Locale

@Composable
fun SensorsCard(status: Status) {
    val readable = status.entities.values
        .filter { it.kind == EntityKind.SENSOR || it.kind == EntityKind.TEXT_SENSOR || it.kind == EntityKind.BINARY_SENSOR }
        .sortedWith(compareBy({ it.diagnostic }, { it.name }))
    Section("Readings") {
        readable.forEach { e ->
            val value = when (val st = status.states[e.key]) {
                is EntityState.Sensor -> if (st.missing) "—" else String.format(Locale.ROOT, "%.${e.decimals}f %s", st.value, e.unit).trim()
                is EntityState.Text -> if (st.missing) "—" else st.value
                is EntityState.Binary -> if (st.missing) "—" else if (st.on) "on" else "off"
                else -> "—"
            }
            Row(Modifier.fillMaxWidth()) {
                Text(e.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text(value, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun SettingsDialog(initial: Config, onDismiss: () -> Unit, onSave: (Config) -> Unit) {
    var ssid by remember { mutableStateOf(initial.ssid) }
    val password = rememberTextFieldState(initial.password)
    var device by remember { mutableStateOf(initial.deviceName) }
    val key = rememberTextFieldState(initial.apiKey)
    var keep by remember { mutableStateOf(initial.keepHotspot) }
    var address by remember { mutableStateOf(initial.manualAddress) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(ssid, { ssid = it }, label = { Text("Hotspot SSID") }, singleLine = true)
                OutlinedSecureTextField(password, label = { Text("Hotspot password") })
                OutlinedTextField(device, { device = it }, label = { Text("ESPHome device name") }, singleLine = true)
                OutlinedSecureTextField(key, label = { Text("API encryption key (base64)") })
                OutlinedTextField(
                    address, { address = it }, label = { Text("Fixed address (optional, host[:port])") }, singleLine = true,
                )
                LabeledSwitch("Keep hotspot running (Shizuku)", keep) { keep = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    initial.copy(
                        ssid = ssid,
                        password = password.text.toString(),
                        deviceName = device,
                        apiKey = key.text.toString(),
                        keepHotspot = keep,
                        manualAddress = address,
                    ),
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
