package de.seemoo.at_tracking_detection.detection

import androidx.room.withTransaction
import de.seemoo.at_tracking_detection.database.AppDatabase
import de.seemoo.at_tracking_detection.database.models.Beacon
import de.seemoo.at_tracking_detection.database.models.Scan
import de.seemoo.at_tracking_detection.database.models.device.BaseDevice
import de.seemoo.at_tracking_detection.database.models.device.DeviceType
import de.seemoo.at_tracking_detection.database.repository.BeaconRepository
import de.seemoo.at_tracking_detection.database.repository.DeviceRepository
import javax.inject.Inject

/** Records one observation per persisted, completed, platform-accepted scan. */
class PhantomTracker @Inject constructor(
    private val database: AppDatabase,
    private val devices: DeviceRepository,
    private val beacons: BeaconRepository,
) {
    suspend fun recordScan(scan: Scan, started: Boolean, failed: Boolean, locationId: Int?) {
        val observedAt = scan.endDate ?: return
        if (!started || failed || scan.scanId <= 0) return
        database.withTransaction {
            // Read the durable marker inside the same transaction as the observation.
            val persisted = database.scanDao().scanWithId(scan.scanId) ?: return@withTransaction
            if (persisted.phantomRecorded) return@withTransaction
            val device = devices.getDevice(ADDRESS)
            if (device == null) {
                devices.insert(BaseDevice(
                    address = ADDRESS, ignore = false, connectable = false, payloadData = null,
                    firstDiscovery = observedAt, lastSeen = observedAt, deviceType = DeviceType.AIRTAG,
                ).copy(uniqueId = "00000000-0000-4000-8000-024354460001"))
            } else if (observedAt > device.lastSeen) {
                device.lastSeen = observedAt
                devices.update(device)
            }
            beacons.insert(Beacon(observedAt, -65, ADDRESS, locationId, null, null, "OFFLINE"))
            persisted.phantomRecorded = true
            database.scanDao().update(persisted)
        }
        // The existing TrackingDetectorWorker evaluates evidence and sends/deduplicates alerts.
    }

    companion object {
        const val ADDRESS = "02:43:54:46:00:01"

        fun allowsTrackingWarning(address: String?): Boolean = address == ADDRESS

        internal fun currentLocation(
            location: android.location.Location?,
            enabled: Boolean,
            nowMillis: Long,
        ): android.location.Location? = location?.takeIf {
            enabled && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
                it.hasAccuracy() && it.accuracy in 0f..LocationProvider.MIN_ACCURACY_METER.toFloat() &&
                nowMillis - it.time in 0..LocationProvider.MAX_AGE_SECONDS * 1000
        }
    }
}
