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
        Keys.UPLOAD_URL to "https://capture.example/",
        Keys.UPLOAD_TOKEN to "build-token",
        Keys.UPLOAD_ENABLED to "",
        Keys.AUTOSTART to "true",
        Keys.SKIP_ONBOARDING to "true",
    )

    @Test
    fun `nothing set means everything off`() {
        val config = DeployConfig.resolve(emptyMap(), emptyMap())
        assertEquals("", config.uploadUrl)
        assertFalse(config.uploadEnabled)
        assertFalse(config.captureAutoStart)
        assertFalse(config.skipOnboarding)
        assertTrue(config.warnings.isEmpty())
    }

    @Test
    fun `upload defaults to on once a server is set at build time`() {
        val config = DeployConfig.resolve(build, emptyMap())
        assertEquals("https://capture.example/", config.uploadUrl)
        assertTrue(config.uploadEnabled)
        assertTrue(config.captureAutoStart)
        assertEquals(Source.BUILD, config.sources[Keys.UPLOAD_URL])
        assertEquals("true (default)", config.describe(Keys.UPLOAD_ENABLED, config.uploadEnabled))
    }

    @Test
    fun `device file wins per key, empty values fall through`() {
        val config = DeployConfig.resolve(
            build,
            mapOf(Keys.UPLOAD_TOKEN to "phone-token", Keys.UPLOAD_URL to "  ", Keys.DEVICE_LABEL to "pixel7-a"),
        )
        assertEquals("phone-token", config.uploadToken)
        assertEquals(Source.DEVICE_FILE, config.sources[Keys.UPLOAD_TOKEN])
        assertEquals("https://capture.example/", config.uploadUrl)
        assertEquals(Source.BUILD, config.sources[Keys.UPLOAD_URL])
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
    fun `release build values only switch on the app usage upload`() {
        // What app/build.gradle puts into a release build: the server, capture mode keys left empty
        val release = mapOf(
            Keys.UPLOAD_URL to "https://capture.example/",
            Keys.UPLOAD_TOKEN to "build-token",
            Keys.APP_USAGE_UPLOAD_ENABLED to "",
            Keys.UPLOAD_ENABLED to "",
            Keys.AUTOSTART to "",
            Keys.SKIP_ONBOARDING to "",
        )
        val config = DeployConfig.resolve(release, emptyMap())
        assertTrue(config.appUsageUploadEnabled)
        assertEquals("build-token", config.uploadToken)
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
        val otherToken = DeployConfig.resolve(build, mapOf(Keys.PROVISIONED_AT to "1", Keys.UPLOAD_TOKEN to "x"))
        assertNotEquals(first.fingerprint, second.fingerprint)
        assertEquals(first.fingerprint, otherToken.fingerprint)
    }
}
