package de.seemoo.at_tracking_detection.capture.processing

/** One stored sample, reduced to what processing needs. */
data class ProcessorSample(
    val timestampMillis: Long,
    val addressHash: String,
    val rssi: Int,
    val isBonded: Boolean,
    /** Kind of device/advertisement; only addresses of the same class can be linked. See [deviceClassOf]. */
    val deviceClass: String,
)

/**
 * Builds the device class used for linking: company ID, service UUIDs and payload type
 * (for Apple the Continuity message type). A phone keeps these when it rotates its address.
 */
fun deviceClassOf(companyId: Int?, serviceUuids: String, payloadType: Int?): String =
    "${companyId ?: "-"}|$serviceUuids|${payloadType ?: "-"}"

/** Everything we know about one address, condensed. */
data class Sighting(
    val addressHash: String,
    val deviceClass: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val sampleCount: Int,
    /** Time covered by samples, counting gaps up to [ProcessingParams.presenceGapMs]. */
    val presentMs: Long,
    val meanRssi: Double,
    /** Mean RSSI during the first [ProcessingParams.handoverRssiWindowMs]. */
    val headRssi: Double,
    /** Mean RSSI during the last [ProcessingParams.handoverRssiWindowMs]. */
    val tailRssi: Double,
    /** True if this address belongs to one of the user's paired devices. */
    val isBonded: Boolean,
)

/**
 * Turns a stream of samples into [Sighting]s, one per address.
 *
 * Samples must arrive sorted by address and then by time (that's how the database pages them).
 * Only one address is held in memory at a time, so this works for sessions of any size.
 */
class SightingBuilder(private val params: ProcessingParams) {

    private val finished = mutableListOf<Sighting>()
    private var current: Accumulator? = null

    fun add(sample: ProcessorSample) {
        val acc = current
        if (acc == null || acc.addressHash != sample.addressHash) {
            acc?.let { finished += it.toSighting() }
            current = Accumulator(sample.addressHash, sample.timestampMillis, params)
        }
        current!!.add(sample)
    }

    fun build(): List<Sighting> {
        current?.let { finished += it.toSighting() }
        current = null
        return finished.toList()
    }

    /** Running statistics for a single address. */
    private class Accumulator(val addressHash: String, val firstSeen: Long, val params: ProcessingParams) {
        var lastSeen = firstSeen
        var count = 0
        var rssiSum = 0L
        var presentMs = 0L
        var headSum = 0L
        var headCount = 0
        var isBonded = false
        val classCounts = mutableMapOf<String, Int>()
        /** Samples of the most recent window, to compute [Sighting.tailRssi]. */
        val tail = ArrayDeque<Pair<Long, Int>>()

        fun add(sample: ProcessorSample) {
            val gap = sample.timestampMillis - lastSeen
            if (count > 0 && gap <= params.presenceGapMs) presentMs += gap
            lastSeen = sample.timestampMillis
            count++
            rssiSum += sample.rssi
            isBonded = isBonded || sample.isBonded
            classCounts.merge(sample.deviceClass, 1, Int::plus)

            if (sample.timestampMillis - firstSeen <= params.handoverRssiWindowMs) {
                headSum += sample.rssi
                headCount++
            }
            tail.addLast(sample.timestampMillis to sample.rssi)
            while (tail.first().first < sample.timestampMillis - params.handoverRssiWindowMs) tail.removeFirst()
        }

        fun toSighting() = Sighting(
            addressHash = addressHash,
            // An address can show different payload types; the most frequent one describes it best.
            deviceClass = classCounts.maxByOrNull { it.value }!!.key,
            firstSeen = firstSeen,
            lastSeen = lastSeen,
            sampleCount = count,
            presentMs = presentMs,
            meanRssi = rssiSum.toDouble() / count,
            headRssi = headSum.toDouble() / headCount,
            tailRssi = tail.sumOf { it.second }.toDouble() / tail.size,
            isBonded = isBonded,
        )
    }
}
