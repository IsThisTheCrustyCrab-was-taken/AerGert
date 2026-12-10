package de.seemoo.at_tracking_detection.capture

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import de.seemoo.at_tracking_detection.util.Utility
import de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor
import timber.log.Timber

/**
 * Runs one long-lived BLE scan for capture mode.
 *
 * Why not `ScanOrchestrator`? The orchestrator manages a single scan slot for the app's regular
 * scanners; our scan would preempt the permanent scanner's lease (or be preempted by the manual
 * scan screen). Android itself supports several concurrent scan clients per app, so capture mode
 * runs its own scan next to the others. We start it once and only restart it after a failure or a
 * Bluetooth toggle, with a delay of at least [RESTART_DELAY_MS] to stay below Android's limit of
 * 5 scan starts per 30 seconds per app.
 *
 * @param census scan without filters (only delivers results while the screen is on).
 */
class CaptureScanner(
    private val context: Context,
    private val census: Boolean,
    private val onResult: (ScanResult) -> Unit,
    private val onFailure: (errorCode: Int) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var wanted = false

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = onResult(result)

        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(onResult)

        override fun onScanFailed(errorCode: Int) {
            Timber.e("Capture scan failed: $errorCode")
            running = false
            onFailure(errorCode)
            scheduleStart(RESTART_DELAY_MS)
        }
    }

    private val bluetoothListener = object : BluetoothStateMonitor.Listener {
        override fun onBluetoothStateChanged(enabled: Boolean) {
            if (!wanted) return
            // Turning Bluetooth off silently ends the scan; start again once it is back on.
            if (enabled) scheduleStart(INITIAL_DELAY_MS) else running = false
        }
    }

    fun start() {
        wanted = true
        BluetoothStateMonitor.addListener(bluetoothListener) // also triggers a first start if BT is on
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        wanted = false
        handler.removeCallbacksAndMessages(null)
        BluetoothStateMonitor.removeListener(bluetoothListener)
        if (!running) return
        try {
            scanner()?.stopScan(callback)
        } catch (t: Throwable) {
            Timber.w(t, "Capture scan stop failed (ignored)")
        }
        running = false
    }

    private fun scheduleStart(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startNow() }, delayMs)
    }

    @SuppressLint("MissingPermission")
    private fun startNow() {
        if (!wanted || running) return
        if (!Utility.checkBluetoothPermission()) {
            Timber.w("Capture scan: Bluetooth permission missing")
            return
        }
        val scanner = scanner() ?: return
        try {
            scanner.startScan(filters(), settings(), callback)
            running = true
            Timber.d("Capture scan started (census=$census)")
        } catch (t: Throwable) {
            Timber.e(t, "Capture scan could not be started, retrying later")
            scheduleStart(RESTART_DELAY_MS)
        }
    }

    private fun scanner() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
        ?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner

    private fun filters(): List<ScanFilter> = if (census) emptyList() else CaptureFilters.scanFilters

    private fun settings(): ScanSettings = ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
        .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
        .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
        .setReportDelay(0)
        .build()

    private companion object {
        const val INITIAL_DELAY_MS = 500L
        const val RESTART_DELAY_MS = 30_000L
    }
}
