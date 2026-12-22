package io.esphome.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.esphome.app.data.WifiChoice
import io.esphome.app.data.WifiChoices
import io.esphome.app.data.WifiMove
import kotlinx.coroutines.launch

/** Asks for the network to move [device] to and sends it (see [WifiMove]); shows the outcome in place. */
@Composable
fun WifiMoveDialog(device: String, route: WifiMove.Route, web: WebLogin, hotspot: Pair<String, String>?, dismiss: () -> Unit) {
    val context = LocalContext.current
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
                SsidField(ssid, { ssid = it }, hotspot) { choice ->
                    ssid = choice.ssid
                    choice.password?.let { password.setTextAndPlaceCursorAtEnd(it) }
                }
                PasswordField(password)
                result?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            if (result == null) {
                TextButton(enabled = !busy && ssid.isNotBlank(), onClick = {
                    busy = true
                    val name = ssid.trim()
                    val pw = password.text.toString()
                    scope.launch {
                        val outcome = WifiMove.move(device, name, pw, web.user to web.password)
                        if (outcome.sent) WifiChoices.remember(context, name, pw)
                        result = outcome.message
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

/**
 * The network name, typed or picked from the arrow's list: last entered, the hotspot from Settings, then nearby
 * networks (asks for the nearby-devices permission the first time the list is opened).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SsidField(value: String, onValue: (String) -> Unit, hotspot: Pair<String, String>?, pick: (WifiChoice) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf(emptyList<WifiChoice>()) }
    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
    fun load() {
        val saved = listOfNotNull(hotspot?.let { (s, p) -> WifiChoice(s, p, "settings") })
        choices = WifiChoices.merge(WifiChoices.recent(context), saved, WifiChoices.nearby(context))
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { load() }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { want ->
        open = want
        if (want) {
            load()
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) ask.launch(permission)
        }
    }) {
        OutlinedTextField(
            value,
            onValue,
            Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            label = { Text("Network name (SSID)") },
            singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (choices.isEmpty()) {
                DropdownMenuItem(text = { Text("No networks known or nearby") }, onClick = { open = false }, enabled = false)
            }
            choices.forEach { c ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(c.ssid)
                            Text(c.source, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    onClick = {
                        pick(c)
                        open = false
                    },
                )
            }
        }
    }
}

/** Password with an eye to show or hide it. */
@Composable
private fun PasswordField(state: TextFieldState) {
    var show by remember { mutableStateOf(false) }
    OutlinedSecureTextField(
        state,
        Modifier.fillMaxWidth(),
        label = { Text("Password") },
        textObfuscationMode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (show) "Hide password" else "Show password")
            }
        },
    )
}
