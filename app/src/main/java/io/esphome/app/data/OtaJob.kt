package io.esphome.app.data

import android.content.Context
import io.esphome.app.esphome.EspOta
import io.esphome.app.service.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * The firmware upload, owned by the process instead of the screen: leaving the device page or the app does not
 * abort it, and [io.esphome.app.service.OtaService] keeps the process in the foreground meanwhile. Shows its
 * progress as a notification that stays until it ends. One upload at a time.
 */
object OtaJob {
    private const val TAG = "ESPHomeOta"
    private const val PERCENT = 100

    data class State(val device: String, val progress: Float = 0f, val result: String? = null) {
        val running: Boolean get() = result == null
    }

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var current: EspOta? = null

    /** Starts the upload unless one is running; [read] loads the firmware on the I/O thread. */
    @Synchronized
    fun start(context: Context, device: String, title: String, ota: EspOta, read: () -> ByteArray): Boolean {
        if (_state.value?.running == true) return false
        val notifier = Notifier(context.applicationContext)
        current = ota
        _state.value = State(device)
        notifier.ota(title, 0, "Starting…")
        // Foreground for the upload's length: the guard service may be off, and a cached process can be killed.
        io.esphome.app.service.OtaService.start(context.applicationContext, title)
        scope.launch {
            var shown = -1
            val result = try {
                val bytes = read()
                ota.upload(bytes) { p ->
                    _state.value = State(device, p)
                    val pct = (p * PERCENT).toInt()
                    if (pct != shown) {
                        shown = pct
                        notifier.ota(title, pct, "$pct %")
                    }
                }
                AppLog.i(TAG, "firmware upload done (${bytes.size} bytes)", device = device)
                "Uploaded. $title is restarting into the new firmware."
            } catch (e: IOException) {
                AppLog.w(TAG, "firmware upload failed", e, device = device)
                "Update failed: ${e.message}"
            } catch (e: SecurityException) {
                // The picker's read grant is gone (e.g. the app was restarted since the file was chosen).
                AppLog.w(TAG, "firmware file not readable", e, device = device)
                "Update failed: the file can no longer be read; choose it again."
            }
            current = null
            _state.value = State(device, result = result)
            notifier.ota(title, null, result)
        }
        return true
    }

    /** Aborts the running upload (the device keeps its old firmware unless the upload had almost finished). */
    fun cancel() {
        current?.cancel()
    }
}
