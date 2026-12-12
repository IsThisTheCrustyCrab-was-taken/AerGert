package de.seemoo.at_tracking_detection

import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.seemoo.at_tracking_detection.detection.BackgroundBluetoothScanner
import de.seemoo.at_tracking_detection.detection.LocationProvider
import de.seemoo.at_tracking_detection.detection.LocationRequester
import de.seemoo.at_tracking_detection.detection.PhantomTracker
import de.seemoo.at_tracking_detection.util.SharedPrefs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real BLE scan and app repositories; only location availability/delay is controlled. */
@RunWith(AndroidJUnit4::class)
class ScanBluetoothWorkerTest {
    private val app get() = requireNotNull(ATTrackingDetectionApplication.getCurrentApp())
    private lateinit var originalProvider: LocationProvider
    private lateinit var provider: TestLocationProvider
    private var originalLocation = true
    private var originalDisabled = false
    private var originalLowPower = false

    @Before fun prepareScanner() {
        assertFalse("Never participate in the study", SharedPrefs.shareData)
        app.useFixedPhantomSource()
        // An immediate scan scheduled by a preceding UI test can still be finishing.
        val deadline = SystemClock.elapsedRealtime() + 40_000
        while (SharedPrefs.isScanningInBackground && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100)
        }
        assertFalse("Previous background scan did not finish", SharedPrefs.isScanningInBackground)
        originalProvider = app.locationProvider
        originalLocation = SharedPrefs.useLocationInTrackingDetection
        originalDisabled = SharedPrefs.deactivateBackgroundScanning
        originalLowPower = SharedPrefs.useLowPowerBLEScan
        SharedPrefs.useLocationInTrackingDetection = true
        SharedPrefs.deactivateBackgroundScanning = false
        SharedPrefs.useLowPowerBLEScan = false
        provider = TestLocationProvider(app.getSystemService(LocationManager::class.java))
        app.locationProvider = provider
    }

    @After fun restoreScanner() {
        if (::provider.isInitialized) provider.cancel()
        if (::originalProvider.isInitialized) {
            app.locationProvider = originalProvider
            SharedPrefs.useLocationInTrackingDetection = originalLocation
            SharedPrefs.deactivateBackgroundScanning = originalDisabled
            SharedPrefs.useLowPowerBLEScan = originalLowPower
        }
        assertFalse(SharedPrefs.shareData)
    }

    private fun scanAndAssert(hasLocation: Boolean) = runBlocking {
        val beforeIds = app.scanRepository.allScans.map { it.scanId }.toSet()
        val result = BackgroundBluetoothScanner.scanInBackground(startedFrom = "InstrumentationTest")
        assertFalse(result.failed)
        val scan = app.scanRepository.allScans.single { it.scanId !in beforeIds }
        assertNotNull(scan.endDate)
        assertFalse(scan.isManual)
        assertTrue("Accepted background scan must reach the phantom recorder", scan.phantomRecorded)
        val beacon = app.beaconRepository.getDeviceBeacons(PHANTOM_ADDRESS)
            .single { it.receivedAt == scan.endDate }
        if (hasLocation) {
            val saved = requireNotNull(app.locationRepository.getLocationWithId(requireNotNull(beacon.locationId)))
            assertEquals(52.4, saved.latitude, 0.00001)
            assertEquals(13.0, saved.longitude, 0.00001)
        } else {
            assertNull(beacon.locationId)
            assertNull(BackgroundBluetoothScanner.location)
        }
    }

    @Test fun testBluetoothScan() {
        provider.available = true
        scanAndAssert(hasLocation = true)
        assertEquals(1, provider.requests)
    }

    @Test fun testDelayedLocationBluetoothScan() {
        provider.available = true
        provider.delayMillis = 1000
        scanAndAssert(hasLocation = true)
        assertEquals(1, provider.requests)
    }

    @Test fun testLocationTimedOutScanBluetooth() {
        // Both the requested fix and fallback cache are unavailable, regardless of emulator GPS.
        scanAndAssert(hasLocation = false)
        assertEquals(1, provider.requests)
        assertTrue(provider.fallbacks > 0)
    }

    @Test fun testLocationNotAllowedInBackgroundScan() {
        provider.available = true
        SharedPrefs.useLocationInTrackingDetection = false
        scanAndAssert(hasLocation = false)
        assertEquals(0, provider.requests)
        assertEquals("Location disabled must also disable the fallback lookup", 0, provider.fallbacks)
    }
}

private class TestLocationProvider(manager: LocationManager) : LocationProvider(manager) {
    var available = false
    var delayMillis = 0L
    var requests = 0
    var fallbacks = 0
    private val handler = Handler(Looper.getMainLooper())

    private fun fix() = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = 52.4
        longitude = 13.0
        accuracy = 5f
        time = System.currentTimeMillis()
    }

    override fun lastKnownOrRequestLocationUpdates(
        locationRequester: LocationRequester, timeoutMillis: Long?
    ): Location? {
        requests++
        if (!available) return null
        if (delayMillis == 0L) return fix()
        handler.postDelayed({ locationRequester.receivedAccurateLocationUpdate(fix()) }, delayMillis)
        return null
    }

    override fun getLastLocation(checkRequirements: Boolean): Location? {
        fallbacks++
        return if (available) fix() else null
    }

    fun cancel() = handler.removeCallbacksAndMessages(null)
}
