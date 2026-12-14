package de.seemoo.at_tracking_detection.ui.scan

import android.bluetooth.le.ScanResult
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.database.models.device.BaseDevice
import de.seemoo.at_tracking_detection.database.models.device.DeviceManager
import de.seemoo.at_tracking_detection.database.models.device.DeviceType
import de.seemoo.at_tracking_detection.database.models.device.DeviceType.Companion.getAllowedDeviceTypesFromSettings
import de.seemoo.at_tracking_detection.database.models.device.types.GoogleFindMyNetwork
import de.seemoo.at_tracking_detection.database.models.device.types.SamsungTrackerType
import de.seemoo.at_tracking_detection.database.repository.BeaconRepository
import de.seemoo.at_tracking_detection.database.repository.DeviceRepository
import de.seemoo.at_tracking_detection.detection.BackgroundBluetoothScanner
import de.seemoo.at_tracking_detection.detection.BackgroundBluetoothScanner.TIME_BETWEEN_BEACONS
import de.seemoo.at_tracking_detection.detection.LocationProvider
import de.seemoo.at_tracking_detection.detection.PhantomTracker
import de.seemoo.at_tracking_detection.detection.PhantomTrackerSpec
import de.seemoo.at_tracking_detection.util.SharedPrefs
import de.seemoo.at_tracking_detection.util.Utility
import de.seemoo.at_tracking_detection.util.Utility.LocationLogger
import de.seemoo.at_tracking_detection.util.ble.BLEScanner
import de.seemoo.at_tracking_detection.util.ble.DeviceSubTypeDetector
import de.seemoo.at_tracking_detection.util.privacyPrint
import de.seemoo.at_tracking_detection.util.risk.RiskLevelEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.LocalDateTime
import javax.inject.Inject

@HiltViewModel
class ScanViewModel @Inject constructor(
    private val deviceRepository: DeviceRepository,
    private val beaconRepository: BeaconRepository,
    private val locationProvider: LocationProvider,
) : ViewModel() {
    /** What the scan screen lists: the phantom trackers the server returned at scan start. */
    val phantomListHighRisk = MutableLiveData<List<PhantomScanItem>>(emptyList())
    val phantomListLowRisk = MutableLiveData<List<PhantomScanItem>>(emptyList())
    private var phantomItems: List<PhantomScanItem> = emptyList()
    private var phantomLoad: Job? = null

    val advancedMode = MutableLiveData<Boolean>(SharedPrefs.advancedMode)

    // Local Bluetooth detections: stored and counted as always, but not shown
    private val _highRiskBase = mutableListOf<ScanResultWrapper>()
    private val _lowRiskBase = mutableListOf<ScanResultWrapper>()

    /**
     * Devices found in this scan, shown or not. Scan length and the scan record use this count,
     * so hiding local detections changes nothing in what is recorded or sent.
     */
    val foundDeviceCount: Int get() = _highRiskBase.size + _lowRiskBase.size

    val sortOrder = MutableLiveData(ScanSortOrder.BY_APPEARANCE)

    val scanFinished = MutableLiveData(false)

    val bluetoothEnabled = MutableLiveData(true)
    val locationEnabled = MutableLiveData(true)
    val canScan: LiveData<Boolean> = MediatorLiveData<Boolean>().apply {
        fun update() {
            val bt = bluetoothEnabled.value == true
            val loc = locationEnabled.value == true
            this.value = bt && loc
        }
        addSource(bluetoothEnabled) { update() }
        addSource(locationEnabled) { update() }
    }

    private val btListener = object : de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor.Listener {
        override fun onBluetoothStateChanged(enabled: Boolean) {
            bluetoothEnabled.postValue(enabled)
            if (!enabled) {
                // Stop any running scan immediately if Bluetooth turns off
                stopForegroundScanIfAny()
            }
        }
    }

    init {
        // Initial values: query system state synchronously
        val btOn = de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor.isBluetoothEnabled()
        bluetoothEnabled.value = btOn

        val locOn = de.seemoo.at_tracking_detection.util.ble.LocationStateMonitor.isLocationEnabled()
        locationEnabled.value = locOn
    }

    fun startMonitoringSystemToggles() {
        de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor.addListener(btListener)
        refreshBluetoothState()
        // Refresh location state whenever the view becomes visible
        locationEnabled.postValue(
            de.seemoo.at_tracking_detection.util.ble.LocationStateMonitor.isLocationEnabled()
        )
    }

    fun stopMonitoringSystemToggles() {
        de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor.removeListener(btListener)
    }

    fun refreshLocationState() {
        val locOn = de.seemoo.at_tracking_detection.util.ble.LocationStateMonitor.isLocationEnabled()
        val previous = locationEnabled.value
        locationEnabled.postValue(locOn)
        if (previous == true && !locOn) {
            // Stop any running scan immediately if Location becomes off and your feature requires it
            stopForegroundScanIfAny()
        }
    }

    fun refreshBluetoothState() {
        val btOn = de.seemoo.at_tracking_detection.util.ble.BluetoothStateMonitor.isBluetoothEnabled()
        val previous = bluetoothEnabled.value
        bluetoothEnabled.postValue(btOn)
        if (previous == true && !btOn) {
            stopForegroundScanIfAny()
        }
    }

    private fun stopForegroundScanIfAny() {
        // Foreground BLEScanner is your UI-time scanner; stop via orchestrator safely
        try {
            BLEScanner.unregisterAllForViewModelStop()
        } catch (_: Throwable) { /* ignore */ }
        try {
            de.seemoo.at_tracking_detection.util.ble.ScanOrchestrator.stopScan("ScanViewModel", null)
        } catch (_: Throwable) { /* ignore */ }
    }


    // Server order, by name or by the signal strength the server gave
    private fun applySort(list: List<PhantomScanItem>): List<PhantomScanItem> {
        return when (sortOrder.value ?: ScanSortOrder.BY_APPEARANCE) {
            ScanSortOrder.BY_APPEARANCE -> list
            ScanSortOrder.BY_NAME -> list.sortedBy { it.device.getDeviceNameWithID() }
            ScanSortOrder.BY_SIGNAL_STRENGTH -> list.sortedByDescending { it.spec.rssi }
        }
    }

    private fun publishPhantoms() {
        phantomListHighRisk.value = applySort(phantomItems.filter { it.highRisk })
        phantomListLowRisk.value = applySort(phantomItems.filterNot { it.highRisk })
    }

    fun setSortOrder(order: ScanSortOrder) {
        sortOrder.value = order
        publishPhantoms()
    }

    /**
     * Called when a manual scan starts: asks the server which phantom trackers to show and lists
     * them. Display only; the scan still records the server's list when it ends. No answer (no
     * server configured, offline) leaves the list empty.
     */
    fun loadPhantomTrackers() {
        phantomLoad?.cancel()
        phantomItems = emptyList()
        publishPhantoms()
        phantomLoad = viewModelScope.launch(Dispatchers.IO) {
            val app = ATTrackingDetectionApplication.getCurrentApp() ?: return@launch
            val specs = app.phantomTracker.preview() ?: return@launch
            val items = specs.map { spec ->
                val stored = deviceRepository.getDevice(spec.address)
                PhantomScanItem(
                    spec = spec,
                    device = stored ?: displayDevice(spec),
                    highRisk = isHighRisk(stored, unsafeConnectionState = false),
                )
            }
            withContext(Dispatchers.Main) {
                phantomItems = items
                publishPhantoms()
            }
        }
    }

    /** How the device list would show a phantom that has not been recorded yet. */
    private fun displayDevice(spec: PhantomTrackerSpec): BaseDevice {
        val now = LocalDateTime.now()
        return BaseDevice(
            address = spec.address, ignore = false, connectable = false, payloadData = null,
            firstDiscovery = now, lastSeen = now, deviceType = spec.type,
        ).copy(uniqueId = spec.uniqueId, name = spec.name)
    }

    fun addScanResult(scanResult: ScanResult): ScanResultWrapper {
        val wrappedScanResult = ScanResultWrapper(scanResult)

        viewModelScope.launch(Dispatchers.IO) {
            val validDeviceTypes = getAllowedDeviceTypesFromSettings()

            if (wrappedScanResult.deviceType !in validDeviceTypes) {
                // If device not selected in settings then do not add ScanResult to list or database
                return@launch
            } else if (wrappedScanResult.deviceType == DeviceType.GOOGLE_FIND_MY_NETWORK) {
                // If a Google Tracker is a phone or a tracker can be determined while the scan is happening without the need to connect to said tracker
                val googleSubType = GoogleFindMyNetwork.getSubType(wrappedScanResult)
                DeviceSubTypeDetector.googleSubDeviceTypeMap[wrappedScanResult.uniqueIdentifier] = googleSubType
            } else if (wrappedScanResult.deviceType == DeviceType.SAMSUNG_TRACKER && wrappedScanResult.advertisedName == "Smart Tag2") {
                // The SmartTag 2 sometimes advertises its Name, so we can set the subtype directly here
                DeviceSubTypeDetector.samsungSubDeviceTypeMap[wrappedScanResult.uniqueIdentifier] = SamsungTrackerType.SMART_TAG_2
            }

            val currentDate = LocalDateTime.now()
            val beaconCountBefore = beaconRepository.getNumberOfBeaconsAddress(
                deviceAddress = wrappedScanResult.uniqueIdentifier,
                since = currentDate.minusMinutes(TIME_BETWEEN_BEACONS)
            )

            if (beaconCountBefore == 0) {
                val skipDevice = Utility.getSkipDevice(wrappedScanResult.deviceType)
                if (skipDevice) return@launch

                // There was no beacon with the address saved in the last TIME_BETWEEN_BEACONS minutes
                LocationLogger.log("ScanViewModel: Request Location from Manual Scan")
                val location = locationProvider.getLastLocation()

                if (location == null) {
                    LocationLogger.log("ScanViewModel: Location could not be retrieved, Location is null")
                } else {
                    LocationLogger.log("ScanViewModel: Got Location: ${location.privacyPrint()}, Altitude: ${location.altitude}, Accuracy: ${location.accuracy}")
                }

                BackgroundBluetoothScanner.insertScanResult(
                    wrappedScanResult = wrappedScanResult,
                    latitude = location?.latitude,
                    longitude = location?.longitude,
                    altitude = location?.altitude,
                    accuracy = location?.accuracy,
                    discoveryDate = currentDate,
                )
            }

            val device: BaseDevice? = deviceRepository.getDevice(wrappedScanResult.uniqueIdentifier)
            val isElementHighRisk = isElementHighRisk(device, wrappedScanResult)

            withContext(Dispatchers.Main) {
                if (scanFinished.value == true) return@withContext

                if (isElementHighRisk) {
                    val existing = _highRiskBase.find { it.uniqueIdentifier == wrappedScanResult.uniqueIdentifier }
                    if (existing != null) {
                        existing.rssi.set(wrappedScanResult.rssi.get())
                        existing.rssiValue = wrappedScanResult.rssiValue
                        existing.txPower = wrappedScanResult.txPower
                        existing.isConnectable = wrappedScanResult.isConnectable
                        // If the new wrapper had its status set (e.g. by ScanFragment), update the existing one
                        if (wrappedScanResult.detectionStatus != ScanResultWrapper.DetectionStatus.IDLE) {
                            existing.detectionStatus = wrappedScanResult.detectionStatus
                        }
                    } else {
                        _highRiskBase.add(wrappedScanResult)
                    }
                } else {
                    val existing = _lowRiskBase.find { it.uniqueIdentifier == wrappedScanResult.uniqueIdentifier }
                    if (existing != null) {
                        existing.rssi.set(wrappedScanResult.rssi.get())
                        existing.rssiValue = wrappedScanResult.rssiValue
                        existing.txPower = wrappedScanResult.txPower
                        existing.isConnectable = wrappedScanResult.isConnectable
                        if (wrappedScanResult.detectionStatus != ScanResultWrapper.DetectionStatus.IDLE) {
                            existing.detectionStatus = wrappedScanResult.detectionStatus
                        }
                    } else {
                        _lowRiskBase.add(wrappedScanResult)
                    }
                }
            }
        }

        Timber.d("Adding scan result ${scanResult.device.address} with unique identifier ${wrappedScanResult.uniqueIdentifier}")
        Timber.d(
            "status bytes: ${
                scanResult.scanRecord?.manufacturerSpecificData?.get(76)?.get(2)?.toString(2)
            }"
        )
        return wrappedScanResult
    }

    val isListEmpty: LiveData<Boolean> = MediatorLiveData<Boolean>().apply {
        // Function to update the isListEmpty LiveData
        fun update() {
            val highRiskEmpty = phantomListHighRisk.value?.isEmpty() != false
            val lowRiskEmpty = phantomListLowRisk.value?.isEmpty() != false
            this.value = highRiskEmpty && lowRiskEmpty
        }

        addSource(phantomListHighRisk) { update() }
        addSource(phantomListLowRisk) { update() }
    }

    val lowRiskIsEmpty: LiveData<Boolean> = MediatorLiveData<Boolean>().apply {
        // Function to update the isListEmpty LiveData
        fun update() {
            val lowRiskEmpty = phantomListLowRisk.value?.isEmpty() != false
            this.value = lowRiskEmpty
        }

        addSource(phantomListLowRisk) { update() }
    }

    fun isElementHighRisk (device: BaseDevice?, wrappedScanResult: ScanResultWrapper): Boolean =
        isHighRisk(device, wrappedScanResult.connectionState in DeviceManager.unsafeConnectionState)

    private fun isHighRisk(device: BaseDevice?, unsafeConnectionState: Boolean): Boolean {
        if (!PhantomTracker.allowsTrackingWarning(device?.address)) return false
        val isUnsafeConnectionState = unsafeConnectionState
        val deviceIsIgnored = device?.ignore == true
        val deviceIsSafeTracker = device?.safeTracker == true
        val notificationSent = device?.notificationSent == true
        val notificationRecent = device?.lastNotificationSent?.isAfter(LocalDateTime.now().minusDays(RiskLevelEvaluator.RELEVANT_DAYS_RISK_LEVEL)) == true
        val riskLevelExistent = (device?.riskLevel ?: 0) > 0

        return if (deviceIsIgnored) {
            // Highest Priority: If user ignores device it is automatically low risk
            false
        } else if (deviceIsSafeTracker) {
            // If device is a safe tracker it is automatically low risk
            false
        } else if (isUnsafeConnectionState) {
            // Every unsafeConnectionState is potentially high risk
            true
        } else if (notificationSent && notificationRecent) {
            // This case is relevant for the 15 minute algorithm
            true
        } else if (riskLevelExistent) {
            // This case is relevant for the 15 minute algorithm
            true
        } else {
            false
        }
    }
}