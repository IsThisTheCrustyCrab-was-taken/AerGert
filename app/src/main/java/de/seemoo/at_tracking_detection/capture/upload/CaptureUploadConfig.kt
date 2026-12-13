package de.seemoo.at_tracking_detection.capture.upload

import de.seemoo.at_tracking_detection.BuildConfig
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore

/**
 * Debug upload of raw capture recordings to our own server (API: `docs/api/capture-upload-api.yaml`).
 *
 * Everything is fixed before deployment (see [de.seemoo.at_tracking_detection.capture.deploy.DeployConfig]):
 * it is active in a debug build with a server URL set, unless `CAPTURE_UPLOAD_ENABLED=false`.
 * There is no switch in the app.
 */
object CaptureUploadConfig {

    /** `formatVersion` of the NDJSON body. Increase on breaking changes. */
    const val FORMAT_VERSION = 1

    val baseUrl: String get() = DeployConfigStore.current.uploadUrl
    val token: String get() = DeployConfigStore.current.uploadToken

    /** PEM of an extra CA the upload client trusts besides the system ones (build time only). */
    val caCertPem: String get() = BuildConfig.CAPTURE_UPLOAD_CA_CERT

    /** Debug build with a server configured. */
    val isConfigured: Boolean get() = BuildConfig.DEBUG && baseUrl.isNotBlank()

    /** Configured and not switched off in the deploy config. */
    val isActive: Boolean get() = isConfigured && DeployConfigStore.current.uploadEnabled
}
