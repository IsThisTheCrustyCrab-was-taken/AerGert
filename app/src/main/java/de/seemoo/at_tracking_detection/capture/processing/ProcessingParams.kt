package de.seemoo.at_tracking_detection.capture.processing

import java.util.concurrent.TimeUnit

/**
 * All thresholds of [CaptureProcessor] in one place. The evaluation protocol sweeps over these
 * values offline, so keep every tunable number here instead of inline in the algorithm.
 */
data class ProcessingParams(
    // ── Linking rotating addresses ──
    /** The old address may disappear at most this long before the new one appears. */
    val maxHandoverGapMs: Long = 3_000,
    /** The old address may still be seen at most this long after the new one appeared. */
    val maxHandoverOverlapMs: Long = 1_000,
    /** Maximum difference between the RSSI at the end of the old and the start of the new address. */
    val maxHandoverRssiDeltaDb: Double = 8.0,
    /** RSSI "at the end"/"at the start" is averaged over this window. */
    val handoverRssiWindowMs: Long = 30_000,

    // ── Presence ──
    /** Gaps between two samples up to this length still count as "present". */
    val presenceGapMs: Long = 30_000,

    // ── Classification: a chain is a finding when all three hold ──
    /** The user must have travelled at least this far while the device was around. */
    val minDistanceMeters: Double = 5_000.0,
    /** The device must have been around for at least this long. */
    val minDurationMs: Long = TimeUnit.MINUTES.toMillis(20),
    /** Share of that time in which the device was actually received. */
    val minPresenceRatio: Double = 0.8,

    // ── Location ──
    /** Location fixes less accurate than this are ignored for distances. */
    val maxLocationAccuracyMeters: Double = 50.0,
)
