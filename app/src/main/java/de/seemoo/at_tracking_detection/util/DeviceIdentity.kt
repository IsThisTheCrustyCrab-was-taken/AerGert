package de.seemoo.at_tracking_detection.util

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication

/**
 * Identifies this phone to our server, without asking the user for anything. Every request uses
 * the same [deviceId]: capture sessions, live scans, phantom trackers, messages and app usage, so
 * the server sees one device per phone (`docs/api/capture-upload-api.yaml`, *Device identity*).
 */
object DeviceIdentity {

    /**
     * `Settings.Secure.ANDROID_ID`: 16 hex characters, the same for this phone across reinstalls
     * and cleared app data. It only changes with a factory reset, and it differs between apps
     * signed with different keys (so debug and release builds have different IDs).
     * Falls back to [installationId] if Android does not provide one.
     */
    @SuppressLint("HardwareIds") // Intended: a stable ID for our own phones
    fun deviceId(context: Context = ATTrackingDetectionApplication.getAppContext()): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: installationId

    /**
     * The phone's name from Settings > About phone > Device name (also shown over Bluetooth), e.g.
     * "Alex's Pixel". Readable without a permission. Falls back to the model name.
     */
    fun deviceName(context: Context = ATTrackingDetectionApplication.getAppContext()): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: Build.MODEL

    /**
     * Random UUID of this installation, created on first use; new after a reinstall or cleared app
     * data. Was the `deviceId` before the switch to [deviceId]; now only sent in the capture
     * session header, so the server can match earlier uploads to the phone.
     */
    val installationId: String get() = SharedPrefs.installationId
}
