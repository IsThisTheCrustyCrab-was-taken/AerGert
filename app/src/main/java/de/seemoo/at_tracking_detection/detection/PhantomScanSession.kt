package de.seemoo.at_tracking_detection.detection

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.database.models.Scan
import de.seemoo.at_tracking_detection.database.repository.ScanRepository
import java.time.LocalDateTime
import java.time.Duration

/** One platform scan attempt. Result count never controls eligibility. */
internal class PhantomScanSession(
    private val manual: Boolean,
    private val mode: Int,
) {
    private val start = LocalDateTime.now()
    @Volatile private var accepted = false
    @Volatile private var failed = false
    private var finished = false

    fun started() { accepted = true }
    fun failed() { failed = true }

    @Synchronized
    private fun claim(): Boolean {
        if (finished) return false
        finished = true
        return accepted && !failed
    }

    suspend fun finish(
        scans: ScanRepository,
        recorder: PhantomTracker,
        completedScan: Scan? = null,
        saveLocation: suspend (LocalDateTime) -> Int?,
    ): Boolean {
        if (!claim()) return false
        val end = LocalDateTime.now()
        val scan = completedScan ?: Scan(start, manual, mode).copy(
            endDate = end, duration = Duration.between(start, end).seconds.toInt(),
            noDevicesFound = 0,
        )
        val persisted = if (scan.scanId > 0) scan else scan.copy(scanId = scans.insert(scan).toInt())
        recorder.recordScan(persisted, true, false, saveLocation(requireNotNull(persisted.endDate)))
        return true
    }

    suspend fun finish(location: Location?, completedScan: Scan? = null) {
        val app = ATTrackingDetectionApplication.getCurrentApp() ?: return
        val recorded = finish(app.scanRepository, app.phantomTracker, completedScan) { end ->
            val fix = PhantomTracker.currentLocation(
                location,
                SharedLocation.enabled(),
                System.currentTimeMillis(),
            )
            if (fix == null) null else BackgroundBluetoothScanner.saveLocation(
                latitude = fix.latitude, longitude = fix.longitude, altitude = fix.altitude,
                discoveryDate = end, accuracy = fix.accuracy,
            ).first?.locationId
        }
        if (recorded) {
            app.backgroundWorkScheduler.scheduleTrackingDetector()
            de.seemoo.at_tracking_detection.notifications.ServerMessages.check(app)
        }
    }

    private object SharedLocation {
        fun enabled() = de.seemoo.at_tracking_detection.util.SharedPrefs.useLocationInTrackingDetection &&
            ContextCompat.checkSelfPermission(ATTrackingDetectionApplication.getAppContext(),
                Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            LocationProvider.isLocationTurnedOn()
    }
}
