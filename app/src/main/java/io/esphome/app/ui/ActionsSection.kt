package io.esphome.app.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.esphome.app.data.AppLog
import io.esphome.app.data.WifiMove
import io.esphome.app.esphome.EspHomeClient
import io.esphome.app.esphome.Messages
import io.esphome.app.esphome.ServiceInfo
import io.esphome.app.service.GuardState
import io.esphome.app.service.Status
import java.io.IOException
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The device's own actions (`api: actions:` in its YAML), runnable with their arguments. Scripts and automations
 * are not visible over the API unless the YAML exposes them as an action, button or switch.
 */
@Composable
fun ActionsSection(status: Status, device: String) {
    val client = GuardState.clients[device]?.takeIf { status.online(device) } ?: return
    val services by client.services.collectAsState()
    // set_wifi has its own button with a password field ("Move Wi-Fi…").
    val shown = services.values.filter { it.name != WifiMove.ACTION }.sortedBy { it.name }
    if (shown.isEmpty()) return
    var running by remember { mutableStateOf<ServiceInfo?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Text("Actions", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Card(Modifier.fillMaxWidth()) {
        shown.forEachIndexed { i, s ->
            if (i > 0) HorizontalDivider()
            Column(Modifier.fillMaxWidth().clickable { if (s.args.isEmpty()) scope.launch { run(context, client, device, s, emptyMap()) } else running = s }.padding(16.dp)) {
                Text(s.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (s.args.isEmpty()) "Tap to run" else s.args.joinToString { "${it.name}: ${typeName(it.type)}" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    running?.let { s -> ArgsDialog(s, { running = null }) { values -> scope.launch { if (run(context, client, device, s, values)) running = null } } }
}

@Composable
private fun ArgsDialog(s: ServiceInfo, dismiss: () -> Unit, submit: (Map<String, String>) -> Unit) {
    val values = remember(s) { mutableStateMapOf<String, String>() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(s.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.args.forEach { a ->
                    OutlinedTextField(
                        values[a.name].orEmpty(),
                        { values[a.name] = it },
                        Modifier.fillMaxWidth(),
                        label = { Text("${a.name} (${typeName(a.type)})") },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { submit(s.args.associate { it.name to values[it.name].orEmpty() }) }) { Text("Run") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

/** Runs it and says so; false (dialog stays open) when an argument does not fit its type or sending failed. */
private suspend fun run(context: android.content.Context, client: EspHomeClient, device: String, s: ServiceInfo, values: Map<String, String>): Boolean {
    val problem = try {
        // Off the main thread: sending is a blocking socket write (NetworkOnMainThreadException otherwise).
        withContext(Dispatchers.IO) { client.execute(s.name, values) }
        null
    } catch (e: IllegalArgumentException) {
        e.message
    } catch (e: IllegalStateException) {
        e.message
    } catch (e: IOException) {
        e.message
    }
    AppLog.i("ESPHomeAction", "run ${s.name}: ${problem ?: "sent"}", device = device)
    Toast.makeText(context, problem?.let { "Not run: $it" } ?: "${s.name} sent", Toast.LENGTH_SHORT).show()
    return problem == null
}

private fun typeName(type: Int): String = when (type) {
    Messages.SERVICE_ARG_BOOL -> "true/false"
    Messages.SERVICE_ARG_INT -> "whole number"
    Messages.SERVICE_ARG_FLOAT -> "number"
    Messages.SERVICE_ARG_STRING -> "text"
    else -> "list (not supported)"
}
