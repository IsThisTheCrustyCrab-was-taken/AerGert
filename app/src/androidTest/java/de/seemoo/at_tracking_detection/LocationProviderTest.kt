package de.seemoo.at_tracking_detection

import android.location.Location
import android.location.LocationManager
import androidx.core.content.getSystemService
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.seemoo.at_tracking_detection.detection.LocationProvider
import de.seemoo.at_tracking_detection.detection.LocationRequester
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class LocationProviderTest {
    private val locationManager get() =
        requireNotNull(ATTrackingDetectionApplication.getAppContext().getSystemService<LocationManager>())

    private fun requestLocation(): Location {
        val received = AtomicReference<Location?>()
        val ready = CountDownLatch(1)
        val provider = LocationProvider(locationManager)
        val immediate = provider.lastKnownOrRequestLocationUpdates(object : LocationRequester() {
            override fun receivedAccurateLocationUpdate(location: Location) {
                // Assertions belong on the test thread, never in a main-thread callback.
                received.set(location)
                ready.countDown()
            }
        }, 60_000)
        if (immediate != null) return immediate
        assertTrue("No location was returned before the request timeout", ready.await(65, TimeUnit.SECONDS))
        return requireNotNull(received.get())
    }

    @Test fun testGettingLocation() {
        val location = requestLocation()
        assertTrue(location.hasAccuracy())
        assertTrue(location.latitude in -90.0..90.0)
        assertTrue(location.longitude in -180.0..180.0)
    }

    @Test fun testGettingLocationPreSDK31() {
        val location = requestLocation()
        // Newer Android versions can legitimately return a fused or passive fix too.
        assertTrue("Location must come from a registered provider",
            location.provider in locationManager.allProviders)
    }
}
