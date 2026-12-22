package io.esphome.app.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import io.esphome.app.logs.LogBook

/**
 * This device's log, newest first: what the app did with it (`app:` lines) plus what it logged over the API (`device:` lines, INFO and
 * up). Kept by the app (see [LogBook]), so it survives restarts and does not depend on logcat.
 */
@Composable
fun DeviceLog(name: String) {
    val all by LogBook.lines.collectAsState()
    val lines = all[name].orEmpty()
    Section("Device log") {
        if (lines.isEmpty()) {
            Text("Nothing logged yet. Connection events and the device's own INFO lines appear here.", style = MaterialTheme.typography.bodySmall)
        } else {
            OutlinedButton(onClick = { LogBook.clear(name) }) { Text("Clear") }
        }
        NewestFirst(lines) { LogLine(it) }
    }
}

/**
 * [lines] newest first, [PAGE] at a time behind a "Show more" button. The screens scroll as a whole (a Column with
 * verticalScroll, where a LazyColumn cannot be nested), so every line shown is composed; a full log would be
 * thousands of Text nodes.
 */
@Composable
internal fun NewestFirst(lines: List<String>, line: @Composable (String) -> Unit) {
    var shown by remember { mutableIntStateOf(PAGE) }
    lines.asReversed().take(shown).forEach { line(it) }
    if (lines.size > shown) {
        TextButton(onClick = { shown += PAGE }) { Text("Show more (${lines.size - shown} older)") }
    }
}

/** One log line with only its time shown; tapping the time shows the full date. */
@Composable
internal fun LogLine(line: String) {
    val context = LocalContext.current
    val (stamp, time, text) = splitLogLine(line)
    Row {
        if (time.isNotEmpty()) {
            Text(
                "$time ",
                Modifier.clickable { Toast.makeText(context, stamp, Toast.LENGTH_SHORT).show() },
                fontFamily = FontFamily.Monospace,
                fontSize = LOG_FONT.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(text, fontFamily = FontFamily.Monospace, fontSize = LOG_FONT.sp)
    }
}

/** (full timestamp, time of day, rest) of a [LogBook] line; lines from before the year was logged have no year. */
internal fun splitLogLine(line: String): Triple<String, String, String> {
    val m = STAMP.find(line) ?: return Triple("", "", line)
    return Triple(m.groupValues[1], m.groupValues[2], line.substring(m.range.last + 1))
}

private val STAMP = Regex("""^((?:\d{4}-)?\d{2}-\d{2} (\d{2}:\d{2}:\d{2})) """)
private const val LOG_FONT = 10
private const val PAGE = 200
