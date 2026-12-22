package io.esphome.app.logs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own log, independent of logcat (which rotates within minutes on a busy phone and, on some vendor
 * builds, drops this app's lines entirely). One channel for the app as a whole ([CORE]) and one per device, each
 * capped at a number of lines and kept in `files/logs/<channel>.log` so it survives restarts.
 *
 * A device's channel holds both what the app did with it (connects, failures, commands) and what the device
 * itself logged over the API. Nothing secret may be passed in; callers log names and outcomes, never keys.
 */
object LogBook {
    /**
     * The app's channel. ESPHome node names are hostnames, which cannot start with a hyphen, so no device channel
     * can share it (a device named "core" shared the old name).
     */
    const val CORE = "-app"
    private const val LEGACY_CORE = "core"
    private const val CORE_LINES = 1_000
    private const val DEVICE_LINES = 400

    private val _lines = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val lines: StateFlow<Map<String, List<String>>> = _lines.asStateFlow()

    private val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private val sinceCompact = HashMap<String, Int>()
    @Volatile private var dir: File? = null

    /** Loads the saved channels; until then lines are kept in memory only. */
    @Synchronized
    fun init(filesDir: File) {
        if (dir != null) return
        val d = File(filesDir, "logs").apply { mkdirs() }
        val loaded = load(d)
        _lines.update { live -> loaded + live.mapValues { (k, v) -> (loaded[k].orEmpty() + v).takeLast(limit(k)) } }
        dir = d
    }

    /**
     * Reads every channel file and cuts one that outgrew its cap back to it. [persist] only compacts after a full
     * cap of appends within one process, so without this a process that keeps being restarted before that (the
     * usual case) would let the files grow without bound.
     */
    internal fun load(d: File): Map<String, List<String>> {
        // The app's channel from before it had a name of its own; a device named "core" starts afresh.
        val legacy = File(d, fileName(LEGACY_CORE))
        if (legacy.exists() && !File(d, fileName(CORE)).exists()) legacy.renameTo(File(d, fileName(CORE)))
        return loadChannels(d)
    }

    private fun loadChannels(d: File): Map<String, List<String>> = d.listFiles { f -> f.name.endsWith(".log") }.orEmpty().associate { f ->
        val channel = f.name.removeSuffix(".log")
        val all = readLines(f)
        val kept = all.takeLast(limit(channel))
        if (kept.size < all.size) {
            try {
                f.writeText(kept.joinToString("\n", postfix = "\n"))
            } catch (_: IOException) {
                // Stays long until the next start; the lines in memory are capped either way.
            }
        }
        channel to kept
    }

    /** Under the lock as a whole: memory and file get the lines in the same order, and a compaction sees them all. */
    @Synchronized
    fun add(channel: String, text: String) {
        val line = "${synchronized(clock) { clock.format(Date()) }} $text"
        _lines.update { all -> all + (channel to ((all[channel] ?: emptyList()) + line).takeLast(limit(channel))) }
        persist(channel, line)
    }

    /** Empties a channel, in memory and on disk. */
    @Synchronized
    fun clear(channel: String) {
        _lines.update { it - channel }
        sinceCompact.remove(channel)
        dir?.let { File(it, fileName(channel)).delete() }
    }

    /** Appends one line; every [limit] appends the file is cut back to the lines kept in memory. */
    @Synchronized
    private fun persist(channel: String, line: String) {
        val d = dir ?: return
        val file = File(d, fileName(channel))
        try {
            val count = (sinceCompact[channel] ?: 0) + 1
            if (count >= limit(channel)) {
                file.writeText(_lines.value[channel].orEmpty().joinToString("\n", postfix = "\n"))
                sinceCompact[channel] = 0
            } else {
                file.appendText(line + "\n")
                sinceCompact[channel] = count
            }
        } catch (_: IOException) {
            // A full or read-only disk must not take logging callers down; memory still has the line.
        }
    }

    private fun readLines(f: File): List<String> = try {
        f.readLines()
    } catch (_: IOException) {
        emptyList()
    }

    private fun limit(channel: String) = if (channel == CORE) CORE_LINES else DEVICE_LINES

    /** Device names are ESPHome node names ([a-z0-9-]); anything else is replaced so it cannot leave the folder. */
    internal fun fileName(channel: String) = channel.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("") + ".log"
}
