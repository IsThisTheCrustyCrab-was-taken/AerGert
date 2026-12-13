package de.seemoo.at_tracking_detection.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import de.seemoo.at_tracking_detection.ui.CtfWarningDialogFragment
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.appusage.AppUsageLiveService
import de.seemoo.at_tracking_detection.ui.OnboardingActivity

class ATTDLifecycleCallbacks : Application.ActivityLifecycleCallbacks {
    lateinit var currentActivity: Activity

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        currentActivity = activity
    }

    override fun onActivityStarted(activity: Activity) {
        currentActivity = activity
    }

    override fun onActivityResumed(activity: Activity) {
        currentActivity = activity

        // Necessary for API 37+
        if (activity !is OnboardingActivity) {
            val app = ATTrackingDetectionApplication.getCurrentApp() ?: return
            if (app.showOnboarding()) {
                app.startOnboarding()
            } else if (!AppUsageTracker.hasUsageStatsPermission(activity)) {
                // The app is only usable with usage access; send the user back to that slide
                app.startOnboarding(OnboardingActivity.PERMISSION_USAGE_ACCESS)
            } else {
                // Coming back here usually ends a session in another app: record it right away
                // instead of waiting for the next loop cycle
                AppUsageTracker.checkNowAsync(activity)
                // Keeps tracking live while the app is in the background (only with a server set)
                AppUsageLiveService.startIfActive(activity)
            }
        }

        if (activity is FragmentActivity) {
            CtfWarningDialogFragment.showIfNeeded(activity)
        }
    }

    override fun onActivityPaused(activity: Activity) {

    }

    override fun onActivityStopped(activity: Activity) {

    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {

    }

    override fun onActivityDestroyed(activity: Activity) {

    }
}