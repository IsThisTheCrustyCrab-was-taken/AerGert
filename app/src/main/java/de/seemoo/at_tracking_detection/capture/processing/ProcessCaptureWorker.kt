package de.seemoo.at_tracking_detection.capture.processing

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import de.seemoo.at_tracking_detection.capture.CaptureNotifications
import de.seemoo.at_tracking_detection.capture.CapturePolicy
import de.seemoo.at_tracking_detection.capture.data.CaptureFinding
import de.seemoo.at_tracking_detection.capture.data.CaptureRepository
import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadConfig
import de.seemoo.at_tracking_detection.worker.BackgroundWorkScheduler
import timber.log.Timber

/**
 * Processes one closed capture session:
 * 1. stream its samples into [Sighting]s (one per address),
 * 2. run [CaptureProcessor] against the user's track,
 * 3. store the findings, mark the session processed,
 * 4. apply retention and the storage cap,
 * 5. notify the user if something moved with them,
 * 6. queue the debug upload if it is switched on (debug builds only).
 */
@HiltWorker
class ProcessCaptureWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: CaptureRepository,
    private val policy: CapturePolicy,
    private val params: ProcessingParams,
    private val backgroundWorkScheduler: BackgroundWorkScheduler,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val sessionId = inputData.getLong(KEY_SESSION_ID, -1)
        val session = repository.session(sessionId) ?: return Result.failure()
        if (session.rawDeleted) {
            Timber.w("Capture: session $sessionId has no raw data anymore, skipping")
            return Result.success()
        }

        val result = processSession(repository, sessionId, params)
        repository.replaceFindings(sessionId, result.findings.map { it.toEntity(sessionId) })
        repository.updateSession(
            session.copy(processedAt = System.currentTimeMillis(), findingCount = result.findings.size)
        )
        Timber.i(
            "Capture: session $sessionId processed: ${result.sightingCount} addresses, " +
                "${result.chainCount} chains, ${result.linkedRotations} rotations linked, " +
                "${result.ambiguousLinks} ambiguous, ${result.findings.size} findings"
        )

        repository.enforceRetentionAndCap(policy, runningSessionId = runningSessionId(), nowMillis = System.currentTimeMillis())

        if (result.findings.isNotEmpty() && !session.isCensus) {
            CaptureNotifications.showFindings(applicationContext, result.findings.size)
        }
        if (CaptureUploadConfig.isActive) {
            backgroundWorkScheduler.scheduleCaptureUpload(anyNetwork = false)
        }
        return Result.success(Data.Builder().putInt(KEY_FINDINGS, result.findings.size).build())
    }

    /** The session that is still being recorded, which must not lose its raw data. */
    private suspend fun runningSessionId(): Long? = repository.openSessions().firstOrNull()?.id

    companion object {
        const val KEY_SESSION_ID = "sessionId"
        const val KEY_FINDINGS = "findings"

        /** Loads a session from the database and runs the processor on it. Also used by the debug screen. */
        suspend fun processSession(repository: CaptureRepository, sessionId: Long, params: ProcessingParams): ProcessingResult {
            val builder = SightingBuilder(params)
            repository.forEachSample(sessionId) { row ->
                builder.add(
                    ProcessorSample(
                        timestampMillis = row.timestampMillis,
                        addressHash = row.addressHash,
                        rssi = row.rssi,
                        isBonded = row.isBonded,
                        deviceClass = deviceClassOf(row.companyId, row.serviceUuids, row.payloadType),
                    )
                )
            }
            val track = repository.locations(sessionId).map {
                TrackPoint(it.timestampMillis, it.latitude, it.longitude, it.accuracyMeters.toDouble())
            }
            return CaptureProcessor(params).process(builder.build(), track)
        }

        private fun ChainSummary.toEntity(sessionId: Long) = CaptureFinding(
            sessionId = sessionId,
            addressHashes = addressHashes.joinToString(","),
            deviceClass = deviceClass,
            firstSeen = firstSeen,
            lastSeen = lastSeen,
            distanceMeters = distanceMeters,
            presenceRatio = presenceRatio,
            linkedRotations = linkedRotations,
            ambiguousLinks = ambiguousLinks,
            meanRssi = meanRssi,
        )
    }
}
