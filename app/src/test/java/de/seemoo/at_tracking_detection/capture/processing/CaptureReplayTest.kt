package de.seemoo.at_tracking_detection.capture.processing

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.sql.DriverManager
import java.util.concurrent.TimeUnit

/**
 * Offline replay for the evaluation protocol (docs/capture-evaluation.md, part B).
 *
 * Re-runs [CaptureProcessor] on an exported capture database over a grid of [ProcessingParams]
 * and session window lengths, and scores the results against a ground-truth file.
 * Skipped unless the environment variables are set:
 *
 * ```
 * CAPTURE_DB=/path/capture_db.sqlite \
 * CAPTURE_TRUTH=/path/truth.csv \
 * ./gradlew :app:testDebugUnitTest --rerun --tests '*CaptureReplayTest*'
 * ```
 * (`--rerun` because Gradle does not see environment variables as inputs and would skip the task.)
 *
 * `truth.csv`: one line per recorded drive, `sessionId,follower` with follower 1 (a follower
 * device was present) or 0 (control drive). Lines starting with `#` are ignored.
 * Results are written to `app/build/capture-replay.csv`.
 */
class CaptureReplayTest {

    private data class Recording(val sessionId: Long, val follower: Boolean, val samples: List<ProcessorSample>, val track: List<TrackPoint>) {
        val startMillis = minOf(samples.minOfOrNull { it.timestampMillis } ?: 0, track.minOfOrNull { it.timestampMillis } ?: 0)
        val endMillis = maxOf(samples.maxOfOrNull { it.timestampMillis } ?: 0, track.maxOfOrNull { it.timestampMillis } ?: 0)
        val hours get() = (endMillis - startMillis) / 3_600_000.0
    }

    /** Windows shorter than a recording simulate a stricter rollover policy (shorter sessions). */
    private val windowMinutes = listOf(30L, 60L, 120L)

    private val grid: List<ProcessingParams> = buildList {
        for (distance in listOf(2_000.0, 5_000.0, 10_000.0))
            for (duration in listOf(10L, 20L, 30L))
                for (presence in listOf(0.6, 0.8))
                    for (rssiDelta in listOf(5.0, 8.0, 12.0))
                        add(
                            ProcessingParams(
                                minDistanceMeters = distance,
                                minDurationMs = TimeUnit.MINUTES.toMillis(duration),
                                minPresenceRatio = presence,
                                maxHandoverRssiDeltaDb = rssiDelta,
                            )
                        )
    }

    @Test
    fun replay() {
        val dbPath = System.getenv("CAPTURE_DB")
        val truthPath = System.getenv("CAPTURE_TRUTH")
        assumeTrue("CAPTURE_DB and CAPTURE_TRUTH not set, skipping replay", dbPath != null && truthPath != null)

        val recordings = load(File(dbPath!!), readTruth(File(truthPath!!)))
        val followerDrives = recordings.filter { it.follower }
        val controlDrives = recordings.filterNot { it.follower }
        val controlHours = controlDrives.sumOf { it.hours }

        val lines = mutableListOf(
            "windowMin,minDistanceM,minDurationMin,minPresence,maxRssiDeltaDb,detectionRate,meanMinutesToDetection,falseFindingsPerHour"
        )
        for (window in windowMinutes) for (params in grid) {
            val detections = followerDrives.mapNotNull { minutesToFirstFinding(it, params, window) }
            val falseFindings = controlDrives.sumOf { findingsIn(it, params, window) }
            lines += listOf(
                window,
                params.minDistanceMeters.toInt(),
                TimeUnit.MILLISECONDS.toMinutes(params.minDurationMs),
                params.minPresenceRatio,
                params.maxHandoverRssiDeltaDb,
                "%.3f".format(if (followerDrives.isEmpty()) 0.0 else detections.size.toDouble() / followerDrives.size),
                "%.1f".format(detections.average().takeIf { !it.isNaN() } ?: -1.0),
                "%.3f".format(if (controlHours == 0.0) 0.0 else falseFindings / controlHours),
            ).joinToString(",")
        }

        val out = File("build/capture-replay.csv")
        out.writeText(lines.joinToString("\n"))
        println("Replayed ${followerDrives.size} follower and ${controlDrives.size} control drives (%.1f h)".format(controlHours))
        println("Results: ${out.absolutePath}")
    }

    /** Splits a recording into windows and processes each; returns the findings per window end time. */
    private fun windowedFindings(recording: Recording, params: ProcessingParams, windowMin: Long): List<Pair<Long, Int>> {
        val windowMs = TimeUnit.MINUTES.toMillis(windowMin)
        return (recording.startMillis until recording.endMillis step windowMs).map { start ->
            val end = start + windowMs
            val builder = SightingBuilder(params)
            recording.samples.filter { it.timestampMillis in start until end }.forEach(builder::add)
            val track = recording.track.filter { it.timestampMillis in start until end }
            end to CaptureProcessor(params).process(builder.build(), track).findings.size
        }
    }

    private fun minutesToFirstFinding(recording: Recording, params: ProcessingParams, windowMin: Long): Double? =
        windowedFindings(recording, params, windowMin).firstOrNull { it.second > 0 }
            ?.let { (minOf(it.first, recording.endMillis) - recording.startMillis) / 60_000.0 }

    private fun findingsIn(recording: Recording, params: ProcessingParams, windowMin: Long): Int =
        windowedFindings(recording, params, windowMin).sumOf { it.second }

    private fun readTruth(file: File): Map<Long, Boolean> = file.readLines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .associate { line ->
            val (id, follower) = line.split(",").map { it.trim() }
            id.toLong() to (follower == "1")
        }

    private fun load(db: File, truth: Map<Long, Boolean>): List<Recording> =
        DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}").use { connection ->
            truth.map { (sessionId, follower) ->
                val samples = mutableListOf<ProcessorSample>()
                connection.prepareStatement(
                    "SELECT timestampMillis, addressHash, rssi, isBonded, companyId, serviceUuids, payloadType " +
                        "FROM capture_sample WHERE sessionId = ? ORDER BY addressHash, timestampMillis, id"
                ).use { statement ->
                    statement.setLong(1, sessionId)
                    statement.executeQuery().use { rows ->
                        while (rows.next()) {
                            val companyId = rows.getInt(5).takeUnless { rows.wasNull() }
                            val payloadType = rows.getInt(7).takeUnless { rows.wasNull() }
                            samples += ProcessorSample(
                                timestampMillis = rows.getLong(1),
                                addressHash = rows.getString(2),
                                rssi = rows.getInt(3),
                                isBonded = rows.getInt(4) != 0,
                                deviceClass = deviceClassOf(companyId, rows.getString(6), payloadType),
                            )
                        }
                    }
                }
                val track = mutableListOf<TrackPoint>()
                connection.prepareStatement(
                    "SELECT timestampMillis, latitude, longitude, accuracyMeters FROM capture_location " +
                        "WHERE sessionId = ? ORDER BY timestampMillis"
                ).use { statement ->
                    statement.setLong(1, sessionId)
                    statement.executeQuery().use { rows ->
                        while (rows.next()) track += TrackPoint(rows.getLong(1), rows.getDouble(2), rows.getDouble(3), rows.getDouble(4))
                    }
                }
                Recording(sessionId, follower, samples, track)
            }
        }
}
