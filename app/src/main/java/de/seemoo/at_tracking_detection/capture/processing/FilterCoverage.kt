package de.seemoo.at_tracking_detection.capture.processing

/** One address seen during a census session. */
data class CensusAddress(
    val addressHash: String,
    /** Labels of all capture filters that matched this address (empty = not covered). */
    val matchedFilters: List<String>,
    val companyId: Int?,
    val serviceUuids: String,
    val firstSeen: Long,
    val lastSeen: Long,
)

data class FilterStats(
    val label: String,
    /** Addresses this filter matched. */
    val hits: Int,
    /** Addresses *only* this filter matched, i.e. what we lose when we drop it. */
    val uniqueHits: Int,
)

data class CoverageReport(
    val totalAddresses: Int,
    val coveredAddresses: Int,
    /** Share of addresses matched by at least one filter. */
    val addressCoverage: Double,
    /** Same, but each address weighted by how long it was around (long-lived devices matter more). */
    val timeWeightedCoverage: Double,
    val perFilter: List<FilterStats>,
    /** Most frequent identifiers among uncovered addresses: candidates for the next filter version. */
    val topUncovered: List<Pair<String, Int>>,
) {
    fun toText(): String = buildString {
        appendLine("Addresses: $totalAddresses, covered: $coveredAddresses")
        appendLine("Coverage: %.1f %% (time weighted %.1f %%)".format(addressCoverage * 100, timeWeightedCoverage * 100))
        appendLine("Per filter (hits / unique):")
        perFilter.forEach { appendLine("  ${it.label}: ${it.hits} / ${it.uniqueHits}") }
        appendLine("Top uncovered:")
        topUncovered.forEach { (key, count) -> appendLine("  $key: $count") }
    }
}

/**
 * Evaluates the capture filters on a census session (recorded without filters).
 * Used by step A of the evaluation protocol in `docs/capture-evaluation.md`.
 */
object FilterCoverage {

    /** Minimum weight per address, so very short sightings still count a little. */
    private const val MIN_WEIGHT_MS = 1_000L

    fun compute(addresses: List<CensusAddress>, filterLabels: List<String>, topN: Int = 10): CoverageReport {
        val covered = addresses.filter { it.matchedFilters.isNotEmpty() }
        fun weight(a: CensusAddress) = maxOf(a.lastSeen - a.firstSeen, MIN_WEIGHT_MS).toDouble()
        val totalWeight = addresses.sumOf { weight(it) }

        val perFilter = filterLabels.map { label ->
            FilterStats(
                label = label,
                hits = addresses.count { label in it.matchedFilters },
                uniqueHits = addresses.count { it.matchedFilters == listOf(label) },
            )
        }

        val topUncovered = addresses
            .filter { it.matchedFilters.isEmpty() }
            .groupingBy { identifierOf(it) }
            .eachCount()
            .entries.sortedByDescending { it.value }
            .take(topN)
            .map { it.key to it.value }

        return CoverageReport(
            totalAddresses = addresses.size,
            coveredAddresses = covered.size,
            addressCoverage = if (addresses.isEmpty()) 0.0 else covered.size.toDouble() / addresses.size,
            timeWeightedCoverage = if (totalWeight == 0.0) 0.0 else covered.sumOf { weight(it) } / totalWeight,
            perFilter = perFilter,
            topUncovered = topUncovered,
        )
    }

    /** How an uncovered address would be described in a filter: company ID or service UUIDs. */
    private fun identifierOf(address: CensusAddress): String = when {
        address.companyId != null -> "company 0x%04X".format(address.companyId)
        address.serviceUuids.isNotEmpty() -> "service ${address.serviceUuids}"
        else -> "no identifier"
    }
}
