package dev.bluscream.suitcase.hotspot

import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

enum class ShizukuStatus { NOT_RUNNING, NO_PERMISSION, READY }

data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
}

/** Runs shell commands as the `shell` user through Shizuku, which may start a hotspot with a fixed SSID. */
object ShizukuShell {
    const val PERMISSION_REQUEST = 4711

    fun status(): ShizukuStatus = when {
        !Shizuku.pingBinder() -> ShizukuStatus.NOT_RUNNING
        Shizuku.isPreV11() -> ShizukuStatus.NOT_RUNNING
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.NO_PERMISSION
        else -> ShizukuStatus.READY
    }

    fun requestPermission() = Shizuku.requestPermission(PERMISSION_REQUEST)

    /** "API 13 · root" / "API 13 · shell" / "not running" / "no permission". */
    fun describe(): String = when (status()) {
        ShizukuStatus.NOT_RUNNING -> "not running"
        ShizukuStatus.NO_PERMISSION -> "API ${Shizuku.getVersion()} · no permission"
        ShizukuStatus.READY -> "API ${Shizuku.getVersion()} · " + when (Shizuku.getUid()) {
            ROOT_UID -> "root"
            SHELL_UID -> "shell"
            else -> "uid ${Shizuku.getUid()}"
        }
    }

    private const val ROOT_UID = 0
    private const val SHELL_UID = 2000

    /**
     * Shizuku 13 hides `newProcess` in favour of AIDL user services; for a handful of one-line `cmd` calls the
     * reflective route is far smaller and is what most Shizuku shell tools use.
     */
    /**
     * Never throws: failures come back as exit code -1 with the reason in stderr, because callers run in the
     * guard service's loops and an escaped exception would kill the service.
     */
    fun run(command: String, timeoutSeconds: Long = TIMEOUT_S): ShellResult {
        if (status() != ShizukuStatus.READY) return ShellResult(-1, "", "Shizuku is not ready")
        val process = try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            )
            method.isAccessible = true
            method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "cannot start '$command'", e)
            return ShellResult(-1, "", (e.cause ?: e).message ?: e.javaClass.simpleName)
        }
        // ShizukuRemoteProcess implements waitFor(timeout) by polling exitValue(), which throws while the
        // process runs, so a watchdog enforces the timeout and the plain blocking waitFor() is used.
        val watchdog = Thread {
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(timeoutSeconds))
                process.destroy()
            } catch (_: InterruptedException) {
                // Finished in time.
            }
        }.apply {
            isDaemon = true
            start()
        }
        return try {
            val out = process.inputStream.bufferedReader().readText()
            val err = process.errorStream.bufferedReader().readText()
            val code = process.waitFor()
            ShellResult(code, out.trim(), err.trim())
        } catch (e: java.io.IOException) {
            ShellResult(-1, "", e.message ?: "I/O error")
        } catch (e: IllegalArgumentException) {
            ShellResult(-1, "", e.message ?: "process error")
        } finally {
            watchdog.interrupt()
        }
    }

    private const val TAG = "SuitcaseShell"

    /** Single-quotes a value for `sh -c`. */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private const val TIMEOUT_S = 15L
}
