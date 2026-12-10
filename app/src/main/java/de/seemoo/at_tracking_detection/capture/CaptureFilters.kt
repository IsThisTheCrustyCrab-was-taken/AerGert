package de.seemoo.at_tracking_detection.capture

import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.os.ParcelUuid
import de.seemoo.at_tracking_detection.database.models.device.types.Chipolo
import de.seemoo.at_tracking_detection.database.models.device.types.GoogleFindMyNetwork
import de.seemoo.at_tracking_detection.database.models.device.types.PebbleBee
import de.seemoo.at_tracking_detection.database.models.device.types.SamsungFindMyMobile
import de.seemoo.at_tracking_detection.database.models.device.types.SamsungTracker
import de.seemoo.at_tracking_detection.database.models.device.types.Tile

/**
 * One entry of the capture filter set.
 *
 * @property label short, stable name stored with every sample (see [CaptureFilters.matchingLabels]).
 * @property scanFilter the filter handed to the Bluetooth controller.
 */
data class CaptureFilter(val label: String, val scanFilter: ScanFilter)

/**
 * The broad filter set used by capture mode.
 *
 * Goal: see as many battery-powered devices as possible that could be carried as a tracker
 * (phones, wearables, finding-network tags), while still passing *some* filter to Android.
 * Without any filter Android stops delivering scan results while the screen is off.
 *
 * Notes:
 * - Filters are OR-ed: a result is delivered if it matches any entry.
 * - Bluetooth controllers only have a limited number of hardware filter slots (often ~16–32, varies
 *   per chip). Keep this list at roughly 20 entries or less, otherwise Android falls back to
 *   software filtering or fails the scan (check the `scanFailures` column of a session).
 * - The list is versioned. Bump [VERSION] whenever it changes; every session stores the version it
 *   was recorded with, so census results stay comparable. Tune it with the census protocol in
 *   `docs/capture-evaluation.md`.
 */
object CaptureFilters {

    /** Stored in every [de.seemoo.at_tracking_detection.capture.data.CaptureSession]. */
    const val VERSION = 1

    val all: List<CaptureFilter> = listOf(
        // ── Manufacturer specific data: matches any payload of that Bluetooth SIG company ID ──
        /** iPhones, iPads, Macs, Watches, AirPods, AirTags (Continuity + Find My). */
        manufacturer("apple", 0x004C),
        /** Galaxy phones, Buds and Watches. */
        manufacturer("samsung", 0x0075),
        /** Windows PCs (Swift Pair, Connected Devices Platform). */
        manufacturer("microsoft", 0x0006),
        /** Google-branded devices (Pixel, Pixel Buds/Watch). */
        manufacturer("google", 0x00E0),
        /** Huawei / Honor phones and wearables. */
        manufacturer("huawei", 0x027D),
        /** Xiaomi phones and wearables. */
        manufacturer("xiaomi", 0x038F),
        /** Garmin watches and fitness devices. */
        manufacturer("garmin", 0x0087),

        // ── Service data: matches any payload for that 16-bit service UUID ──
        /** Google Nearby / Quick Share, advertised by many Android phones. */
        serviceData("google_nearby", uuid16(0xFEF3)),
        /** Google Fast Pair, mostly earbuds and other accessories. */
        serviceData("fast_pair", uuid16(0xFE2C)),
        /** Google Find Hub (FMDN) trackers and Eddystone beacons. */
        serviceData("google_fmdn", GoogleFindMyNetwork.offlineFindingServiceUUID),
        /** Samsung SmartTags (Samsung Find network). */
        serviceData("samsung_tag", SamsungTracker.offlineFindingServiceUUID),
        /** Tile trackers. */
        serviceData("tile", Tile.offlineFindingServiceUUID),
        /** Xiaomi MiBeacon (Xiaomi IoT devices and wearables). */
        serviceData("xiaomi_mibeacon", uuid16(0xFE95)),
        /** IETF DULT standard for unwanted-tracking detection (cross-vendor trackers). */
        serviceData("dult", uuid16(0xFCB2)),

        // ── Service UUID list ──
        /** Samsung Find My Mobile offline finding (Galaxy phones and watches). */
        serviceUuid("samsung_find_my_mobile", SamsungFindMyMobile.offlineFindingServiceUUID),
        /** Chipolo trackers. */
        serviceUuid("chipolo", Chipolo.offlineFindingServiceUUID),
        /** Pebblebee trackers. */
        serviceUuid("pebblebee", PebbleBee.offlineFindingServiceUUID),
    )

    /** The plain [ScanFilter]s to pass to `BluetoothLeScanner.startScan`. */
    val scanFilters: List<ScanFilter> get() = all.map { it.scanFilter }

    /**
     * Labels of *all* filters that match [result], comma separated, or an empty string.
     * We store all matches (not just the first) so the census can compute each filter's
     * unique contribution.
     */
    fun matchingLabels(result: ScanResult): String =
        all.filter { it.scanFilter.matches(result) }.joinToString(",") { it.label }

    /** Builds the full 128-bit UUID of a 16-bit Bluetooth SIG service UUID. */
    fun uuid16(shortUuid: Int): ParcelUuid =
        ParcelUuid.fromString(String.format("0000%04X-0000-1000-8000-00805F9B34FB", shortUuid))

    private fun manufacturer(label: String, companyId: Int) = CaptureFilter(
        label,
        // An empty data array matches every payload of this company ID.
        ScanFilter.Builder().setManufacturerData(companyId, byteArrayOf()).build()
    )

    private fun serviceData(label: String, uuid: ParcelUuid) = CaptureFilter(
        label,
        ScanFilter.Builder().setServiceData(uuid, byteArrayOf()).build()
    )

    private fun serviceUuid(label: String, uuid: ParcelUuid) = CaptureFilter(
        label,
        ScanFilter.Builder().setServiceUuid(uuid).build()
    )
}
