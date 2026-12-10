package de.seemoo.at_tracking_detection.capture.data

import de.seemoo.at_tracking_detection.capture.CapturePolicy
import de.seemoo.at_tracking_detection.capture.StoredSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * Single entry point to the capture database.
 *
 * @param uploadActive whether the debug upload is switched on; while it is, retention keeps raw
 *   data of sessions that were not uploaded yet (see [CapturePolicy.expiredSessions]).
 */
class CaptureRepository(
    private val database: CaptureDatabase,
    private val uploadActive: () -> Boolean = { false },
) {

    private val dao = database.captureDao()

    val sessions: Flow<List<CaptureSession>> = dao.observeSessions()

    suspend fun insertSession(session: CaptureSession): Long = dao.insertSession(session)
    suspend fun updateSession(session: CaptureSession) = dao.updateSession(session)
    suspend fun session(id: Long): CaptureSession? = dao.session(id)
    suspend fun allSessions(): List<CaptureSession> = dao.sessions()
    suspend fun openSessions(): List<CaptureSession> = dao.openSessions()
    suspend fun unprocessedClosedSessions(): List<CaptureSession> = dao.unprocessedClosedSessions()
    suspend fun sessionsAwaitingUpload(): List<CaptureSession> = dao.sessionsAwaitingUpload()
    suspend fun markUploaded(sessionId: Long, uploadedAt: Long) = dao.setUploadedAt(sessionId, uploadedAt)

    suspend fun insertSamples(samples: List<CaptureSample>) {
        if (samples.isNotEmpty()) dao.insertSamples(samples)
    }

    suspend fun insertLocations(locations: List<CaptureLocation>) {
        if (locations.isNotEmpty()) dao.insertLocations(locations)
    }

    suspend fun locations(sessionId: Long): List<CaptureLocation> = dao.locations(sessionId)
    suspend fun addressSummaries(sessionId: Long): List<AddressSummary> = dao.addressSummaries(sessionId)
    suspend fun findings(sessionId: Long): List<CaptureFinding> = dao.findings(sessionId)

    /** Replaces all findings of a session (processing can be re-run). */
    suspend fun replaceFindings(sessionId: Long, findings: List<CaptureFinding>) {
        dao.deleteFindings(sessionId)
        if (findings.isNotEmpty()) dao.insertFindings(findings)
    }

    /**
     * Streams all samples of a session ordered by address and time, page by page, so even very
     * large sessions never have to fit into memory at once.
     */
    suspend fun forEachSample(sessionId: Long, pageSize: Int = 5_000, action: (SampleRow) -> Unit) {
        var lastAddress = ""
        var lastTime = 0L
        var lastId = 0L
        while (true) {
            val page = dao.samplePage(sessionId, lastAddress, lastTime, lastId, pageSize)
            page.forEach(action)
            if (page.size < pageSize) return
            val last = page.last()
            lastAddress = last.addressHash
            lastTime = last.timestampMillis
            lastId = last.id
        }
    }

    /** Streams full sample rows of a session in insertion order, page by page (for the debug upload). */
    suspend fun forEachFullSample(sessionId: Long, pageSize: Int = 2_000, action: (CaptureSample) -> Unit) {
        var lastId = 0L
        while (true) {
            val page = dao.fullSamplePage(sessionId, lastId, pageSize)
            page.forEach(action)
            if (page.size < pageSize) return
            lastId = page.last().id
        }
    }

    /** Deletes samples and locations of a session but keeps the session row and its findings. */
    suspend fun deleteRawData(session: CaptureSession) {
        dao.deleteSamples(session.id)
        dao.deleteLocations(session.id)
        dao.updateSession(session.copy(rawDeleted = true))
    }

    /**
     * Bytes currently used by data in the database (excludes free pages). Deleting rows lowers
     * this number even though SQLite keeps the file size and reuses the space later.
     */
    suspend fun usedBytes(): Long = withContext(Dispatchers.IO) {
        val db = database.openHelper.readableDatabase
        fun pragma(name: String): Long = db.query("PRAGMA $name").use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
        (pragma("page_count") - pragma("freelist_count")) * pragma("page_size")
    }

    /**
     * Applies the retention period and the storage cap:
     * 1. raw data of sessions processed longer than [CapturePolicy.rawRetentionMs] ago is deleted,
     * 2. while more than [CapturePolicy.storageCapBytes] are used, raw data is deleted in
     *    [CapturePolicy.evictionOrder].
     */
    suspend fun enforceRetentionAndCap(policy: CapturePolicy, runningSessionId: Long?, nowMillis: Long) {
        val sessions = allSessions()
        val byId = sessions.associateBy { it.id }
        val stored = sessions.map { it.toStored() }

        policy.expiredSessions(stored, nowMillis).forEach { expired ->
            Timber.d("Capture: retention expired for session ${expired.id}")
            byId[expired.id]?.let { deleteRawData(it) }
        }

        val candidates = policy.evictionOrder(
            allSessions().map { it.toStored() },
            runningSessionId,
        ).iterator()
        while (usedBytes() > policy.storageCapBytes && candidates.hasNext()) {
            val victim = candidates.next()
            Timber.w("Capture: storage cap exceeded, deleting raw data of session ${victim.id}")
            session(victim.id)?.let { deleteRawData(it) }
        }
    }

    private fun CaptureSession.toStored(): StoredSession {
        val awaitingUpload = uploadActive() && uploadedAt == null
        return StoredSession(id, startedAt, processedAt, rawDeleted, awaitingUpload)
    }

    /** Writes the WAL into the main file, so [databaseFile] is complete (needed before export). */
    suspend fun checkpoint() = withContext(Dispatchers.IO) {
        database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    }

    fun databaseFile(): File = File(database.openHelper.writableDatabase.path!!)

    /** Deletes everything capture mode ever stored. */
    suspend fun clearAll() = withContext(Dispatchers.IO) {
        database.clearAllTables()
        database.openHelper.writableDatabase.execSQL("VACUUM")
    }
}
