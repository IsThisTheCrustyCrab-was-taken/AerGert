package de.seemoo.at_tracking_detection

import de.seemoo.at_tracking_detection.database.models.device.DeviceType
import de.seemoo.at_tracking_detection.detection.PhantomTracker
import de.seemoo.at_tracking_detection.detection.PhantomTrackerSource
import de.seemoo.at_tracking_detection.detection.PhantomTrackerSpec

/** The demo server's classic answer: one AirTag. */
internal object FixedPhantomSource : PhantomTrackerSource() {
    override suspend fun fetch() = listOf(PhantomTrackerSpec(DeviceType.AIRTAG))
}

internal val PHANTOM_ADDRESS = PhantomTracker.addressFor(DeviceType.AIRTAG, "")

/** Lets the real app record phantoms without a demo server. */
internal fun ATTrackingDetectionApplication.useFixedPhantomSource() {
    phantomTracker.source = FixedPhantomSource
}
