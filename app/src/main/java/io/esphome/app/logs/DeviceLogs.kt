package io.esphome.app.logs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last lines each device logged over the API, kept in memory. logcat alone is no good for this: on a busy
 * phone its buffer rotates within minutes and a quiet device's lines are gone before anyone looks.
 */
object DeviceLogs {
    private const val MAX_LINES = 300
    private val _lines = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val lines: StateFlow<Map<String, List<String>>> = _lines.asStateFlow()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    fun add(device: String, text: String) {
        val line = "${synchronized(clock) { clock.format(Date()) }} $text"
        _lines.update { all -> all + (device to ((all[device] ?: emptyList()) + line).takeLast(MAX_LINES)) }
    }
}
