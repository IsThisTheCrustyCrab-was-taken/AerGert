package de.seemoo.at_tracking_detection.appusage

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Background fallback for [AppUsageUploader]: uploads pending app usage days when the immediate
 * upload failed (retried with backoff once a network is available) and when the periodic
 * [de.seemoo.at_tracking_detection.worker.AppUsageTrackingWorker] finds days still pending.
 */
@HiltWorker
class AppUsageUploadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val result = try {
            AppUsageUploader.uploadPending(applicationContext) { isStopped }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "App usage upload failed")
            AppUsageUploader.RunResult.RETRY
        }
        return when (result) {
            AppUsageUploader.RunResult.DONE -> Result.success()
            AppUsageUploader.RunResult.RETRY -> Result.retry()
            AppUsageUploader.RunResult.FAILED -> Result.failure()
        }
    }
}
