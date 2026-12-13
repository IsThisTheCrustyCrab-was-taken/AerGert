package de.seemoo.at_tracking_detection.capture.upload

import de.seemoo.at_tracking_detection.capture.deploy.DeployConfigStore
import de.seemoo.at_tracking_detection.server.ServerConfig

/**
 * Debug upload of raw capture recordings to our own server ([ServerConfig]).
 *
 * Everything is fixed before deployment (see [de.seemoo.at_tracking_detection.capture.deploy.DeployConfig]):
 * it is active in a debug build with a server URL set, unless `CAPTURE_UPLOAD_ENABLED=false`.
 * There is no switch in the app.
 */
object CaptureUploadConfig {

    /** `formatVersion` of the NDJSON body. Increase on breaking changes. */
    const val FORMAT_VERSION = 1

    /** Server configured and the upload not switched off in the deploy config. */
    val isActive: Boolean get() = ServerConfig.isConfigured && DeployConfigStore.current.uploadEnabled
}
