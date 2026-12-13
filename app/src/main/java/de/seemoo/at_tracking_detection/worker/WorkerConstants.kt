package de.seemoo.at_tracking_detection.worker

object WorkerConstants {
    const val MIN_MINUTES_TO_NEXT_BT_SCAN = 15L
    const val MIN_HOURS_TO_NEXT_SEND_STATISTICS = 4L
    const val PERIODIC_SCAN_WORKER = "PeriodicScanWorker"
    const val SCAN_IMMEDIATELY = "PeriodicScanWorker_NOW"
    const val PERIODIC_SEND_STATISTICS_WORKER = "PeriodicSendStatisticsWorker"
    const val ONETIME_SEND_STATISTICS_WORKER = "OneTimeSendStatisticsWorker"
    const val TRACKING_DETECTION_WORKER = "TrackingDetectionWorker"
    const val IGNORE_DEVICE_WORKER = "IgnoreDeviceWorker"
    const val FALSE_ALARM_WORKER = "FalseAlarmWorker"
    const val DEVICE_CLEANUP_WORKER = "DeviceCleanupWorker"
    const val DEVICE_CLEANUP_WORKER_NOW = "DeviceCleanupWorker_NOW"
    /** Prefix; the session id is appended so every session gets its own unique work. */
    const val CAPTURE_PROCESSING_WORKER = "CaptureProcessing_"
    const val CAPTURE_UPLOAD_WORKER = "CaptureUpload"
    const val DEVICE_CLEANUP_INTERVAL_HOURS = 6L
    const val APP_USAGE_TRACKING_WORKER = "AppUsageTrackingWorker"
    // WorkManager's minimum periodic interval
    const val APP_USAGE_TRACKING_INTERVAL_MINUTES = 15L
    const val APP_USAGE_UPLOAD_WORKER = "AppUsageUpload"
    const val KIND_DELAY = 1L
}