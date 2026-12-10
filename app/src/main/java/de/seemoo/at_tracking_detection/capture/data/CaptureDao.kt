package de.seemoo.at_tracking_detection.capture.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CaptureDao {

    // ── Sessions ──

    @Insert
    suspend fun insertSession(session: CaptureSession): Long

    @Update
    suspend fun updateSession(session: CaptureSession)

    @Query("SELECT * FROM capture_session WHERE id = :id")
    suspend fun session(id: Long): CaptureSession?

    @Query("SELECT * FROM capture_session ORDER BY startedAt DESC")
    suspend fun sessions(): List<CaptureSession>

    @Query("SELECT * FROM capture_session ORDER BY startedAt DESC")
    fun observeSessions(): Flow<List<CaptureSession>>

    /** Sessions that were closed but never processed (e.g. the app was killed). */
    @Query("SELECT * FROM capture_session WHERE endedAt IS NOT NULL AND processedAt IS NULL AND rawDeleted = 0")
    suspend fun unprocessedClosedSessions(): List<CaptureSession>

    /** Sessions left open by a crash or process death. */
    @Query("SELECT * FROM capture_session WHERE endedAt IS NULL")
    suspend fun openSessions(): List<CaptureSession>

    /** Closed, processed sessions whose raw data still has to go to the debug server. */
    @Query("SELECT * FROM capture_session WHERE processedAt IS NOT NULL AND uploadedAt IS NULL AND rawDeleted = 0 ORDER BY startedAt")
    suspend fun sessionsAwaitingUpload(): List<CaptureSession>

    @Query("UPDATE capture_session SET uploadedAt = :uploadedAt WHERE id = :id")
    suspend fun setUploadedAt(id: Long, uploadedAt: Long)

    // ── Raw data ──

    @Insert
    suspend fun insertSamples(samples: List<CaptureSample>)

    @Insert
    suspend fun insertLocations(locations: List<CaptureLocation>)

    /**
     * One page of samples ordered by address and time (keyset pagination, so it stays fast on
     * large sessions). Start with `afterAddress = ""`, `afterTime = 0`, `afterId = 0` and pass the
     * last row of the previous page afterwards.
     */
    @Query(
        """
        SELECT id, timestampMillis, addressHash, rssi, isBonded, companyId, serviceUuids, payloadType
        FROM capture_sample
        WHERE sessionId = :sessionId AND (
            addressHash > :afterAddress OR
            (addressHash = :afterAddress AND (timestampMillis > :afterTime OR (timestampMillis = :afterTime AND id > :afterId)))
        )
        ORDER BY addressHash, timestampMillis, id
        LIMIT :limit
        """
    )
    suspend fun samplePage(sessionId: Long, afterAddress: String, afterTime: Long, afterId: Long, limit: Int): List<SampleRow>

    /** Full sample rows in insertion order, one page after [afterId] (for the debug upload). */
    @Query("SELECT * FROM capture_sample WHERE sessionId = :sessionId AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun fullSamplePage(sessionId: Long, afterId: Long, limit: Int): List<CaptureSample>

    @Query("SELECT * FROM capture_location WHERE sessionId = :sessionId ORDER BY timestampMillis")
    suspend fun locations(sessionId: Long): List<CaptureLocation>

    @Query(
        """
        SELECT addressHash, MAX(matchedFilters) AS matchedFilters, MAX(companyId) AS companyId,
               MAX(serviceUuids) AS serviceUuids, COUNT(*) AS sampleCount,
               MIN(timestampMillis) AS firstSeen, MAX(timestampMillis) AS lastSeen
        FROM capture_sample WHERE sessionId = :sessionId GROUP BY addressHash
        """
    )
    suspend fun addressSummaries(sessionId: Long): List<AddressSummary>

    @Query("DELETE FROM capture_sample WHERE sessionId = :sessionId")
    suspend fun deleteSamples(sessionId: Long)

    @Query("DELETE FROM capture_location WHERE sessionId = :sessionId")
    suspend fun deleteLocations(sessionId: Long)

    // ── Findings ──

    @Insert
    suspend fun insertFindings(findings: List<CaptureFinding>)

    @Query("DELETE FROM capture_finding WHERE sessionId = :sessionId")
    suspend fun deleteFindings(sessionId: Long)

    @Query("SELECT * FROM capture_finding WHERE sessionId = :sessionId ORDER BY firstSeen")
    suspend fun findings(sessionId: Long): List<CaptureFinding>
}
