package de.seemoo.at_tracking_detection.detection

import android.os.Build
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfig
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore
import de.seemoo.at_tracking_detection.util.SharedPrefs
import timber.log.Timber

/**
 * Detection sensitivity for live demos: a phantom tracker warns on its first sighting, with no
 * minimum tracking time and no location requirement (see
 * [de.seemoo.at_tracking_detection.util.risk.RiskLevelEvaluator]), and the permanent scanner
 * ends a scan window, and so records a sighting, every [SCAN_WINDOW_MS].
 *
 * Only phantom trackers can raise warnings at all ([PhantomTracker.allowsTrackingWarning]), so
 * this cannot cause false alarms for real devices.
 *
 * Selectable in the settings like any other sensitivity, or locked on before deployment with
 * `PARANOID_MODE=true` in `deploy.properties` ([DeployConfig.paranoidMode]).
 */
object ParanoidMode {
    /** Value of [SharedPrefs.riskSensitivity] (preference `risk_sensitivity`). */
    const val SENSITIVITY = "paranoid"

    /** Minimum time between two warnings for the same tracker. */
    const val MINUTES_BETWEEN_NOTIFICATIONS: Long = 5

    /** Length of one permanent scan window in paranoid mode (normally 15 minutes). */
    const val SCAN_WINDOW_MS: Long = 30_000L

    val isActive: Boolean get() = SharedPrefs.riskSensitivity == SENSITIVITY

    /** Locked on by the deploy config: the settings cannot leave paranoid mode. */
    val isLocked: Boolean get() = DeployConfigStore.current.paranoidMode

    /**
     * Runs at every app start, before the permanent scanner starts: with `PARANOID_MODE=true`,
     * puts the sensitivity back to paranoid even if it was changed some other way.
     */
    fun enforce(config: DeployConfig) {
        if (!config.paranoidMode) return
        if (SharedPrefs.riskSensitivity != SENSITIVITY) {
            Timber.i("Paranoid mode locked by the deploy config")
            SharedPrefs.riskSensitivity = SENSITIVITY
        }
        requirePermanentScanner()
    }

    /**
     * Paranoid mode relies on the permanent scanner for sightings within seconds; it only exists
     * on Android 12+. Older phones fall back to the 15-minute background scans.
     */
    fun requirePermanentScanner() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !SharedPrefs.usePermanentBluetoothScanner) {
            SharedPrefs.usePermanentBluetoothScanner = true
        }
    }
}
