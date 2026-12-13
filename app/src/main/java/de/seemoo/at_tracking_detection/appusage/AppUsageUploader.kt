package de.seemoo.at_tracking_detection.appusage

import android.content.Context
import android.os.Build
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.BuildConfig
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore
import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadClient
import de.seemoo.at_tracking_detection.capture.upload.UploadOutcome
import de.seemoo.at_tracking_detection.util.AppUsageTracker
import de.seemoo.at_tracking_detection.util.AppUsageTracker.AppUsageSession
import de.seemoo.at_tracking_detection.util.DeviceIdentity
import java.io.File
import java.io.FileOutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Uploads app usage to the home server (`docs/api/capture-upload-api.yaml`, `putAppUsageDay`), one
 * request per local calendar day that got new sessions since its last upload, oldest day first.
 * Each request replaces the whole day on the server, so repeated uploads are always safe.
 *
 * [uploadNow] runs right after new sessions are recorded, so they reach the server within seconds.
 * When that fails (no network, server down), [AppUsageUploadWorker] takes over and retries with
 * backoff. Both share one lock, so only one upload runs at a time.
 */
object AppUsageUploader {

    enum class RunResult { DONE, RETRY, FAILED }

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Uploads all pending days now, in this process; on failure hands over to [AppUsageUploadWorker]. */
    fun uploadNow(context: Context) {
        if (!AppUsageUploadConfig.isActive) return
        val appContext = context.applicationContext
        scope.launch {
            val result = try {
                uploadPending(appContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "App usage upload failed")
                RunResult.RETRY
            }
            if (result == RunResult.RETRY) {
                try {
                    ATTrackingDetectionApplication.getCurrentApp()?.backgroundWorkScheduler?.scheduleAppUsageUpload()
                } catch (e: Exception) {
                    Timber.w(e, "Failed scheduling the app usage upload retry")
                }
            }
        }
    }

    /**
     * Uploads every pending day. Waits while another upload runs, then only sends what is still pending.
     * @param isStopped checked between days, so a stopped worker ends early
     */
    suspend fun uploadPending(context: Context, isStopped: () -> Boolean = { false }): RunResult =
        mutex.withLock {
            withContext(Dispatchers.IO) { uploadPendingLocked(context, isStopped) }
        }

    private fun uploadPendingLocked(context: Context, isStopped: () -> Boolean): RunResult {
        if (!AppUsageUploadConfig.isActive) return RunResult.DONE
        val client = CaptureUploadClient.fromConfig()
        val deviceId = DeviceIdentity.deviceId(context)

        AppUsageTracker.markAllDaysPendingUploadOnce(context)
        val days = AppUsageTracker.pendingUploadDays(context).sorted()
        var uploaded = 0
        for (day in days) {
            if (isStopped()) return RunResult.RETRY
            val sessions = AppUsageTracker.sessionsOnDay(context, day)
            if (sessions.isEmpty()) {
                // History was cleared or trimmed: keep the server copy instead of overwriting it with nothing
                AppUsageTracker.markDayUploaded(context, day, sessions)
                continue
            }
            when (val outcome = upload(context, client, deviceId, day, sessions)) {
                is UploadOutcome.Success -> {
                    AppUsageTracker.markDayUploaded(context, day, sessions)
                    uploaded++
                    Timber.i("App usage upload: $day (${sessions.size} session(s)) uploaded (${outcome.message})")
                }
                is UploadOutcome.Unauthorized, is UploadOutcome.Misconfigured -> {
                    Timber.w("App usage upload failed: ${outcome.message}")
                    return RunResult.FAILED
                }
                is UploadOutcome.Retry -> {
                    Timber.w("App usage upload: uploaded $uploaded day(s), will retry: ${outcome.message}")
                    return RunResult.RETRY
                }
                is UploadOutcome.Rejected -> {
                    // Stays pending and is tried again with the next upload
                    Timber.w("App usage upload: $day rejected: ${outcome.message}")
                }
            }
        }
        if (days.isNotEmpty()) Timber.i("App usage upload: uploaded $uploaded of ${days.size} pending day(s)")
        return RunResult.DONE
    }

    private fun upload(
        context: Context,
        client: CaptureUploadClient,
        deviceId: String,
        day: String,
        sessions: List<AppUsageSession>,
    ): UploadOutcome {
        val dir = File(context.cacheDir, "app_usage_upload").apply { mkdirs() }
        val file = File(dir, "app_usage_$day.ndjson.gz")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            AppUsageUploadRecords.writeBody(
                output = DigestOutputStream(FileOutputStream(file), digest),
                header = header(context, deviceId, day),
                sessions = sessions,
            )
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            return client.putAppUsageDay(deviceId, day, file, sha256)
        } finally {
            file.delete()
        }
    }

    private fun header(context: Context, deviceId: String, day: String) = AppUsageUploadRecords.header(
        deviceId = deviceId,
        // Only a label set in the deploy config (CAPTURE_DEVICE_LABEL), else null
        deviceLabel = DeployConfigStore.current.deviceLabel,
        deviceName = DeviceIdentity.deviceName(context),
        createdAt = System.currentTimeMillis(),
        day = day,
        timeZone = ZoneId.systemDefault().id,
        applicationId = BuildConfig.APPLICATION_ID,
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        buildType = BuildConfig.BUILD_TYPE,
        manufacturer = Build.MANUFACTURER,
        model = Build.MODEL,
        androidSdk = Build.VERSION.SDK_INT,
    )
}
