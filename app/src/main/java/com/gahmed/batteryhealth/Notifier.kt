package com.gahmed.batteryhealth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

/** The one notification: shown only while a charge is being measured. */
object Notifier {

    const val ID_MEASURING = 1
    private const val CHANNEL_MEASURING = "measuring"

    fun ensureChannel(context: Context) {
        context.systemService<NotificationManager>().createNotificationChannel(
            NotificationChannel(CHANNEL_MEASURING, "Measuring a charge", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown only while Battery Health measures a charge"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    fun measuring(context: Context, text: String): Notification {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            context,
            1,
            Intent(context, MeasureService::class.java).setAction(MeasureService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val icon = Icon.createWithResource(context, R.drawable.ic_stat_battery)
        return Notification.Builder(context, CHANNEL_MEASURING)
            .setSmallIcon(icon)
            .setColor(context.getColor(R.color.brand))
            .setContentTitle("Measuring this charge")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(icon, "Stop", stop).build())
            .build()
    }

    fun update(context: Context, text: String) {
        context.systemService<NotificationManager>().notify(ID_MEASURING, measuring(context, text))
    }
}
