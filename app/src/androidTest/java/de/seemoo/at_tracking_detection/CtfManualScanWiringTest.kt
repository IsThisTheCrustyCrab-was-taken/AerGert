package de.seemoo.at_tracking_detection

import android.os.SystemClock
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.seemoo.at_tracking_detection.detection.PhantomTracker
import de.seemoo.at_tracking_detection.ui.MainActivity
import de.seemoo.at_tracking_detection.util.SharedPrefs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run on an onboarded test device with Bluetooth/location permissions granted. */
@RunWith(AndroidJUnit4::class)
class CtfManualScanWiringTest {
    @Test fun actualManualScreenRecordsEmptyScansOnTheirOwnPersistentIds() {
        val app = requireNotNull(ATTrackingDetectionApplication.getCurrentApp())
        assertFalse("Never participate in the study", SharedPrefs.shareData)
        assertTrue("Finish onboarding before this device validation", SharedPrefs.onBoardingCompleted)
        val originalLocation = SharedPrefs.useLocationInTrackingDetection
        val previousIds = app.scanRepository.allScans.map { it.scanId }.toSet()
        val previousBeacons = app.beaconRepository.getDeviceBeacons(PhantomTracker.ADDRESS).size
        SharedPrefs.useLocationInTrackingDetection = false
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dialog = activity.supportFragmentManager.findFragmentByTag("ctf_warning")
                        as? androidx.fragment.app.DialogFragment
                    dialog?.dialog?.findViewById<Button>(android.R.id.button1)?.performClick()
                }
                onView(withId(R.id.navigation_manual_scan)).perform(click())
                // Exercise the actual 60-second empty-scan timeout that the user sees.
                await(70_000) {
                    app.scanRepository.allScans.count {
                        it.scanId !in previousIds && it.isManual && it.phantomRecorded
                    } == 1
                }
                val first = app.scanRepository.allScans.single {
                    it.scanId !in previousIds && it.isManual
                }
                assertEquals(0, first.noDevicesFound)
                assertNotNull(first.endDate)
                assertNull(app.beaconRepository.getDeviceBeacons(PhantomTracker.ADDRESS)
                    .single { it.receivedAt == first.endDate }.locationId)

                // A second manual scan shares the existing foreground radio session.
                SharedPrefs.useLocationInTrackingDetection = originalLocation
                onView(withId(R.id.button_start_stop_scan)).perform(click())
                SystemClock.sleep(1500)
                onView(withId(R.id.button_start_stop_scan)).perform(click())
                await {
                    app.scanRepository.allScans.count {
                        it.scanId !in previousIds && it.isManual && it.phantomRecorded
                    } == 2
                }
                // Navigation/destruction must not finish either scan a second time.
                onView(withId(R.id.navigation_dashboard)).perform(click())
                SystemClock.sleep(500)
                assertEquals(2, app.scanRepository.allScans.count {
                    it.scanId !in previousIds && it.isManual
                })
                assertEquals(previousBeacons + 2,
                    app.beaconRepository.getDeviceBeacons(PhantomTracker.ADDRESS).size)
            }
        } finally {
            SharedPrefs.useLocationInTrackingDetection = originalLocation
        }
        assertFalse(SharedPrefs.shareData)
    }

    private fun await(timeoutMillis: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue("Manual UI completion did not reach the persisted phantom recorder", condition())
    }
}
