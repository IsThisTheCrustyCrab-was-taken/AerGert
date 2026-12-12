package de.seemoo.at_tracking_detection

import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import de.seemoo.at_tracking_detection.database.AppDatabase
import de.seemoo.at_tracking_detection.database.models.Location
import de.seemoo.at_tracking_detection.database.models.Scan
import de.seemoo.at_tracking_detection.database.repository.*
import de.seemoo.at_tracking_detection.database.viewmodel.NotificationViewModel
import de.seemoo.at_tracking_detection.detection.PhantomTracker
import de.seemoo.at_tracking_detection.detection.TrackingDetectorWorker
import de.seemoo.at_tracking_detection.notifications.NotificationBuilder
import de.seemoo.at_tracking_detection.notifications.NotificationService
import de.seemoo.at_tracking_detection.util.SharedPrefs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** Synthetic dated evidence in a separate database; delivery uses the real Android notification service. */
@RunWith(AndroidJUnit4::class)
class CtfNotificationDeliveryTest {
    @Test fun persistedEvidenceReachesAndroidNotificationAndHonorsCooldownAndGenuineSuppression() = runBlocking {
        assertFalse("Never participate in the study", SharedPrefs.shareData)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val devices = DeviceRepository(database.deviceDao())
        val beacons = BeaconRepository(database.beaconDao())
        val scans = ScanRepository(database.scanDao())
        val notifications = NotificationRepository(database.notificationDao())
        val recorder = PhantomTracker(database, devices, beacons, FixedPhantomSource)
        val compat = NotificationManagerCompat.from(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val service = NotificationService(compat, NotificationBuilder(context), NotificationViewModel(notifications))
        val originalSensitivity = SharedPrefs.riskSensitivity
        val originalLocation = SharedPrefs.useLocationInTrackingDetection
        val originalDisabled = SharedPrefs.deactivateBackgroundScanning
        val originalLastScan = SharedPrefs.lastScanDate
        val originalHint = SharedPrefs.showTooManyNotificationsHint
        val now = LocalDateTime.now()
        // Keep test notification IDs separate from the installed app's historical notifications.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO sqlite_sequence(name, seq) VALUES ('notification', 1000000000)")
        try {
            assertTrue("Grant notification permission on the test emulator", compat.areNotificationsEnabled())
            SharedPrefs.riskSensitivity = "medium"
            SharedPrefs.useLocationInTrackingDetection = true
            SharedPrefs.deactivateBackgroundScanning = false
            SharedPrefs.lastScanDate = now
            service.setup()
            val factory = object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String,
                                          workerParameters: WorkerParameters): ListenableWorker =
                    TrackingDetectorWorker(appContext, workerParameters, service, devices, beacons, notifications)
            }
            suspend fun detect(): Int {
                val result = TestListenableWorkerBuilder<TrackingDetectorWorker>(context)
                    .setWorkerFactory(factory).build().doWork()
                assertTrue(result is ListenableWorker.Result.Success)
                return (result as ListenableWorker.Result.Success).outputData.getInt("sentNotifications", -1)
            }
            suspend fun record(index: Int) {
                val at = now.minusMinutes((3 - index) * 40L)
                val locationId = database.locationDao().insert(
                    Location(at, 13.0 + index * 0.01, 52.4 + index * 0.01, null, 10f)).toInt()
                val row = Scan(at.minusSeconds(20), index == 3, 0).apply {
                    endDate = at
                    duration = 20
                    noDevicesFound = 0
                }
                val persisted = row.copy(scanId = scans.insert(row).toInt())
                recorder.recordScan(persisted, true, false, locationId)
                // A new recorder instance must still deduplicate by persistent scan identity.
                PhantomTracker(database, devices, beacons, FixedPhantomSource).recordScan(
                    persisted.copy(endDate = at.plusSeconds(1)), true, false, locationId)
            }
            record(0)
            assertEquals(0, detect())
            assertTrue(notifications.getAllNotifications().isEmpty())
            for (index in 1..3) record(index)
            assertEquals(4, beacons.getDeviceBeacons(PHANTOM_ADDRESS).size)

            val phantom = requireNotNull(devices.getDevice(PHANTOM_ADDRESS))
            val genuine = phantom.copy(deviceId = 0, address = "02:43:54:46:10:02", uniqueId = "ctf-delivery-fixture")
            devices.insert(genuine)
            beacons.getDeviceBeacons(phantom.address).forEach {
                beacons.insert(it.copy(beaconId = 0, deviceAddress = genuine.address))
            }
            assertEquals(1, detect())
            val saved = notifications.getAllNotifications().single()
            assertEquals(PHANTOM_ADDRESS, saved.deviceAddress)
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (manager.activeNotifications.none {
                    it.tag == NotificationService.TRACKING_NOTIFICATION_TAG && it.id == saved.notificationId
                } && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
            val delivered = manager.activeNotifications.single {
                it.tag == NotificationService.TRACKING_NOTIFICATION_TAG && it.id == saved.notificationId
            }
            assertNotNull(delivered.notification.contentIntent)
            assertTrue(requireNotNull(devices.getDevice(phantom.address)).notificationSent)
            assertNotNull(requireNotNull(devices.getDevice(phantom.address)).lastNotificationSent)
            assertFalse(requireNotNull(devices.getDevice(genuine.address)).notificationSent)
            assertEquals(0, detect())
            service.sendTrackingNotification(genuine)
            assertEquals(1, notifications.getAllNotifications().size)
        } finally {
            notifications.getAllNotifications().forEach {
                compat.cancel(NotificationService.TRACKING_NOTIFICATION_TAG, it.notificationId)
            }
            database.close()
            SharedPrefs.riskSensitivity = originalSensitivity
            SharedPrefs.useLocationInTrackingDetection = originalLocation
            SharedPrefs.deactivateBackgroundScanning = originalDisabled
            SharedPrefs.lastScanDate = originalLastScan
            SharedPrefs.showTooManyNotificationsHint = originalHint
        }
        assertFalse(SharedPrefs.shareData)
    }
}
