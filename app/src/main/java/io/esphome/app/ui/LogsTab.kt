package io.esphome.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import io.esphome.app.logs.LogBook
import io.esphome.app.logs.LogReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The app's own log (see [LogBook]; each device's log is on its page), then the live system log of the app, its
 * devices, Shizuku, tethering and Wi-Fi when Shizuku can read it.
 */
@Composable
fun LogsTab() {
    val book by LogBook.lines.collectAsState()
    val core = book[LogBook.CORE].orEmpty()
    Section("App log (${core.size})") {
        Text("Kept by the app across restarts: connections, discovery, hotspot, commands. Newest first.", style = MaterialTheme.typography.bodySmall)
        if (core.isNotEmpty()) OutlinedButton(onClick = { LogBook.clear(LogBook.CORE) }) { Text("Clear") }
        core.asReversed().forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = LOG_FONT.sp) }
    }
    SystemLog()
}

/** Live logcat through Shizuku. */
@Composable
private fun SystemLog() {
    var paused by remember { mutableStateOf(false) }
    var since by remember { mutableStateOf("") }
    val lines by produceState(emptyList<String>(), paused, since) {
        while (!paused) {
            value = withContext(Dispatchers.IO) { LogReader.read(since) }
            delay(REFRESH_MS)
        }
    }
    val access by produceState("…") { value = withContext(Dispatchers.IO) { LogReader.access() } }
    Section("System log") {
        Text(access, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { paused = !paused }) { Text(if (paused) "Resume" else "Pause") }
            OutlinedButton(onClick = { since = lines.lastOrNull()?.take(LogReader.TIMESTAMP_LEN) ?: "" }) { Text("Clear") }
        }
    }
    Section("System log, newest first (${lines.size})") {
        lines.asReversed().forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = LOG_FONT.sp) }
    }
}

private const val REFRESH_MS = 2_000L
private const val LOG_FONT = 10
