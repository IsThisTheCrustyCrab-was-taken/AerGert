package de.seemoo.at_tracking_detection.capture.upload

import android.content.Context
import android.net.ConnectivityManager
import de.seemoo.at_tracking_detection.capture.data.CaptureLocation
import de.seemoo.at_tracking_detection.capture.data.CaptureSample
import de.seemoo.at_tracking_detection.util.DeviceIdentity
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import timber.log.Timber
import de.seemoo.at_tracking_detection.server.ServerClient
import de.seemoo.at_tracking_detection.server.UploadOutcome

/**
 * DEBUG ONLY, for live debugging: sends the samples and location fixes of every capture flush (about every 5 s) to
 * `PUT v1/devices/{deviceId}/scans/{timestampMillis}` right away, so the server sees scans as they happen.
 *
 * Deliberately simple and not careful with data: only on unmetered networks, no retries, and a
 * batch that cannot be sent is dropped (it is still part of the full session upload later). Runs
 * whenever [CaptureUploadConfig.isActive]. Before any real use this needs rethinking: it streams
 * the raw advertisements of bystanders' devices and the recorder's exact position to the server within seconds.
 *
 * @param scope sends run here, one at a time; cancelling it stops the uploader.
 */
class LiveScanUploader(private val context: Context, scope: CoroutineScope) {

    private class Batch(val timestampMillis: Long, val locations: List<CaptureLocation>, val samples: List<CaptureSample>)

    // A slow server must not hold up capture or pile up memory: keep only the newest few batches.
    private val batches = Channel<Batch>(MAX_PENDING, BufferOverflow.DROP_OLDEST)

    init {
        scope.launch {
            for (batch in batches) send(batch)
        }
    }

    /** Queues one flushed batch, [timestampMillis] being the time it was cut. Never blocks. */
    fun offer(timestampMillis: Long, locations: List<CaptureLocation>, samples: List<CaptureSample>) {
        if ((locations.isEmpty() && samples.isEmpty()) || !CaptureUploadConfig.isActive) return
        batches.trySend(Batch(timestampMillis, locations, samples))
    }

    private fun send(batch: Batch) {
        if (!isUnmetered()) return
        val body = ByteArrayOutputStream().also { CaptureUploadRecords.writeScanBody(it, batch.locations, batch.samples) }.toByteArray()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val outcome = ServerClient.fromConfig()
            .putScan(DeviceIdentity.deviceId(context), batch.timestampMillis, body, sha256)
        if (outcome is UploadOutcome.Success) {
            Timber.d("Live scan upload: ${batch.samples.size} samples, ${batch.locations.size} fixes, ${body.size} bytes (${outcome.message})")
        } else {
            Timber.w("Live scan upload: dropped ${batch.samples.size} samples, ${batch.locations.size} fixes: ${outcome.message}")
        }
    }

    private fun isUnmetered(): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return connectivity.activeNetwork != null && !connectivity.isActiveNetworkMetered
    }

    private companion object {
        const val MAX_PENDING = 4
    }
}
