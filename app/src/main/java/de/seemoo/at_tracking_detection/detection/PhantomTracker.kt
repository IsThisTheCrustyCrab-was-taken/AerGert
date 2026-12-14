package de.seemoo.at_tracking_detection.detection

import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.seemoo.at_tracking_detection.database.AppDatabase
import de.seemoo.at_tracking_detection.database.models.Beacon
import de.seemoo.at_tracking_detection.database.models.Scan
import de.seemoo.at_tracking_detection.database.models.device.BaseDevice
import de.seemoo.at_tracking_detection.database.models.device.DeviceType
import de.seemoo.at_tracking_detection.database.repository.BeaconRepository
import de.seemoo.at_tracking_detection.database.repository.DeviceRepository
import de.seemoo.at_tracking_detection.util.DeviceIdentity
import de.seemoo.at_tracking_detection.util.SharedPrefs
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import de.seemoo.at_tracking_detection.server.ServerClient
import de.seemoo.at_tracking_detection.server.ServerConfig

/** One tracker the demo server wants this phone to "see" (an entry of `GET v1/devices/{deviceId}/trackers`). */
data class PhantomTrackerSpec(
    val type: DeviceType,
    /** Server-chosen identity; the same `type` + `id` is the same device across scans. */
    val id: String = "",
    val rssi: Int = PhantomTracker.DEFAULT_RSSI,
    /** Optional display name, replaces the type's default name in the app. */
    val name: String? = null,
) {
    val address: String get() = PhantomTracker.addressFor(type, id)
    val uniqueId: String get() = UUID.nameUUIDFromBytes("phantom:${type.name}:$id".toByteArray()).toString()
}

/** Asks the demo server which phantom trackers to record. [ServerConfig] server and token, [DeviceIdentity] device ID. */
open class PhantomTrackerSource @Inject constructor() {
    /** The current list, or null if no server is configured or it did not answer. */
    open suspend fun fetch(): List<PhantomTrackerSpec>? = withContext(Dispatchers.IO) {
        if (!ServerConfig.isConfigured) return@withContext null
        val body = ServerClient.fromConfig().trackers(DeviceIdentity.deviceId())
            ?: return@withContext null
        try {
            PhantomTracker.parseTrackers(body)
        } catch (e: RuntimeException) {
            Timber.w(e, "Phantom trackers: unreadable response")
            null
        }
    }
}

/**
 * Records one observation of every tracker the demo server lists, per persisted, completed,
 * platform-accepted scan. Whether a tracker shows up at all is decided on the server.
 */
class PhantomTracker @Inject constructor(
    private val database: AppDatabase,
    private val devices: DeviceRepository,
    private val beacons: BeaconRepository,
    /** Replaceable so instrumented tests can run the real app without a demo server. */
    @set:VisibleForTesting internal var source: PhantomTrackerSource,
) {
    suspend fun recordScan(scan: Scan, started: Boolean, failed: Boolean, locationId: Int?) {
        val observedAt = scan.endDate ?: return
        if (!started || failed || scan.scanId <= 0) return
        // Skip the request for scans that are gone or already handled; re-checked in the transaction.
        if (database.scanDao().scanWithId(scan.scanId)?.phantomRecorded != false) return
        val trackers = source.fetch() ?: return
        // Easter egg: the map plays Bad Apple!! while the newest list has one (no answer: unchanged).
        SharedPrefs.badAppleInRange = trackers.any { it.type == DeviceType.BAD_APPLE }
        if (trackers.isEmpty()) return
        database.withTransaction {
            // Read the durable marker inside the same transaction as the observations.
            val persisted = database.scanDao().scanWithId(scan.scanId) ?: return@withTransaction
            if (persisted.phantomRecorded) return@withTransaction
            trackers.forEach { record(it, observedAt, locationId) }
            persisted.phantomRecorded = true
            database.scanDao().update(persisted)
        }
        Timber.d("Phantom trackers recorded: ${trackers.joinToString { it.type.name }}")
        // The existing TrackingDetectorWorker evaluates evidence and sends/deduplicates alerts.
    }

    /**
     * The server's current list, only to show it (manual scan screen, at scan start). Records
     * nothing and changes no state; sightings still come from [recordScan] when the scan ends.
     */
    suspend fun preview(): List<PhantomTrackerSpec>? = source.fetch()

    private suspend fun record(tracker: PhantomTrackerSpec, observedAt: java.time.LocalDateTime, locationId: Int?) {
        val address = tracker.address
        val device = devices.getDevice(address)
        if (device == null) {
            devices.insert(BaseDevice(
                address = address, ignore = false, connectable = false, payloadData = null,
                firstDiscovery = observedAt, lastSeen = observedAt, deviceType = tracker.type,
            ).copy(uniqueId = tracker.uniqueId, name = tracker.name))
        } else if (observedAt > device.lastSeen || (tracker.name != null && tracker.name != device.name)) {
            if (observedAt > device.lastSeen) device.lastSeen = observedAt
            if (tracker.name != null) device.name = tracker.name
            devices.update(device)
        }
        beacons.insert(Beacon(observedAt, tracker.rssi, address, locationId, null, null, "OFFLINE"))
    }

    companion object {
        /** Locally administered prefix of every phantom address ("\u0002CT"). */
        const val ADDRESS_PREFIX = "02:43:54:"

        /**
         * SQL `LIKE` pattern for phantom addresses. Queries that feed the UI use it, so the app only
         * shows trackers from the server; local detections are still stored and processed as before.
         */
        const val ADDRESS_LIKE = "$ADDRESS_PREFIX%"
        const val DEFAULT_RSSI = -65

        fun isPhantom(address: String?): Boolean = address?.startsWith(ADDRESS_PREFIX) == true

        /** CTF rule: only phantom trackers may raise tracking warnings. */
        fun allowsTrackingWarning(address: String?): Boolean = isPhantom(address)

        /** Stable Bluetooth-style address for a server tracker: prefix + 3 bytes of SHA-256 over type and id. */
        fun addressFor(type: DeviceType, id: String): String {
            val hash = MessageDigest.getInstance("SHA-256").digest("${type.name}:$id".toByteArray())
            return ADDRESS_PREFIX + (0 until 3).joinToString(":") { "%02X".format(hash[it]) }
        }

        /**
         * Parses the `/trackers` response: a JSON array of `{type, id?, rssi?, name?}`. `type` is a
         * [DeviceType] name, case-insensitive. Entries with an unknown type are skipped.
         */
        fun parseTrackers(json: String): List<PhantomTrackerSpec> =
            JsonParser.parseString(json).asJsonArray.mapNotNull { element ->
                val entry = element as? JsonObject ?: return@mapNotNull null
                val typeName = entry.string("type")?.trim()?.uppercase()
                val type = DeviceType.entries.firstOrNull { it.name == typeName }
                if (type == null) {
                    Timber.w("Phantom trackers: skipping unknown type $typeName")
                    return@mapNotNull null
                }
                PhantomTrackerSpec(
                    type = type,
                    id = entry.string("id") ?: "",
                    rssi = entry.get("rssi")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
                        ?: DEFAULT_RSSI,
                    name = entry.string("name")?.takeIf { it.isNotBlank() },
                )
            }.distinctBy { it.address }

        private fun JsonObject.string(key: String): String? =
            get(key)?.takeIf { it.isJsonPrimitive }?.asString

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
