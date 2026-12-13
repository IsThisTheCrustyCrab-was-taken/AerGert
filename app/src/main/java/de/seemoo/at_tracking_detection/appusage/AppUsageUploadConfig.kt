package de.seemoo.at_tracking_detection.appusage

import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore

/**
 * Upload of recorded app usage to the home server (API: `putAppUsageDay` in `docs/api/capture-upload-api.yaml`).
 *
 * Uses the server, token, CA and device ID of the capture upload, but unlike the capture upload
 * it works in release builds too: on whenever `CAPTURE_UPLOAD_URL` was set at build time, unless
 * `APP_USAGE_UPLOAD_ENABLED=false`.
 */
object AppUsageUploadConfig {
    val isActive: Boolean
        get() = DeployConfigStore.current.let { it.uploadUrl.isNotBlank() && it.appUsageUploadEnabled }
}
