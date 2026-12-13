package de.seemoo.at_tracking_detection.detection

import android.content.Context
import android.content.SharedPreferences
import androidx.core.app.NotificationManagerCompat
import androidx.preference.PreferenceManager
import androidx.room.withTransaction
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.database.AppDatabase
import de.seemoo.at_tracking_detection.database.daos.*
import de.seemoo.at_tracking_detection.database.models.Beacon
import de.seemoo.at_tracking_detection.database.models.Scan
import de.seemoo.at_tracking_detection.database.models.Location
import de.seemoo.at_tracking_detection.database.models.device.DeviceType
import de.seemoo.at_tracking_detection.database.relations.DeviceBeaconNotification
import de.seemoo.at_tracking_detection.statistics.SendStatisticsWorker
import de.seemoo.at_tracking_detection.database.models.device.BaseDevice
import de.seemoo.at_tracking_detection.database.repository.*
import de.seemoo.at_tracking_detection.database.viewmodel.NotificationViewModel
import de.seemoo.at_tracking_detection.notifications.NotificationBuilder
import de.seemoo.at_tracking_detection.notifications.NotificationService
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDateTime
import java.time.ZoneId
import de.seemoo.at_tracking_detection.util.SharedPrefs

class PhantomTrackerTest {
    private val database = mockk<AppDatabase>()
    private val scanDao = mockk<ScanDao>()
    private val scanRows = mutableMapOf<Int, Scan>()
    private lateinit var scans: ScanRepository
    private val deviceDao = mockk<DeviceDao>(relaxed = true)
    private val beaconDao = mockk<BeaconDao>(relaxed = true)
    private val locationDao = mockk<LocationDao>(relaxed = true)
    private val locationRows = mutableMapOf<Int, Location>()
    private val manager = mockk<NotificationManagerCompat>(relaxed = true)
    private val builder = mockk<NotificationBuilder>(relaxed = true)
    private val notificationModel = mockk<NotificationViewModel>(relaxed = true)
    private val deviceRows = mutableMapOf<String, BaseDevice>()
    private val beaconRows = mutableListOf<Beacon>()
    private lateinit var devices: DeviceRepository
    private lateinit var beacons: BeaconRepository
    private lateinit var service: NotificationService
    private lateinit var phantom: PhantomTracker
    private var serverTrackers: List<PhantomTrackerSpec>? = listOf(PhantomTrackerSpec(DeviceType.AIRTAG))
    private var fetches = 0
    private val source = object : PhantomTrackerSource() {
        override suspend fun fetch(): List<PhantomTrackerSpec>? { fetches++; return serverTrackers }
    }
    private val PHANTOM = PhantomTracker.addressFor(DeviceType.AIRTAG, "")
    private var now = LocalDateTime.of(2026, 11, 21, 12, 0)
    private val scanIds = mutableMapOf<LocalDateTime, Int>()

    @Before fun setup() {
        mockkStatic(android.os.Looper::class)
        every { android.os.Looper.getMainLooper() } returns mockk(relaxed = true)
        mockkObject(ATTrackingDetectionApplication.Companion)
        every { ATTrackingDetectionApplication.getAppContext() } returns mockk<Context>(relaxed = true)
        mockkStatic(PreferenceManager::class)
        every { PreferenceManager.getDefaultSharedPreferences(any()) } returns mockk<SharedPreferences>(relaxed = true)
        mockkObject(SharedPrefs)
        every { SharedPrefs.deactivateBackgroundScanning } returns false
        every { SharedPrefs.riskSensitivity } returns "low"
        every { manager.areNotificationsEnabled() } returns true
        coEvery { notificationModel.insertToDb(any()) } returns 77
        every { deviceDao.getByAddress(any()) } answers { deviceRows[firstArg()]?.copy() }
        coEvery { deviceDao.insert(any()) } coAnswers {
            val device = firstArg<BaseDevice>()
            deviceRows.putIfAbsent(device.address, device.copy(deviceId = deviceRows.size + 1))
            deviceRows.size.toLong()
        }
        coEvery { deviceDao.update(any()) } coAnswers {
            val device = firstArg<BaseDevice>()
            if (deviceRows[device.address]?.deviceId == device.deviceId) deviceRows[device.address] = device.copy()
        }
        coEvery { beaconDao.insert(any()) } coAnswers {
            beaconRows.add(firstArg<Beacon>().copy(beaconId = beaconRows.size + 1))
            beaconRows.size.toLong()
        }
        every { beaconDao.getDeviceBeacons(any()) } answers {
            val address = firstArg<String>()
            beaconRows.filter { it.deviceAddress == address }.sortedByDescending { it.receivedAt }
        }
        every { beaconDao.getDeviceBeaconsSince(any(), any()) } answers {
            val address = firstArg<String>()
            val since = secondArg<LocalDateTime>()
            beaconRows.filter { it.deviceAddress == address && it.receivedAt >= since }.sortedByDescending { it.receivedAt }
        }
        // Fake only transaction execution; repositories and production observation logic remain real.
        mockkStatic("androidx.room.RoomDatabaseKt")
        val transactionLock = Mutex()
        coEvery { database.withTransaction<Any?>(any()) } coAnswers {
            val block = secondArg<suspend () -> Any?>()
            transactionLock.withLock { block() }
        }
        coEvery { locationDao.insert(any()) } coAnswers {
            val id = locationRows.size + 1
            locationRows[id] = firstArg<Location>().copy(locationId = id)
            id.toLong()
        }
        every { locationDao.getLocationWithId(any()) } answers { locationRows[firstArg()] }
        devices = DeviceRepository(deviceDao)
        beacons = BeaconRepository(beaconDao)
        service = NotificationService(manager, builder, notificationModel)
        phantom = PhantomTracker(database, devices, beacons, source)
        scans = ScanRepository(scanDao)
        every { database.scanDao() } returns scanDao
        every { scanDao.scanWithId(any()) } answers { scanRows[firstArg()]?.copy() }
        coEvery { scanDao.insert(any()) } coAnswers {
            val id = (scanRows.keys.maxOrNull() ?: 0) + 1
            scanRows[id] = firstArg<Scan>().copy(scanId = id)
            id.toLong()
        }
        coEvery { scanDao.update(any()) } coAnswers {
            val row = firstArg<Scan>()
            scanRows[row.scanId] = row.copy()
        }
    }

    @After fun cleanup() = unmockkAll()

    private fun scan() = Scan(now.minusSeconds(20), false, 0).copy(
        scanId = scanIds.getOrPut(now) { scanIds.size + 1 }, endDate = now, duration = 20, noDevicesFound = 0).also { scanRows.putIfAbsent(it.scanId, it.copy()) }

    private suspend fun observe(locationId: Int? = null) =
        phantom.recordScan(scan(), started = true, failed = false, locationId = locationId)

    private fun location(ageMillis: Long = 0): android.location.Location {
        val fix = mockk<android.location.Location>()
        every { fix.latitude } returns 52.4
        every { fix.longitude } returns 13.0
        every { fix.hasAccuracy() } returns true
        every { fix.accuracy } returns 10f
        every { fix.time } returns millis() - ageMillis
        return fix
    }

    private fun millis() = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun validLocationIsAcceptedAndAssociated() = runBlocking {
        val fix = requireNotNull(PhantomTracker.currentLocation(location(), true, millis()))
        assertEquals(52.4, fix.latitude, 0.0)
        assertEquals(13.0, fix.longitude, 0.0)
        val locations = LocationRepository(locationDao)
        val id = locations.insert(Location(now, fix.longitude, fix.latitude, null, fix.accuracy)).toInt()
        observe(locationId = id)
        val saved = requireNotNull(locations.getLocationWithId(requireNotNull(beaconRows.single().locationId)))
        assertEquals(fix.latitude, saved.latitude, 0.0)
        assertEquals(fix.longitude, saved.longitude, 0.0)
        assertEquals(now, beaconRows.single().receivedAt)
    }

    private suspend fun unavailableLocation(enabled: Boolean) {
        val fix = PhantomTracker.currentLocation(location(), enabled, millis())
        assertNull(fix)
        observe()
        assertNull(beaconRows.single().locationId)
    }

    @Test fun permissionDeniedStillRecords() = runBlocking { unavailableLocation(false) }
    @Test fun servicesDisabledStillRecords() = runBlocking { unavailableLocation(false) }
    @Test fun locationSettingDisabledStillRecords() = runBlocking { unavailableLocation(false) }

    @Test fun nullLookupStillRecords() = runBlocking {
        assertNull(PhantomTracker.currentLocation(null, true, millis()))
        observe()
        assertNull(beaconRows.single().locationId)
    }

    @Test fun staleAndFutureLocationsAreRejected() {
        assertNull(PhantomTracker.currentLocation(location(121_000), true, millis()))
        assertNull(PhantomTracker.currentLocation(location(-1), true, millis()))
    }

    @Test fun zeroRealDevicesStillProducesFirstObservation() = runBlocking {
        assertEquals(0, scan().noDevicesFound)
        observe()
        assertEquals(1, beaconRows.size)
        assertEquals(now, devices.getDevice(PHANTOM)?.firstDiscovery)
        assertFalse(requireNotNull(devices.getDevice(PHANTOM)).notificationSent)
        coVerify(exactly = 0) { notificationModel.insertToDb(any()) }
    }

    @Test fun noExecutionOrRejectedFailedOrIncompleteScanProducesNothing() = runBlocking {
        assertTrue(beaconRows.isEmpty()) // construction alone never seeds anything
        phantom.recordScan(scan(), false, false, null)
        phantom.recordScan(scan(), true, true, null)
        phantom.recordScan(scan().copy(endDate = null), true, false, null)
        assertTrue(beaconRows.isEmpty())
        assertTrue(deviceRows.isEmpty())
        coVerify(exactly = 0) { database.withTransaction<Unit>(any()) }
    }

    @Test fun repeatedProcessingAndConcurrentRetriesDoNotDuplicate() = runBlocking {
        coroutineScope { repeat(5) { launch { observe() } } }
        observe()
        assertEquals(1, beaconRows.size)
        assertEquals(1, deviceRows.size)
    }

    @Test fun restartAndMultipleDaysPreserveIdentityAndMixedHistory() = runBlocking {
        observe(11)
        val first = requireNotNull(devices.getDevice(PHANTOM))
        now = now.plusMinutes(20)
        observe()
        phantom = PhantomTracker(database, devices, beacons, source)
        now = now.plusDays(2)
        observe(12)
        val last = requireNotNull(devices.getDevice(PHANTOM))
        assertEquals(first.deviceId, last.deviceId)
        assertEquals(first.uniqueId, last.uniqueId)
        assertEquals(first.firstDiscovery, last.firstDiscovery)
        assertEquals(now, last.lastSeen)
        assertEquals(listOf(11, null, 12), beaconRows.map { it.locationId })
        assertEquals(3, beacons.getDeviceBeacons(PHANTOM).size)
    }

    @Test fun stationaryScansKeepTheSameLocationAndDoNotMeetLocationCriteria() = runBlocking {
        repeat(4) { observe(42); now = now.plusHours(1) }
        val device = requireNotNull(devices.getDevice(PHANTOM))
        assertFalse(TrackingDetectorWorker.throwNotification(device, true, beacons, now))
        assertTrue(TrackingDetectorWorker.throwNotification(device, false, beacons, now))
    }

    @Test fun noLocationUsesExistingDurationCountAndPreferenceRules() = runBlocking {
        observe()
        var device = requireNotNull(devices.getDevice(PHANTOM))
        assertFalse(TrackingDetectorWorker.throwNotification(device, false, beacons, now))
        now = now.plusHours(1); observe()
        assertFalse(TrackingDetectorWorker.throwNotification(device, false, beacons, now))
        now = now.plusHours(1); observe()
        device = requireNotNull(devices.getDevice(PHANTOM))
        assertTrue(TrackingDetectorWorker.throwNotification(device, false, beacons, now))
        assertFalse(TrackingDetectorWorker.throwNotification(device, true, beacons, now))
        assertTrue(beaconRows.all { it.locationId == null })
    }

    @Test fun phantomAlertsOnlyAfterEvidenceAndPreservesCooldownAndRecency() = runBlocking {
        repeat(4) { observe(it + 1); now = now.plusHours(1) }
        val device = requireNotNull(devices.getDevice(PHANTOM))
        assertTrue(TrackingDetectorWorker.throwNotification(device, true, beacons, now))
        service.sendTrackingNotification(device)
        coVerify(exactly = 1) { notificationModel.insertToDb(PHANTOM) }
        verify { builder.buildTrackingNotification(match { it.address == PHANTOM }, 77) }
        verify { manager.notify(NotificationService.TRACKING_NOTIFICATION_TAG, 77, any()) }
        device.lastNotificationSent = now
        assertFalse(TrackingDetectorWorker.throwNotification(device, true, beacons, now.plusHours(1)))
        device.lastNotificationSent = null
        assertFalse(TrackingDetectorWorker.throwNotification(device, true, beacons, now.plusDays(2)))
    }

    @Test fun paranoidModeWarnsOnFirstSightingEvenWhenStationary() = runBlocking {
        every { SharedPrefs.riskSensitivity } returns ParanoidMode.SENSITIVITY
        observe(42)
        val device = requireNotNull(devices.getDevice(PHANTOM))
        assertTrue(TrackingDetectorWorker.throwNotification(device, true, beacons, now))
        assertTrue(TrackingDetectorWorker.throwNotification(device, false, beacons, now))
    }

    @Test fun paranoidModeRepeatsAfterMinutesButOnlyForNewSightings() = runBlocking {
        every { SharedPrefs.riskSensitivity } returns ParanoidMode.SENSITIVITY
        observe(42)
        val device = requireNotNull(devices.getDevice(PHANTOM))
        device.lastNotificationSent = now.plusSeconds(1)
        val cooldown = ParanoidMode.MINUTES_BETWEEN_NOTIFICATIONS
        assertFalse(TrackingDetectorWorker.throwNotification(device, true, beacons, now.plusMinutes(cooldown - 1)))
        // Cooldown over, but nothing seen since the last warning
        assertFalse(TrackingDetectorWorker.throwNotification(device, true, beacons, now.plusMinutes(cooldown).plusSeconds(2)))
        now = now.plusMinutes(cooldown).plusSeconds(1)
        observe(42)
        assertTrue(TrackingDetectorWorker.throwNotification(device, true, beacons, now.plusSeconds(1)))
    }

    @Test fun genuineWarningsRemainSuppressedAlongsidePhantom() = runBlocking {
        repeat(4) { observe(it + 1); now = now.plusHours(1) }
        repeat(3) { index ->
            val address = "AA:BB:CC:DD:EE:0$index"
            val genuine = requireNotNull(devices.getDevice(PHANTOM)).copy(address = address)
            devices.insert(genuine)
            beaconRows.filter { it.deviceAddress == PHANTOM }.forEach {
                beacons.insert(it.copy(deviceAddress = address))
            }
            assertTrue(TrackingDetectorWorker.throwNotification(genuine, true, beacons, now))
            service.sendTrackingNotification(genuine)
            assertEquals(4, beacons.getDeviceBeacons(address).size)
            coVerify(exactly = 0) { notificationModel.insertToDb(address) }
        }
        verify(exactly = 0) { manager.notify(any<String>(), any(), any()) }
    }

    @Test fun researchStatisticsExcludePhantomButKeepGenuineRecords() = runBlocking {
        observe()
        fun row(address: String) = DeviceBeaconNotification(
            1, "uuid", address, false, false, null, now, now, DeviceType.AIRTAG,
            beacons.getDeviceBeacons(address), emptyList(),
        )
        val genuine = row("AA:BB:CC:DD:EE:FF")
        val synthetic = row(PHANTOM)
        val result = SendStatisticsWorker.researchDevices(listOf(genuine, synthetic))
        assertEquals(listOf(genuine), result)
        assertEquals(1, synthetic.beacons.size)
        assertEquals(PHANTOM, beaconRows.single().deviceAddress)
    }

    @Test fun persistentIdentitySurvivesChangedCompletionTimeAndTimestampCollisions() = runBlocking {
        val first = scan()
        phantom.recordScan(first, true, false, null)
        val retry = first.copy(endDate = now.plusSeconds(1))
        PhantomTracker(database, devices, beacons, source).recordScan(retry, true, false, null)
        val other = first.copy(scanId = first.scanId + 1)
        scanRows[other.scanId] = other
        phantom.recordScan(other, true, false, null)
        phantom.recordScan(first.copy(scanId = 0), true, false, null)
        assertEquals(2, beaconRows.size)
        assertTrue(scanRows.values.all { it.phantomRecorded })
    }

    private fun scannerEnvironment(): android.bluetooth.le.BluetoothLeScanner {
        val app = mockk<ATTrackingDetectionApplication>()
        val context = mockk<Context>(relaxed = true)
        val manager = mockk<android.bluetooth.BluetoothManager>()
        val adapter = mockk<android.bluetooth.BluetoothAdapter>()
        val platform = mockk<android.bluetooth.le.BluetoothLeScanner>(relaxed = true)
        every { ATTrackingDetectionApplication.getCurrentApp() } returns app
        every { ATTrackingDetectionApplication.getAppContext() } returns context
        every { app.scanRepository } returns scans
        every { app.phantomTracker } returns phantom
        every { app.backgroundWorkScheduler } returns mockk(relaxed = true)
        every { app.locationProvider } returns mockk(relaxed = true)
        every { context.getSystemService(Context.BLUETOOTH_SERVICE) } returns manager
        every { manager.adapter } returns adapter
        every { adapter.isEnabled } returns true
        every { adapter.bluetoothLeScanner } returns platform
        every { SharedPrefs.useLocationInTrackingDetection } returns false
        mockkStatic(android.os.ParcelUuid::class)
        every { android.os.ParcelUuid.fromString(any()) } returns mockk(relaxed = true)
        mockkConstructor(android.bluetooth.le.ScanFilter.Builder::class)
        every { anyConstructed<android.bluetooth.le.ScanFilter.Builder>().setManufacturerData(any(), any(), any()) } answers { self as android.bluetooth.le.ScanFilter.Builder }
        every { anyConstructed<android.bluetooth.le.ScanFilter.Builder>().setManufacturerData(any(), any()) } answers { self as android.bluetooth.le.ScanFilter.Builder }
        every { anyConstructed<android.bluetooth.le.ScanFilter.Builder>().setServiceUuid(any()) } answers { self as android.bluetooth.le.ScanFilter.Builder }
        every { anyConstructed<android.bluetooth.le.ScanFilter.Builder>().setServiceData(any(), any(), any()) } answers { self as android.bluetooth.le.ScanFilter.Builder }
        every { anyConstructed<android.bluetooth.le.ScanFilter.Builder>().build() } returns mockk(relaxed = true)
        mockkObject(de.seemoo.at_tracking_detection.database.models.device.DeviceManager)
        every { de.seemoo.at_tracking_detection.database.models.device.DeviceManager.scanFilter } returns emptyList()
        mockkConstructor(android.bluetooth.le.ScanSettings.Builder::class)
        every { anyConstructed<android.bluetooth.le.ScanSettings.Builder>().setScanMode(any()) } answers { self as android.bluetooth.le.ScanSettings.Builder }
        every { anyConstructed<android.bluetooth.le.ScanSettings.Builder>().build() } returns mockk(relaxed = true)
        return platform
    }

    @Test fun manualScannerWiresEmptyRejectedAndFailedAttemptsToRecorder() = runBlocking {
        scannerEnvironment()
        val orchestrator = de.seemoo.at_tracking_detection.util.ble.ScanOrchestrator
        val scanner = de.seemoo.at_tracking_detection.util.ble.BLEScanner
        mockkObject(orchestrator)
        every { orchestrator.getLeScanner() } returns mockk(relaxed = true)
        every { orchestrator.stopScan(any(), any()) } just Runs
        var accepted = false
        var fail = false
        every { orchestrator.startScan(any(), any(), any(), any(), any(), any(), any()) } answers {
            if (accepted) arg<(() -> Unit)?>(6)?.invoke()
            if (fail) arg<android.bluetooth.le.ScanCallback>(3).onScanFailed(2)
        }
        // Exercise the same start/complete API used by ScanFragment; radio stop is separate.
        scanner.stopBluetoothScan()
        var manual = scanner.beginManualScan()
        scanner.startBluetoothScan(ATTrackingDetectionApplication.getAppContext())
        manual.complete(0).join()
        scanner.stopBluetoothScan()
        assertTrue(beaconRows.isEmpty())
        accepted = true
        fail = true
        manual = scanner.beginManualScan()
        scanner.startBluetoothScan(ATTrackingDetectionApplication.getAppContext())
        manual.complete(0).join()
        scanner.stopBluetoothScan()
        assertTrue(beaconRows.isEmpty())
        fail = false
        scanner.startBluetoothScan(ATTrackingDetectionApplication.getAppContext())
        // The foreground radio is already running when the manual screen opens.
        assertEquals(2, scanRows.size)
        manual = scanner.beginManualScan()
        manual.complete(0).join()
        manual.complete(0).join()
        scanner.stopBluetoothScan()
        assertEquals(1, beaconRows.size)
        assertNull(beaconRows.single().locationId)
        assertEquals(3, scanRows.size)
        assertEquals(1, scanRows.values.count { it.phantomRecorded })
        assertTrue(scanRows.values.all { it.isManual && it.endDate != null })
        val scheduler = requireNotNull(ATTrackingDetectionApplication.getCurrentApp()).backgroundWorkScheduler
        verify(exactly = 1) { scheduler.scheduleTrackingDetector() }
    }

    @Test fun permanentPendingIntentScannerWiresAcceptedEmptyRejectedAndFailedWindows() = runBlocking {
        val platform = scannerEnvironment()
        mockkObject(de.seemoo.at_tracking_detection.util.Utility)
        every { de.seemoo.at_tracking_detection.util.Utility.checkBluetoothPermission() } returns true
        mockkObject(de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor)
        every { de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor.addListener(any()) } just Runs
        mockkStatic(android.app.PendingIntent::class)
        every { android.app.PendingIntent.getBroadcast(any(), any(), any(), any()) } returns mockk(relaxed = true)
        mockkConstructor(android.content.Intent::class)
        every { anyConstructed<android.content.Intent>().setAction(any()) } answers { self as android.content.Intent }
        every { platform.startScan(any(), any(), any<android.app.PendingIntent>()) } returns 1
        PermanentBluetoothScanner.startPendingIntentScan()
        PermanentBluetoothScanner.finishPhantomWindow().join()
        assertTrue(beaconRows.isEmpty())
        every { platform.startScan(any(), any(), any<android.app.PendingIntent>()) } returns 0
        PermanentBluetoothScanner.startPendingIntentScan()
        PermanentBluetoothScanner.scanFailed()
        PermanentBluetoothScanner.finishPhantomWindow().join()
        assertTrue(beaconRows.isEmpty())
        PermanentBluetoothScanner.startPendingIntentScan()
        PermanentBluetoothScanner.startPendingIntentScan()
        PermanentBluetoothScanner.finishPhantomWindow().join()
        PermanentBluetoothScanner.finishPhantomWindow().join()
        PermanentBluetoothScanner.scanFailed()
        assertEquals(1, beaconRows.size)
        assertNull(beaconRows.single().locationId)
        assertFalse(scanRows.values.single().isManual)
    }

    @Test fun permanentCallbackLeaseWiresPlatformAcceptanceWithoutRealResults() = runBlocking {
        scannerEnvironment()
        mockkObject(de.seemoo.at_tracking_detection.util.Utility)
        every { de.seemoo.at_tracking_detection.util.Utility.checkBluetoothPermission() } returns true
        val orchestrator = de.seemoo.at_tracking_detection.util.ble.ScanOrchestrator
        mockkObject(orchestrator)
        val accepted = java.util.concurrent.CountDownLatch(1)
        every { orchestrator.ensureRunningLease(any(), any(), any(), any(), any(), any()) } answers {
            arg<(() -> Unit)?>(4)?.invoke()
            accepted.countDown()
        }
        every { orchestrator.stopScan(any(), any()) } just Runs
        every { orchestrator.releaseLease(any()) } just Runs
        try {
            PermanentBluetoothScanner.scan()
            assertTrue(accepted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            PermanentBluetoothScanner.finishPhantomWindow().join()
            assertEquals(1, beaconRows.size)
            assertNull(beaconRows.single().locationId)
        } finally {
            PermanentBluetoothScanner.stopPermanentScan()
            PermanentBluetoothScanner.scanFailed()
        }
    }

    @Test fun unrelatedNotificationsRemainOperational() {
        service.sendBLEErrorNotification()
        service.sendObserveTrackerFailedNotification()
        service.sendObserveTrackerNotification("AA:BB:CC:DD:EE:FF", "AIRTAG", 60, false)
        verify(exactly = 3) { manager.notify(any<String>(), any(), any()) }
        service.sendObserveTrackerNotification("AA:BB:CC:DD:EE:FF", "AIRTAG", 60, true)
        verify(exactly = 3) { manager.notify(any<String>(), any(), any()) }
    }

    @Test fun serverListDecidesWhichTrackersAreRecorded() = runBlocking {
        serverTrackers = listOf(
            PhantomTrackerSpec(DeviceType.SCHWERER_GUSTAV, rssi = -42, name = "Gustav"),
            PhantomTrackerSpec(DeviceType.BUTTPLUG, rssi = -80),
        )
        observe(5)
        val gustav = PhantomTracker.addressFor(DeviceType.SCHWERER_GUSTAV, "")
        val plug = PhantomTracker.addressFor(DeviceType.BUTTPLUG, "")
        assertEquals(setOf(gustav, plug), deviceRows.keys)
        assertEquals(DeviceType.SCHWERER_GUSTAV, deviceRows[gustav]?.deviceType)
        assertEquals("Gustav", deviceRows[gustav]?.name)
        assertEquals(listOf(-42, -80), beaconRows.map { it.rssi })
        assertTrue(beaconRows.all { it.locationId == 5 })
        // Toggled off on the server: the next scan records only what is still listed.
        serverTrackers = listOf(PhantomTrackerSpec(DeviceType.BUTTPLUG, rssi = -70))
        now = now.plusMinutes(10); observe()
        assertEquals(1, beacons.getDeviceBeacons(gustav).size)
        assertEquals(2, beacons.getDeviceBeacons(plug).size)
        assertTrue(PhantomTracker.allowsTrackingWarning(gustav))
    }

    @Test fun unreachableOrEmptyServerRecordsNothingAndAlreadyRecordedScansSkipTheRequest() = runBlocking {
        serverTrackers = null
        observe()
        serverTrackers = emptyList()
        observe()
        assertTrue(beaconRows.isEmpty())
        assertFalse(scanRows.values.single().phantomRecorded)
        serverTrackers = listOf(PhantomTrackerSpec(DeviceType.AIRTAG))
        observe()
        observe()
        assertEquals(1, beaconRows.size)
        assertEquals(3, fetches)
    }

    @Test fun newestServerListDecidesWhetherBadAppleIsInRange() = runBlocking {
        val writes = mutableListOf<Boolean>()
        every { SharedPrefs.badAppleInRange = any() } answers { writes += firstArg<Boolean>() }
        serverTrackers = listOf(PhantomTrackerSpec(DeviceType.AIRTAG), PhantomTrackerSpec(DeviceType.BAD_APPLE))
        observe()
        // No answer leaves it as it was; an answer without one (also `[]`) takes it out of range.
        serverTrackers = null
        now = now.plusMinutes(10); observe()
        serverTrackers = emptyList()
        now = now.plusMinutes(10); observe()
        assertEquals(listOf(true, false), writes)
        assertEquals(DeviceType.BAD_APPLE, deviceRows[PhantomTracker.addressFor(DeviceType.BAD_APPLE, "")]?.deviceType)
        assertTrue(PhantomTracker.parseTrackers("""[{"type": "bad_apple"}]""").single().type == DeviceType.BAD_APPLE)
    }

    @Test fun parsesServerResponse() {
        val parsed = PhantomTracker.parseTrackers("""
            [{"type": "airtag", "rssi": -42},
             {"type": "SAMSUNG_SMART_FRIDGE", "id": "kitchen", "name": "Fridge", "rssi": -71, "extra": true},
             {"type": "samsung_smart_fridge", "id": "garage"},
             {"type": "airtag", "rssi": -50},
             {"type": "teapot"}, {"rssi": -1}, 42]
        """)
        assertEquals(listOf(
            PhantomTrackerSpec(DeviceType.AIRTAG, "", -42),
            PhantomTrackerSpec(DeviceType.SAMSUNG_SMART_FRIDGE, "kitchen", -71, "Fridge"),
            PhantomTrackerSpec(DeviceType.SAMSUNG_SMART_FRIDGE, "garage", PhantomTracker.DEFAULT_RSSI),
        ), parsed)
        assertNotEquals(parsed[1].address, parsed[2].address)
        assertTrue(parsed.all { PhantomTracker.isPhantom(it.address) })
        assertEquals(parsed[1].address, PhantomTracker.addressFor(DeviceType.SAMSUNG_SMART_FRIDGE, "kitchen"))
        assertFalse(PhantomTracker.isPhantom("AA:BB:CC:DD:EE:FF"))
    }
}
