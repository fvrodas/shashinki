package dev.shashinki.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.shashinki.app.MainActivity
import dev.shashinki.app.R
import dev.shashinki.app.data.IntervalProgress
import dev.shashinki.app.ui.describeError
import dev.shashinki.ptp.nikon.IntervalSummary

/** Builds the interval notifications: an ongoing one while running, and a summary at the end. */
internal class IntervalNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RUNNING, context.getString(R.string.channel_interval), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, context.getString(R.string.channel_interval_done), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /**
     * The ongoing notification. The countdown to the next shot is drawn by the system chronometer,
     * so the notification only changes when a shot happens.
     */
    fun running(progress: IntervalProgress, msUntilNext: Long?, battery: Long?): Notification {
        val title = context.getString(R.string.notif_shot_of, progress.current.coerceAtLeast(1), progress.count)
        val text = buildList {
            if (progress.failed > 0) add(context.resources.getQuantityString(R.plurals.notif_failed, progress.failed, progress.failed))
            if (battery != null) {
                add(
                    context.getString(
                        if (battery < LOW_BATTERY) R.string.notif_battery_low else R.string.notif_battery,
                        battery,
                    ),
                )
            }
        }.joinToString(" · ")
        return NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text.ifEmpty { null })
            .setSubText(if (msUntilNext != null) context.getString(R.string.notif_next_shot) else null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(progress.count, progress.taken + progress.failed, false)
            .apply {
                if (msUntilNext != null) {
                    setWhen(System.currentTimeMillis() + msUntilNext)
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                    setShowWhen(true)
                } else {
                    setShowWhen(false)
                }
            }
            .setContentIntent(openApp())
            .addAction(0, context.getString(R.string.interval_stop), stopIntent())
            .build()
    }

    fun summary(summary: IntervalSummary): Notification {
        val title = when {
            summary.error != null -> context.getString(R.string.notif_done_error)
            summary.cancelled -> context.getString(R.string.notif_done_stopped)
            else -> context.getString(R.string.notif_done)
        }
        val counts = context.resources.getQuantityString(R.plurals.notif_summary, summary.taken, summary.taken, summary.failed)
        val text = summary.error?.let { "${describeError(it).resolve(context.resources)} · $counts" } ?: counts
        return NotificationCompat.Builder(context, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
    }

    fun notify(id: Int, notification: Notification) {
        // Without POST_NOTIFICATIONS this is a no-op; the run itself is unaffected.
        runCatching { manager.notify(id, notification) }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stopIntent(): PendingIntent = PendingIntent.getService(
        context, 1,
        Intent(context, IntervalService::class.java).setAction(IntervalService.ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL_RUNNING = "interval"
        const val CHANNEL_DONE = "interval_done"
        const val ID_RUNNING = 1
        const val ID_SUMMARY = 2

        /** Below this camera battery percentage the notification warns. */
        const val LOW_BATTERY = 20
    }
}
