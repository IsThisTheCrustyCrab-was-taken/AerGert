package de.seemoo.at_tracking_detection.server

import de.seemoo.at_tracking_detection.BuildConfig
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore

/**
 * Our own server (API: `docs/api/capture-upload-api.yaml`), shared by everything that talks to it:
 * phantom trackers, server messages, the capture upload and the app usage upload.
 *
 * Fixed before deployment in `deploy.properties` (`SERVER_URL`, `SERVER_TOKEN`, `SERVER_CA_CERT`,
 * see [de.seemoo.at_tracking_detection.capture.deploy.DeployConfig]). There is no switch in the app.
 */
object ServerConfig {
    val baseUrl: String get() = DeployConfigStore.current.serverUrl
    val token: String get() = DeployConfigStore.current.serverToken

    /** PEM of an extra CA the server client trusts besides the system ones (build time only). */
    val caCertPem: String get() = BuildConfig.SERVER_CA_CERT

    /**
     * Debug build with a server configured: enables phantom trackers, server messages and the
     * capture upload. The app usage upload also works in release builds, see
     * [de.seemoo.at_tracking_detection.appusage.AppUsageUploadConfig].
     */
    val isConfigured: Boolean get() = BuildConfig.DEBUG && baseUrl.isNotBlank()
}
