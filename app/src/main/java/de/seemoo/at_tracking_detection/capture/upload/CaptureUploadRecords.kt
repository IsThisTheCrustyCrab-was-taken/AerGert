package de.seemoo.at_tracking_detection.capture.upload

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import de.seemoo.at_tracking_detection.capture.data.CaptureFinding
import de.seemoo.at_tracking_detection.capture.data.CaptureLocation
import de.seemoo.at_tracking_detection.capture.data.CaptureSample
import de.seemoo.at_tracking_detection.capture.data.CaptureSession
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Base64
import java.util.zip.GZIPOutputStream

/** Record counts of one upload body, also sent in its `end` line. */
data class UploadCounts(val locations: Int, val findings: Int, val samples: Int)

/**
 * Converts capture rows into the NDJSON records of `docs/api/capture-upload-api.yaml` and writes the
 * gzip-compressed body. Pure JVM code so it can be unit tested.
 *
 * The session salt is deliberately left out: hashes only need to be consistent within a session.
 */
object CaptureUploadRecords {

    /** Value of `ScanResult.txPower` when the advertisement carries none (`ScanResult.TX_POWER_NOT_PRESENT`). */
    private const val TX_POWER_NOT_PRESENT = 127

    val gson: Gson = GsonBuilder().serializeNulls().disableHtmlEscaping().create()

    fun header(
        deviceId: String,
        installationId: String,
        deviceLabel: String,
        deviceName: String,
        createdAt: Long,
        applicationId: String,
        versionName: String,
        versionCode: Int,
        buildType: String,
        manufacturer: String,
        model: String,
        androidSdk: Int,
        filterSetVersion: Int,
        filterLabels: List<String>,
        processingParams: JsonElement,
    ) = record("header") {
        addProperty("formatVersion", CaptureUploadConfig.FORMAT_VERSION)
        addProperty("deviceId", deviceId)
        // The installation's random UUID, which was the deviceId before; lets the server match old uploads
        addProperty("installationId", installationId)
        // Optional name from the deploy config (CAPTURE_DEVICE_LABEL); null when not set
        addProperty("deviceLabel", deviceLabel.ifEmpty { null })
        addProperty("deviceName", deviceName)
        addProperty("createdAt", createdAt)
        add("app", JsonObject().apply {
            addProperty("applicationId", applicationId)
            addProperty("versionName", versionName)
            addProperty("versionCode", versionCode)
            addProperty("buildType", buildType)
        })
        add("phone", JsonObject().apply {
            addProperty("manufacturer", manufacturer)
            addProperty("model", model)
            addProperty("androidSdk", androidSdk)
        })
        add("filterSet", JsonObject().apply {
            addProperty("version", filterSetVersion)
            add("labels", strings(filterLabels))
        })
        add("processingParams", processingParams)
    }

    /**
     * The server's key of [session]'s upload (`sessionId` in the URL and the session record): its start
     * time. The local database ID would restart at 1 after a reinstall and overwrite earlier
     * uploads, as [de.seemoo.at_tracking_detection.util.DeviceIdentity.deviceId] survives reinstalls.
     * Only one session records at a time, so start times never repeat on a phone.
     */
    fun uploadSessionId(session: CaptureSession): Long = session.startedAt

    fun session(s: CaptureSession) = record("session") {
        addProperty("sessionId", uploadSessionId(s))
        // The ID on this phone (debug screen, logs); restarts after a reinstall
        addProperty("localSessionId", s.id)
        addProperty("startedAt", s.startedAt)
        addProperty("endedAt", s.endedAt)
        addProperty("endReason", s.endReason)
        addProperty("isCensus", s.isCensus)
        addProperty("filterSetVersion", s.filterSetVersion)
        addProperty("distanceMeters", s.distanceMeters)
        addProperty("sampleCount", s.sampleCount)
        addProperty("bytesWritten", s.bytesWritten)
        add("scanFailures", JsonArray().apply { splitList(s.scanFailures).forEach { it.toIntOrNull()?.let(::add) } })
        addProperty("batteryStart", s.batteryStart)
        addProperty("batteryEnd", s.batteryEnd)
        addProperty("processedAt", s.processedAt)
        addProperty("findingCount", s.findingCount)
    }

    fun location(l: CaptureLocation) = record("location") {
        addProperty("timestampMillis", l.timestampMillis)
        addProperty("latitude", l.latitude)
        addProperty("longitude", l.longitude)
        addProperty("accuracyMeters", l.accuracyMeters)
        addProperty("speedMetersPerSecond", l.speedMetersPerSecond)
    }

    fun finding(f: CaptureFinding) = record("finding") {
        add("addressHashes", strings(splitList(f.addressHashes)))
        addProperty("deviceClass", f.deviceClass)
        addProperty("firstSeen", f.firstSeen)
        addProperty("lastSeen", f.lastSeen)
        addProperty("distanceMeters", f.distanceMeters)
        addProperty("presenceRatio", f.presenceRatio)
        addProperty("linkedRotations", f.linkedRotations)
        addProperty("ambiguousLinks", f.ambiguousLinks)
        addProperty("meanRssi", f.meanRssi)
    }

    fun sample(s: CaptureSample) = record("sample") {
        addProperty("id", s.id)
        addProperty("timestampMillis", s.timestampMillis)
        addProperty("addressHash", s.addressHash)
        addProperty("rssi", s.rssi)
        addProperty("txPower", s.txPower.takeIf { it != TX_POWER_NOT_PRESENT })
        addProperty("isConnectable", s.isConnectable)
        addProperty("isBonded", s.isBonded)
        add("matchedFilters", strings(splitList(s.matchedFilters)))
        addProperty("companyId", s.companyId)
        add("serviceUuids", strings(splitList(s.serviceUuids)))
        addProperty("payloadType", s.payloadType)
        addProperty("payloadLength", s.payloadLength)
        addProperty("payloadHash", s.payloadHash)
        addProperty("rawAdvertisement", s.rawAdvertisement?.let { Base64.getEncoder().encodeToString(it) })
    }

    fun end(counts: UploadCounts) = record("end") {
        add("counts", JsonObject().apply {
            addProperty("location", counts.locations)
            addProperty("finding", counts.findings)
            addProperty("sample", counts.samples)
        })
    }

    /**
     * Writes a complete gzip NDJSON body to [output] and closes it.
     * Samples come last and are streamed through [forEachSample], so large sessions never sit in memory.
     */
    suspend fun writeBody(
        output: OutputStream,
        header: JsonObject,
        session: CaptureSession,
        locations: List<CaptureLocation>,
        findings: List<CaptureFinding>,
        forEachSample: suspend ((CaptureSample) -> Unit) -> Unit,
    ): UploadCounts {
        BufferedWriter(OutputStreamWriter(GZIPOutputStream(output), Charsets.UTF_8)).use { writer ->
            fun line(record: JsonObject) {
                gson.toJson(record, writer)
                writer.write("\n")
            }
            line(header)
            line(session(session))
            locations.forEach { line(location(it)) }
            findings.forEach { line(finding(it)) }
            var samples = 0
            forEachSample { line(sample(it)); samples++ }
            val counts = UploadCounts(locations.size, findings.size, samples)
            line(end(counts))
            return counts
        }
    }

    /**
     * Body of one live scan upload (`PUT v1/devices/{deviceId}/scans/{timestampMillis}`): gzip NDJSON,
     * one `location` line per fix, then one `sample` line per sample, and nothing else. Samples are
     * sent before they are stored, so they have no row `id` yet and it is left out. Writes to
     * [output] and closes it.
     */
    fun writeScanBody(output: OutputStream, locations: List<CaptureLocation>, samples: List<CaptureSample>) {
        BufferedWriter(OutputStreamWriter(GZIPOutputStream(output), Charsets.UTF_8)).use { writer ->
            fun line(record: JsonObject) {
                gson.toJson(record, writer)
                writer.write("\n")
            }
            locations.forEach { line(location(it)) }
            samples.forEach { line(sample(it).apply { remove("id") }) }
        }
    }

    private inline fun record(type: String, fill: JsonObject.() -> Unit) =
        JsonObject().apply { addProperty("type", type); fill() }

    private fun splitList(value: String): List<String> = value.split(",").filter(String::isNotEmpty)

    private fun strings(values: List<String>) = JsonArray().apply { values.forEach(::add) }
}
