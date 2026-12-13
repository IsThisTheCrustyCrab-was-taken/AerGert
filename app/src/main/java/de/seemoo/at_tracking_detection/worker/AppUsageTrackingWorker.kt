package de.seemoo.at_tracking_detection.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import de.seemoo.at_tracking_detection.appusage.AppUsageUploadConfig
import de.seemoo.at_tracking_detection.util.AppUsageTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.coroutines.cancellation.CancellationException

/**
 * Periodically records completed app usage sessions.
 *
 * The in-process loop in [AppUsageTracker.startPermanentAppTracking] dies with the app process,
 * so this worker is the safety net: WorkManager keeps it scheduled across process death and
 * reboots. Usage events are queried retrospectively, so each run catches up on everything since
 * the last recorded check. Afterwards it queues the upload of days with new sessions, if the
 * home server upload is configured (see [AppUsageUploadConfig]).
 */
@HiltWorker
class AppUsageTrackingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val backgroundWorkScheduler: BackgroundWorkScheduler,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        if (!AppUsageTracker.hasUsageStatsPermission(applicationContext)) {
            Timber.d("Usage access not granted; skipping periodic app usage check")
            return Result.success()
        }

        return try {
            val sessions = withContext(Dispatchers.IO) {
                AppUsageTracker.checkAndRecordNewAppUsage(applicationContext)
            }
            Timber.d("Periodic app usage check finished: ${sessions.size} new session(s)")
            scheduleUploadIfPending()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Periodic app usage check failed")
            Result.retry()
        }
    }

    /** The in-process loop records sessions too, so this checks the pending days, not just this run's. */
    private fun scheduleUploadIfPending() {
        if (!AppUsageUploadConfig.isActive) return
        AppUsageTracker.markAllDaysPendingUploadOnce(applicationContext)
        if (AppUsageTracker.pendingUploadDays(applicationContext).isNotEmpty()) {
            backgroundWorkScheduler.scheduleAppUsageUpload()
        }
    }
}
