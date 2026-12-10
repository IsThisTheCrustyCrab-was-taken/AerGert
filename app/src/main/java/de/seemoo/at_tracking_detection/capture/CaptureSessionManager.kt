package de.seemoo.at_tracking_detection.capture

import de.seemoo.at_tracking_detection.capture.data.CaptureLocation
import de.seemoo.at_tracking_detection.capture.data.CaptureRepository
import de.seemoo.at_tracking_detection.capture.data.CaptureSample
import de.seemoo.at_tracking_detection.capture.data.CaptureSession
import timber.log.Timber

/**
 * Owns the lifecycle of capture sessions: opening, writing, rolling over and closing them.
 *
 * The service calls [flush] every few seconds with whatever was buffered. After each write the
 * [CapturePolicy] decides whether the session is "full" (time, distance or size). If so, the
 * session is closed, handed to processing via [onSessionClosed], and a new one starts at once.
 *
 * All methods except [addDistance] and [recordScanFailure] must be called from one coroutine.
 */
class CaptureSessionManager(
    private val repository: CaptureRepository,
    private val policy: CapturePolicy,
    private val isCensus: Boolean,
    private val readBattery: () -> Int?,
    private val readBondedAddresses: () -> Set<String>,
    private val onSessionClosed: (sessionId: Long) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Read by the scan callback to tag new samples; replaced atomically on rollover. */
    @Volatile
    var context: SessionContext? = null
        private set

    private var session: CaptureSession? = null
    private var bytesAtStart = 0L
    private val lock = Any()
    private var distanceMeters = 0.0
    private val scanFailures = mutableListOf<Int>()

    val currentSession: CaptureSession? get() = session

    /** Closes sessions a previous run left open, then opens a new session. */
    suspend fun start() {
        recoverInterruptedSessions()
        openSession()
    }

    /** Called from the location listener (main thread). */
    fun addDistance(meters: Double) = synchronized(lock) { distanceMeters += meters }

    /** Called from the scan callback when the scan fails. */
    fun recordScanFailure(errorCode: Int) = synchronized(lock) { scanFailures += errorCode }

    /**
     * Writes buffered data, updates the session statistics and rolls over if a limit was hit.
     * @return the reason if the session was rolled over, otherwise null.
     */
    suspend fun flush(samples: List<CaptureSample>, locations: List<CaptureLocation>): EndReason? {
        val running = session ?: return null
        repository.insertSamples(samples)
        repository.insertLocations(locations)

        val usedBytes = repository.usedBytes()
        val updated = synchronized(lock) {
            running.copy(
                sampleCount = running.sampleCount + samples.size,
                distanceMeters = distanceMeters,
                bytesWritten = (usedBytes - bytesAtStart).coerceAtLeast(0),
                scanFailures = scanFailures.joinToString(","),
            )
        }
        repository.updateSession(updated)
        session = updated

        // Processing may lag behind; never let raw data grow past the cap in the meantime.
        if (usedBytes > policy.storageCapBytes) {
            repository.enforceRetentionAndCap(policy, updated.id, clock())
        }

        val reason = policy.endReason(
            SessionStats(updated.startedAt, updated.distanceMeters, updated.bytesWritten), clock()
        ) ?: return null
        Timber.i("Capture: rolling over session ${updated.id} because of $reason")
        closeSession(reason)
        openSession()
        return reason
    }

    /** Closes the running session (the caller should flush first). */
    suspend fun stop() {
        closeSession(EndReason.STOPPED)
    }

    private suspend fun openSession() {
        val bonded = readBondedAddresses()
        val salt = Hashing.newSalt()
        val new = CaptureSession(
            startedAt = clock(),
            isCensus = isCensus,
            filterSetVersion = CaptureFilters.VERSION,
            salt = salt,
            batteryStart = readBattery(),
        )
        val id = repository.insertSession(new)
        session = new.copy(id = id)
        bytesAtStart = repository.usedBytes()
        synchronized(lock) {
            distanceMeters = 0.0
            scanFailures.clear()
        }
        context = SessionContext(id, salt, bonded)
        Timber.i("Capture: opened session $id (census=$isCensus, ${bonded.size} bonded devices)")
    }

    private suspend fun closeSession(reason: EndReason) {
        val running = session ?: return
        val closed = running.copy(endedAt = clock(), endReason = reason.name, batteryEnd = readBattery())
        repository.updateSession(closed)
        session = null
        context = null
        onSessionClosed(closed.id)
    }

    private suspend fun recoverInterruptedSessions() {
        repository.openSessions().forEach { open ->
            Timber.w("Capture: closing session ${open.id} left open by a previous run")
            repository.updateSession(open.copy(endedAt = clock(), endReason = EndReason.STOPPED.name))
        }
        repository.unprocessedClosedSessions().forEach { onSessionClosed(it.id) }
    }
}
