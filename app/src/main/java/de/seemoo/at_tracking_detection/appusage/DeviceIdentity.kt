package de.seemoo.at_tracking_detection.appusage

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import de.seemoo.at_tracking_detection.util.SharedPrefs

/** Identifies this phone in the app usage upload, without asking the user for anything. */
object DeviceIdentity {

    /**
     * `Settings.Secure.ANDROID_ID`: 16 hex characters, the same for this phone across reinstalls
     * and cleared app data. It only changes with a factory reset, and it differs between apps
     * signed with different keys (so debug and release builds have different IDs).
     * Falls back to the random installation ID if Android does not provide one.
     */
    @SuppressLint("HardwareIds") // Intended: a stable ID for our own phones
    fun deviceId(context: Context): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: SharedPrefs.captureUploadDeviceId

    /**
     * The phone's name from Settings > About phone > Device name (also shown over Bluetooth), e.g.
     * "Alex's Pixel". Readable without a permission. Falls back to the model name.
     */
    fun deviceName(context: Context): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: Build.MODEL
}
