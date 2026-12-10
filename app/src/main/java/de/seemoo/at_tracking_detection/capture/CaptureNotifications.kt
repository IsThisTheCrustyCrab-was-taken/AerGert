package de.seemoo.at_tracking_detection.capture

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.seemoo.at_tracking_detection.R
import de.seemoo.at_tracking_detection.capture.data.CaptureSession
import de.seemoo.at_tracking_detection.notifications.NotificationConstants
import java.util.concurrent.TimeUnit

/** Notifications of capture mode: the ongoing "recording" notification and the findings summary. */
object CaptureNotifications {

    const val ONGOING_NOTIFICATION_ID = -300
    private const val FINDINGS_NOTIFICATION_ID = -301

    /** Ongoing notification of [CaptureService] with live statistics and a Stop action. */
    fun ongoing(context: Context, session: CaptureSession?, isCensus: Boolean): Notification {
        val minutes = session?.let { TimeUnit.MILLISECONDS.toMinutes(System.currentTimeMillis() - it.startedAt) } ?: 0
        val text = context.getString(
            R.string.capture_notification_text,
            minutes.toInt(),
            (session?.distanceMeters ?: 0.0) / 1000.0,
            (session?.sampleCount ?: 0).toInt(),
        )
        val stopIntent = PendingIntent.getService(
            context,
            0,
            Intent(context, CaptureService::class.java).setAction(CaptureService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (isCensus) R.string.capture_notification_census_title else R.string.capture_notification_title
        return NotificationCompat.Builder(context, NotificationConstants.CAPTURE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_scan_icon)
            .setContentTitle(context.getString(title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(launchAppIntent(context))
            .addAction(0, context.getString(R.string.capture_notification_stop), stopIntent)
            .build()
    }

    @SuppressLint("MissingPermission")
    fun update(context: Context, session: CaptureSession?, isCensus: Boolean) {
        val manager = NotificationManagerCompat.from(context)
        if (manager.areNotificationsEnabled()) {
            manager.notify(ONGOING_NOTIFICATION_ID, ongoing(context, session, isCensus))
        }
    }

    /** Low-priority summary after processing found devices that moved with the user. */
    @SuppressLint("MissingPermission")
    fun showFindings(context: Context, findingCount: Int) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val notification = NotificationCompat.Builder(context, NotificationConstants.INFO_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_scan_icon)
            .setContentTitle(context.getString(R.string.capture_findings_title))
            .setContentText(context.getString(R.string.capture_findings_text, findingCount))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.capture_findings_text, findingCount)))
            .setContentIntent(launchAppIntent(context))
            .setAutoCancel(true)
            .build()
        manager.notify(FINDINGS_NOTIFICATION_ID, notification)
    }

    private fun launchAppIntent(context: Context): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
}
