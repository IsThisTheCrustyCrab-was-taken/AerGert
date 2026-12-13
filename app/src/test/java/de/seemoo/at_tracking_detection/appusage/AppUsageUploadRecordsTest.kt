package de.seemoo.at_tracking_detection.appusage

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.seemoo.at_tracking_detection.util.AppUsageTracker
import de.seemoo.at_tracking_detection.util.AppUsageTracker.AppUsageSession
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.zip.GZIPInputStream

class AppUsageUploadRecordsTest {

    private fun session(pkg: String, start: Long, end: Long) = AppUsageSession(
        packageName = pkg, appName = pkg.substringAfterLast('.'), startTime = start, endTime = end,
        durationMs = end - start, durationSeconds = (end - start) / 1000, formattedDuration = "",
        formattedStart = "", formattedEnd = "",
    )

    private fun writeAndRead(sessions: List<AppUsageSession>): List<JsonObject> {
        val out = ByteArrayOutputStream()
        AppUsageUploadRecords.writeBody(
            output = out,
            header = AppUsageUploadRecords.header(
                "device", "", "Alex's Pixel", 10_000, "2026-12-12", "Europe/Berlin",
                "app.id", "1.0", 1, "debug", "Google", "Pixel 9", 37,
            ),
            sessions = sessions,
        )
        val text = GZIPInputStream(out.toByteArray().inputStream()).bufferedReader().readText()
        return text.trimEnd('\n').split("\n").map { JsonParser.parseString(it).asJsonObject }
    }

    @Test
    fun `body has header, sessions sorted by start and end with the count`() {
        val records = writeAndRead(
            listOf(session("com.android.chrome", 5_000, 9_000), session("com.android.settings", 1_000, 3_000)),
        )
        assertEquals(listOf("header", "appSession", "appSession", "end"), records.map { it["type"].asString })
        assertEquals("com.android.settings", records[1]["packageName"].asString)
        assertEquals(4_000, records[2]["durationMs"].asLong)
        assertEquals(2, records.last()["counts"].asJsonObject["appSession"].asInt)
    }

    @Test
    fun `header carries the day, time zone and a null label when none is set`() {
        val header = writeAndRead(emptyList()).first()
        assertEquals(AppUsageUploadRecords.FORMAT_VERSION, header["formatVersion"].asInt)
        assertEquals("2026-12-12", header["day"].asString)
        assertEquals("Europe/Berlin", header["timeZone"].asString)
        assertEquals(true, header["deviceLabel"].isJsonNull)
        assertEquals("Alex's Pixel", header["deviceName"].asString)
        assertEquals(37, header["phone"].asJsonObject["androidSdk"].asInt)
    }

    @Test
    fun `sessions belong to the local day they started on`() {
        val berlin = ZoneId.of("Europe/Berlin")
        // 2026-12-11 23:30 UTC is already 2026-12-12 00:30 in Berlin
        val start = java.time.Instant.parse("2026-12-11T23:30:00Z").toEpochMilli()
        assertEquals("2026-12-12", AppUsageTracker.dayOf(start, berlin))
        assertEquals("2026-12-11", AppUsageTracker.dayOf(start, ZoneId.of("UTC")))
    }
}
