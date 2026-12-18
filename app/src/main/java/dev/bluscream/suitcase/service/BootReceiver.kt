package dev.bluscream.suitcase.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.bluscream.suitcase.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Restarts the guard after a reboot if it was enabled. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (AppSettings(context).current().serviceEnabled) GuardService.start(context)
            } finally {
                pending.finish()
            }
        }
    }
}
