package de.seemoo.at_tracking_detection

import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanSettings
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.seemoo.at_tracking_detection.util.ble.ScanOrchestrator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CtfScanOwnershipTest {
    @Test fun stoppingRejectedBackgroundAttemptDoesNotReleaseForegroundOwner() {
        val foreground = object : ScanCallback() {}
        val background = object : ScanCallback() {}
        val started = CountDownLatch(1)
        val unexpectedStart = CountDownLatch(1)
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            ScanOrchestrator.startScan("CTF-owner-test", emptyList(), settings, foreground,
                ScanOrchestrator.Priority.HIGH, onStarted = { started.countDown() })
            assertTrue("Platform did not accept the foreground scan", started.await(5, TimeUnit.SECONDS))
            ScanOrchestrator.startScan("CTF-rejected-test", emptyList(), settings, background,
                ScanOrchestrator.Priority.MEDIUM, onStarted = { unexpectedStart.countDown() })
            ScanOrchestrator.stopScan("CTF-rejected-test", background)
            ScanOrchestrator.startScan("CTF-rejected-test", emptyList(), settings, background,
                ScanOrchestrator.Priority.MEDIUM, onStarted = { unexpectedStart.countDown() })
            assertFalse("A rejected stop cleared the foreground owner",
                unexpectedStart.await(1, TimeUnit.SECONDS))
        } finally {
            ScanOrchestrator.stopScan("CTF-owner-test", foreground)
        }
    }
}
