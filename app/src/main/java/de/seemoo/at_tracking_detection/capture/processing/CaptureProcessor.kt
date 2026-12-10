package de.seemoo.at_tracking_detection.capture.processing

import kotlin.math.abs

/** A sequence of addresses that we believe belong to the same physical device. */
data class Chain(
    val sightings: List<Sighting>,
    /** Handovers into this chain that were skipped because several candidates fit. */
    val ambiguousLinks: Int,
) {
    val firstSeen: Long get() = sightings.first().firstSeen
    val lastSeen: Long get() = sightings.last().lastSeen
    val durationMs: Long get() = lastSeen - firstSeen
}

/** Result for one chain, whether or not it became a finding. */
data class ChainSummary(
    val addressHashes: List<String>,
    val deviceClass: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val distanceMeters: Double,
    val presenceRatio: Double,
    val linkedRotations: Int,
    val ambiguousLinks: Int,
    val meanRssi: Double,
)

data class ProcessingResult(
    /** Chains that moved with the user (see [ProcessingParams] for the criteria). */
    val findings: List<ChainSummary>,
    val sightingCount: Int,
    val chainCount: Int,
    val linkedRotations: Int,
    val ambiguousLinks: Int,
)

/**
 * Finds devices that moved together with the user, even if they rotate their Bluetooth address.
 *
 * Steps:
 * 1. [link]: join addresses into chains when one address disappears and a new address of the
 *    same device class appears at the same moment with a similar signal strength.
 * 2. [summarize]: per chain, measure how long it was around, how much of that time it was
 *    actually received, and how far the user travelled meanwhile.
 * 3. [isFinding]: keep chains that stayed with the user over distance and time.
 *
 * Pure Kotlin and deterministic, so it can be tested and re-run offline with other [params].
 */
class CaptureProcessor(private val params: ProcessingParams) {

    fun process(sightings: List<Sighting>, track: List<TrackPoint>): ProcessingResult {
        // The user's own paired devices are always "with" the user and never interesting.
        val candidates = sightings.filterNot { it.isBonded }
        val chains = link(candidates)
        val sortedTrack = track.sortedBy { it.timestampMillis }
        val summaries = chains.map { summarize(it, sortedTrack) }
        return ProcessingResult(
            findings = summaries.filter { isFinding(it) },
            sightingCount = candidates.size,
            chainCount = chains.size,
            linkedRotations = summaries.sumOf { it.linkedRotations },
            ambiguousLinks = summaries.sumOf { it.ambiguousLinks },
        )
    }

    /**
     * Links each sighting to the one address that handed over to it, if exactly one fits.
     * When several addresses fit (e.g. two phones rotated at the same moment) we do not guess,
     * we start a new chain and count the link as ambiguous.
     */
    fun link(sightings: List<Sighting>): List<Chain> {
        val predecessor = mutableMapOf<Sighting, Sighting>()
        val hasSuccessor = mutableSetOf<Sighting>()
        val ambiguous = mutableMapOf<Sighting, Int>()

        // Only sightings of the same class can be linked; within a class sort by end time
        // so all possible predecessors of a sighting can be found quickly.
        val byClassSortedByEnd = sightings.groupBy { it.deviceClass }
            .mapValues { (_, list) -> list.sortedBy { it.lastSeen } }

        for (next in sightings.sortedBy { it.firstSeen }) {
            val sameClass = byClassSortedByEnd.getValue(next.deviceClass)
            val fitting = possiblePredecessors(next, sameClass)
            when {
                fitting.isEmpty() -> Unit
                fitting.size == 1 && fitting[0] !in hasSuccessor -> {
                    predecessor[next] = fitting[0]
                    hasSuccessor += fitting[0]
                }
                else -> ambiguous[next] = 1
            }
        }

        // Every sighting without a predecessor starts a chain; follow the links from there.
        val successor = predecessor.entries.associate { (next, previous) -> previous to next }
        return sightings.filter { it !in predecessor }.map { start ->
            val members = generateSequence(start) { successor[it] }.toList()
            Chain(members, members.sumOf { ambiguous[it] ?: 0 })
        }
    }

    /** Sightings that ended right when [next] started and sounded the same. */
    private fun possiblePredecessors(next: Sighting, sameClassSortedByEnd: List<Sighting>): List<Sighting> {
        val earliestEnd = next.firstSeen - params.maxHandoverGapMs
        val latestEnd = next.firstSeen + params.maxHandoverOverlapMs
        val startIndex = sameClassSortedByEnd.binarySearchFirstEndAtOrAfter(earliestEnd)
        val result = mutableListOf<Sighting>()
        for (i in startIndex until sameClassSortedByEnd.size) {
            val previous = sameClassSortedByEnd[i]
            if (previous.lastSeen > latestEnd) break
            val handsOver = previous !== next &&
                previous.firstSeen < next.firstSeen &&
                previous.lastSeen < next.lastSeen &&
                abs(previous.tailRssi - next.headRssi) <= params.maxHandoverRssiDeltaDb
            if (handsOver) result += previous
        }
        return result
    }

    /** Measures time, presence and distance of a chain. */
    fun summarize(chain: Chain, sortedTrack: List<TrackPoint>): ChainSummary {
        val sightings = chain.sightings
        val handoverPresence = sightings.zipWithNext().sumOf { (previous, next) ->
            val gap = next.firstSeen - previous.lastSeen
            if (gap in 0..params.presenceGapMs) gap else 0L
        }
        val presentMs = sightings.sumOf { it.presentMs } + handoverPresence
        val presenceRatio = if (chain.durationMs > 0) {
            (presentMs.toDouble() / chain.durationMs).coerceAtMost(1.0)
        } else 0.0
        val totalSamples = sightings.sumOf { it.sampleCount }

        return ChainSummary(
            addressHashes = sightings.map { it.addressHash },
            deviceClass = sightings.first().deviceClass,
            firstSeen = chain.firstSeen,
            lastSeen = chain.lastSeen,
            distanceMeters = DistanceAccumulator.distanceBetween(
                sortedTrack, chain.firstSeen, chain.lastSeen, params.maxLocationAccuracyMeters
            ),
            presenceRatio = presenceRatio,
            linkedRotations = sightings.size - 1,
            ambiguousLinks = chain.ambiguousLinks,
            meanRssi = sightings.sumOf { it.meanRssi * it.sampleCount } / totalSamples,
        )
    }

    fun isFinding(summary: ChainSummary): Boolean =
        summary.distanceMeters >= params.minDistanceMeters &&
            summary.lastSeen - summary.firstSeen >= params.minDurationMs &&
            summary.presenceRatio >= params.minPresenceRatio

    /** Index of the first sighting whose `lastSeen` is >= [time] (list sorted by `lastSeen`). */
    private fun List<Sighting>.binarySearchFirstEndAtOrAfter(time: Long): Int {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (this[mid].lastSeen < time) low = mid + 1 else high = mid
        }
        return low
    }
}
