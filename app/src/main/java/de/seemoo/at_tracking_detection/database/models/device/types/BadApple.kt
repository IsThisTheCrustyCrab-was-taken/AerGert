package de.seemoo.at_tracking_detection.database.models.device.types

import android.bluetooth.le.ScanFilter
import androidx.annotation.DrawableRes
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.R
import de.seemoo.at_tracking_detection.database.models.device.Device
import de.seemoo.at_tracking_detection.database.models.device.DeviceContext
import de.seemoo.at_tracking_detection.database.models.device.DeviceType

/**
 * Demo-only phantom device: never detected over Bluetooth (it is not in DeviceManager.devices), only
 * recorded when the demo server lists it (see PhantomTracker and docs/api/capture-upload-api.yaml).
 * Easter egg: while the last scan saw one, opening the map plays Bad Apple!! (DeviceMapFragment).
 */
class BadApple(val id: Int) : Device() {
    override val imageResource: Int
        @DrawableRes
        get() = R.drawable.ic_phantom_bad_apple

    override val defaultDeviceNameWithId: String
        get() = ATTrackingDetectionApplication.getAppContext().resources.getString(R.string.device_name_bad_apple)
            .format(id)

    override val deviceContext: DeviceContext
        get() = BadApple

    companion object : DeviceContext {
        /** Never registered with the scanner. */
        override val bluetoothFilter: ScanFilter
            get() = ScanFilter.Builder().build()

        override val deviceType: DeviceType
            get() = DeviceType.BAD_APPLE

        override val defaultDeviceName: String
            get() = ATTrackingDetectionApplication.getAppContext().resources.getString(R.string.bad_apple_default_name)

        override val statusByteDeviceType: UInt
            get() = 0u

        override val websiteManufacturer: String
            get() = "https://en.wikipedia.org/wiki/Bad_Apple!!"
    }
}
