package de.seemoo.at_tracking_detection.capture.upload

import android.content.Context
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import de.seemoo.at_tracking_detection.BuildConfig
import de.seemoo.at_tracking_detection.capture.CaptureFilters
import de.seemoo.at_tracking_detection.capture.data.CaptureRepository
import de.seemoo.at_tracking_detection.capture.data.CaptureSession
import de.seemoo.at_tracking_detection.capture.processing.ProcessingParams
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore
import de.seemoo.at_tracking_detection.util.DeviceIdentity
import de.seemoo.at_tracking_detection.util.SharedPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import de.seemoo.at_tracking_detection.server.ServerClient
import de.seemoo.at_tracking_detection.server.UploadOutcome

/**
 * Uploads every processed capture session that was not uploaded yet to the debug server
 * (`docs/api/capture-upload-api.yaml`), one request per session, oldest first.
 *
 * Scheduled after each processed session (unmetered network only) and by *Upload now* on the
 * debug screen (any network). Does nothing unless [CaptureUploadConfig.isActive].
 */
@HiltWorker
class UploadCaptureWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: CaptureRepository,
    private val params: ProcessingParams,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        if (!CaptureUploadConfig.isActive) return Result.success()
        val client = ServerClient.fromConfig()
        val deviceId = DeviceIdentity.deviceId(applicationContext)

        val attempted = mutableSetOf<Long>()
        var uploaded = 0
        var rejected = 0
        // Re-query after every session, so sessions processed meanwhile are picked up too.
        while (!isStopped) {
            val session = repository.sessionsAwaitingUpload().firstOrNull { it.id !in attempted } ?: break
            attempted += session.id
            when (val outcome = upload(client, deviceId, session)) {
                is UploadOutcome.Success -> {
                    repository.markUploaded(session.id, System.currentTimeMillis())
                    uploaded++
                    Timber.i("Capture upload: session ${session.id} uploaded (${outcome.message})")
                }
                is UploadOutcome.Unauthorized, is UploadOutcome.Misconfigured -> {
                    report("Failed: ${outcome.message}")
                    return Result.failure()
                }
                is UploadOutcome.Retry -> {
                    report("Uploaded $uploaded, will retry: ${outcome.message}")
                    return Result.retry()
                }
                is UploadOutcome.Rejected -> {
                    rejected++
                    Timber.w("Capture upload: session ${session.id} rejected: ${outcome.message}")
                    report("Session #${session.id} rejected: ${outcome.message}")
                }
            }
        }
        report("Uploaded $uploaded session(s)" + if (rejected > 0) ", $rejected rejected" else "")
        return Result.success()
    }

    private suspend fun upload(client: ServerClient, deviceId: String, session: CaptureSession): UploadOutcome =
        withContext(Dispatchers.IO) {
            val dir = File(applicationContext.cacheDir, "capture_upload").apply { mkdirs() }
            val file = File(dir, "session_${session.id}.ndjson.gz")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val counts = CaptureUploadRecords.writeBody(
                    output = DigestOutputStream(FileOutputStream(file), digest),
                    header = header(deviceId),
                    session = session,
                    locations = repository.locations(session.id),
                    findings = repository.findings(session.id),
                    forEachSample = { action -> repository.forEachFullSample(session.id, action = action) },
                )
                val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                Timber.d("Capture upload: session ${session.id}: $counts, ${file.length()} bytes")
                client.putSession(deviceId, CaptureUploadRecords.uploadSessionId(session), file, sha256)
            } finally {
                file.delete()
            }
        }

    private fun header(deviceId: String) = CaptureUploadRecords.header(
        deviceId = deviceId,
        installationId = DeviceIdentity.installationId,
        // Only a label set in the deploy config (CAPTURE_DEVICE_LABEL), else null
        deviceLabel = DeployConfigStore.current.deviceLabel,
        deviceName = DeviceIdentity.deviceName(applicationContext),
        createdAt = System.currentTimeMillis(),
        applicationId = BuildConfig.APPLICATION_ID,
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        buildType = BuildConfig.BUILD_TYPE,
        manufacturer = Build.MANUFACTURER,
        model = Build.MODEL,
        androidSdk = Build.VERSION.SDK_INT,
        filterSetVersion = CaptureFilters.VERSION,
        filterLabels = CaptureFilters.all.map { it.label },
        processingParams = CaptureUploadRecords.gson.toJsonTree(params),
    )

    private fun report(status: String) {
        SharedPrefs.captureUploadStatus = status
    }
}
