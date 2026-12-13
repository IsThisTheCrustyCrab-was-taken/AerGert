package de.seemoo.at_tracking_detection.ui.debug

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import de.seemoo.at_tracking_detection.R
import de.seemoo.at_tracking_detection.capture.CaptureFilters
import de.seemoo.at_tracking_detection.capture.CaptureService
import de.seemoo.at_tracking_detection.capture.data.CaptureRepository
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfig.Keys
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore
import de.seemoo.at_tracking_detection.capture.data.CaptureSession
import de.seemoo.at_tracking_detection.capture.processing.CensusAddress
import de.seemoo.at_tracking_detection.capture.processing.FilterCoverage
import de.seemoo.at_tracking_detection.capture.processing.ProcessCaptureWorker
import de.seemoo.at_tracking_detection.capture.processing.ProcessingParams
import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadConfig
import de.seemoo.at_tracking_detection.worker.BackgroundWorkScheduler
import de.seemoo.at_tracking_detection.worker.WorkerConstants
import de.seemoo.at_tracking_detection.util.DeviceIdentity
import de.seemoo.at_tracking_detection.util.SharedPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import de.seemoo.at_tracking_detection.server.ServerClient
import de.seemoo.at_tracking_detection.server.UploadOutcome
import de.seemoo.at_tracking_detection.server.ServerConfig

/**
 * Debug screen for capture mode. Keeps the screen on while open, which census sessions need.
 */
@AndroidEntryPoint
class CaptureDebugFragment : Fragment() {

    @Inject lateinit var repository: CaptureRepository
    @Inject lateinit var params: ProcessingParams
    @Inject lateinit var backgroundWorkScheduler: BackgroundWorkScheduler

    private lateinit var report: TextView
    private lateinit var uploadStatus: TextView
    private var uploadWorkState: String = "-"

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                repository.checkpoint()
                requireContext().contentResolver.openOutputStream(uri)?.use { output ->
                    repository.databaseFile().inputStream().use { it.copyTo(output) }
                }
            }
            showMessage("Capture database exported")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_capture_debug, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        report = view.findViewById(R.id.capture_report)
        val sessionsText = view.findViewById<TextView>(R.id.capture_sessions)

        view.findViewById<View>(R.id.capture_start).setOnClickListener {
            SharedPrefs.captureModeEnabled = true
            CaptureService.start(requireContext())
        }
        view.findViewById<View>(R.id.capture_start_census).setOnClickListener {
            CaptureService.start(requireContext(), census = true)
        }
        view.findViewById<View>(R.id.capture_stop).setOnClickListener {
            SharedPrefs.captureModeEnabled = false
            CaptureService.stop(requireContext())
        }
        view.findViewById<View>(R.id.capture_process_latest).setOnClickListener { processLatest() }
        view.findViewById<View>(R.id.capture_coverage).setOnClickListener { coverageOfLatestCensus() }
        view.findViewById<View>(R.id.capture_export).setOnClickListener {
            exportLauncher.launch("capture_db_${System.currentTimeMillis()}.sqlite")
        }
        view.findViewById<View>(R.id.capture_delete).setOnClickListener { deleteAll() }
        setUpUpload(view)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.sessions.collect { sessions ->
                    sessionsText.text = sessions.joinToString("\n\n") { describe(it) }.ifEmpty { "No sessions yet" }
                }
            }
        }
    }

    /**
     * Debug upload status. All settings are fixed before deployment (deploy.properties, at
     * build time or per phone), so this only shows them and offers a test and a manual run.
     */
    private fun setUpUpload(view: View) {
        uploadStatus = view.findViewById(R.id.capture_upload_status)
        val test = view.findViewById<View>(R.id.capture_upload_test)
        val now = view.findViewById<View>(R.id.capture_upload_now)

        if (!ServerConfig.isConfigured) {
            listOf(test, now).forEach { it.isEnabled = false }
            uploadStatus.text = "Not configured: set SERVER_URL in deploy.properties and " +
                "rebuild (debug builds only), or push a per-phone file (docs/deploy.md)"
            return
        }

        test.setOnClickListener { testServer() }
        now.isEnabled = CaptureUploadConfig.isActive
        now.setOnClickListener { backgroundWorkScheduler.scheduleCaptureUpload(anyNetwork = true) }
        backgroundWorkScheduler.getState(WorkerConstants.CAPTURE_UPLOAD_WORKER).observe(viewLifecycleOwner) { state ->
            uploadWorkState = state?.name ?: "-"
            refreshUploadStatus()
        }
        refreshUploadStatus()
    }

    private fun refreshUploadStatus() = lifecycleScope.launch {
        val pending = repository.sessionsAwaitingUpload().size
        val config = DeployConfigStore.current
        uploadStatus.text = buildString {
            appendLine("Server: ${config.describe(Keys.SERVER_URL, config.serverUrl)}")
            appendLine("Upload: ${config.describe(Keys.UPLOAD_ENABLED, if (config.uploadEnabled) "on" else "off")}")
            appendLine("Autostart: ${config.describe(Keys.AUTOSTART, config.captureAutoStart)}")
            appendLine("Paranoid mode: ${config.describe(Keys.PARANOID_MODE, config.paranoidMode)}")
            appendLine(
                "Device label: " + if (config.deviceLabel.isEmpty()) {
                    "- (not set)"
                } else {
                    config.describe(Keys.DEVICE_LABEL, config.deviceLabel)
                }
            )
            val context = requireContext()
            appendLine("Device ID: ${DeviceIdentity.deviceId(context)} · ${DeviceIdentity.deviceName(context)}")
            appendLine("Installation ID: ${DeviceIdentity.installationId}")
            config.warnings.forEach { appendLine("Warning: $it") }
            appendLine("Pending sessions: $pending · worker: $uploadWorkState")
            append("Last run: ${SharedPrefs.captureUploadStatus.ifEmpty { "-" }}")
        }
    }

    private fun testServer() = lifecycleScope.launch {
        val outcome = withContext(Dispatchers.IO) { ServerClient.fromConfig().health() }
        showMessage(if (outcome is UploadOutcome.Success) "Server OK" else "Server test failed: ${outcome.message}")
    }

    /** Re-runs processing on the newest closed session and shows the result. */
    private fun processLatest() = lifecycleScope.launch {
        val session = repository.allSessions().firstOrNull { it.endedAt != null && !it.rawDeleted }
            ?: return@launch showMessage("No closed session with raw data")
        report.text = "Processing session #${session.id}…"
        val result = ProcessCaptureWorker.processSession(repository, session.id, params)
        report.text = buildString {
            appendLine("Session #${session.id}")
            appendLine("Addresses: ${result.sightingCount}, chains: ${result.chainCount}")
            appendLine("Linked rotations: ${result.linkedRotations}, ambiguous: ${result.ambiguousLinks}")
            appendLine("Findings: ${result.findings.size}")
            result.findings.forEach {
                appendLine(
                    "  ${it.deviceClass}: %.1f km, %d min, presence %.0f %%, %d rotations".format(
                        it.distanceMeters / 1000, (it.lastSeen - it.firstSeen) / 60_000, it.presenceRatio * 100, it.linkedRotations
                    )
                )
            }
        }
    }

    /** Shows how well the capture filters cover what the newest census session saw. */
    private fun coverageOfLatestCensus() = lifecycleScope.launch {
        val census = repository.allSessions().firstOrNull { it.isCensus && !it.rawDeleted }
            ?: return@launch showMessage("No census session with raw data")
        val addresses = repository.addressSummaries(census.id).map {
            CensusAddress(
                addressHash = it.addressHash,
                matchedFilters = it.matchedFilters.split(",").filter(String::isNotEmpty),
                companyId = it.companyId,
                serviceUuids = it.serviceUuids,
                firstSeen = it.firstSeen,
                lastSeen = it.lastSeen,
            )
        }
        val coverage = FilterCoverage.compute(addresses, CaptureFilters.all.map { it.label })
        report.text = "Census session #${census.id} (filter set v${census.filterSetVersion})\n" + coverage.toText()
    }

    private fun deleteAll() = lifecycleScope.launch {
        if (repository.openSessions().isNotEmpty()) return@launch showMessage("Stop capture first")
        repository.clearAll()
        report.text = ""
        showMessage("All capture data deleted")
    }

    private fun describe(s: CaptureSession): String = buildString {
        append("#${s.id}${if (s.isCensus) " census" else ""}  ${TIME_FORMAT.format(Instant.ofEpochMilli(s.startedAt))}")
        val end = s.endedAt ?: System.currentTimeMillis()
        append("\n  ${(end - s.startedAt) / 60_000} min · %.1f km · ${s.sampleCount} samples · %.1f MB".format(
            s.distanceMeters / 1000, s.bytesWritten / 1_048_576.0
        ))
        append("\n  ${s.endReason ?: "RUNNING"}")
        s.processedAt?.let { append(" · processed, ${s.findingCount} findings") }
        if (s.uploadedAt != null) append(" · uploaded")
        if (s.rawDeleted) append(" · raw deleted")
        if (s.scanFailures.isNotEmpty()) append("\n  scan failures: ${s.scanFailures}")
        if (s.batteryStart != null && s.batteryEnd != null) append("\n  battery ${s.batteryStart} → ${s.batteryEnd} %")
    }

    private fun showMessage(text: String) {
        view?.let { Snackbar.make(it, text, Snackbar.LENGTH_LONG).show() }
    }

    private companion object {
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM. HH:mm").withZone(ZoneId.systemDefault())
    }
}
