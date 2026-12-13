package de.seemoo.at_tracking_detection.appusage

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.seemoo.at_tracking_detection.R
import de.seemoo.at_tracking_detection.notifications.NotificationConstants
import timber.log.Timber

/**
 * Keeps the app process running while the app usage upload is active, so sessions reach the
 * server within seconds.
 *
 * Without it, Android freezes the cached app process shortly after it leaves the screen (Android
 * 14+ does so by default), which stops the 10 s check loop in
 * [de.seemoo.at_tracking_detection.util.AppUsageTracker.startPermanentAppTracking]; sessions would
 * then only arrive with the 15-minute fallback worker. The service itself does no work, it only
 * keeps the process in the foreground state. Its notification tells the user that this is running.
 *
 * Started whenever the app comes to the foreground (starting it from the background is not
 * allowed on Android 12+). Only while [AppUsageUploadConfig.isActive], i.e. when a server was
 * configured at build time.
 */
class AppUsageLiveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must enter the foreground before anything else: startForegroundService() requires it
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this), type)
        } catch (e: Exception) {
            Timber.w(e, "App usage live upload: could not start the foreground service")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!AppUsageUploadConfig.isActive) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    companion object {
        private const val NOTIFICATION_ID = -400

        /** Starts the service if the upload is active. Call while the app is in the foreground. */
        fun startIfActive(context: Context) {
            if (!AppUsageUploadConfig.isActive) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, AppUsageLiveService::class.java))
            } catch (e: Exception) {
                // e.g. ForegroundServiceStartNotAllowedException; the fallback worker still uploads
                Timber.w(e, "App usage live upload: could not start the service")
            }
        }

        private fun notification(context: Context): Notification {
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(
                    NotificationConstants.APP_USAGE_CHANNEL_ID,
                    NotificationManagerCompat.IMPORTANCE_LOW,
                ).setName(context.getString(R.string.app_usage_live_channel)).build(),
            )
            val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
            }
            return NotificationCompat.Builder(context, NotificationConstants.APP_USAGE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_baseline_analytics_24)
                .setContentTitle(context.getString(R.string.app_usage_live_title))
                .setContentText(context.getString(R.string.app_usage_live_text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(openApp)
                .build()
        }
    }
}
