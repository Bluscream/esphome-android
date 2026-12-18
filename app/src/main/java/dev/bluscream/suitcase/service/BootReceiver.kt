package dev.bluscream.suitcase.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.bluscream.suitcase.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException

/** Restarts the guard after a reboot or an app update (which kills the running service) if it was enabled. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (AppSettings(context).current().serviceEnabled) GuardService.start(context)
            } catch (e: IOException) {
                Log.w(TAG, "cannot read settings", e)
            } catch (e: IllegalStateException) {
                // Background start refused by the OS; the guard starts when the app is next opened.
                Log.w(TAG, "cannot start the guard", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "SuitcaseBoot"
    }
}
