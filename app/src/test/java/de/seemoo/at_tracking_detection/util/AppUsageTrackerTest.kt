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
