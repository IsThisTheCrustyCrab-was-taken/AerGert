package de.seemoo.at_tracking_detection.capture

import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import de.seemoo.at_tracking_detection.capture.data.CaptureLocation
import de.seemoo.at_tracking_detection.capture.data.CaptureRepository
import de.seemoo.at_tracking_detection.capture.upload.LiveScanUploader
import de.seemoo.at_tracking_detection.detection.ParanoidMode
import de.seemoo.at_tracking_detection.notifications.ServerMessages
import de.seemoo.at_tracking_detection.util.SharedPrefs
import de.seemoo.at_tracking_detection.worker.BackgroundWorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Foreground service that runs capture mode.
 *
 * Wiring:
 * ```
 * CaptureScanner ──results──► SampleBuffer ◄──fixes── CaptureLocationTracker
 *                                  │ every flushIntervalMs
 *                                  ▼
 *                        CaptureSessionManager ──closed session──► ProcessCaptureWorker
 * ```
 * Start and stop it with [start] and [stop]. Stopping is graceful: buffered data is written and
 * the last session is closed and queued for processing.
 *
 * Built for Android 12–14. Started from the foreground (settings, debug screen, or MainActivity when
 * capture mode is on) or after boot / app update (ScheduleWorkersReceiver); afterwards it keeps
 * running with the screen off.
 */
@AndroidEntryPoint
class CaptureService : Service() {

    @Inject lateinit var repository: CaptureRepository
    @Inject lateinit var backgroundWorkScheduler: BackgroundWorkScheduler
    @Inject lateinit var policy: CapturePolicy

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private var messagesJob: Job? = null
    private var isCapturing = false
    private var isCensus = false

    private lateinit var buffer: SampleBuffer
    private lateinit var sessionManager: CaptureSessionManager
    private var scanner: CaptureScanner? = null
    private var locationTracker: CaptureLocationTracker? = null
    private var liveUploader: LiveScanUploader? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SharedPrefs.captureModeEnabled = false
            if (isCapturing) stopCapture() else stopSelf()
            return START_NOT_STICKY
        }
        if (!isCapturing) {
            // A null intent means Android restarted us after killing the process: resume normal capture.
            startCapture(census = intent?.getBooleanExtra(EXTRA_CENSUS, false) ?: false)
        }
        return START_STICKY
    }

    private fun startCapture(census: Boolean) {
        isCensus = census
        buffer = SampleBuffer(policy.sampleIntervalMs)
        sessionManager = CaptureSessionManager(
            repository = repository,
            policy = policy,
            isCensus = census,
            readBattery = ::batteryPercent,
            readBondedAddresses = ::bondedAddresses,
            onSessionClosed = { sessionId -> backgroundWorkScheduler.scheduleCaptureProcessing(sessionId) },
        )
        val tracker = CaptureLocationTracker(this, onFix = ::onLocation)
        val paranoid = ParanoidMode.isActive
        if (!enterForeground(withLocation = tracker.hasPermission(paranoid))) {
            stopSelf()
            return
        }
        isCapturing = true
        acquireWakeLock()
        liveUploader = LiveScanUploader(this, scope)

        loopJob = scope.launch {
            sessionManager.start()
            withContext(Dispatchers.Main) {
                scanner = CaptureScanner(
                    this@CaptureService, census, ::onScanResult, sessionManager::recordScanFailure
                ).also { it.start() }
                locationTracker = tracker.also { it.start(paranoid) }
            }
            while (isActive) {
                delay(policy.flushIntervalMs)
                flushOnce()
            }
        }
        // Debug builds with a server: pick up server messages more often than scans end (see ServerMessages).
        messagesJob = scope.launch {
            while (isActive) {
                ServerMessages.check(this@CaptureService)
                delay(ServerMessages.CAPTURE_INTERVAL_MS)
            }
        }
    }

    private suspend fun flushOnce() {
        val paranoid = ParanoidMode.isActive
        followParanoidMode(paranoid)
        val (samples, locations) = buffer.drain()
        // Debug builds with upload on: send this batch to the server right away (see LiveScanUploader).
        liveUploader?.offer(System.currentTimeMillis(), liveLocations(locations, paranoid), samples)
        if (sessionManager.flush(samples, locations) != null) {
            sessionManager.context?.let { buffer.forgetSessionsOtherThan(it.sessionId) }
        }
        CaptureNotifications.update(this, sessionManager.currentSession, isCensus)
    }

    /** Restarts location tracking when paranoid mode was switched on or off since it started. */
    private suspend fun followParanoidMode(paranoid: Boolean) {
        val tracker = locationTracker ?: return
        if (!isCapturing || tracker.isParanoid == paranoid) return
        Timber.i("Capture: paranoid mode ${if (paranoid) "on" else "off"}, restarting location tracking")
        withContext(Dispatchers.Main) {
            // stopCapture() runs on the main thread too: never resubscribe after it stopped the tracker
            if (!isCapturing) return@withContext
            tracker.stop()
            tracker.start(paranoid)
        }
    }

    /**
     * Locations for a live upload. In paranoid mode every batch carries a position if there is any:
     * without a new fix in this batch, the newest one seen so far (its own timestamp shows how old it is).
     * Only for the upload, so the session's stored track has no duplicates.
     */
    private fun liveLocations(locations: List<CaptureLocation>, paranoid: Boolean): List<CaptureLocation> {
        if (!paranoid || locations.isNotEmpty()) return locations
        val last = locationTracker?.lastLocation ?: return locations
        return listOf(last.toCaptureLocation(sessionManager.context?.sessionId ?: 0))
    }

    private fun stopCapture() {
        isCapturing = false
        messagesJob?.cancel()
        scanner?.stop()
        locationTracker?.stop()
        scope.launch {
            loopJob?.cancelAndJoin()
            flushOnce()
            sessionManager.stop()
            withContext(Dispatchers.Main) {
                releaseWakeLock()
                ServiceCompat.stopForeground(this@CaptureService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        // Normally we get here through stopCapture(). If not (e.g. stopService was called),
        // still close the session so its data gets processed.
        if (isCapturing) {
            isCapturing = false
            messagesJob?.cancel()
            scanner?.stop()
            locationTracker?.stop()
            releaseWakeLock()
            CoroutineScope(Dispatchers.IO).launch {
                loopJob?.cancelAndJoin()
                flushOnce()
                sessionManager.stop()
            }
        } else {
            scope.coroutineContext[Job]?.cancel()
        }
        super.onDestroy()
    }

    // ── Callbacks ──

    private fun onScanResult(result: ScanResult) {
        val context = sessionManager.context ?: return
        val timestamp = SampleFactory.wallClockMillis(result.timestampNanos)
        buffer.offer(context.sessionId, result.device.address, timestamp) {
            SampleFactory.create(result, context, timestamp)
        }
    }

    private fun onLocation(location: Location, addedMeters: Double) {
        val context = sessionManager.context ?: return
        sessionManager.addDistance(addedMeters)
        buffer.offer(location.toCaptureLocation(context.sessionId))
    }

    private fun Location.toCaptureLocation(sessionId: Long) = CaptureLocation(
        sessionId = sessionId,
        timestampMillis = time,
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = accuracy,
        speedMetersPerSecond = if (hasSpeed()) speed else null,
    )

    // ── Helpers ──

    /** Promotes the service to the foreground. Returns false if Android refused. */
    private fun enterForeground(withLocation: Boolean): Boolean {
        var types = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (withLocation) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        return try {
            ServiceCompat.startForeground(
                this, CaptureNotifications.ONGOING_NOTIFICATION_ID,
                CaptureNotifications.ongoing(this, null, isCensus), types,
            )
            true
        } catch (t: Throwable) {
            Timber.e(t, "Capture: could not start foreground service")
            false
        }
    }

    private fun acquireWakeLock() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AirGuard::CaptureMode").apply {
            // Safety net: never hold the CPU awake for more than a day if something goes wrong.
            acquire(TimeUnit.HOURS.toMillis(24))
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun batteryPercent(): Int? =
        (getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 }

    /** Addresses of paired devices; scan results of these report their resolved identity address. */
    @SuppressLint("MissingPermission")
    private fun bondedAddresses(): Set<String> = try {
        (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter?.bondedDevices?.map { it.address }?.toSet().orEmpty()
    } catch (e: SecurityException) {
        Timber.w("Capture: cannot read bonded devices: ${e.message}")
        emptySet()
    }

    companion object {
        const val ACTION_STOP = "de.seemoo.at_tracking_detection.capture.STOP"
        private const val EXTRA_CENSUS = "census"

        /**
         * Starts capture mode. Must be called while the app is in the foreground, or from a
         * BOOT_COMPLETED / MY_PACKAGE_REPLACED receiver.
         * @param census scan without any filters (results only arrive while the screen is on).
         */
        fun start(context: Context, census: Boolean = false) {
            val intent = Intent(context, CaptureService::class.java).putExtra(EXTRA_CENSUS, census)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Stops capture mode gracefully (writes buffered data, closes and processes the session). */
        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}
