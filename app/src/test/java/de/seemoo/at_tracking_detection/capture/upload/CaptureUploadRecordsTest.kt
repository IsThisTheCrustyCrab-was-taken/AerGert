package de.seemoo.at_tracking_detection.capture.upload

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.seemoo.at_tracking_detection.capture.data.CaptureFinding
import de.seemoo.at_tracking_detection.capture.data.CaptureLocation
import de.seemoo.at_tracking_detection.capture.data.CaptureSample
import de.seemoo.at_tracking_detection.capture.data.CaptureSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream

class CaptureUploadRecordsTest {

    private val session = CaptureSession(
        id = 12, startedAt = 1_000, endedAt = 9_000, endReason = "STOPPED", isCensus = false,
        filterSetVersion = 1, salt = "secret-salt", scanFailures = "5,5", processedAt = 9_500, findingCount = 1,
    )

    private fun sample(id: Long, raw: ByteArray?) = CaptureSample(
        id = id, sessionId = 12, timestampMillis = 2_000 + id, addressHash = "0123456789abcdef", rssi = -60,
        txPower = 127, isConnectable = true, isBonded = false, matchedFilters = "apple,samsung", companyId = 0x004C,
        serviceUuids = "", payloadType = 0x10, payloadLength = 3, payloadHash = "fedcba9876543210", rawAdvertisement = raw,
    )

    private fun writeAndRead(): List<JsonObject> {
        val out = ByteArrayOutputStream()
        runBlocking {
            CaptureUploadRecords.writeBody(
                output = out,
                header = CaptureUploadRecords.header(
                    "3f1c9a7b2e4d6081", "0b1d2f3e-4a5b-6c7d-8e9f-a0b1c2d3e4f5", "pixel7-a", "Alex's Pixel",
                    10_000, "app.id", "1.0", 1, "debug", "Google", "Pixel", 34,
                    1, listOf("apple", "samsung"), JsonObject(),
                ),
                session = session,
                locations = listOf(CaptureLocation(1, 12, 3_000, 52.5, 13.4, 5f, null)),
                findings = listOf(CaptureFinding(1, 12, "a,b", "76|-|16", 2_000, 8_000, 6_000.0, 0.9, 1, 0, -55.0)),
                forEachSample = { action -> listOf(sample(1, byteArrayOf(1, 2, 3)), sample(2, null)).forEach(action) },
            )
        }
        val text = GZIPInputStream(out.toByteArray().inputStream()).bufferedReader().readText()
        return text.trimEnd('\n').split("\n").map { JsonParser.parseString(it).asJsonObject }
    }

    @Test
    fun `body has the documented record order and counts`() {
        val types = writeAndRead().map { it["type"].asString }
        assertEquals(listOf("header", "session", "location", "finding", "sample", "sample", "end"), types)
        val counts = writeAndRead().last()["counts"].asJsonObject
        assertEquals(1, counts["location"].asInt)
        assertEquals(1, counts["finding"].asInt)
        assertEquals(2, counts["sample"].asInt)
    }

    @Test
    fun `header carries the device id, installation id, label and name`() {
        val header = writeAndRead().first()
        assertEquals("3f1c9a7b2e4d6081", header["deviceId"].asString)
        assertEquals("0b1d2f3e-4a5b-6c7d-8e9f-a0b1c2d3e4f5", header["installationId"].asString)
        assertEquals("pixel7-a", header["deviceLabel"].asString)
        assertEquals("Alex's Pixel", header["deviceName"].asString)
    }

    @Test
    fun `session is keyed by its start time, the local id travels along`() {
        val sessionRecord = writeAndRead()[1]
        assertEquals(1_000L, CaptureUploadRecords.uploadSessionId(session))
        assertEquals(1_000L, sessionRecord["sessionId"].asLong)
        assertEquals(12L, sessionRecord["localSessionId"].asLong)
    }

    @Test
    fun `salt is never uploaded`() {
        val sessionRecord = writeAndRead()[1]
        assertFalse(sessionRecord.has("salt"))
        assertFalse(sessionRecord.toString().contains("secret-salt"))
        assertEquals(listOf(5, 5), sessionRecord["scanFailures"].asJsonArray.map { it.asInt })
    }

    @Test
    fun `samples use arrays, base64 and null for missing values`() {
        val (first, second) = writeAndRead().filter { it["type"].asString == "sample" }
        assertEquals(listOf("apple", "samsung"), first["matchedFilters"].asJsonArray.map { it.asString })
        assertEquals(0, first["serviceUuids"].asJsonArray.size())
        assertTrue(first["txPower"].isJsonNull)
        assertEquals(Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)), first["rawAdvertisement"].asString)
        assertTrue(second.has("rawAdvertisement") && second["rawAdvertisement"].isJsonNull)
    }

    @Test
    fun `live scan body has locations then samples, samples without row ids`() {
        val out = ByteArrayOutputStream()
        CaptureUploadRecords.writeScanBody(
            out,
            locations = listOf(CaptureLocation(1, 12, 3_000, 52.5, 13.4, 5f, 1.5f)),
            samples = listOf(sample(0, byteArrayOf(1, 2, 3)), sample(0, null)),
        )
        val lines = GZIPInputStream(out.toByteArray().inputStream()).bufferedReader().readText()
            .trimEnd('\n').split("\n").map { JsonParser.parseString(it).asJsonObject }
        assertEquals(listOf("location", "sample", "sample"), lines.map { it["type"].asString })
        assertEquals(52.5, lines[0]["latitude"].asDouble, 0.0)
        assertEquals(13.4, lines[0]["longitude"].asDouble, 0.0)
        assertEquals(3_000L, lines[0]["timestampMillis"].asLong)
        val samples = lines.drop(1)
        assertTrue(samples.none { it.has("id") })
        assertEquals(2_000L, samples[0]["timestampMillis"].asLong)
        assertEquals(Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)), samples[0]["rawAdvertisement"].asString)
    }
}
