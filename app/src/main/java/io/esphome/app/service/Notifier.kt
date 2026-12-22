package io.esphome.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import io.esphome.app.R
import io.esphome.app.data.AlertEvent
import io.esphome.app.ui.MainActivity

class Notifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var stopped = false

    init {
        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val alarmAudio = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(STATUS, "Guard status", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(LINK, "Connection and hotspot", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(OTA, "Firmware updates", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(ALERT, "Entity alerts", NotificationManager.IMPORTANCE_HIGH),
                // No setBypassDnd: Android ignores it from apps. Alarm usage and category let Do Not Disturb pass
                // it when it allows alarms; overriding it fully is the user's channel setting (alarmSettings).
                NotificationChannel(ALARM, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(alarmSound, alarmAudio)
                    enableVibration(true)
                },
            ),
        )
    }

    // Not ongoing: from Android 14 on the user can swipe even the service's own notification away.
    fun status(text: String): Notification = builder(STATUS, "ESPHome", text).build()

    /**
     * Firmware upload in progress: the one notification the app keeps up on purpose, so the upload is not mistaken
     * for idle and killed halfway. [percent] null = finished; then it becomes a normal, dismissible message.
     */
    fun ota(device: String, percent: Int?, text: String) = post(OTA_ID, otaNotification(device, percent, text))

    /** Untagged: one upload runs at a time, and [OtaService] shows the same notification as its foreground one. */
    fun otaNotification(device: String, percent: Int?, text: String): Notification {
        val b = builder(OTA, "Updating $device", text)
        if (percent != null) b.setOngoing(true).setOnlyAlertOnce(true).setProgress(PERCENT, percent, false) else b.setAutoCancel(true)
        return b.build()
    }


    fun updateStatus(text: String) = post(STATUS_ID, status(text))

    /** Posts an entity alert: alarms ring insistently on the alarm channel, others are a normal heads-up. */
    fun alert(event: AlertEvent) {
        val entity = "${event.rule.device}/${event.rule.objectId}"
        if (event.rule.alarm) {
            alarm(event.text, entity)
        } else {
            post(ALERT_ID, builder(ALERT, event.rule.device, event.text).build(), tag = "alert:$entity")
        }
    }

    /** One alarm per entity ([entity] = "device/objectId"): a second one must not silently replace the first. */
    private fun alarm(reason: String, entity: String) = post(
        ALARM_ID,
        builder(ALARM, "Alarm!", reason)
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(openApp(), true)
            .build()
            // Keeps ringing until the notification is seen: a single chime in a pocket is easy to miss.
            .apply { flags = flags or Notification.FLAG_INSISTENT },
        tag = "alarm:$entity",
    )

    /**
     * Ends status updates for good. The service's coroutines are cancelled asynchronously; one of them posting
     * a status after the service is gone would leave a stuck ongoing notification behind.
     */
    @Synchronized
    fun shutDown() {
        stopped = true
        manager.cancel(STATUS_ID)
    }

    fun connectionLost(device: String, detail: String) =
        post(LINK_ID, builder(LINK, "$device disconnected", detail).build(), tag = "link:$device")

    fun needsKey(device: String) =
        post(KEY_ID, builder(LINK, "$device needs its API key", "It refused the default key. Open it in the app to enter its own.").build(), tag = "key:$device")


    fun hotspotDown(detail: String) = post(HOTSPOT_ID, builder(LINK, "Hotspot is off", detail).build())

    fun clearHotspotDown() = manager.cancel(HOTSPOT_ID)

    private fun builder(channel: String, title: String, text: String): Notification.Builder =
        Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.esphome_blue))
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp())
            .setAutoCancel(channel != STATUS && channel != OTA)

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @Synchronized
    /** Per-device and per-entity notifications are told apart by [tag] (exact), not by hashing names into ids. */
    private fun post(id: Int, notification: Notification, tag: String? = null) {
        // Below Android 13 notifications need no runtime permission.
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (allowed && !(stopped && id == STATUS_ID)) {
            manager.notify(tag, id, notification)
        }
    }

    companion object {
        const val STATUS_ID = 1
        private const val ALARM_ID = 2
        private const val ALERT_ID = 5
        private const val KEY_ID = 6
        const val OTA_ID = 7
        private const val OTA = "ota"
        private const val PERCENT = 100
        private const val ALERT = "alert"
        private const val LINK_ID = 3
        private const val HOTSPOT_ID = 4
        private const val STATUS = "status"
        private const val LINK = "link"
        private const val ALARM = "alarm"

        /** The alarm channel's system settings, where the user can let it override Do Not Disturb. */
        fun alarmSettings(context: Context): Intent = Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, ALARM)

        /** Whether an alarm would actually reach the user: notifications allowed and the alarm channel not muted. */
        fun alarmsEnabled(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(ALARM)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }
}
