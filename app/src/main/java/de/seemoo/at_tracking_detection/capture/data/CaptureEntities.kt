package de.seemoo.at_tracking_detection.capture.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Tables of the capture database. All times are epoch milliseconds (wall clock).
 * Addresses and payloads are stored as salted hashes, see capture/Hashing.kt.
 */

/** One continuous recording. Closed when a [de.seemoo.at_tracking_detection.capture.CapturePolicy] limit is hit. */
@Entity(tableName = "capture_session")
data class CaptureSession(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
    /** Name of a [de.seemoo.at_tracking_detection.capture.EndReason], null while running. */
    val endReason: String? = null,
    /** Census sessions scan without filters (screen must stay on). */
    val isCensus: Boolean,
    val filterSetVersion: Int,
    /** Salt for all hashes of this session, hex encoded. Never leaves the device. */
    val salt: String,
    val distanceMeters: Double = 0.0,
    val sampleCount: Long = 0,
    /** Bytes the database grew by during this session (approximation). */
    val bytesWritten: Long = 0,
    /** Comma separated `onScanFailed` error codes, for diagnosing filter-slot problems. */
    val scanFailures: String = "",
    val batteryStart: Int? = null,
    val batteryEnd: Int? = null,
    val processedAt: Long? = null,
    val findingCount: Int? = null,
    /** True once samples and locations were deleted (retention or storage cap). */
    val rawDeleted: Boolean = false,
    /** When the raw data was uploaded to the debug server (debug builds only), see capture/upload. */
    val uploadedAt: Long? = null,
)

/** One received advertisement (downsampled to at most one per address and second). */
@Entity(
    tableName = "capture_sample",
    foreignKeys = [ForeignKey(
        entity = CaptureSession::class,
        parentColumns = ["id"],
        childColumns = ["sessionId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["sessionId", "addressHash", "timestampMillis"])],
)
data class CaptureSample(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val timestampMillis: Long,
    val addressHash: String,
    val rssi: Int,
    val txPower: Int,
    val isConnectable: Boolean,
    /** The address belongs to a device paired with this phone (the user's own device). */
    val isBonded: Boolean,
    /** Labels of all matching capture filters, comma separated, empty if none matched. */
    val matchedFilters: String,
    /** Bluetooth SIG company ID of the manufacturer data, if any. */
    val companyId: Int?,
    /** 16-bit service UUIDs (service list + service data), comma separated, e.g. "FEF3,FE2C". */
    val serviceUuids: String,
    /** First byte of the main payload (for Apple: the Continuity message type). */
    val payloadType: Int?,
    val payloadLength: Int,
    val payloadHash: String,
    /** Full advertisement bytes. Only filled in debug builds, for research. */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val rawAdvertisement: ByteArray? = null,
) {
    // Rows are identified by their id; this also avoids comparing the byte array by reference.
    override fun equals(other: Any?): Boolean = other is CaptureSample && other.id == id
    override fun hashCode(): Int = id.hashCode()
}

/** One accepted location fix of the user. */
@Entity(
    tableName = "capture_location",
    foreignKeys = [ForeignKey(
        entity = CaptureSession::class,
        parentColumns = ["id"],
        childColumns = ["sessionId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["sessionId", "timestampMillis"])],
)
data class CaptureLocation(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val speedMetersPerSecond: Float?,
)

/** A chain of (possibly rotating) addresses that moved with the user. Kept after raw data is deleted. */
@Entity(
    tableName = "capture_finding",
    foreignKeys = [ForeignKey(
        entity = CaptureSession::class,
        parentColumns = ["id"],
        childColumns = ["sessionId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["sessionId"])],
)
data class CaptureFinding(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    /** Address hashes of the chain in order, comma separated. */
    val addressHashes: String,
    val deviceClass: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val distanceMeters: Double,
    val presenceRatio: Double,
    val linkedRotations: Int,
    val ambiguousLinks: Int,
    val meanRssi: Double,
)

/** Light projection of [CaptureSample] used while processing (keeps memory low). */
data class SampleRow(
    val id: Long,
    val timestampMillis: Long,
    val addressHash: String,
    val rssi: Int,
    val isBonded: Boolean,
    val companyId: Int?,
    val serviceUuids: String,
    val payloadType: Int?,
)

/** Per-address summary used by the filter coverage report. */
data class AddressSummary(
    val addressHash: String,
    val matchedFilters: String,
    val companyId: Int?,
    val serviceUuids: String,
    val sampleCount: Int,
    val firstSeen: Long,
    val lastSeen: Long,
)
