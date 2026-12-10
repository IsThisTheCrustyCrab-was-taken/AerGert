package de.seemoo.at_tracking_detection.capture.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Synthetic scenarios for [CaptureProcessor]. Times are in milliseconds from 0.
 * The user drives north at 20 m/s (72 km/h) unless a test says otherwise.
 */
class CaptureProcessorTest {

    private val params = ProcessingParams()
    private val apple = deviceClassOf(0x004C, "", 0x10)

    // ── Scenario builders ──

    /** A track with a fix every 5 s, moving [speed] m/s north. */
    private fun track(durationMs: Long, speed: Double = 20.0): List<TrackPoint> =
        (0..durationMs step 5_000).map { t ->
            TrackPoint(t, 52.0 + (speed * t / 1000.0) / 111_000.0, 13.0, accuracyMeters = 8.0)
        }

    /** One address sending every second from [from] to [to] with a slightly varying RSSI. */
    private fun address(
        hash: String, from: Long, to: Long, rssi: Int = -60,
        deviceClass: String = apple, bonded: Boolean = false,
    ): List<ProcessorSample> = (from..to step 1_000).mapIndexed { i, t ->
        ProcessorSample(t, hash, rssi + (i % 3) - 1, bonded, deviceClass)
    }

    /** A phone that rotates its address every [rotationMs], the new one appearing 1 s later. */
    private fun rotatingPhone(
        prefix: String, durationMs: Long, rotationMs: Long = 15 * MINUTE, rssi: Int = -60,
    ): List<ProcessorSample> = (0 until durationMs step rotationMs).mapIndexed { i, start ->
        val end = minOf(start + rotationMs - 1_000, durationMs)
        address("$prefix$i", start, end, rssi)
    }.flatten()

    private fun run(samples: List<ProcessorSample>, track: List<TrackPoint>): ProcessingResult {
        val builder = SightingBuilder(params)
        samples.sortedWith(compareBy({ it.addressHash }, { it.timestampMillis })).forEach(builder::add)
        return CaptureProcessor(params).process(builder.build(), track)
    }

    // ── Tests ──

    @Test
    fun `rotating phone that follows a 40 km drive is found as one chain`() {
        val duration = 34 * MINUTE // ≈ 40 km at 72 km/h
        val result = run(rotatingPhone("phone", duration), track(duration))

        assertEquals(1, result.findings.size)
        val finding = result.findings.single()
        assertEquals(2, finding.linkedRotations)
        assertTrue("distance ${finding.distanceMeters}", finding.distanceMeters > 38_000)
        assertTrue("presence ${finding.presenceRatio}", finding.presenceRatio > 0.95)
    }

    @Test
    fun `devices passing by are not findings`() {
        val duration = 40 * MINUTE
        // A new car next to us for 20 s every minute, never handing over to each other.
        val passing = (0 until duration step MINUTE).mapIndexed { i, start ->
            address("car$i", start, start + 20_000, rssi = -70 - (i % 10))
        }.flatten()

        val result = run(passing, track(duration))

        assertTrue(result.findings.isEmpty())
        assertEquals(0, result.linkedRotations)
    }

    @Test
    fun `neighbour while the user stands still is not a finding`() {
        val duration = 60 * MINUTE
        val result = run(rotatingPhone("neighbour", duration), track(duration, speed = 0.0))

        assertTrue(result.findings.isEmpty())
    }

    @Test
    fun `two phones rotating at the same moment are not linked`() {
        val duration = 30 * MINUTE
        val samples = rotatingPhone("a", duration, rssi = -60) + rotatingPhone("b", duration, rssi = -62)

        val result = run(samples, track(duration))

        // Both new addresses have two fitting predecessors, so neither handover is linked.
        assertEquals(0, result.linkedRotations)
        assertEquals(2, result.ambiguousLinks)
        assertTrue(result.findings.isEmpty())
    }

    @Test
    fun `handover with a very different signal strength is not linked`() {
        val duration = 30 * MINUTE
        val samples = address("old", 0, 15 * MINUTE - 1_000, rssi = -55) +
            address("new", 15 * MINUTE, duration, rssi = -85)

        val result = run(samples, track(duration))

        assertEquals(0, result.linkedRotations)
        assertEquals(2, result.chainCount)
    }

    @Test
    fun `paired devices of the user are ignored`() {
        val duration = 40 * MINUTE
        val watch = address("watch", 0, duration, bonded = true)

        val result = run(watch, track(duration))

        assertEquals(0, result.sightingCount)
        assertTrue(result.findings.isEmpty())
    }

    @Test
    fun `addresses of different device classes are never linked`() {
        val duration = 30 * MINUTE
        val samples = address("old", 0, 15 * MINUTE - 1_000) +
            address("new", 15 * MINUTE, duration, deviceClass = deviceClassOf(0x0075, "", 0x42))

        val result = run(samples, track(duration))

        assertEquals(0, result.linkedRotations)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
