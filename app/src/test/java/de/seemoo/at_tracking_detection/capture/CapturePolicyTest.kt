package de.seemoo.at_tracking_detection.capture

import de.seemoo.at_tracking_detection.capture.data.CaptureSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePolicyTest {

    private val policy = CapturePolicy(
        maxSessionDurationMs = 1_000,
        maxSessionDistanceMeters = 100.0,
        maxSessionBytes = 10,
        rawRetentionMs = 500,
    )

    @Test
    fun `session keeps running below all limits`() {
        assertNull(policy.endReason(SessionStats(startedAtMillis = 0, distanceMeters = 99.0, bytesWritten = 9), nowMillis = 999))
    }

    @Test
    fun `each limit closes the session with its own reason`() {
        assertEquals(EndReason.DURATION, policy.endReason(SessionStats(0, 0.0, 0), nowMillis = 1_000))
        assertEquals(EndReason.DISTANCE, policy.endReason(SessionStats(0, 100.0, 0), nowMillis = 1))
        assertEquals(EndReason.SIZE, policy.endReason(SessionStats(0, 0.0, 10), nowMillis = 1))
    }

    @Test
    fun `eviction deletes processed sessions first, oldest first, never the running one`() {
        val sessions = listOf(
            StoredSession(id = 1, startedAtMillis = 100, processedAtMillis = null, rawDeleted = false),
            StoredSession(id = 2, startedAtMillis = 200, processedAtMillis = 300, rawDeleted = false),
            StoredSession(id = 3, startedAtMillis = 50, processedAtMillis = 60, rawDeleted = false),
            StoredSession(id = 4, startedAtMillis = 10, processedAtMillis = 20, rawDeleted = true),
            StoredSession(id = 5, startedAtMillis = 400, processedAtMillis = null, rawDeleted = false),
        )
        val order = policy.evictionOrder(sessions, runningSessionId = 5).map { it.id }
        assertEquals(listOf(3L, 2L, 1L), order)
    }

    @Test
    fun `raw data expires only after processing plus retention`() {
        val sessions = listOf(
            StoredSession(1, 0, processedAtMillis = 0, rawDeleted = false),     // expired
            StoredSession(2, 0, processedAtMillis = 900, rawDeleted = false),   // too recent
            StoredSession(3, 0, processedAtMillis = null, rawDeleted = false),  // not processed
            StoredSession(4, 0, processedAtMillis = 0, rawDeleted = true),      // already gone
        )
        assertEquals(listOf(1L), policy.expiredSessions(sessions, nowMillis = 1_000).map { it.id })
    }

    @Test
    fun `raw data awaiting the debug upload does not expire`() {
        val sessions = listOf(
            StoredSession(1, 0, processedAtMillis = 0, rawDeleted = false, awaitingUpload = true),
            StoredSession(2, 0, processedAtMillis = 0, rawDeleted = false, awaitingUpload = false),
        )
        assertEquals(listOf(2L), policy.expiredSessions(sessions, nowMillis = 1_000).map { it.id })
    }

    @Test
    fun `storage cap evicts uploaded sessions before those awaiting upload`() {
        val sessions = listOf(
            StoredSession(1, startedAtMillis = 10, processedAtMillis = 20, rawDeleted = false, awaitingUpload = true),
            StoredSession(2, startedAtMillis = 30, processedAtMillis = 40, rawDeleted = false, awaitingUpload = false),
            StoredSession(3, startedAtMillis = 5, processedAtMillis = null, rawDeleted = false, awaitingUpload = true),
        )
        assertEquals(listOf(2L, 1L, 3L), policy.evictionOrder(sessions, runningSessionId = null).map { it.id })
    }
}

class HashingTest {

    @Test
    fun `same value and salt give the same hash, other salts do not`() {
        val salt = Hashing.newSalt()
        val hash = Hashing.hash(salt, "AA:BB:CC:DD:EE:FF")
        assertEquals(hash, Hashing.hash(salt, "AA:BB:CC:DD:EE:FF"))
        assertNotEquals(hash, Hashing.hash(Hashing.newSalt(), "AA:BB:CC:DD:EE:FF"))
        assertEquals(16, hash.length)
    }
}

class SampleBufferTest {

    private fun sample(session: Long, time: Long) = CaptureSample(
        sessionId = session, timestampMillis = time, addressHash = "h", rssi = -60, txPower = 0,
        isConnectable = false, isBonded = false, matchedFilters = "", companyId = null,
        serviceUuids = "", payloadType = null, payloadLength = 0, payloadHash = "",
    )

    @Test
    fun `keeps at most one sample per address and interval`() {
        val buffer = SampleBuffer(sampleIntervalMs = 1_000)
        val kept = listOf(0L, 300, 999, 1_000, 1_500, 2_100).count { t ->
            buffer.offer(1, "AA", t) { sample(1, t) }
        }
        assertEquals(3, kept) // 0, 1000, 2100
        assertTrue(buffer.offer(1, "BB", 300) { sample(1, 300) }) // other address
        assertTrue(buffer.offer(2, "AA", 300) { sample(2, 300) }) // other session
        assertEquals(5, buffer.drain().first.size)
        assertTrue(buffer.drain().first.isEmpty())
    }

    @Test
    fun `dropped samples are never built`() {
        val buffer = SampleBuffer(sampleIntervalMs = 1_000)
        buffer.offer(1, "AA", 0) { sample(1, 0) }
        var built = false
        assertFalse(buffer.offer(1, "AA", 10) { built = true; sample(1, 10) })
        assertFalse(built)
    }
}
