package de.seemoo.at_tracking_detection.util

import org.junit.Assert.assertEquals
import org.junit.Test

class AppUsageTrackerTest {

    @Test
    fun testNormalAppSession() {
        val rawEvents = listOf(
            AppUsageTracker.RawEvent("com.example.app", isForeground = true, timestamp = 10_000L),
            AppUsageTracker.RawEvent("com.example.app", isForeground = false, timestamp = 25_000L)
        )

        val sessions = AppUsageTracker.processRawEvents(rawEvents) { "Example App" }

        assertEquals(1, sessions.size)
        val session = sessions[0]
        assertEquals("com.example.app", session.packageName)
        assertEquals("Example App", session.appName)
        assertEquals(10_000L, session.startTime)
        assertEquals(25_000L, session.endTime)
        assertEquals(15_000L, session.durationMs)
        assertEquals(15L, session.durationSeconds)
        assertEquals("15.0s", session.formattedDuration)
    }

    @Test
    fun testRapidActivitySwitchSessionContinuity() {
        // Pause and resume within 1 second should keep session continuous
        val rawEvents = listOf(
            AppUsageTracker.RawEvent("com.example.app", isForeground = true, timestamp = 10_000L),
            AppUsageTracker.RawEvent("com.example.app", isForeground = false, timestamp = 15_000L),
            AppUsageTracker.RawEvent("com.example.app", isForeground = true, timestamp = 16_000L), // gap 1s
            AppUsageTracker.RawEvent("com.example.app", isForeground = false, timestamp = 30_000L)
        )

        val sessions = AppUsageTracker.processRawEvents(rawEvents) { "Example App" }

        assertEquals(1, sessions.size)
        val session = sessions[0]
        assertEquals(10_000L, session.startTime)
        assertEquals(30_000L, session.endTime)
        assertEquals(20_000L, session.durationMs)
        assertEquals(20L, session.durationSeconds)
        assertEquals("20.0s", session.formattedDuration)
    }

    @Test
    fun testMultipleDistinctSessions() {
        // Gap > 2s creates distinct sessions
        val rawEvents = listOf(
            AppUsageTracker.RawEvent("com.example.app", isForeground = true, timestamp = 10_000L),
            AppUsageTracker.RawEvent("com.example.app", isForeground = false, timestamp = 15_000L),
            AppUsageTracker.RawEvent("com.example.app", isForeground = true, timestamp = 25_000L), // gap 10s
            AppUsageTracker.RawEvent("com.example.app", isForeground = false, timestamp = 35_000L)
        )

        val sessions = AppUsageTracker.processRawEvents(rawEvents) { "Example App" }

        assertEquals(2, sessions.size)
        assertEquals(10_000L, sessions[0].startTime)
        assertEquals(15_000L, sessions[0].endTime)
        assertEquals(5L, sessions[0].durationSeconds)
        assertEquals("5.0s", sessions[0].formattedDuration)

        assertEquals(25_000L, sessions[1].startTime)
        assertEquals(35_000L, sessions[1].endTime)
        assertEquals(10L, sessions[1].durationSeconds)
        assertEquals("10.0s", sessions[1].formattedDuration)
    }

    @Test
    fun testSubSecondDurationFormatting() {
        assertEquals("750ms", AppUsageTracker.formatDuration(750L))
        assertEquals("1.4s", AppUsageTracker.formatDuration(1400L))
        assertEquals("2m 15s", AppUsageTracker.formatDuration(135_000L))
        assertEquals("2m", AppUsageTracker.formatDuration(120_000L))
    }

    private fun ev(isForeground: Boolean, timestamp: Long, activity: String) =
        AppUsageTracker.RawEvent("com.google.android.gm", isForeground, timestamp, activity)

    @Test
    fun testSwitchingBetweenOwnScreensKeepsTheSessionOpen() {
        // Gmail opening: the first screen pauses, the second resumes. (Its late ACTIVITY_STOPPED is
        // not passed in at all anymore.) The app is still open, so there is no completed session.
        val opened = listOf(
            ev(true, 10_000L, "MailActivity"),
            ev(false, 11_000L, "MailActivity"),
            ev(true, 11_050L, "WelcomeTourActivity"),
        )
        assertEquals(0, AppUsageTracker.processRawEvents(opened) { "Gmail" }.size)

        // Closing it: one session from opening to closing
        val closed = opened + ev(false, 40_000L, "WelcomeTourActivity")
        val sessions = AppUsageTracker.processRawEvents(closed) { "Gmail" }
        assertEquals(1, sessions.size)
        assertEquals(10_000L, sessions[0].startTime)
        assertEquals(40_000L, sessions[0].endTime)
    }

    @Test
    fun testSessionLastsWhileAnyActivityIsResumed() {
        // Two activities resumed at once (e.g. split screen): pausing one does not end the session
        val events = listOf(
            ev(true, 10_000L, "A"),
            ev(true, 12_000L, "B"),
            ev(false, 15_000L, "A"),
        )
        assertEquals(0, AppUsageTracker.processRawEvents(events) { "Gmail" }.size)
        val sessions = AppUsageTracker.processRawEvents(events + ev(false, 30_000L, "B")) { "Gmail" }
        assertEquals(listOf(10_000L to 30_000L), sessions.map { it.startTime to it.endTime })
    }

    @Test
    fun testMissingPauseDoesNotKeepAnAppOpenForever() {
        // Android sometimes reports no pause for a resumed activity (seen for Chrome, Gmail, YouTube,
        // Photos). The home screen coming to the front ends the session anyway, and the app's next
        // use is a new session.
        val launcher = "com.google.android.apps.nexuslauncher"
        val events = listOf(
            ev(true, 10_000L, "FirstRunActivity"), // never paused
            AppUsageTracker.RawEvent(launcher, true, 20_000L, "Launcher"),
            ev(true, 60_000L, "MainActivity"),
            ev(false, 70_000L, "MainActivity"),
        )
        val sessions = AppUsageTracker.processRawEvents(events, isTracked = { it != launcher }) { "Gmail" }
        assertEquals(listOf(10_000L to 20_000L, 60_000L to 70_000L), sessions.map { it.startTime to it.endTime })
        assertEquals(listOf("com.google.android.gm", "com.google.android.gm"), sessions.map { it.packageName })
    }

    @Test
    fun testDeviceShutdownEndsAnOpenSession() {
        // Phone powered off with the app open: no pause event, the shutdown ends the session
        val events = listOf(ev(true, 10_000L, "A"), ev(true, 70_000L, "A"), ev(false, 80_000L, "A"))
        val sessions = AppUsageTracker.processRawEvents(events, deviceResets = listOf(20_000L)) { "Gmail" }
        assertEquals(listOf(10_000L to 20_000L, 70_000L to 80_000L), sessions.map { it.startTime to it.endTime })
    }

    @Test
    fun testSessionWithSameStartReplacesTheStoredOne() {
        fun session(start: Long, end: Long) = AppUsageTracker.processRawEvents(
            listOf(ev(true, start, "A"), ev(false, end, "A"))
        ) { "Gmail" }.single()
        val stored = mutableListOf(session(10_000L, 12_000L), session(50_000L, 60_000L))

        val changed = AppUsageTracker.mergeSessions(stored, listOf(session(10_000L, 40_000L), session(50_000L, 60_000L)))

        assertEquals(listOf(10_000L to 40_000L), changed.map { it.startTime to it.endTime })
        assertEquals(listOf(10_000L to 40_000L, 50_000L to 60_000L), stored.map { it.startTime to it.endTime })
    }

    @Test
    fun testOwnAppLaunchersAndSystemUiAreNotTracked() {
        val launchers = setOf("com.google.android.apps.nexuslauncher")
        val own = "de.seemoo.at_tracking_detection.debug"
        assertEquals(true, AppUsageTracker.isTrackedPackage("com.android.chrome", own, launchers))
        assertEquals(true, AppUsageTracker.isTrackedPackage("com.android.settings", own, launchers))
        assertEquals(false, AppUsageTracker.isTrackedPackage(own, own, launchers))
        // Other build variants of this app neither
        assertEquals(false, AppUsageTracker.isTrackedPackage("de.seemoo.at_tracking_detection.release", own, launchers))
        assertEquals(false, AppUsageTracker.isTrackedPackage("de.seemoo.at_tracking_detection", own, launchers))
        assertEquals(false, AppUsageTracker.isTrackedPackage("com.google.android.apps.nexuslauncher", own, launchers))
        assertEquals(false, AppUsageTracker.isTrackedPackage("com.android.systemui", own, launchers))
    }

    @Test
    fun testVeryShortSessionRecorded() {
        // Even sub-second sessions are recorded; there is no minimum duration
        val rawEvents = listOf(
            AppUsageTracker.RawEvent("com.example.app", isForeground = true, timestamp = 10_000L),
            AppUsageTracker.RawEvent("com.example.app", isForeground = false, timestamp = 10_200L) // 200ms
        )

        val sessions = AppUsageTracker.processRawEvents(rawEvents) { "Example App" }

        assertEquals(1, sessions.size)
        assertEquals(200L, sessions[0].durationMs)
        assertEquals("200ms", sessions[0].formattedDuration)
    }
}
