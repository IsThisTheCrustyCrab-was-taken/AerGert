package de.seemoo.at_tracking_detection.server

import de.seemoo.at_tracking_detection.appusage.AppUsageUploadRecords
import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** What happened to one request, mapped to the retry rules of `docs/api/capture-upload-api.yaml`. */
sealed interface UploadOutcome {
    val message: String

    /** Any 2xx. */
    data class Success(val code: Int) : UploadOutcome {
        override val message get() = "HTTP $code"
    }

    /** 401/403: wrong token, stop the run. */
    data class Unauthorized(val code: Int) : UploadOutcome {
        override val message get() = "HTTP $code (check SERVER_TOKEN in deploy.properties)"
    }

    /** SERVER_URL is not a valid http(s) URL: stop the run. */
    data class Misconfigured(override val message: String) : UploadOutcome

    /** Network error, 408, 429 or 5xx: try again later. */
    data class Retry(override val message: String) : UploadOutcome

    /** Any other status: the server does not want this body; skip it until the next run. */
    data class Rejected(val code: Int, val body: String) : UploadOutcome {
        override val message get() = "HTTP $code $body".trim()
    }
}

/**
 * Minimal blocking HTTP client for our server ([ServerConfig]). Call from a background thread.
 * Neither the token nor request bodies are ever logged.
 */
class ServerClient(
    baseUrl: String,
    private val token: String,
    private val http: OkHttpClient = defaultClient,
) {
    private val base: HttpUrl? = baseUrl.toHttpUrlOrNull()

    fun health(): UploadOutcome = execute(
        url("v1/health")?.let { Request.Builder().url(it).get() }
    )

    fun putSession(deviceId: String, sessionId: Long, body: File, sha256Hex: String): UploadOutcome = execute(
        url("v1/devices/$deviceId/sessions/$sessionId")?.let { Request.Builder().url(it) }
            ?.header("Content-Encoding", "gzip")
            ?.header("X-Capture-Format-Version", CaptureUploadConfig.FORMAT_VERSION.toString())
            ?.header("X-Content-SHA256", sha256Hex)
            ?.put(body.asRequestBody(NDJSON))
    )

    /** Replaces the app usage sessions of one local calendar day (`putAppUsageDay` in `docs/api/capture-upload-api.yaml`). */
    fun putAppUsageDay(deviceId: String, day: String, body: File, sha256Hex: String): UploadOutcome = execute(
        url("v1/devices/$deviceId/app-usage/$day")?.let { Request.Builder().url(it) }
            ?.header("Content-Encoding", "gzip")
            ?.header("X-App-Usage-Format-Version", AppUsageUploadRecords.FORMAT_VERSION.toString())
            ?.header("X-Content-SHA256", sha256Hex)
            ?.put(body.asRequestBody(NDJSON))
    )

    /**
     * One live scan batch (`PUT v1/devices/{deviceId}/scans/{timestampMillis}`), see [de.seemoo.at_tracking_detection.capture.upload.LiveScanUploader].
     * Gives up after [LIVE_TIMEOUT_SECONDS]: the next batch follows a few seconds later anyway.
     */
    fun putScan(deviceId: String, timestampMillis: Long, body: ByteArray, sha256Hex: String): UploadOutcome = execute(
        url("v1/devices/$deviceId/scans/$timestampMillis")?.let { Request.Builder().url(it) }
            ?.header("Content-Encoding", "gzip")
            ?.header("X-Capture-Format-Version", CaptureUploadConfig.FORMAT_VERSION.toString())
            ?.header("X-Content-SHA256", sha256Hex)
            ?.put(body.toRequestBody(NDJSON)),
        client = http.newBuilder().callTimeout(LIVE_TIMEOUT_SECONDS, TimeUnit.SECONDS).build(),
    )

    /**
     * Demo phantom trackers (`GET v1/devices/{deviceId}/trackers`): the JSON body on 2xx, else null.
     * Runs at the end of every scan, so it gives up quickly instead of retrying.
     */
    fun trackers(deviceId: String): String? = getQuickly(url("v1/devices/$deviceId/trackers"), "Phantom trackers")

    /**
     * Server messages (`GET v1/devices/{deviceId}/messages?after=`): the JSON body on 2xx, else null.
     * [after] is the `cursor` of the last answer, null on the first request. Gives up quickly like [trackers].
     */
    fun messages(deviceId: String, after: String?): String? = getQuickly(
        base?.newBuilder()?.addPathSegments("v1/devices/$deviceId/messages")
            ?.apply { if (after != null) addQueryParameter("after", after) }?.build(),
        "Server messages",
    )

    /** GET with a [QUICK_TIMEOUT_SECONDS] limit: the body on 2xx, else null (logged as [what], never retried). */
    private fun getQuickly(url: HttpUrl?, what: String): String? {
        if (url == null) return null
        val request = Request.Builder().url(url).get().header("Authorization", "Bearer $token").build()
        return try {
            http.newBuilder().callTimeout(QUICK_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
                .newCall(request).execute().use { response ->
                    if (response.isSuccessful) response.body.string() else {
                        Timber.w("$what: HTTP ${response.code}")
                        null
                    }
                }
        } catch (e: IOException) {
            Timber.w("$what: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private fun url(path: String): HttpUrl? = base?.newBuilder()?.addPathSegments(path)?.build()

    private fun execute(request: Request.Builder?, client: OkHttpClient = http): UploadOutcome = if (request == null) {
        UploadOutcome.Misconfigured("Invalid SERVER_URL")
    } else try {
        client.newCall(request.header("Authorization", "Bearer $token").build()).execute().use { response ->
            val code = response.code
            when {
                response.isSuccessful -> UploadOutcome.Success(code)
                code == 401 || code == 403 -> UploadOutcome.Unauthorized(code)
                code == 408 || code == 429 || code >= 500 -> UploadOutcome.Retry("HTTP $code")
                else -> UploadOutcome.Rejected(code, response.body.string().take(200))
            }
        }
    } catch (e: IOException) {
        UploadOutcome.Retry(e.message ?: e.javaClass.simpleName)
    }

    companion object {
        private val NDJSON = "application/x-ndjson".toMediaType()
        /** Requests made at the end of a scan: phantom trackers and server messages. */
        private const val QUICK_TIMEOUT_SECONDS = 5L
        private const val LIVE_TIMEOUT_SECONDS = 15L

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.MINUTES)
                .readTimeout(2, TimeUnit.MINUTES)
                .build()
        }

        /** [defaultClient] plus the extra CA from the deploy config, if one was set at build time. */
        private val configuredClient: OkHttpClient by lazy {
            val pem = ServerConfig.caCertPem
            if (pem.isBlank()) {
                defaultClient
            } else {
                val trust = ExtraCaTrust(pem)
                defaultClient.newBuilder().sslSocketFactory(trust.sslContext.socketFactory, trust.trustManager).build()
            }
        }

        /** Client for the server, token and CA of [ServerConfig]. */
        fun fromConfig() = ServerClient(ServerConfig.baseUrl, ServerConfig.token, configuredClient)
    }
}
