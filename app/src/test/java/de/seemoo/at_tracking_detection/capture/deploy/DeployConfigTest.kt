package de.seemoo.at_tracking_detection.capture.deploy

import de.seemoo.at_tracking_detection.capture.deploy.DeployConfig.Keys
import de.seemoo.at_tracking_detection.capture.deploy.DeployConfig.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeployConfigTest {

    private val build = mapOf(
        Keys.SERVER_URL to "https://capture.example/",
        Keys.SERVER_TOKEN to "build-token",
        Keys.UPLOAD_ENABLED to "",
        Keys.AUTOSTART to "true",
        Keys.SKIP_ONBOARDING to "true",
    )

    @Test
    fun `nothing set means everything off`() {
        val config = DeployConfig.resolve(emptyMap(), emptyMap())
        assertEquals("", config.serverUrl)
        assertFalse(config.uploadEnabled)
        assertFalse(config.captureAutoStart)
        assertFalse(config.skipOnboarding)
        assertTrue(config.warnings.isEmpty())
    }

    @Test
    fun `upload defaults to on once a server is set at build time`() {
        val config = DeployConfig.resolve(build, emptyMap())
        assertEquals("https://capture.example/", config.serverUrl)
        assertTrue(config.uploadEnabled)
        assertTrue(config.captureAutoStart)
        assertEquals(Source.BUILD, config.sources[Keys.SERVER_URL])
        assertEquals("true (default)", config.describe(Keys.UPLOAD_ENABLED, config.uploadEnabled))
    }

    @Test
    fun `device file wins per key, empty values fall through`() {
        val config = DeployConfig.resolve(
            build,
            mapOf(Keys.SERVER_TOKEN to "phone-token", Keys.SERVER_URL to "  ", Keys.DEVICE_LABEL to "pixel7-a"),
        )
        assertEquals("phone-token", config.serverToken)
        assertEquals(Source.DEVICE_FILE, config.sources[Keys.SERVER_TOKEN])
        assertEquals("https://capture.example/", config.serverUrl)
        assertEquals(Source.BUILD, config.sources[Keys.SERVER_URL])
        assertEquals("pixel7-a", config.deviceLabel)
    }

    @Test
    fun `device file can switch the upload off`() {
        val config = DeployConfig.resolve(build, mapOf(Keys.UPLOAD_ENABLED to "false"))
        assertFalse(config.uploadEnabled)
    }

    @Test
    fun `app usage upload follows the server and can be switched off on its own`() {
        assertFalse(DeployConfig.resolve(emptyMap(), emptyMap()).appUsageUploadEnabled)
        assertTrue(DeployConfig.resolve(build, emptyMap()).appUsageUploadEnabled)
        val off = DeployConfig.resolve(build, mapOf(Keys.APP_USAGE_UPLOAD_ENABLED to "false"))
        assertFalse(off.appUsageUploadEnabled)
        assertTrue(off.uploadEnabled)
        assertTrue(off.warnings.isEmpty())
    }

    @Test
    fun `paranoid mode is off unless set, and can be set per phone`() {
        assertFalse(DeployConfig.resolve(build, emptyMap()).paranoidMode)
        assertTrue(DeployConfig.resolve(build + (Keys.PARANOID_MODE to "true"), emptyMap()).paranoidMode)
        val phone = DeployConfig.resolve(build + (Keys.PARANOID_MODE to "true"), mapOf(Keys.PARANOID_MODE to "false"))
        assertFalse(phone.paranoidMode)
        assertEquals(Source.DEVICE_FILE, phone.sources[Keys.PARANOID_MODE])
    }

    @Test
    fun `old key names are ignored with a rename warning`() {
        val config = DeployConfig.resolve(emptyMap(), mapOf("CAPTURE_UPLOAD_URL" to "https://old.example/"))
        assertEquals("", config.serverUrl)
        assertEquals(listOf("CAPTURE_UPLOAD_URL was renamed to SERVER_URL (ignored)"), config.warnings)
    }

    @Test
    fun `release build values only switch on the app usage upload`() {
        // What app/build.gradle puts into a release build: the server, capture mode keys left empty
        val release = mapOf(
            Keys.SERVER_URL to "https://capture.example/",
            Keys.SERVER_TOKEN to "build-token",
            Keys.APP_USAGE_UPLOAD_ENABLED to "",
            Keys.UPLOAD_ENABLED to "",
            Keys.AUTOSTART to "",
            Keys.SKIP_ONBOARDING to "",
        )
        val config = DeployConfig.resolve(release, emptyMap())
        assertTrue(config.appUsageUploadEnabled)
        assertEquals("build-token", config.serverToken)
        assertFalse(config.captureAutoStart)
        assertFalse(config.skipOnboarding)
        assertTrue(config.warnings.isEmpty())
    }

    @Test
    fun `invalid flags and unknown keys produce warnings and defaults`() {
        val config = DeployConfig.resolve(build, mapOf(Keys.AUTOSTART to "maybe", "CAPTURE_UPLAOD_URL" to "typo"))
        assertFalse(config.captureAutoStart)
        assertEquals(null, config.sources[Keys.AUTOSTART])
        assertEquals(2, config.warnings.size)
    }

    @Test
    fun `fingerprint changes with each new PROVISIONED_AT but not with the token`() {
        val first = DeployConfig.resolve(build, mapOf(Keys.PROVISIONED_AT to "1"))
        val second = DeployConfig.resolve(build, mapOf(Keys.PROVISIONED_AT to "2"))
        val otherToken = DeployConfig.resolve(build, mapOf(Keys.PROVISIONED_AT to "1", Keys.SERVER_TOKEN to "x"))
        assertNotEquals(first.fingerprint, second.fingerprint)
        assertEquals(first.fingerprint, otherToken.fingerprint)
    }
}
