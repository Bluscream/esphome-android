package io.esphome.app.data

import android.util.Log
import io.esphome.app.logs.LogBook

/**
 * The app's logging: logcat plus the app's own [LogBook] (INFO and up), in the channel of [device] when the line
 * is about one device, else the core channel. JVM unit tests swap [sink], because android.jar's `Log` only throws
 * there (`isReturnDefaultValues = false`).
 */
object AppLog {
    fun interface Sink {
        fun log(priority: Int, tag: String, message: String, error: Throwable?, device: String?)
    }

    @Volatile
    var sink: Sink = Sink { priority, tag, message, error, device ->
        Log.println(priority, tag, if (error == null) message else "$message\n${Log.getStackTraceString(error)}")
        if (priority >= Log.INFO) {
            val level = if (priority >= Log.WARN) "W" else "I"
            val detail = error?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()
            // A device's own log tells only the source apart (the app vs. lines the device sent, see
            // GuardService); the core log keeps level and tag, as every line there is the app's.
            if (device == null) {
                LogBook.add(LogBook.CORE, "$level $tag: $message$detail")
            } else {
                LogBook.add(device, "app${if (level == "W") " (warning)" else ""}: $message$detail")
            }
        }
    }

    fun d(tag: String, message: String, device: String? = null) = sink.log(Log.DEBUG, tag, message, null, device)

    fun i(tag: String, message: String, device: String? = null) = sink.log(Log.INFO, tag, message, null, device)

    fun w(tag: String, message: String, error: Throwable? = null, device: String? = null) = sink.log(Log.WARN, tag, message, error, device)
}
