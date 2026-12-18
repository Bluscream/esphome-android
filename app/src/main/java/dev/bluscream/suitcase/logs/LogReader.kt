package dev.bluscream.suitcase.logs

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import dev.bluscream.suitcase.hotspot.ShizukuShell
import dev.bluscream.suitcase.hotspot.ShizukuStatus
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Reads logcat for the Logs tab. Without READ_LOGS an app only sees its own lines; with it (granted once
 * through Shizuku, a development permission the shell user may grant) the system's tethering/Wi-Fi lines too.
 */
object LogReader {
    /** "MM-DD HH:MM:SS.mmm" prefix of `logcat -v time` lines. */
    const val TIMESTAMP_LEN = 18
    private const val TAG = "SuitcaseLogs"
    private const val PKG = "dev.bluscream.suitcase"
    private const val TAIL = "3000"
    private const val MAX_LINES = 500
    private const val TIMEOUT_S = 5L
    private const val READ_LOGS = "android.permission.READ_LOGS"

    /** Tags of interest: the app, its devices, Shizuku, tethering, soft AP and Wi-Fi. */
    private val INTERESTING = Regex(
        // `logcat -v time` lines look like "12-18 19:30:56.777 D/SuitcaseApi(30223): …".
        """ [VDIWEF]/(Suitcase\w*|ESP/[\w-]+|Tethering\w*|SoftApManager[^(]*|WifiService|WifiActiveModeWarden|hostapd|Shizuku\w*)\s*\(""",
    )

    /** Grants READ_LOGS via Shizuku if needed; returns a one-line description of what can be seen. */
    fun ensureAccess(context: Context): String {
        if (context.checkSelfPermission(READ_LOGS) == PackageManager.PERMISSION_GRANTED) return "Showing app, device, tethering and Wi-Fi logs."
        if (ShizukuShell.status() != ShizukuStatus.READY) return "Only the app's own logs (Shizuku is needed for system logs)."
        val r = ShizukuShell.run("pm grant $PKG $READ_LOGS")
        Log.i(TAG, "READ_LOGS grant: ${if (r.ok) "ok" else r.stderr}")
        return if (r.ok) {
            "System logs granted; they appear after the app restarts."
        } else {
            "Only the app's own logs (READ_LOGS grant failed: ${r.stderr})."
        }
    }

    /** The newest interesting lines, oldest first, optionally only those after [since] (a timestamp prefix). */
    fun read(since: String = ""): List<String> = try {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", TAIL).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readLines()
        p.waitFor(TIMEOUT_S, TimeUnit.SECONDS)
        out.filter { INTERESTING.containsMatchIn(it) && (since.isEmpty() || it.take(TIMESTAMP_LEN) > since) }.takeLast(MAX_LINES)
    } catch (e: IOException) {
        listOf("cannot read logcat: ${e.message}")
    }

}
