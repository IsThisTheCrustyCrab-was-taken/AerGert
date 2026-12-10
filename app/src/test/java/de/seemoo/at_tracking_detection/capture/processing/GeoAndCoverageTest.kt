package de.seemoo.at_tracking_detection.capture.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DistanceAccumulatorTest {

    @Test
    fun `GPS jitter while standing still adds almost nothing`() {
        val accumulator = DistanceAccumulator()
        // ±5 m noise around one point, accuracy 10 m.
        (0 until 100).forEach { i ->
            val offset = if (i % 2 == 0) 0.00004 else -0.00004
            accumulator.add(TrackPoint(i * 5_000L, 52.0 + offset, 13.0, 10.0))
        }
        assertTrue("jitter added ${accumulator.totalMeters} m", accumulator.totalMeters < 20.0)
    }

    @Test
    fun `driving in a straight line is measured correctly`() {
        val accumulator = DistanceAccumulator()
        // 1 km north in 10 m steps (latitude: ~111 km per degree).
        (0..100).forEach { i -> accumulator.add(TrackPoint(i * 1_000L, 52.0 + i * 10 / 111_000.0, 13.0, 5.0)) }
        assertEquals(1_000.0, accumulator.totalMeters, 15.0)
    }

    @Test
    fun `inaccurate fixes are ignored`() {
        val accumulator = DistanceAccumulator(maxAccuracyMeters = 50.0)
        accumulator.add(TrackPoint(0, 52.0, 13.0, 5.0))
        accumulator.add(TrackPoint(1, 52.1, 13.0, 500.0)) // 11 km jump, but 500 m accuracy
        assertEquals(0.0, accumulator.totalMeters, 0.0)
    }
}

class FilterCoverageTest {

    private fun address(hash: String, filters: List<String>, companyId: Int? = null, durationMs: Long = 10_000) =
        CensusAddress(hash, filters, companyId, "", firstSeen = 0, lastSeen = durationMs)

    @Test
    fun `coverage, unique hits and uncovered identifiers are reported`() {
        val addresses = listOf(
            address("a", listOf("apple"), 0x004C),
            address("b", listOf("apple", "dult"), 0x004C),
            address("c", listOf("samsung"), 0x0075),
            address("d", emptyList(), 0x0499),
        )

        val report = FilterCoverage.compute(addresses, listOf("apple", "samsung", "dult"))

        assertEquals(4, report.totalAddresses)
        assertEquals(3, report.coveredAddresses)
        assertEquals(0.75, report.addressCoverage, 1e-9)
        val apple = report.perFilter.first { it.label == "apple" }
        assertEquals(2, apple.hits)
        assertEquals(1, apple.uniqueHits) // "b" is also covered by dult
        assertEquals(0, report.perFilter.first { it.label == "dult" }.uniqueHits)
        assertEquals("company 0x0499" to 1, report.topUncovered.single())
    }

    @Test
    fun `long-lived addresses weigh more in time weighted coverage`() {
        val addresses = listOf(
            address("covered", listOf("apple"), durationMs = 90_000),
            address("uncovered", emptyList(), durationMs = 10_000),
        )
        val report = FilterCoverage.compute(addresses, listOf("apple"))
        assertEquals(0.5, report.addressCoverage, 1e-9)
        assertEquals(0.9, report.timeWeightedCoverage, 1e-9)
    }
}
