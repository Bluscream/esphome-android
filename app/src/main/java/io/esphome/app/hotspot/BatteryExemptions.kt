package io.esphome.app.hotspot

import io.esphome.app.data.AppLog

/**
 * Exempts the app from Android's background limits through Shizuku, so the guard keeps its socket, hotspot
 * and alarms alive with the screen off: Doze whitelist, background-run app-ops, the EXEMPTED standby bucket,
 * no permission auto-revoke and no app hibernation. Re-applied on every service start because OS updates,
 * "clear data" or vendor cleaners can reset them. Vendor managers (Unisoc, MIUI) still need their own UI toggle.
 */
object BatteryExemptions {
    private const val TAG = "ESPHomeBattery"

    fun commands(pkg: String): List<String> = listOf(
        "dumpsys deviceidle whitelist +$pkg",
        "cmd appops set $pkg RUN_IN_BACKGROUND allow",
        "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow",
        "am set-standby-bucket $pkg active",
        "cmd appops set $pkg AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore",
        "cmd app_hibernation set-state --global $pkg false",
        "cmd app_hibernation set-state $pkg false",
    )

    /** Applies every exemption; returns how many commands succeeded. No-op without Shizuku. */
    fun apply(pkg: String): Int {
        if (ShizukuShell.status() != ShizukuStatus.READY) return 0
        return commands(pkg).count { cmd ->
            val r = ShizukuShell.run(cmd)
            if (!r.ok) AppLog.w(TAG, "'$cmd' failed: ${r.stderr.ifBlank { r.stdout }}")
            r.ok
        }.also { AppLog.i(TAG, "battery exemptions applied: $it/${commands(pkg).size}") }
    }
}
