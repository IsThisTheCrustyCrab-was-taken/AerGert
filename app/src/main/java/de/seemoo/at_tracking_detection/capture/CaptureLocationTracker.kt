package de.seemoo.at_tracking_detection.capture

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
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
 * In paranoid mode ([start] with `paranoid = true`) the goal is a position for every live upload
 * rather than a clean track:
 * - fixes arrive every [UPDATE_INTERVAL_MS] even when the phone does not move (no minimum distance),
 * - fixes of any accuracy are passed on ([DistanceAccumulator] still ignores inaccurate ones for the distance),
 * - both providers are subscribed even while disabled, so fixes start once location is switched on,
 * - approximate location permission is enough,
 * - [lastLocation] starts from the providers' last known position.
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

    /** Whether the running subscription uses the paranoid settings, see the class comment. */
    @Volatile
    var isParanoid = false
        private set

    /** Newest position seen, of any accuracy (including the last known one in paranoid mode); null if none yet. */
    @Volatile
    var lastLocation: Location? = null
        private set

    /**
     * Not a lambda: up to Android 10 (API 29) the provider and status callbacks are abstract, and a
     * lambda only implements [LocationListener.onLocationChanged]. Paranoid mode subscribes disabled
     * providers, which call [LocationListener.onProviderDisabled] right away (AbstractMethodError).
     */
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            remember(location)
            if (location.accuracy > maxAccuracyMeters && !isParanoid) return
            val added = accumulator.add(location.toTrackPoint())
            onFix(location, added)
        }

        override fun onProviderEnabled(provider: String) {
            Timber.d("Capture: $provider location enabled")
        }

        override fun onProviderDisabled(provider: String) {
            Timber.d("Capture: $provider location disabled")
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
            // Still called up to Android 9; see above
        }
    }

    /** Fine location, or in paranoid mode also approximate location. */
    fun hasPermission(paranoid: Boolean = false): Boolean =
        isGranted(Manifest.permission.ACCESS_FINE_LOCATION) ||
            (paranoid && isGranted(Manifest.permission.ACCESS_COARSE_LOCATION))

    @SuppressLint("MissingPermission")
    fun start(paranoid: Boolean = false) {
        isParanoid = paranoid
        if (!hasPermission(paranoid)) {
            Timber.w("Capture: no location permission, recording without distance")
            return
        }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { paranoid || locationManager.isProviderEnabled(it) }
        if (paranoid) {
            providers.mapNotNull { lastKnown(it) }.forEach(::remember)
            Timber.i("Capture: paranoid location tracking, last known position ${lastLocation?.let { "from ${it.provider}" } ?: "none"}")
        }
        val minDistance = if (paranoid) 0f else MIN_DISTANCE_METERS
        providers.forEach { provider ->
            try {
                locationManager.requestLocationUpdates(
                    provider, UPDATE_INTERVAL_MS, minDistance, listener, Looper.getMainLooper()
                )
            } catch (e: Exception) {
                // Paranoid mode: a provider that does not exist, or GPS with only approximate location before Android 12
                Timber.w("Capture: no location updates from $provider: ${e.message}")
            }
        }
    }

    fun stop() {
        locationManager.removeUpdates(listener)
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(provider: String): Location? = try {
        locationManager.getLastKnownLocation(provider)
    } catch (e: Exception) {
        null
    }

    private fun remember(location: Location) {
        val previous = lastLocation
        if (previous == null || location.time >= previous.time) lastLocation = location
    }

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun Location.toTrackPoint() = TrackPoint(time, latitude, longitude, accuracy.toDouble())

    private companion object {
        const val UPDATE_INTERVAL_MS = 5_000L
        const val MIN_DISTANCE_METERS = 10f
    }
}
