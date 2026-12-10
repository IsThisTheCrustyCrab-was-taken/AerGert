package de.seemoo.at_tracking_detection

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.seemoo.at_tracking_detection.capture.CapturePolicy
import de.seemoo.at_tracking_detection.capture.data.CaptureDatabase
import de.seemoo.at_tracking_detection.capture.data.CaptureFinding
import de.seemoo.at_tracking_detection.capture.data.CaptureLocation
import de.seemoo.at_tracking_detection.capture.data.CaptureRepository
import de.seemoo.at_tracking_detection.capture.data.CaptureSample
import de.seemoo.at_tracking_detection.capture.data.CaptureSession
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureDatabaseTest {

    private lateinit var database: CaptureDatabase
    private lateinit var repository: CaptureRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), CaptureDatabase::class.java
        ).build()
        repository = CaptureRepository(database)
    }

    @After
    fun tearDown() = database.close()

    private suspend fun newSession(startedAt: Long = 0) = repository.insertSession(
        CaptureSession(startedAt = startedAt, isCensus = false, filterSetVersion = 1, salt = "salt")
    )

    private fun sample(sessionId: Long, address: String, time: Long) = CaptureSample(
        sessionId = sessionId, timestampMillis = time, addressHash = address, rssi = -60, txPower = 0,
        isConnectable = true, isBonded = false, matchedFilters = "apple", companyId = 0x004C,
        serviceUuids = "", payloadType = 0x10, payloadLength = 10, payloadHash = "p",
    )

    @Test
    fun samplesArePagedInAddressAndTimeOrder() = runTest {
        val id = newSession()
        repository.insertSamples(
            (0 until 25).flatMap { i -> listOf(sample(id, "b", i * 1000L), sample(id, "a", i * 1000L)) }
        )

        val seen = mutableListOf<Pair<String, Long>>()
        repository.forEachSample(id, pageSize = 7) { seen += it.addressHash to it.timestampMillis }

        assertEquals(50, seen.size)
        assertEquals(seen.sortedWith(compareBy({ it.first }, { it.second })), seen)
    }

    @Test
    fun deletingRawDataKeepsSessionAndFindings() = runTest {
        val id = newSession()
        repository.insertSamples(listOf(sample(id, "a", 0)))
        repository.insertLocations(listOf(CaptureLocation(sessionId = id, timestampMillis = 0, latitude = 52.0, longitude = 13.0, accuracyMeters = 5f, speedMetersPerSecond = null)))
        repository.replaceFindings(id, listOf(CaptureFinding(sessionId = id, addressHashes = "a", deviceClass = "x", firstSeen = 0, lastSeen = 1, distanceMeters = 1.0, presenceRatio = 1.0, linkedRotations = 0, ambiguousLinks = 0, meanRssi = -60.0)))

        repository.deleteRawData(repository.session(id)!!)

        assertTrue(repository.session(id)!!.rawDeleted)
        assertTrue(repository.addressSummaries(id).isEmpty())
        assertTrue(repository.locations(id).isEmpty())
        assertEquals(1, repository.findings(id).size)
    }

    @Test
    fun storageCapEvictsProcessedSessionsFirst() = runTest {
        val processed = newSession(startedAt = 100)
        val unprocessed = newSession(startedAt = 50)
        repository.updateSession(repository.session(processed)!!.copy(endedAt = 200, processedAt = 300))
        repository.updateSession(repository.session(unprocessed)!!.copy(endedAt = 90))
        listOf(processed, unprocessed).forEach { id ->
            repository.insertSamples((0 until 2_000).map { sample(id, "addr$it", it.toLong()) })
        }

        // A cap just below the current size forces exactly one eviction: the processed session.
        val cap = repository.usedBytes() - 1
        repository.enforceRetentionAndCap(CapturePolicy(storageCapBytes = cap), runningSessionId = null, nowMillis = 400)

        assertTrue(repository.session(processed)!!.rawDeleted)
    }
}
