package io.esphome.app.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import io.esphome.app.data.AppLog
import io.esphome.app.data.OtaJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the process in the foreground while [OtaJob] uploads firmware, so the upload survives the app going to the
 * background even when the guard service is off. Its notification is the upload's progress notification; when the
 * upload ends it is left behind with the result and the service stops.
 */
class OtaService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        try {
            startForeground(Notifier.OTA_ID, Notifier(this).otaNotification(title, 0, "Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: the upload still runs, only without the protection.
            AppLog.w(TAG, "cannot enter the foreground", e)
        }
        scope.launch {
            OtaJob.state.first { it?.running != true }
            // Detached, not removed: the notification now shows the upload's result.
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ESPHomeOta"
        private const val EXTRA_TITLE = "title"

        fun start(context: Context, title: String) {
            context.startForegroundService(Intent(context, OtaService::class.java).putExtra(EXTRA_TITLE, title))
        }
    }
}
