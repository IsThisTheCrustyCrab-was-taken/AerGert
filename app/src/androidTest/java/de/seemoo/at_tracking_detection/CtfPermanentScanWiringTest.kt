package de.seemoo.at_tracking_detection

import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.seemoo.at_tracking_detection.detection.PermanentBluetoothScanner
import de.seemoo.at_tracking_detection.detection.PhantomTracker
import de.seemoo.at_tracking_detection.util.SharedPrefs
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CtfPermanentScanWiringTest {
    @Test fun realPendingIntentScanRecordsOneObservationWhenWindowCloses() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val app = requireNotNull(ATTrackingDetectionApplication.getCurrentApp())
        assertFalse(SharedPrefs.shareData)
        assertFalse("Enable background scanning for this device validation",
            SharedPrefs.deactivateBackgroundScanning)
        val previousIds = app.scanRepository.allScans.map { it.scanId }.toSet()
        val previousBeacons = app.beaconRepository.getDeviceBeacons(PhantomTracker.ADDRESS).size
        try {
            PermanentBluetoothScanner.scan()
            SystemClock.sleep(1500)
        } finally {
            PermanentBluetoothScanner.stopPermanentScan()
        }
        val deadline = SystemClock.elapsedRealtime() + 10_000
        fun recorded() = app.scanRepository.allScans.filter {
            it.scanId !in previousIds && !it.isManual && it.phantomRecorded
        }
        while (recorded().isEmpty() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertEquals("Accepted permanent window must record once, including an empty window",
            1, recorded().size)
        val scan = recorded().single()
        assertNotNull(scan.endDate)
        val beacon = app.beaconRepository.getDeviceBeacons(PhantomTracker.ADDRESS)
            .single { it.receivedAt == scan.endDate }
        assertEquals(previousBeacons + 1,
            app.beaconRepository.getDeviceBeacons(PhantomTracker.ADDRESS).size)
        // A second stop must not create another observation/window.
        PermanentBluetoothScanner.stopPermanentScan()
        SystemClock.sleep(500)
        assertEquals(1, recorded().size)
        assertEquals(scan.endDate, beacon.receivedAt)
        assertFalse(SharedPrefs.shareData)
    }
}
