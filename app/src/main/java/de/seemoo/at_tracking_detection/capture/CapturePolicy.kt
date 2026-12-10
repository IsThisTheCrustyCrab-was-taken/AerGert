package de.seemoo.at_tracking_detection.capture

import java.util.concurrent.TimeUnit

/** Why a capture session was closed. Stored as text in the session row. */
enum class EndReason {
    /** The session ran for [CapturePolicy.maxSessionDurationMs]. */
    DURATION,

    /** The user travelled [CapturePolicy.maxSessionDistanceMeters]. */
    DISTANCE,

    /** The session wrote [CapturePolicy.maxSessionBytes] to the database. */
    SIZE,

    /** The user stopped capture mode (or the service was destroyed). */
    STOPPED,
}

/** A snapshot of the running session, used to decide whether to roll over. */
data class SessionStats(
    val startedAtMillis: Long,
    val distanceMeters: Double,
    val bytesWritten: Long,
)

/** Minimal view of a session for deciding which raw data to delete first. */
data class StoredSession(
    val id: Long,
    val startedAtMillis: Long,
    val processedAtMillis: Long?,
    val rawDeleted: Boolean,
    /** Debug upload is on and this session's raw data was not uploaded yet. */
    val awaitingUpload: Boolean = false,
)

/**
 * All tunable limits of capture mode in one place.
 *
 * A session is closed and handed to processing as soon as **one** of the session limits is hit;
 * a new session starts right away so capture continues without gaps.
 */
data class CapturePolicy(
    /** Close a session after this much time. */
    val maxSessionDurationMs: Long = TimeUnit.HOURS.toMillis(2),
    /** Close a session after the user travelled this far. */
    val maxSessionDistanceMeters: Double = 50_000.0,
    /** Close a session after it grew the database by this many bytes. */
    val maxSessionBytes: Long = 100L * MB,
    /** Hard cap for all raw capture data. Oldest raw data is deleted first. */
    val storageCapBytes: Long = 500L * MB,
    /** Raw samples and locations are deleted this long after a session was processed. */
    val rawRetentionMs: Long = TimeUnit.HOURS.toMillis(48),
    /** At most one stored sample per address in this interval (downsampling). */
    val sampleIntervalMs: Long = 1_000,
    /** How often buffered samples are written and the limits are checked. */
    val flushIntervalMs: Long = 5_000,
) {

    /** Returns the reason to close the running session now, or null to keep going. */
    fun endReason(stats: SessionStats, nowMillis: Long): EndReason? = when {
        nowMillis - stats.startedAtMillis >= maxSessionDurationMs -> EndReason.DURATION
        stats.distanceMeters >= maxSessionDistanceMeters -> EndReason.DISTANCE
        stats.bytesWritten >= maxSessionBytes -> EndReason.SIZE
        else -> null
    }

    /**
     * Order in which sessions give up their raw data when the storage cap is exceeded:
     * processed sessions first (their results are already saved), then unprocessed ones,
     * oldest first within each group. Within processed sessions, those still waiting for the
     * debug upload go last. The running session is never evicted.
     */
    fun evictionOrder(sessions: List<StoredSession>, runningSessionId: Long?): List<StoredSession> =
        sessions
            .filter { !it.rawDeleted && it.id != runningSessionId }
            .sortedWith(
                compareBy<StoredSession> { it.processedAtMillis == null }
                    .thenBy { it.awaitingUpload }
                    .thenBy { it.startedAtMillis }
            )

    /** Sessions whose raw data is past the retention period. Sessions awaiting the debug upload are kept. */
    fun expiredSessions(sessions: List<StoredSession>, nowMillis: Long): List<StoredSession> =
        sessions.filter { session ->
            val processedAt = session.processedAtMillis
            !session.rawDeleted && !session.awaitingUpload &&
                processedAt != null && nowMillis - processedAt >= rawRetentionMs
        }

    companion object {
        const val MB = 1024L * 1024L
    }
}
