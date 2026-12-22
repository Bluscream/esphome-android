package io.esphome.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.esphome.app.data.WifiMove
import kotlinx.coroutines.launch

/** Asks for the network to move [device] to and sends it (see [WifiMove]); shows the outcome in place. */
@Composable
fun WifiMoveDialog(device: String, route: WifiMove.Route, web: WebLogin, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var ssid by remember { mutableStateOf("") }
    val password = rememberTextFieldState()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Move Wi-Fi") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when (route) {
                        WifiMove.Route.Action -> "Sent over the connection through the device's set_wifi action."
                        is WifiMove.Route.Portal -> "Sent through the device's own access point (${route.host})."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(ssid, { ssid = it }, Modifier.fillMaxWidth(), label = { Text("Network name (SSID)") }, singleLine = true)
                OutlinedSecureTextField(password, Modifier.fillMaxWidth(), label = { Text("Password") })
                result?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            if (result == null) {
                TextButton(enabled = !busy && ssid.isNotBlank(), onClick = {
                    busy = true
                    scope.launch {
                        result = WifiMove.move(device, ssid.trim(), password.text.toString(), web.user to web.password)
                        busy = false
                    }
                }) { Text(if (busy) "Sending…" else "Move") }
            } else {
                TextButton(onClick = dismiss) { Text("Close") }
            }
        },
        dismissButton = { if (result == null) TextButton(enabled = !busy, onClick = dismiss) { Text("Cancel") } },
    )
}
