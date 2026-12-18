package dev.bluscream.suitcase.logs

import dev.bluscream.suitcase.hotspot.ShizukuShell
import dev.bluscream.suitcase.hotspot.ShizukuStatus
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Reads logcat for the Logs tab: everything relevant through Shizuku, else only the app's own lines.
 */
object LogReader {
    /** "MM-DD HH:MM:SS.mmm" prefix of `logcat -v time` lines. */
    const val TIMESTAMP_LEN = 18
    private const val TAIL = "3000"
    private const val MAX_LINES = 500
    private const val TIMEOUT_S = 5L

    /** Tags of interest: the app, its devices, Shizuku, tethering, soft AP and Wi-Fi. */
    private val INTERESTING = Regex(
        // `logcat -v time` lines look like "12-18 19:30:56.777 D/SuitcaseApi(30223): …".
        """ [VDIWEF]/(Suitcase\w*|ESP/[\w-]+|Tethering\w*|SoftApManager[^(]*|WifiService|WifiActiveModeWarden|hostapd|Shizuku\w*)\s*\(""",
    )

    /** One-line description of what the tab can show. */
    fun access(): String =
        if (ShizukuShell.status() == ShizukuStatus.READY) {
            "App, device, tethering and Wi-Fi logs (read through Shizuku)."
        } else {
            "Only the app's own logs (Shizuku is needed for system logs)."
        }

    /**
     * The newest interesting lines, oldest first, optionally only those after [since] (a timestamp prefix).
     * Read through Shizuku when possible: the shell user sees every log without READ_LOGS, which since
     * Android 13 would show a consent dialog on every read.
     */
    fun read(since: String = ""): List<String> = try {
        val out = if (ShizukuShell.status() == ShizukuStatus.READY) {
            ShizukuShell.run("logcat -d -v time -t $TAIL").stdout.lines()
        } else {
            val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", TAIL).redirectErrorStream(true).start()
            p.inputStream.bufferedReader().readLines().also { p.waitFor(TIMEOUT_S, TimeUnit.SECONDS) }
        }
        out.filter { INTERESTING.containsMatchIn(it) && (since.isEmpty() || it.take(TIMESTAMP_LEN) > since) }.takeLast(MAX_LINES)
    } catch (e: IOException) {
        listOf("cannot read logcat: ${e.message}")
    }

}
