package io.esphome.app.hotspot

import io.esphome.app.data.AppLog
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

enum class ShizukuStatus { NOT_RUNNING, NO_PERMISSION, READY }

data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
}

/** Runs shell commands as the `shell` user through Shizuku, which may start a hotspot with a fixed SSID. */
object ShizukuShell {
    const val PERMISSION_REQUEST = 4711

    fun status(): ShizukuStatus = try {
        when {
            !Shizuku.pingBinder() -> ShizukuStatus.NOT_RUNNING
            Shizuku.isPreV11() -> ShizukuStatus.NOT_RUNNING
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.NO_PERMISSION
            else -> ShizukuStatus.READY
        }
    } catch (e: RuntimeException) {
        // Shizuku dying between the ping and the next call surfaces as a bare RuntimeException / IllegalStateException.
        AppLog.w(TAG, "Shizuku went away", e)
        ShizukuStatus.NOT_RUNNING
    }

    fun requestPermission() = Shizuku.requestPermission(PERMISSION_REQUEST)

    /** "API 13 · root" / "API 13 · shell" / "not running" / "no permission". */
    fun describe(): String = try {
        when (status()) {
            ShizukuStatus.NOT_RUNNING -> "not running"
            ShizukuStatus.NO_PERMISSION -> "API ${Shizuku.getVersion()} · no permission"
            ShizukuStatus.READY -> "API ${Shizuku.getVersion()} · " + when (Shizuku.getUid()) {
                ROOT_UID -> "root"
                SHELL_UID -> "shell"
                else -> "uid ${Shizuku.getUid()}"
            }
        }
    } catch (e: RuntimeException) {
        // Same as in status(): the binder can die between two calls.
        AppLog.w(TAG, "Shizuku went away", e)
        "not running"
    }

    private const val ROOT_UID = 0
    private const val SHELL_UID = 2000

    /**
     * Shizuku 13 hides `newProcess` in favour of AIDL user services; for a handful of one-line `cmd` calls the
     * reflective route is far smaller and is what most Shizuku shell tools use.
     *
     * Never throws: failures come back as exit code -1 with the reason in stderr, because callers run in the
     * guard service's loops and an escaped exception would kill the service. The command is never logged: it
     * can carry the hotspot password. [stdin] is written to the shell's standard input and closed: a secret passed
     * that way stays off the `sh -c` command line.
     */
    fun run(command: String, timeoutSeconds: Long = TIMEOUT_S, stdin: String? = null): ShellResult {
        if (status() != ShizukuStatus.READY) return ShellResult(-1, "", "Shizuku is not ready")
        return try {
            execute(command, timeoutSeconds, stdin)
        } catch (e: ReflectiveOperationException) {
            AppLog.w(TAG, "cannot start a Shizuku process", e)
            ShellResult(-1, "", (e.cause ?: e).message ?: e.javaClass.simpleName)
        } catch (e: java.io.IOException) {
            ShellResult(-1, "", e.message ?: "I/O error")
        } catch (e: RuntimeException) {
            // ShizukuRemoteProcess wraps a dead binder (Shizuku killed or updated mid-command) in RuntimeException.
            AppLog.w(TAG, "Shizuku process failed", e)
            ShellResult(-1, "", e.message ?: e.javaClass.simpleName)
        }
    }

    private fun execute(command: String, timeoutSeconds: Long, stdin: String?): ShellResult {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        method.isAccessible = true
        val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        // ShizukuRemoteProcess implements waitFor(timeout) by polling exitValue(), which throws while the
        // process runs, so a watchdog enforces the timeout and the plain blocking waitFor() is used.
        val watchdog = Thread {
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(timeoutSeconds))
                process.destroy()
            } catch (_: InterruptedException) {
                // Finished in time.
            } catch (e: RuntimeException) {
                // destroy() goes through the same binder; a dead one must not crash the app from this thread.
                AppLog.w(TAG, "cannot stop a timed-out Shizuku process", e)
            }
        }.apply {
            isDaemon = true
            start()
        }
        return try {
            process.outputStream.bufferedWriter().use { w -> if (stdin != null) w.write(stdin + "\n") }
            val out = process.inputStream.bufferedReader().use { it.readText() }
            val err = process.errorStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            ShellResult(code, out.trim(), err.trim())
        } finally {
            watchdog.interrupt()
            // Releases the remote process and its binder; a no-op once it has exited.
            process.destroy()
        }
    }

    private const val TAG = "ESPHomeShell"

    /** Single-quotes a value for `sh -c`. */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private const val TIMEOUT_S = 15L
}
