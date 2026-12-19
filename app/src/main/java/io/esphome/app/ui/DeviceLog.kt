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
import androidx.compose.material3.OutlinedButton
import io.esphome.app.logs.LogBook

/**
 * This device's log, newest first: what the app did with it plus what it logged over the API (`esp` lines, INFO and
 * up). Kept by the app (see [LogBook]), so it survives restarts and does not depend on logcat.
 */
@Composable
fun DeviceLog(name: String) {
    var open by remember { mutableStateOf(false) }
    Section("Device log") {
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show") }
        if (!open) return@Section
        val all by LogBook.lines.collectAsState()
        val lines = all[name].orEmpty()
        if (lines.isEmpty()) {
            Text("Nothing logged yet. Connection events and the device's own INFO lines appear here.", style = MaterialTheme.typography.bodySmall)
        } else {
            OutlinedButton(onClick = { LogBook.clear(name) }) { Text("Clear") }
        }
        lines.asReversed().forEach {
            Text(it, fontFamily = FontFamily.Monospace, fontSize = LOG_FONT.sp)
        }
    }
}

private const val LOG_FONT = 10
