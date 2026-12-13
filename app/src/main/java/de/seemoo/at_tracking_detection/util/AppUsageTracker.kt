package de.seemoo.at_tracking_detection.util

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Utility to manage permissions, permanently monitor app usage in the background,
 * and persist chronological usage sessions (open time, close time, duration) for retrospective tracking.
 */
object AppUsageTracker {

    private const val PREF_LAST_CHECK_TIMESTAMP = "app_usage_last_check_timestamp"
    /** Local days (ISO `yyyy-MM-dd`) that got new sessions since their last upload. */
    private const val PREF_PENDING_UPLOAD_DAYS = "app_usage_pending_upload_days"
    /** Set once the history recorded before the upload was set up has been queued. */
    private const val PREF_UPLOAD_BACKFILLED = "app_usage_upload_backfilled"
    private const val HISTORY_FILE_NAME = "app_usage_history.json"
    private const val MAX_SAVED_SESSIONS = 5000
    private const val DEFAULT_BACKGROUND_CHECK_INTERVAL_MS = 10_000L // 10 seconds
    /**
     * A background event followed by a foreground event of the same app within this gap is a
     * transition inside one session (e.g. between two of its activities), not two sessions.
     */
    private const val SESSION_MERGE_GAP_MS = 2_000L
    private const val LOOKBACK_WINDOW_MS = 24 * 60 * 60 * 1000L // 24 hours

    /**
     * Home activities that are not real launchers. Settings declares FallbackHome as the
     * placeholder home shown during boot, so without this exclusion the entire Settings app
     * would be treated as a launcher and never tracked.
     */
    private val PLACEHOLDER_HOME_ACTIVITIES = setOf(
        "com.android.settings.FallbackHome",
    )

    /**
     * System packages that are never recorded: they are not apps the user chose to open but parts
     * of the system UI (notification shade, recents, system dialogs) that would only add noise.
     */
    private val IGNORED_PACKAGES = setOf(
        "com.android.systemui",
    )

    /**
     * Whether foreground time of [packageName] counts as app usage. Not for this app in any build
     * variant (debug and release installed side by side would otherwise record each other).
     */
    internal fun isTrackedPackage(packageName: String, ownPackage: String, launcherPackages: Set<String>): Boolean =
        !isThisApp(packageName, ownPackage) && packageName !in launcherPackages && packageName !in IGNORED_PACKAGES

    /** Whether [packageName] is this app in any build variant. */
    private fun isThisApp(packageName: String, ownPackage: String): Boolean {
        val appBase = ownPackage.removeSuffix(".debug").removeSuffix(".release")
        return packageName == appBase || packageName.startsWith("$appBase.")
    }

    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val lock = Any()
    private var permanentTrackingJob: Job? = null
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Called after new sessions were added to the history (on the recording thread, keep it short).
     * The application sets this to upload them to the home server right away.
     */
    @Volatile
    var onSessionsRecorded: ((Context) -> Unit)? = null

    /**
     * Represents a discrete session where an application was in the foreground.
     */
    data class AppUsageSession(
        val packageName: String,
        val appName: String,
        val startTime: Long,
        val endTime: Long,
        val durationMs: Long,
        val durationSeconds: Long,
        val formattedDuration: String,
        val formattedStart: String,
        val formattedEnd: String
    )

    /**
     * Represents aggregated foreground usage time for an app over a time range.
     */
    data class AppAggregateUsage(
        val packageName: String,
        val appName: String,
        val totalTimeInForegroundMs: Long
    )

    // Backwards compatibility alias for existing code referencing launch events
    typealias AppLaunchEvent = AppUsageSession

    /**
     * Represents a raw foreground or background event for processing.
     * @param className the activity the event is about; an app counts as in the foreground while
     *   any of its activities is resumed
     */
    internal data class RawEvent(
        val packageName: String,
        val isForeground: Boolean,
        val timestamp: Long,
        val className: String? = null,
        /** Device shutdown/startup: ends every running session. */
        val isDeviceReset: Boolean = false,
    )

    /**
     * Checks if the PACKAGE_USAGE_STATS permission has been granted via AppOps.
     */
    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false

        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        // MODE_DEFAULT means "decide by the permission" (e.g. granted via adb or by some OEMs);
        // this mirrors how UsageStatsManager itself checks access.
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            context.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    /**
     * Opens the system "Usage access" list, where the user selects this app and grants access.
     *
     * Deliberately no `package:` URI: on recent Android versions that deep link opens a legacy
     * screen which only reads and writes the per-package app-op, while the current Settings UI
     * (and the access check) use the per-UID mode, which takes precedence. If access was revoked
     * through the current UI, the legacy screen shows the switch as on and toggling it has no
     * effect, leaving the user locked out. The list always uses the current implementation.
     */
    fun openUsageAccessSettings(context: Context) {
        val newTask = context !is Activity
        val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Timber.w(e, "Usage access settings not available, falling back to main settings")
            val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
        }
    }

    /**
     * Starts a permanent background coroutine loop that periodically checks
     * for newly closed/opened apps as long as the application process is alive.
     */
    fun startPermanentAppTracking(
        context: Context,
        intervalMs: Long = DEFAULT_BACKGROUND_CHECK_INTERVAL_MS
    ) {
        synchronized(lock) {
            if (permanentTrackingJob?.isActive == true) {
                Timber.d("Permanent app usage tracking is already running")
                return
            }

            val appContext = context.applicationContext
            permanentTrackingJob = CoroutineScope(Dispatchers.IO).launch {
                Timber.i("Started permanent background app usage monitoring (interval: ${intervalMs}ms)")
                while (isActive) {
                    try {
                        if (hasUsageStatsPermission(appContext)) {
                            checkAndRecordNewAppUsage(appContext)
                        } else {
                            Timber.d("Usage access permission not yet granted; skipping cycle")
                        }
                    } catch (t: Throwable) {
                        Timber.w(t, "Error during background app tracking cycle")
                    }
                    delay(intervalMs)
                }
            }
        }
    }

    /**
     * Runs one check in the background as soon as possible, e.g. when the app comes back to the
     * foreground. The session that just ended only counts as final [SESSION_MERGE_GAP_MS] after its
     * last background event, and that event (the other app's ACTIVITY_STOPPED) can arrive a moment
     * after this app resumed. So this waits out the gap and checks again shortly after if nothing
     * was final yet.
     */
    fun checkNowAsync(context: Context) {
        val appContext = context.applicationContext
        backgroundScope.launch {
            for (wait in longArrayOf(SESSION_MERGE_GAP_MS + 1_000L, 2_000L)) {
                delay(wait)
                try {
                    if (checkAndRecordNewAppUsage(appContext).isNotEmpty()) break
                } catch (e: Exception) {
                    Timber.w(e, "Immediate app usage check failed")
                }
            }
        }
    }

    /**
     * Stops the permanent background loop if active.
     */
    fun stopPermanentAppTracking() {
        synchronized(lock) {
            permanentTrackingJob?.cancel()
            permanentTrackingJob = null
            Timber.i("Stopped permanent background app usage monitoring")
        }
    }

    /**
     * Core background checking logic:
     * Reads all new app usage sessions completed since the last recorded timestamp,
     * logs human-readable summaries, appends them to formatted history, and advances the timestamp.
     */
    fun checkAndRecordNewAppUsage(context: Context): List<AppUsageSession> {
        if (!hasUsageStatsPermission(context)) {
            return emptyList()
        }

        val appContext = context.applicationContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
        val now = System.currentTimeMillis()

        synchronized(lock) {
            // First run (fresh install or cleared data): rebuild today from Android's own usage
            // records, which survive a reinstall. The upload replaces whole days on the server and
            // the device ID stays the same after a reinstall, so a shorter look back would replace
            // today's earlier sessions on the server with nothing.
            val firstRun = prefs.getLong(PREF_LAST_CHECK_TIMESTAMP, 0L) <= 0L
            val lastCheck = if (firstRun) {
                startOfDay(now)
            } else {
                prefs.getLong(PREF_LAST_CHECK_TIMESTAMP, 0L)
            }

            // Only sessions that ended more than SESSION_MERGE_GAP_MS ago are final: if the app comes
            // back within that gap, the session continues and would otherwise be stored twice.
            // The next check takes sessions ending after this cutoff, so none is skipped or repeated.
            val cutoff = now - SESSION_MERGE_GAP_MS - 1
            if (cutoff <= lastCheck) {
                return emptyList()
            }

            val newSessions = getAppUsageSessions(appContext, lastCheck, now)
                // On the first run also leave out sessions that started yesterday: their day would
                // be uploaded with only them and replace that day on the server
                .filter { it.endTime <= cutoff && (!firstRun || it.startTime >= lastCheck) }

            if (newSessions.isNotEmpty()) {
                val summaryLines = newSessions.joinToString("\n") { session ->
                    "  • ${session.appName}: ${session.formattedDuration} (${session.formattedStart.substringAfter(" ")} -> ${session.formattedEnd.substringAfter(" ")})"
                }
                Timber.i("Recorded ${newSessions.size} completed app session(s):\n$summaryLines")

                // Append to persistent pretty history file and queue the affected days for upload
                val added = saveToHistoryFile(appContext, newSessions)
                addPendingUploadDays(appContext, added.map { dayOf(it.startTime) })
                if (added.isNotEmpty()) {
                    try {
                        onSessionsRecorded?.invoke(appContext)
                    } catch (e: Exception) {
                        Timber.w(e, "onSessionsRecorded failed")
                    }
                }
            }

            // Update timestamp so we don't duplicate sessions on next scan
            prefs.edit { putLong(PREF_LAST_CHECK_TIMESTAMP, cutoff) }

            return newSessions
        }
    }

    /**
     * Backwards-compatible alias for existing callers.
     */
    fun checkAndRecordNewAppLaunches(context: Context): List<AppUsageSession> {
        return checkAndRecordNewAppUsage(context)
    }

    /**
     * Retrieves all recorded app usage history from the persistent storage.
     */
    fun getRecordedHistory(context: Context): List<AppUsageSession> {
        val file = File(context.filesDir, HISTORY_FILE_NAME)
        synchronized(lock) {
            if (!file.exists()) return emptyList()
            return try {
                val json = file.readText()
                val type = object : TypeToken<List<AppUsageSession>>() {}.type
                // Sessions of ignored packages recorded by older versions are never handed out, and
                // of sessions with the same app and start (older versions could store a cut-short
                // copy next to the full one) only the longest
                (gson.fromJson<List<AppUsageSession>>(json, type) ?: emptyList())
                    .filter { it.packageName !in IGNORED_PACKAGES && !isThisApp(it.packageName, context.packageName) }
                    .groupBy { it.packageName to it.startTime }.values
                    .map { copies -> copies.maxBy { it.endTime } }
                    .sortedBy { it.startTime }
            } catch (e: Exception) {
                Timber.w(e, "Failed to read app usage history file")
                emptyList()
            }
        }
    }

    /**
     * Clears stored history file and resets the check timestamp.
     */
    fun clearHistory(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            val file = File(appContext.filesDir, HISTORY_FILE_NAME)
            if (file.exists()) {
                file.delete()
            }
            PreferenceManager.getDefaultSharedPreferences(appContext).edit {
                remove(PREF_LAST_CHECK_TIMESTAMP)
            }
        }
    }

    /** Start of the local calendar day that contains [timestamp], in epoch ms. */
    private fun startOfDay(timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * Local calendar day (ISO `yyyy-MM-dd`) a session belongs to for the upload: the day it started,
     * in the phone's current time zone.
     */
    fun dayOf(timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().toString()

    /** Days with sessions that were not uploaded yet. */
    fun pendingUploadDays(context: Context): Set<String> = synchronized(lock) {
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            .getStringSet(PREF_PENDING_UPLOAD_DAYS, null)?.toSet() ?: emptySet()
    }

    /**
     * Queues every day in the history once, so sessions recorded before the upload was set up
     * reach the server too.
     */
    fun markAllDaysPendingUploadOnce(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        synchronized(lock) {
            if (prefs.getBoolean(PREF_UPLOAD_BACKFILLED, false)) return
            addPendingUploadDays(context, getRecordedHistory(context).map { dayOf(it.startTime) })
            prefs.edit { putBoolean(PREF_UPLOAD_BACKFILLED, true) }
        }
    }

    /** Recorded sessions that started on [day], oldest first. */
    fun sessionsOnDay(context: Context, day: String): List<AppUsageSession> =
        getRecordedHistory(context).filter { dayOf(it.startTime) == day }.sortedBy { it.startTime }

    /**
     * Removes [day] from the pending days after its sessions [uploaded] were uploaded.
     * If its sessions changed during the upload (added or replaced), it stays pending for the next run.
     */
    fun markDayUploaded(context: Context, day: String, uploaded: List<AppUsageSession>) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        synchronized(lock) {
            if (sessionsOnDay(context, day) != uploaded) return
            val pending = pendingUploadDays(context) - day
            prefs.edit { putStringSet(PREF_PENDING_UPLOAD_DAYS, pending) }
        }
    }

    private fun addPendingUploadDays(context: Context, days: Collection<String>) {
        if (days.isEmpty()) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        synchronized(lock) {
            prefs.edit { putStringSet(PREF_PENDING_UPLOAD_DAYS, pendingUploadDays(context) + days) }
        }
    }

    /**
     * Adds [newSessions] to the history file. A session is identified by app + start time: one
     * with the same start as a stored session but a different end replaces it. Returns the sessions
     * that were new or changed.
     */
    private fun saveToHistoryFile(context: Context, newSessions: List<AppUsageSession>): List<AppUsageSession> {
        val file = File(context.filesDir, HISTORY_FILE_NAME)
        return try {
            val existingList: MutableList<AppUsageSession> = if (file.exists()) {
                val json = file.readText()
                val type = object : TypeToken<MutableList<AppUsageSession>>() {}.type
                try {
                    gson.fromJson(json, type) ?: mutableListOf()
                } catch (_: Exception) {
                    mutableListOf()
                }
            } else {
                mutableListOf()
            }

            val uniqueNewSessions = mergeSessions(existingList, newSessions)
            // Drop sessions of ignored packages recorded by older versions
            existingList.removeAll { it.packageName in IGNORED_PACKAGES }

            // Keep only the most recent sessions up to MAX_SAVED_SESSIONS
            val trimmedList = if (existingList.size > MAX_SAVED_SESSIONS) {
                existingList.takeLast(MAX_SAVED_SESSIONS)
            } else {
                existingList
            }

            file.writeText(gson.toJson(trimmedList))
            uniqueNewSessions
        } catch (e: Exception) {
            Timber.w(e, "Failed to persist app usage history")
            emptyList()
        }
    }

    /**
     * Merges [newSessions] into [stored] (kept sorted by start time): a session with the same app
     * and start as a stored one replaces it. Returns the sessions that were new or changed.
     */
    internal fun mergeSessions(
        stored: MutableList<AppUsageSession>,
        newSessions: List<AppUsageSession>,
    ): List<AppUsageSession> {
        val storedByKey = stored.associateBy { it.packageName to it.startTime }
        val changed = newSessions
            .associateBy { it.packageName to it.startTime }.values
            .filter { storedByKey[it.packageName to it.startTime]?.endTime != it.endTime }
        if (changed.isEmpty()) return emptyList()
        val changedKeys = changed.map { it.packageName to it.startTime }.toSet()
        stored.removeAll { (it.packageName to it.startTime) in changedKeys }
        stored.addAll(changed)
        stored.sortBy { it.startTime }
        return changed
    }

    /**
     * Queries usage events and stitches foreground and background transitions
     * to compute start time, end time, and duration for each usage session.
     */
    fun getAppUsageSessions(
        context: Context,
        startTime: Long,
        endTime: Long
    ): List<AppUsageSession> {
        if (!hasUsageStatsPermission(context)) {
            Timber.w("Cannot query usage events: PACKAGE_USAGE_STATS permission not granted")
            return emptyList()
        }

        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return emptyList()

        // Look back 24h prior to startTime so sessions starting before startTime but ending inside range are detected
        val queryStart = (startTime - LOOKBACK_WINDOW_MS).coerceAtLeast(0L)
        val events = usageStatsManager.queryEvents(queryStart, endTime) ?: return emptyList()

        val packageManager = context.packageManager
        val launcherPackages = getLauncherPackages(packageManager)
        val appNameCache = mutableMapOf<String, String>()

        val rawEvents = mutableListOf<RawEvent>()
        val deviceResets = mutableListOf<Long>()

        val outEvent = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(outEvent)
            val eventType = outEvent.eventType

            // A shutdown or startup ends every running session (an app open while the phone powered
            // off never reports a pause)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                (eventType == UsageEvents.Event.DEVICE_SHUTDOWN || eventType == UsageEvents.Event.DEVICE_STARTUP)
            ) {
                deviceResets += outEvent.timeStamp
                continue
            }

            // Events of untracked apps (this app, home screen, System UI) are kept too: when one of
            // them comes to the front, the tracked app before it has left the foreground
            val pkgName = outEvent.packageName ?: continue

            // Only resumed/paused, i.e. ACTIVITY_RESUMED/ACTIVITY_PAUSED (the same values as
            // MOVE_TO_FOREGROUND/MOVE_TO_BACKGROUND, which also exist on Android 9).
            // ACTIVITY_STOPPED is ignored on purpose: it arrives late, after the app's next activity
            // was already resumed (e.g. a splash screen stopping after the main screen opened), so
            // it does not mean the app left the foreground.
            @Suppress("DEPRECATION")
            val isForeground = eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            @Suppress("DEPRECATION")
            val isBackground = eventType == UsageEvents.Event.MOVE_TO_BACKGROUND

            if (isForeground || isBackground) {
                rawEvents.add(RawEvent(pkgName, isForeground, outEvent.timeStamp, outEvent.className))
            }
        }

        val allSessions = processRawEvents(
            rawEvents,
            deviceResets,
            // Filter out our own app, home launchers and ignored system packages
            isTracked = { isTrackedPackage(it, context.packageName, launcherPackages) },
        ) { pkg ->
            appNameCache.getOrPut(pkg) { resolveAppName(packageManager, pkg) }
        }

        // Filter sessions that ended within or after the requested startTime window
        return allSessions.filter { it.endTime > startTime && it.startTime <= endTime }.sortedBy { it.startTime }
    }

    /**
     * Uses UsageStatsManager.queryUsageStats to get aggregated total foreground time per app
     * within the specified time range.
     */
    fun getAggregateAppUsage(
        context: Context,
        startTime: Long,
        endTime: Long
    ): List<AppAggregateUsage> {
        if (!hasUsageStatsPermission(context)) return emptyList()
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return emptyList()

        val statsList = usageStatsManager.queryUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            startTime,
            endTime
        ) ?: return emptyList()

        val packageManager = context.packageManager
        val launcherPackages = getLauncherPackages(packageManager)
        val appNameCache = mutableMapOf<String, String>()

        val aggregatedMap = mutableMapOf<String, Long>()
        for (stat in statsList) {
            val pkg = stat.packageName ?: continue
            if (pkg == context.packageName || launcherPackages.contains(pkg)) continue
            val time = stat.totalTimeInForeground
            if (time > 0) {
                aggregatedMap[pkg] = (aggregatedMap[pkg] ?: 0L) + time
            }
        }

        return aggregatedMap.map { (pkg, totalTime) ->
            val appName = appNameCache.getOrPut(pkg) { resolveAppName(packageManager, pkg) }
            AppAggregateUsage(
                packageName = pkg,
                appName = appName,
                totalTimeInForegroundMs = totalTime
            )
        }.sortedByDescending { it.totalTimeInForegroundMs }
    }

    /** Session state of one app while walking through the event timeline. */
    private class SessionState {
        var start: Long? = null
        /** When the app left the foreground; null while it is (or may be) in the foreground. */
        var lastBackground: Long? = null
        /** Activity the app resumed last, i.e. the one on screen. */
        var currentActivity: String? = null
    }

    /**
     * Pure function to process raw foreground/background events into completed AppUsageSessions.
     *
     * Walks through the events of all apps in time order. Android does not report a pause for
     * every resume, so a session never depends on matching pairs:
     * - An app leaves the foreground when the activity it resumed last pauses (a late pause of an
     *   earlier activity, e.g. a splash screen, is ignored), or at the latest when another app
     *   (including the home screen) comes to the front, or at a device shutdown/startup.
     * - If it comes back within [SESSION_MERGE_GAP_MS], the session continues.
     *
     * @param rawEvents events of all apps, including untracked ones (home screen, this app): they
     *   end the sessions of the tracked apps when they come to the front
     * @param deviceResets times of device shutdowns/startups: they end every running session
     * @param isTracked whether sessions of a package are recorded
     */
    internal fun processRawEvents(
        rawEvents: List<RawEvent>,
        deviceResets: List<Long> = emptyList(),
        isTracked: (String) -> Boolean = { true },
        appNameResolver: (String) -> String
    ): List<AppUsageSession> {
        val completedSessions = mutableListOf<AppUsageSession>()
        val states = linkedMapOf<String, SessionState>()

        fun leaveForeground(state: SessionState, timestamp: Long) {
            if (state.start != null && state.lastBackground == null) state.lastBackground = timestamp
        }

        // sortedBy is stable, so a reset at the same millisecond as an app event comes after it
        val resets = deviceResets.map { RawEvent("", isForeground = false, timestamp = it, isDeviceReset = true) }
        for (ev in (rawEvents + resets).sortedBy { it.timestamp }) {
            val activity = ev.className ?: ""
            when {
                ev.isDeviceReset -> states.values.forEach { leaveForeground(it, ev.timestamp) }

                ev.isForeground -> {
                    // Another app came to the front: every other app has left it, reported or not
                    states.forEach { (pkg, state) -> if (pkg != ev.packageName) leaveForeground(state, ev.timestamp) }
                    if (!isTracked(ev.packageName)) continue

                    val state = states.getOrPut(ev.packageName) { SessionState() }
                    state.currentActivity = activity
                    val start = state.start
                    val lastBackground = state.lastBackground
                    if (start == null) {
                        state.start = ev.timestamp
                    } else if (lastBackground != null) {
                        if (ev.timestamp - lastBackground > SESSION_MERGE_GAP_MS) {
                            // Previous session ended and a new session started after a gap
                            completedSessions.add(
                                createSession(ev.packageName, appNameResolver(ev.packageName), start, lastBackground)
                            )
                            state.start = ev.timestamp
                        }
                        // Back within the gap: the session simply continues
                        state.lastBackground = null
                    }
                }

                else -> {
                    val state = states[ev.packageName] ?: continue
                    if (activity == state.currentActivity) leaveForeground(state, ev.timestamp)
                }
            }
        }

        // Finalize every session that has left the foreground
        for ((pkgName, state) in states) {
            val start = state.start ?: continue
            val lastBackground = state.lastBackground ?: continue
            if (lastBackground >= start) {
                completedSessions.add(createSession(pkgName, appNameResolver(pkgName), start, lastBackground))
            }
        }

        return completedSessions.sortedBy { it.startTime }
    }

    private fun createSession(
        packageName: String,
        appName: String,
        startTime: Long,
        endTime: Long
    ): AppUsageSession {
        val durationMs = endTime - startTime
        val roundedSeconds = (durationMs + 500L) / 1000L
        return AppUsageSession(
            packageName = packageName,
            appName = appName,
            startTime = startTime,
            endTime = endTime,
            durationMs = durationMs,
            durationSeconds = roundedSeconds,
            formattedDuration = formatDuration(durationMs),
            formattedStart = formatTimestamp(startTime),
            formattedEnd = formatTimestamp(endTime)
        )
    }

    fun formatDuration(durationMs: Long): String {
        return when {
            durationMs < 1000L -> "${durationMs}ms"
            durationMs < 60_000L -> {
                val secs = durationMs / 1000.0
                String.format(Locale.US, "%.1fs", secs)
            }
            else -> {
                val totalSecs = durationMs / 1000L
                val mins = totalSecs / 60L
                val secs = totalSecs % 60L
                if (secs == 0L) "${mins}m" else "${mins}m ${secs}s"
            }
        }
    }

    /**
     * Resolves all installed home screen / launcher package names
     * so their events can be excluded from app usage tracking.
     */
    private fun getLauncherPackages(packageManager: PackageManager): Set<String> {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(
                homeIntent,
                PackageManager.MATCH_DEFAULT_ONLY
            )
        }
        val launcherPkgs = resolveInfos
            .mapNotNull { it.activityInfo }
            // Settings registers com.android.settings.FallbackHome as a boot-time placeholder
            // home activity. Without this filter the whole Settings app counts as a launcher
            // and every second spent in Settings is silently dropped.
            .filterNot { it.name in PLACEHOLDER_HOME_ACTIVITIES }
            .map { it.packageName }
            .toMutableSet()

        // Common known stock/OEM launcher fallbacks
        launcherPkgs.add("com.google.android.apps.nexuslauncher")
        launcherPkgs.add("com.android.launcher3")
        return launcherPkgs
    }

    private fun resolveAppName(packageManager: PackageManager, packageName: String): String {
        return try {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(packageName, 0)
            }
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    private fun formatTimestamp(timestamp: Long): String {
        return LocalDateTime.ofInstant(
            Instant.ofEpochMilli(timestamp),
            ZoneId.systemDefault()
        ).format(timeFormatter)
    }
}
