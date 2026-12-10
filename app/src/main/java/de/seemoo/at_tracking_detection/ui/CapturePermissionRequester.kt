package de.seemoo.at_tracking_detection.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import de.seemoo.at_tracking_detection.R
import timber.log.Timber

/**
 * Asks for what capture mode needs beyond the app's base permissions (which onboarding enforces):
 *
 * - **Notifications** (Android 13+): shows the ongoing capture notification with its Stop button.
 * - **Background location** (Android 10+): without it Android refuses a location foreground service
 *   started from the background (Android 14+), so capture would not resume with location after a
 *   reboot or app update.
 * - **Battery optimisation exemption**: no Doze during long captures.
 *
 * On provisioned phones the script grants these over adb; otherwise this asks for the missing ones
 * once per app process while capture mode is on. Each step runs after the previous one finished, in
 * [Step] order, and re-checks the current state, so it also survives activity recreation mid-flow.
 * Denying is fine: capture still runs, just with the limitations above, and the next cold start asks
 * again.
 *
 * Construct it as an activity property: the result launchers must be registered before `onStart`.
 */
class CapturePermissionRequester(private val activity: ComponentActivity) {

    private enum class Step { NOTIFICATIONS, BACKGROUND_LOCATION, BATTERY_OPTIMIZATION }

    private val notificationLauncher =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Timber.i("Capture permissions: notifications granted=$granted")
            continueAfter(Step.NOTIFICATIONS)
        }

    private val backgroundLocationLauncher =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Timber.i("Capture permissions: background location granted=$granted")
            continueAfter(Step.BACKGROUND_LOCATION)
        }

    private val batteryLauncher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            Timber.i("Capture permissions: battery exemption=${isIgnoringBatteryOptimizations()}")
            continueAfter(Step.BATTERY_OPTIMIZATION)
        }

    /**
     * Starts asking for the missing items. Call while in the foreground with the base permissions
     * (fine location) granted: background location can only be requested on top of it.
     */
    fun requestMissing() {
        if (askedThisProcess) return
        if (missingSteps().isEmpty()) return
        askedThisProcess = true
        continueAfter(null)
    }

    private fun continueAfter(done: Step?) {
        val next = missingSteps().firstOrNull { done == null || it.ordinal > done.ordinal } ?: return
        Timber.i("Capture permissions: asking for $next")
        when (next) {
            Step.NOTIFICATIONS -> notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            Step.BACKGROUND_LOCATION -> explainBackgroundLocation()
            Step.BATTERY_OPTIMIZATION -> requestBatteryExemption()
        }
    }

    private fun missingSteps(): List<Step> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !isGranted(Manifest.permission.POST_NOTIFICATIONS)
        ) add(Step.NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            isGranted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        ) add(Step.BACKGROUND_LOCATION)
        if (!isIgnoringBatteryOptimizations()) add(Step.BATTERY_OPTIMIZATION)
    }

    /** On Android 11+ the request opens the app's location settings, so say what to pick first. */
    @SuppressLint("InlinedApi") // only reached on Android 10+, see missingSteps()
    private fun explainBackgroundLocation() {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.capture_permission_background_location_title)
            .setMessage(R.string.capture_permission_background_location_message)
            .setCancelable(false)
            .setPositiveButton(R.string.capture_permission_continue) { _, _ ->
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton(R.string.capture_permission_skip) { _, _ ->
                continueAfter(Step.BACKGROUND_LOCATION)
            }
            .show()
    }

    // The app qualifies for this request, see IgnoreBatteryOptimizationFragment.
    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData("package:${activity.packageName}".toUri())
        try {
            batteryLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            Timber.w(e, "Capture permissions: no battery optimisation dialog on this phone")
        }
    }

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    private fun isIgnoringBatteryOptimizations(): Boolean =
        (activity.getSystemService(PowerManager::class.java))
            ?.isIgnoringBatteryOptimizations(activity.packageName) ?: true

    companion object {
        /** Once per process, so leaving and re-entering the activity (e.g. via Settings) does not ask again. */
        @Volatile
        private var askedThisProcess = false
    }
}
