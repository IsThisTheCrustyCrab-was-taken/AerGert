package de.seemoo.at_tracking_detection.capture

import android.bluetooth.le.ScanResult
import android.os.SystemClock
import de.seemoo.at_tracking_detection.BuildConfig
import de.seemoo.at_tracking_detection.capture.data.CaptureSample

/** The parts of the running session a sample needs. Replaced as a whole on rollover. */
data class SessionContext(val sessionId: Long, val salt: String, val bondedAddresses: Set<String>)

/** Converts a raw [ScanResult] into a compact, hashed [CaptureSample]. */
object SampleFactory {

    private const val BLUETOOTH_BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    fun create(result: ScanResult, session: SessionContext, timestampMillis: Long = wallClockMillis(result.timestampNanos)): CaptureSample {
        val record = result.scanRecord
        val address = result.device.address

        // Main payload: manufacturer data if present, otherwise the first service data entry.
        val manufacturerData = record?.manufacturerSpecificData
        val companyId = if (manufacturerData != null && manufacturerData.size() > 0) manufacturerData.keyAt(0) else null
        val payload: ByteArray = companyId?.let { manufacturerData?.get(it) }
            ?: record?.serviceData?.values?.firstOrNull()
            ?: ByteArray(0)

        val uuids = (record?.serviceUuids.orEmpty() + record?.serviceData?.keys.orEmpty())
            .map { shortUuid(it.uuid.toString()) }
            .distinct()
            .sorted()

        return CaptureSample(
            sessionId = session.sessionId,
            timestampMillis = timestampMillis,
            addressHash = Hashing.hash(session.salt, address),
            rssi = result.rssi,
            txPower = result.txPower,
            isConnectable = result.isConnectable,
            isBonded = address in session.bondedAddresses,
            matchedFilters = CaptureFilters.matchingLabels(result),
            companyId = companyId,
            serviceUuids = uuids.joinToString(","),
            payloadType = payload.firstOrNull()?.toInt()?.and(0xFF),
            payloadLength = payload.size,
            payloadHash = Hashing.hash(session.salt, payload),
            rawAdvertisement = if (BuildConfig.DEBUG) record?.bytes else null,
        )
    }

    /** `ScanResult.timestampNanos` counts from boot; convert it to wall-clock milliseconds. */
    fun wallClockMillis(timestampNanos: Long): Long {
        val ageMillis = (SystemClock.elapsedRealtimeNanos() - timestampNanos) / 1_000_000L
        return System.currentTimeMillis() - ageMillis
    }

    /** "0000fef3-0000-1000-8000-00805f9b34fb" → "FEF3"; other UUIDs are kept in full. */
    private fun shortUuid(uuid: String): String {
        val lower = uuid.lowercase()
        return if (lower.startsWith("0000") && lower.endsWith(BLUETOOTH_BASE_UUID_SUFFIX)) {
            lower.substring(4, 8).uppercase()
        } else lower
    }
}
