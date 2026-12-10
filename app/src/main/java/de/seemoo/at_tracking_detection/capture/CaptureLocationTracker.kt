package de.seemoo.at_tracking_detection.capture

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import de.seemoo.at_tracking_detection.capture.processing.DistanceAccumulator
import de.seemoo.at_tracking_detection.capture.processing.TrackPoint
import timber.log.Timber

/**
 * Follows the user's location while capture mode runs and adds up the travelled distance.
 *
 * Uses the platform [LocationManager] (the app ships without Google Play Services): GPS as the main
 * source plus the network provider as a fallback indoors. Fixes worse than [maxAccuracyMeters] are
 * dropped. The existing `LocationProvider` only does one-shot requests, so capture mode has its own
 * continuous subscription.
 *
 * @param onFix called for every accepted fix together with the distance it added.
 */
class CaptureLocationTracker(
    private val context: Context,
    private val maxAccuracyMeters: Double = 50.0,
    private val onFix: (location: Location, addedMeters: Double) -> Unit,
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val accumulator = DistanceAccumulator(maxAccuracyMeters)

    private val listener = LocationListener { location ->
        if (location.accuracy > maxAccuracyMeters) return@LocationListener
        val added = accumulator.add(location.toTrackPoint())
        onFix(location, added)
    }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasPermission()) {
            Timber.w("Capture: no location permission, recording without distance")
            return
        }
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { locationManager.isProviderEnabled(it) }
            .forEach { provider ->
                locationManager.requestLocationUpdates(
                    provider, UPDATE_INTERVAL_MS, MIN_DISTANCE_METERS, listener, Looper.getMainLooper()
                )
            }
    }

    fun stop() {
        locationManager.removeUpdates(listener)
    }

    private fun Location.toTrackPoint() = TrackPoint(time, latitude, longitude, accuracy.toDouble())

    private companion object {
        const val UPDATE_INTERVAL_MS = 5_000L
        const val MIN_DISTANCE_METERS = 10f
    }
}
