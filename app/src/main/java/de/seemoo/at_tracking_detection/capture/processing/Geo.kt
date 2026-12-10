package de.seemoo.at_tracking_detection.capture.processing

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One location fix of the user. Pure Kotlin so it can be used in JVM tests. */
data class TrackPoint(
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double,
)

object Geo {
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /** Great-circle distance between two points in meters. */
    fun distanceMeters(a: TrackPoint, b: TrackPoint): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(h))
    }
}

/**
 * Sums up the distance the user travelled while ignoring GPS jitter.
 *
 * It keeps an *anchor* point and only counts a step once the user moved further away from the
 * anchor than the accuracy of either fix. Standing still therefore adds (almost) nothing, while
 * slow movement is not lost: the distance is counted once it adds up beyond the noise.
 */
class DistanceAccumulator(private val maxAccuracyMeters: Double = 50.0) {

    var totalMeters: Double = 0.0
        private set

    private var anchor: TrackPoint? = null

    /** Adds a fix and returns the distance it contributed (0 if it was ignored). */
    fun add(point: TrackPoint): Double {
        if (point.accuracyMeters > maxAccuracyMeters) return 0.0
        val current = anchor ?: run {
            anchor = point
            return 0.0
        }
        val step = Geo.distanceMeters(current, point)
        if (step < max(current.accuracyMeters, point.accuracyMeters)) return 0.0
        totalMeters += step
        anchor = point
        return step
    }

    companion object {
        /** Distance travelled between [fromMillis] and [toMillis] along [track] (sorted by time). */
        fun distanceBetween(track: List<TrackPoint>, fromMillis: Long, toMillis: Long, maxAccuracyMeters: Double): Double {
            val accumulator = DistanceAccumulator(maxAccuracyMeters)
            track.asSequence()
                .filter { it.timestampMillis in fromMillis..toMillis }
                .forEach { accumulator.add(it) }
            return accumulator.totalMeters
        }
    }
}
