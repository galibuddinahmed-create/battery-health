package com.gahmed.batteryhealth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

/**
 * Two separate notification channels:
 * - standby (IMPORTANCE_MIN): silent, minimized, no status bar icon; users can disable it in
 *   Android settings to keep the shade completely clean while Auto-measure stays active.
 * - measuring (IMPORTANCE_LOW): live progress while a charge is actively being recorded.
 */
object Notifier {

    const val ID_MEASURING = 1
    const val CHANNEL_MEASURING = "measuring"
    const val CHANNEL_STANDBY = "standby"

    fun ensureChannel(context: Context) {
        val manager = context.systemService<NotificationManager>()
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MEASURING, "Measuring a charge", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Live progress while Battery Health measures a charge"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_STANDBY, "Waiting for charger", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Silent standby for Auto-measure. Turn this channel off here to hide it while Auto-measure keeps running."
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
    }

    fun measuring(context: Context, text: String): Notification {
        val open = openIntent(context)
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

    fun standby(context: Context): Notification {
        val open = openIntent(context)
        val disable = PendingIntent.getService(
            context,
            2,
            Intent(context, MeasureService::class.java).setAction(MeasureService.ACTION_DISABLE_AUTO),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val icon = Icon.createWithResource(context, R.drawable.ic_stat_battery)
        val text = "Auto-measure is on. Will record charges starting at ${CapacityEstimator.HIGHEST_START}% or lower."
        return Notification.Builder(context, CHANNEL_STANDBY)
            .setSmallIcon(icon)
            .setColor(context.getColor(R.color.brand))
            .setContentTitle("Waiting for charger")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(icon, "Turn off", disable).build())
            .build()
    }

    fun isStandbyHidden(context: Context): Boolean {
        val manager = context.systemService<NotificationManager>()
        if (!manager.areNotificationsEnabled()) return true
        val channel = manager.getNotificationChannel(CHANNEL_STANDBY) ?: return false
        return channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    fun update(context: Context, text: String) {
        context.systemService<NotificationManager>().notify(ID_MEASURING, measuring(context, text))
    }

    private fun openIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )
}
