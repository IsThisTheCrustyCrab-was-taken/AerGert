package de.seemoo.at_tracking_detection

import androidx.recyclerview.widget.RecyclerView
import androidx.test.espresso.Espresso
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isNotChecked
import de.seemoo.at_tracking_detection.database.models.device.DeviceManager
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.RecyclerViewActions
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.activityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.seemoo.at_tracking_detection.ui.MainActivity
import org.hamcrest.CoreMatchers.allOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import de.seemoo.at_tracking_detection.util.SharedPrefs
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DevicesTabUITest {


    /**
     * Use [ActivityScenarioRule] to create and launch the activity under test before each test,
     * and close it after each test. This is a replacement for
     * [androidx.test.rule.ActivityTestRule].
     */
    @get:Rule
    var activityScenarioRule = activityScenarioRule<MainActivity>()

    private var originalAdvancedMode = false
    private var originalFilter = emptySet<String>()

    @Before
    fun prepareDeviceScreen() {
        originalAdvancedMode = SharedPrefs.advancedMode
        originalFilter = SharedPrefs.devicesFilter
        SharedPrefs.advancedMode = true
        SharedPrefs.devicesFilter = SharedPrefs.getAllDevicesFilterOptions()
        activityScenarioRule.scenario.onActivity { activity ->
            val warning = activity.supportFragmentManager.findFragmentByTag("ctf_warning")
                as? androidx.fragment.app.DialogFragment
            warning?.dialog?.findViewById<android.widget.Button>(android.R.id.button1)?.performClick()
        }
    }

    @After
    fun restorePreferences() {
        SharedPrefs.advancedMode = originalAdvancedMode
        SharedPrefs.devicesFilter = originalFilter
    }

    @Test
    fun openDevicesTab() {

        onView(withId(R.id.navigation_allDevicesFragment))
            .perform(click())

        onView(withId(R.id.tracker_devices_card))
            .perform(click())
        openFirstItem()

        onView(withId(R.id.ignored_devices_card))
            .perform(click())
        onView(withId(R.id.devices_recycler_view)).perform(ViewActions.pressBack())

        onView(withId(R.id.airtags_found_card))
            .perform(click())
        openFirstItem()

        onView(withId(R.id.findmy_found_card))
            .perform(click())
        openFirstItem()

        onView(withId(R.id.tiles_found_card))
            .perform(click())
        openFirstItem()

        onView(withId(R.id.smarttags_found_card))
            .perform(click())
        openFirstItem()

        onView(withId(R.id.all_devices_card))
            .perform(click())
        openFirstItem()
    }

    fun openFirstItem() {

        // Empty categories are expected on an emulator without physical trackers.
        var itemCount = 0
        onView(withId(R.id.devices_recycler_view)).check { view, error ->
            if (error != null) throw error
            itemCount = (view as RecyclerView).adapter?.itemCount ?: 0
        }
        if (itemCount > 0) {
            onView(withId(R.id.devices_recycler_view)).perform(
                RecyclerViewActions.actionOnItemAtPosition<RecyclerView.ViewHolder>(0, click()))
            Espresso.pressBack()
        }
        Espresso.pressBack()
    }

    @Test
    fun testFilters() {
        onView(withId(R.id.navigation_allDevicesFragment))
            .perform(click())

        onView(withId(R.id.all_devices_card))
            .perform(click())

        onView(withId(R.id.filter_expand_button))
            .perform(click())

        onView(allOf(withText("Device Types"))).check(matches(isDisplayed()))

        // Exercise every supported type using the same stable IDs as the filter UI.
        DeviceManager.devices.forEach { device ->
            onView(withId((device.deviceType.toString() + ".chip").hashCode()))
                .perform(scrollTo(), click()).check(matches(isNotChecked()))
        }

        onView(withId(R.id.show_all_devices_button)).check(matches(isDisplayed()))

        DeviceManager.devices.forEach { device ->
            onView(withId((device.deviceType.toString() + ".chip").hashCode()))
                .perform(scrollTo(), click()).check(matches(isChecked()))
        }

        onView(withId(R.id.filter_notified_chip)).perform(scrollTo(), click())
        onView(withId(R.id.filter_notified_chip)).perform(scrollTo(), click())

        onView(withId(R.id.filter_ignore_chip)).perform(scrollTo(), click())
        onView(withId(R.id.filter_ignore_chip)).perform(scrollTo(), click())

        onView(withId(R.id.filter_expand_button))
            .perform(click())
//        onView(allOf(withText("Device Types"))).check(doesNotExist())

    }
}