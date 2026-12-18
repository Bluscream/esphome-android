package io.esphome.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import io.esphome.app.logs.DeviceLogs

/** The device's own log (streamed over the API while connected), newest first; refreshed while open. */
@Composable
fun DeviceLog(name: String) {
    var open by remember { mutableStateOf(false) }
    Section("Device log") {
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show") }
        if (!open) return@Section
        val all by DeviceLogs.lines.collectAsState()
        val lines = all[name].orEmpty()
        if (lines.isEmpty()) {
            Text("Nothing logged since the app started. Lines appear as the connected device logs (INFO and up).", style = MaterialTheme.typography.bodySmall)
        }
        lines.asReversed().forEach {
            Text(it, fontFamily = FontFamily.Monospace, fontSize = LOG_FONT.sp)
        }
    }
}

private const val LOG_FONT = 10
