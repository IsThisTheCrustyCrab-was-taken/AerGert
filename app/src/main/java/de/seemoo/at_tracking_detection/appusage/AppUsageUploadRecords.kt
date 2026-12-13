package de.seemoo.at_tracking_detection.appusage

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import de.seemoo.at_tracking_detection.util.AppUsageTracker.AppUsageSession
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.GZIPOutputStream

/**
 * Converts recorded app usage sessions into the NDJSON records of `putAppUsageDay` in `docs/api/capture-upload-api.yaml`
 * and writes the gzip-compressed body. Pure JVM code so it can be unit tested.
 */
object AppUsageUploadRecords {

    /** `formatVersion` of the NDJSON body. Increase on breaking changes. */
    const val FORMAT_VERSION = 1

    val gson: Gson = GsonBuilder().serializeNulls().disableHtmlEscaping().create()

    fun header(
        deviceId: String,
        deviceLabel: String,
        deviceName: String,
        createdAt: Long,
        day: String,
        timeZone: String,
        applicationId: String,
        versionName: String,
        versionCode: Int,
        buildType: String,
        manufacturer: String,
        model: String,
        androidSdk: Int,
    ) = record("header") {
        addProperty("formatVersion", FORMAT_VERSION)
        addProperty("deviceId", deviceId)
        addProperty("deviceLabel", deviceLabel.ifEmpty { null })
        addProperty("deviceName", deviceName)
        addProperty("createdAt", createdAt)
        addProperty("day", day)
        addProperty("timeZone", timeZone)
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
    }

    fun appSession(s: AppUsageSession) = record("appSession") {
        addProperty("packageName", s.packageName)
        addProperty("appName", s.appName)
        addProperty("startTime", s.startTime)
        addProperty("endTime", s.endTime)
        addProperty("durationMs", s.durationMs)
    }

    fun end(sessionCount: Int) = record("end") {
        add("counts", JsonObject().apply { addProperty("appSession", sessionCount) })
    }

    /** Writes a complete gzip NDJSON body (header, sessions oldest first, end) to [output] and closes it. */
    fun writeBody(output: OutputStream, header: JsonObject, sessions: List<AppUsageSession>): Int {
        BufferedWriter(OutputStreamWriter(GZIPOutputStream(output), Charsets.UTF_8)).use { writer ->
            fun line(record: JsonObject) {
                gson.toJson(record, writer)
                writer.write("\n")
            }
            line(header)
            sessions.sortedBy { it.startTime }.forEach { line(appSession(it)) }
            line(end(sessions.size))
        }
        return sessions.size
    }

    private inline fun record(type: String, fill: JsonObject.() -> Unit) =
        JsonObject().apply { addProperty("type", type); fill() }
}
