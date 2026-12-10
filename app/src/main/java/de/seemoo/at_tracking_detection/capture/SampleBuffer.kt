package de.seemoo.at_tracking_detection.capture

import de.seemoo.at_tracking_detection.capture.data.CaptureLocation
import de.seemoo.at_tracking_detection.capture.data.CaptureSample

/**
 * Collects samples and locations between two database flushes.
 *
 * Scan callbacks can arrive many times per second per device. We keep at most one sample per
 * address and [sampleIntervalMs], which is plenty for linking and presence, and write the buffer
 * in one batch on every flush. The decision is made on the raw address *before* the sample is
 * built, so dropped results cost no hashing. Raw addresses only live in memory here and are
 * never written to disk.
 *
 * Thread-safe: the scanner and the flush loop run on different threads.
 */
class SampleBuffer(private val sampleIntervalMs: Long) {

    private val samples = mutableListOf<CaptureSample>()
    private val locations = mutableListOf<CaptureLocation>()

    /** Time of the last kept sample per (session, raw address). */
    private val lastKept = HashMap<Pair<Long, String>, Long>()

    /**
     * Keeps the sample built by [create] unless [address] was kept less than [sampleIntervalMs]
     * before [timestampMillis]. Returns whether it was kept.
     */
    @Synchronized
    fun offer(sessionId: Long, address: String, timestampMillis: Long, create: () -> CaptureSample): Boolean {
        val key = sessionId to address
        val previous = lastKept[key]
        if (previous != null && timestampMillis - previous < sampleIntervalMs) return false
        lastKept[key] = timestampMillis
        samples += create()
        return true
    }

    @Synchronized
    fun offer(location: CaptureLocation) {
        locations += location
    }

    /** Returns and clears everything collected since the last call. */
    @Synchronized
    fun drain(): Pair<List<CaptureSample>, List<CaptureLocation>> {
        val result = samples.toList() to locations.toList()
        samples.clear()
        locations.clear()
        return result
    }

    /** Forgets downsampling state of old sessions so the map does not grow forever. */
    @Synchronized
    fun forgetSessionsOtherThan(sessionId: Long) {
        lastKept.keys.removeAll { it.first != sessionId }
    }
}
