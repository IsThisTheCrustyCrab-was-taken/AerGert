package de.seemoo.at_tracking_detection.capture.deploy

import android.content.Context
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.BuildConfig
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfig.Keys
import de.seemoo.at_tracking_detection.util.SharedPrefs
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.Properties

/** Loads the [DeployConfig] of this phone and applies its one-time settings. */
object DeployConfigStore {

    /** Same name as the build-time file; lives in the app's private `files/` directory. */
    const val DEVICE_FILE_NAME = "deploy.properties"
    /** Name before the rename; still read (with a warning) when there is no [DEVICE_FILE_NAME]. */
    private const val LEGACY_DEVICE_FILE_NAME = "capture_deploy.properties"

    @Volatile
    private var cached: DeployConfig? = null

    /** The configuration loaded at app start (loads it now if [load] was not called yet). */
    val current: DeployConfig
        get() = cached ?: load(ATTrackingDetectionApplication.getAppContext())

    /**
     * Reads build-time values and the device file. Release builds only get the server for the app
     * usage upload and paranoid mode at build time (see app/build.gradle) and never read the device file.
     */
    fun load(context: Context): DeployConfig {
        val config = if (BuildConfig.DEBUG) {
            DeployConfig.resolve(buildTimeValues(), readDeviceFile(context))
        } else {
            DeployConfig.resolve(buildTimeValues(), emptyMap())
        }
        config.warnings.forEach { Timber.w("Deploy config: $it") }
        Timber.i(
            "Deploy config: server=${config.serverUrl.ifEmpty { "-" }}, upload=${config.uploadEnabled}, " +
                "appUsageUpload=${config.appUsageUploadEnabled}, paranoid=${config.paranoidMode}, " +
                "autostart=${config.captureAutoStart}, skipOnboarding=${config.skipOnboarding}, " +
                "label=${config.deviceLabel.ifEmpty { "-" }}"
        )
        cached = config
        return config
    }

    /**
     * Applies the settings that only make sense once (switch capture on, skip onboarding), once per
     * [DeployConfig.fingerprint]. Afterwards the phone's own settings win again until the
     * configuration changes, so stopping capture by hand is not undone by the next app start.
     * @return true if the configuration changed since it was last applied
     */
    fun applyOnce(config: DeployConfig): Boolean {
        if (SharedPrefs.deployConfigApplied == config.fingerprint) return false
        if (config.skipOnboarding) {
            SharedPrefs.onBoardingCompleted = true
            SharedPrefs.showOnboarding = false
        }
        if (config.captureAutoStart) SharedPrefs.captureModeEnabled = true
        SharedPrefs.deployConfigApplied = config.fingerprint
        Timber.i("Deploy config applied (autostart=${config.captureAutoStart}, skipOnboarding=${config.skipOnboarding})")
        return true
    }

    fun deviceFile(context: Context) = File(context.filesDir, DEVICE_FILE_NAME)

    private fun buildTimeValues(): Map<String, String> = mapOf(
        Keys.SERVER_URL to BuildConfig.SERVER_URL,
        Keys.SERVER_TOKEN to BuildConfig.SERVER_TOKEN,
        Keys.UPLOAD_ENABLED to BuildConfig.CAPTURE_UPLOAD_ENABLED,
        Keys.APP_USAGE_UPLOAD_ENABLED to BuildConfig.APP_USAGE_UPLOAD_ENABLED,
        Keys.AUTOSTART to BuildConfig.CAPTURE_AUTOSTART,
        Keys.SKIP_ONBOARDING to BuildConfig.CAPTURE_SKIP_ONBOARDING,
        Keys.PARANOID_MODE to BuildConfig.PARANOID_MODE,
    )

    private fun readDeviceFile(context: Context): Map<String, String> {
        val file = deviceFile(context)
        if (file.isFile) return readDeviceFile(file)
        val legacy = File(context.filesDir, LEGACY_DEVICE_FILE_NAME)
        if (!legacy.isFile) return emptyMap()
        Timber.w("Deploy config: reading ${legacy.name}, rename it to $DEVICE_FILE_NAME")
        return readDeviceFile(legacy)
    }

    private fun readDeviceFile(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return try {
            val properties = Properties().apply { file.reader().use { load(it) } }
            properties.stringPropertyNames().associateWith { properties.getProperty(it) }
        } catch (e: IOException) {
            Timber.w(e, "Deploy config: could not read ${file.path}")
            emptyMap()
        } catch (e: IllegalArgumentException) {
            Timber.w(e, "Deploy config: malformed ${file.path}")
            emptyMap()
        }
    }
}
