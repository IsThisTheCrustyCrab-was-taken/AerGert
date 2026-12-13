package de.seemoo.at_tracking_detection.notifications

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.seemoo.at_tracking_detection.R
import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadClient
import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadConfig
import de.seemoo.at_tracking_detection.util.DeviceIdentity
import de.seemoo.at_tracking_detection.util.SharedPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/** One entry of `GET v1/devices/{deviceId}/messages`. [id] doubles as the notification ID. */
data class ServerMessage(val id: Int, val title: String?, val body: String)

/** One answer of `GET v1/devices/{deviceId}/messages`. */
data class ServerMessagePage(val messages: List<ServerMessage>, val cursor: String?, val more: Boolean)

/**
 * DEBUG ONLY: shows texts the debug server queued for this phone as notifications
 * (API: "Messages" in `docs/api/capture-upload-api.yaml`). Same server, token, device ID and gating
 * as the phantom trackers.
 *
 * The app keeps no list of seen messages, only the server's `cursor` ([SharedPrefs.serverMessagesCursor]),
 * which it stores after showing a page. If the app dies in between, the page comes again; the
 * message ID is the notification ID, so a repeat replaces the notification already shown.
 *
 * Checked at the end of every accepted scan and every [CAPTURE_INTERVAL_MS] while capture mode runs.
 */
object ServerMessages {

    const val CAPTURE_INTERVAL_MS = 30_000L

    /** Pages fetched per check at most, in case a server keeps answering `more: true`. */
    private const val MAX_PAGES = 10
    private const val TAG = "de.seemoo.at_tracking_detection.server_message"

    // Scan end and capture mode can check at the same time; both would read the same cursor.
    private val mutex = Mutex()

    /**
     * Fetches and shows new messages. Never throws (except cancellation): it runs at the end of
     * scans, whose callers must not fail because of a debug feature.
     */
    suspend fun check(context: Context) {
        try {
            checkOrThrow(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Server messages: check failed")
        }
    }

    private suspend fun checkOrThrow(context: Context) {
        if (!CaptureUploadConfig.isConfigured) return
        val notifications = NotificationManagerCompat.from(context)
        // Without notification permission, leave them on the server until they can be shown.
        if (!notifications.areNotificationsEnabled()) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val client = CaptureUploadClient.fromConfig()
                val deviceId = DeviceIdentity.deviceId(context)
                deliver(
                    cursor = SharedPrefs.serverMessagesCursor,
                    fetch = { after -> client.messages(deviceId, after) },
                    show = { show(context, notifications, it) },
                    saveCursor = { SharedPrefs.serverMessagesCursor = it },
                )
            }
        }
    }

    /**
     * Fetches pages from [cursor] on, shows each page's messages, then saves its cursor; stops at the
     * first failed or unreadable answer, keeping the cursor of the last good one.
     */
    internal fun deliver(
        cursor: String?,
        fetch: (after: String?) -> String?,
        show: (ServerMessage) -> Unit,
        saveCursor: (String?) -> Unit,
    ) {
        var after = cursor
        repeat(MAX_PAGES) {
            val body = fetch(after) ?: return
            val page = try {
                parsePage(body)
            } catch (e: RuntimeException) {
                Timber.w(e, "Server messages: unreadable response")
                return
            }
            page.messages.forEach(show)
            if (page.messages.isNotEmpty()) Timber.d("Server messages: showed ${page.messages.map { it.id }}")
            // A server that answers without a new cursor keeps ours; asking again would repeat the page.
            if (page.cursor == null || page.cursor == after) return
            after = page.cursor
            saveCursor(after)
            if (!page.more || page.messages.isEmpty()) return
        }
    }

    /**
     * Parses `{messages: [{id, title?, body}], cursor, more}`. Messages without a valid `id`
     * (1..2^31-1) or with an empty `body` are skipped.
     */
    internal fun parsePage(json: String): ServerMessagePage {
        val root = JsonParser.parseString(json).asJsonObject
        val messages = root.getAsJsonArray("messages")?.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val id = entry.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asNumber?.toLong()?.takeIf { it in 1..Int.MAX_VALUE }?.toInt()
            val body = entry.string("body")
            if (id == null || body.isNullOrEmpty()) {
                Timber.w("Server messages: skipping an entry without id or body")
                return@mapNotNull null
            }
            ServerMessage(id, entry.string("title")?.takeIf { it.isNotBlank() }, body)
        } ?: emptyList()
        val more = root.get("more")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false
        return ServerMessagePage(messages, root.string("cursor"), more)
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    @SuppressLint("MissingPermission") // checked with areNotificationsEnabled() in check()
    private fun show(context: Context, notifications: NotificationManagerCompat, message: ServerMessage) {
        // Created here rather than at app start, so release builds never list an empty channel.
        notifications.createNotificationChannel(
            NotificationChannelCompat.Builder(
                NotificationConstants.SERVER_MESSAGES_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH
            ).setName(NotificationConstants.NOTIFICATION_CHANNEL_SERVER_MESSAGES).build()
        )
        try {
            notifications.notify(TAG, message.id, build(context, message))
        } catch (e: SecurityException) {
            Timber.w(e, "Server messages: notification permission revoked")
        }
    }

    private fun build(context: Context, message: ServerMessage): Notification {
        val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?.let {
                PendingIntent.getActivity(
                    context, message.id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }
        return NotificationCompat.Builder(context, NotificationConstants.SERVER_MESSAGES_CHANNEL_ID)
            .setContentTitle(message.title ?: context.getString(R.string.app_name))
            .setContentText(message.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.body))
            .setSmallIcon(R.drawable.ic_scan_icon)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
    }
}
