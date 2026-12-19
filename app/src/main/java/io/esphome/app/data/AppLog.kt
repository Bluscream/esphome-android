package io.esphome.app.data

import android.util.Log

/**
 * Logging for the data layer. Goes to logcat in the app; JVM unit tests swap [sink], because android.jar's
 * `Log` only throws there (`isReturnDefaultValues = false`), which kept `Commands` and `Repository` untested.
 */
object AppLog {
    fun interface Sink {
        fun log(priority: Int, tag: String, message: String, error: Throwable?)
    }

    @Volatile
    var sink: Sink = Sink { priority, tag, message, error ->
        Log.println(priority, tag, if (error == null) message else "$message\n${Log.getStackTraceString(error)}")
    }

    fun d(tag: String, message: String) = sink.log(Log.DEBUG, tag, message, null)

    fun i(tag: String, message: String) = sink.log(Log.INFO, tag, message, null)

    fun w(tag: String, message: String, error: Throwable? = null) = sink.log(Log.WARN, tag, message, error)
}
