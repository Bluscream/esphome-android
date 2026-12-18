package dev.bluscream.suitcase.hotspot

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

    fun status(): ShizukuStatus = when {
        !Shizuku.pingBinder() -> ShizukuStatus.NOT_RUNNING
        Shizuku.isPreV11() -> ShizukuStatus.NOT_RUNNING
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.NO_PERMISSION
        else -> ShizukuStatus.READY
    }

    fun requestPermission() = Shizuku.requestPermission(PERMISSION_REQUEST)

    /**
     * Shizuku 13 hides `newProcess` in favour of AIDL user services; for a handful of one-line `cmd` calls the
     * reflective route is far smaller and is what most Shizuku shell tools use.
     */
    fun run(command: String, timeoutSeconds: Long = TIMEOUT_S): ShellResult {
        check(status() == ShizukuStatus.READY) { "Shizuku is not ready" }
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        method.isAccessible = true
        val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        val out = process.inputStream.bufferedReader().readText()
        val err = process.errorStream.bufferedReader().readText()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroy()
            return ShellResult(-1, out, "timed out")
        }
        return ShellResult(process.exitValue(), out.trim(), err.trim())
    }

    /** Single-quotes a value for `sh -c`. */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private const val TIMEOUT_S = 15L
}
