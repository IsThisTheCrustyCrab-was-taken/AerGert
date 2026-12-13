package de.seemoo.at_tracking_detection.capture.deploy

/**
 * Capture settings fixed before a phone is handed out, so test phones record and upload without
 * anyone tapping through the app. Two layers, the later one wins per key:
 *
 * 1. **Build time**: `capture_deploy.properties` in the project root → BuildConfig (all keys in
 *    debug builds; release builds only get the server for the app usage upload, see
 *    app/build.gradle). Enough on its own: build, install, done.
 * 2. **Per device** (optional): `files/capture_deploy.properties` in the app's private storage,
 *    pushed by hand through `adb run-as` (see docs/capture-deploy.md), so only debuggable builds
 *    can get one. Used for a device label and per-phone overrides.
 *
 * Both files use the keys in [Keys]. An empty value counts as unset. Release builds never read
 * the per-device file.
 * Pure Kotlin so it can be unit tested; [DeployConfigStore] loads it on the phone.
 */
data class DeployConfig(
    val uploadUrl: String = "",
    val uploadToken: String = "",
    /** Upload processed sessions automatically (on unmetered networks). Defaults to on when a server is set. */
    val uploadEnabled: Boolean = false,
    /** Upload recorded app usage sessions to the same server. Defaults to on when a server is set. */
    val appUsageUploadEnabled: Boolean = false,
    /** Switch capture mode on at the first start after each (re)configuration. */
    val captureAutoStart: Boolean = false,
    /**
     * Mark onboarding as done. Permissions still have to be granted on the phone (onboarding for the
     * base ones, CapturePermissionRequester for the rest).
     */
    val skipOnboarding: Boolean = false,
    /** Human-readable name of this phone, sent in the upload header. Empty: the device ID is sent instead. */
    val deviceLabel: String = "",
    /** Per-phone file only: any new value makes the one-time settings apply again. */
    val provisionedAt: String = "",
    /** Which layer each set key came from. */
    val sources: Map<String, Source> = emptyMap(),
    val warnings: List<String> = emptyList(),
) {
    enum class Source(val label: String) { BUILD("build"), DEVICE_FILE("device file") }

    /**
     * Changes whenever a one-time setting changes. [DeployConfigStore.applyOnce] applies those
     * settings once per fingerprint, so a manual change on the phone (e.g. stopping capture)
     * sticks until the configuration changes (e.g. a new PROVISIONED_AT). The token is deliberately left out.
     */
    val fingerprint: String
        get() = listOf(captureAutoStart, skipOnboarding, uploadEnabled, uploadUrl, provisionedAt).joinToString("|")

    /** "value (source)" for the status display. */
    fun describe(key: String, value: Any): String = "$value (${sources[key]?.label ?: "default"})"

    object Keys {
        const val UPLOAD_URL = "CAPTURE_UPLOAD_URL"
        const val UPLOAD_TOKEN = "CAPTURE_UPLOAD_TOKEN"
        const val UPLOAD_ENABLED = "CAPTURE_UPLOAD_ENABLED"
        const val APP_USAGE_UPLOAD_ENABLED = "APP_USAGE_UPLOAD_ENABLED"
        const val AUTOSTART = "CAPTURE_AUTOSTART"
        const val SKIP_ONBOARDING = "CAPTURE_SKIP_ONBOARDING"
        const val DEVICE_LABEL = "CAPTURE_DEVICE_LABEL"
        const val PROVISIONED_AT = "PROVISIONED_AT"

        val all = setOf(
            UPLOAD_URL, UPLOAD_TOKEN, UPLOAD_ENABLED, APP_USAGE_UPLOAD_ENABLED, AUTOSTART, SKIP_ONBOARDING,
            DEVICE_LABEL, PROVISIONED_AT,
        )
    }

    companion object {
        fun resolve(build: Map<String, String>, device: Map<String, String>): DeployConfig {
            val warnings = mutableListOf<String>()
            (build.keys + device.keys).filter { it !in Keys.all }.distinct().forEach {
                warnings += "Unknown key $it (ignored)"
            }
            val sources = mutableMapOf<String, Source>()

            fun value(key: String): String? {
                device[key]?.trim()?.takeIf { it.isNotEmpty() }?.let { sources[key] = Source.DEVICE_FILE; return it }
                build[key]?.trim()?.takeIf { it.isNotEmpty() }?.let { sources[key] = Source.BUILD; return it }
                return null
            }

            fun flag(key: String, default: Boolean): Boolean {
                val raw = value(key) ?: return default
                return when (raw.lowercase()) {
                    "true", "1", "yes", "on" -> true
                    "false", "0", "no", "off" -> false
                    else -> {
                        warnings += "$key: '$raw' is not true/false, using $default"
                        sources.remove(key)
                        default
                    }
                }
            }

            val url = value(Keys.UPLOAD_URL).orEmpty()
            return DeployConfig(
                uploadUrl = url,
                uploadToken = value(Keys.UPLOAD_TOKEN).orEmpty(),
                uploadEnabled = flag(Keys.UPLOAD_ENABLED, default = url.isNotEmpty()),
                appUsageUploadEnabled = flag(Keys.APP_USAGE_UPLOAD_ENABLED, default = url.isNotEmpty()),
                captureAutoStart = flag(Keys.AUTOSTART, default = false),
                skipOnboarding = flag(Keys.SKIP_ONBOARDING, default = false),
                deviceLabel = value(Keys.DEVICE_LABEL).orEmpty(),
                provisionedAt = value(Keys.PROVISIONED_AT).orEmpty(),
                sources = sources,
                warnings = warnings,
            )
        }
    }
}
