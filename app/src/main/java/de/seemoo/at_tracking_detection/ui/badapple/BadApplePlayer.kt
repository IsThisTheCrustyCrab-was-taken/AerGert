package de.seemoo.at_tracking_detection.ui.badapple

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import de.seemoo.at_tracking_detection.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.infowindow.InfoWindow
import timber.log.Timber
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Plays Bad Apple!! on a [MapView]: the audio runs in a [MediaPlayer], and on every display refresh
 * the frame to show is computed from the audio position at the moment that refresh will reach the
 * screen. Video therefore follows the audio clock; if drawing falls behind, frames are skipped
 * instead of letting the picture drift.
 *
 * While playing, the map's own overlays (markers, location circles) are taken off the map; the
 * attribution and tap handling stay. [stop] puts them back where they were, along with the camera,
 * open info windows and the screen-on flag. Must be used from the main thread.
 */
class BadApplePlayer(
    private val context: Context,
    private val window: Window,
    private val map: MapView,
    private val scope: CoroutineScope,
    private val onStateChanged: (State) -> Unit,
) {
    enum class State { IDLE, LOADING, PLAYING }

    var state: State = State.IDLE
        private set(value) {
            if (field == value) return
            field = value
            onStateChanged(value)
        }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val choreographer = Choreographer.getInstance()
    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        onVsync(frameTimeNanos, frameTimeNanos + FALLBACK_PRESENT_LATENCY_VSYNCS * vsyncPeriodNanos())
    }
    private val vsyncCallback: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Api33.vsyncCallback(this) else null
    private val frameMetricsListener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        onFrameMetrics(metrics, dropped)
    }

    private var frames: BadAppleFrames? = null
    private var loadJob: Job? = null
    private var player: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var takeover: Takeover? = null

    private var pacer = FramePacer()
    private var stats = Stats()

    /** Starts from the first frame when idle, otherwise stops and restores the map. */
    fun toggle() {
        if (state == State.IDLE) start() else stop("stopped by user")
    }

    private fun start() {
        state = State.LOADING
        loadJob = scope.launch {
            val loaded = frames ?: try {
                withContext(Dispatchers.IO) {
                    context.assets.open(BadAppleFrames.ASSET_PATH).use { BadAppleFrames.read(it) }
                }
            } catch (e: IOException) {
                Timber.tag(TAG).e(e, "Could not load frames")
                stop("frames unavailable")
                return@launch
            }
            frames = loaded
            preparePlayer(loaded)
        }
    }

    private fun preparePlayer(frames: BadAppleFrames) {
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        try {
            mediaPlayer.setAudioAttributes(AUDIO_ATTRIBUTES)
            context.resources.openRawResourceFd(R.raw.bad_apple_audio).use {
                mediaPlayer.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Could not open audio")
            stop("audio unavailable")
            return
        }
        mediaPlayer.setOnPreparedListener { if (it === player && state == State.LOADING) begin(frames, it) }
        mediaPlayer.setOnCompletionListener { if (it === player) stop("finished") }
        mediaPlayer.setOnErrorListener { mp, what, extra ->
            if (mp === player) stop("media error $what/$extra")
            true
        }
        mediaPlayer.prepareAsync()
    }

    private fun begin(frames: BadAppleFrames, mediaPlayer: MediaPlayer) {
        if (map.width == 0 || map.height == 0) {
            stop("map not laid out")
            return
        }
        if (!requestAudioFocus()) {
            stop("audio focus denied")
            return
        }
        val takeover = takeOverMap(frames)
        this.takeover = takeover
        pacer = FramePacer()
        stats = Stats()
        window.addOnFrameMetricsAvailableListener(frameMetricsListener, mainHandler)
        stats.metricsListening = true

        // Frame 0 is on screen before the first sample plays; the clock moves it on from there.
        takeover.overlay.frame = pacer.onTick(0, 0) ?: 0
        map.invalidate()
        mediaPlayer.start()
        state = State.PLAYING
        scheduleVsync()
        Timber.tag(TAG).i(
            "Started: %d frames %dx%d, %.2f s, vsync %.2f ms, presentation time from %s",
            frames.frameCount, frames.width, frames.height, frames.durationUs / 1e6,
            vsyncPeriodNanos() / 1e6, if (vsyncCallback != null) "FrameData" else "frame time + 2 vsyncs",
        )
    }

    /** Stops playback if it is running or loading, and puts the map back as it was. */
    fun stop(reason: String) {
        if (state == State.IDLE) return
        loadJob?.cancel()
        loadJob = null
        cancelVsync()
        if (stats.metricsListening) {
            stats.metricsListening = false
            try {
                window.removeOnFrameMetricsAvailableListener(frameMetricsListener)
            } catch (e: IllegalArgumentException) {
                Timber.tag(TAG).w(e, "Frame metrics listener was not registered")
            }
        }
        player?.run {
            setOnPreparedListener(null)
            setOnCompletionListener(null)
            setOnErrorListener(null)
            release()
        }
        player = null
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        takeover?.let {
            restoreMap(it)
            logSummary(reason, it)
        }
        takeover = null
        state = State.IDLE
    }

    private fun onVsync(frameTimeNanos: Long, presentationNanos: Long) {
        if (state != State.PLAYING) return
        val mediaPlayer = player ?: return
        val takeover = takeover ?: return
        scheduleVsync()

        val period = vsyncPeriodNanos()
        if (stats.lastFrameTimeNanos != 0L && frameTimeNanos - stats.lastFrameTimeNanos > period * 3 / 2) {
            stats.missedVsyncs += ((frameTimeNanos - stats.lastFrameTimeNanos) / period - 1).toInt()
        }
        stats.lastFrameTimeNanos = frameTimeNanos

        takeOffForeignOverlays(takeover)
        val frames = takeover.frames
        val mediaTimeUs = audioTimeAt(mediaPlayer, presentationNanos + stats.presentationDelayVsyncs * period)
        val target = frames.frameAt(mediaTimeUs)
        val frame = pacer.onTick(target, mediaTimeUs - frames.frameStartUs(target)) ?: return
        takeover.overlay.frame = frame
        map.invalidate()

        // Audio time at presentation minus the start of the frame shown: 0..33 ms is in sync.
        stats.recordShown(mediaTimeUs - frames.frameStartUs(frame))
        if (frame >= stats.nextProgressFrame) {
            stats.nextProgressFrame = frame + PROGRESS_LOG_EVERY_FRAMES
            Timber.tag(TAG).d(
                "t=%.3f s frame=%d shown=%d dropped=%d resyncs=%d missedVsyncs=%d lateRenders=%d/%d " +
                    "presentationDelay=%d draw avg %.2f ms max %.2f ms",
                mediaTimeUs / 1e6, frame, pacer.framesShown, pacer.framesDropped, pacer.resyncs,
                stats.missedVsyncs, stats.lateRenders, stats.measuredRenders, stats.presentationDelayVsyncs,
                takeover.overlay.averageDrawMillis, takeover.overlay.maxDrawMillis,
            )
        }
    }

    /**
     * The audio position, in media time, that will be audible at [atNanos].
     *
     * NuPlayer derives getCurrentPosition() from its media clock, which already subtracts the audio
     * output latency, so it is the position being heard now (rounded to the nearest millisecond).
     * MediaPlayer.getTimestamp() is only that same value paired with System.nanoTime(), so the
     * position is read directly and timed with the midpoint of the call. Until audio starts the clock
     * sits at 0 and is not extrapolated.
     */
    private fun audioTimeAt(mediaPlayer: MediaPlayer, atNanos: Long): Long {
        val before = System.nanoTime()
        val positionMs = mediaPlayer.currentPosition
        val after = System.nanoTime()
        if (positionMs <= 0) return 0
        return AudioClockAnchor(positionMs * 1000L, (before + after) / 2, 1f).mediaTimeAt(atNanos)
    }

    /**
     * Learns how late rendered frames actually reach the screen. A frame that finishes rendering
     * after its deadline misses SurfaceFlinger's latch and is shown one refresh (or more) after the
     * expected presentation time, on slow GPUs every time. The median lateness of recent frames is
     * added to the presentation estimate in [onVsync], so frames are still picked for the moment
     * they will really appear. While playing, this window only redraws for new video frames.
     */
    private fun onFrameMetrics(metrics: FrameMetrics, droppedReports: Int) {
        if (!stats.metricsListening) return
        stats.droppedMetricReports += droppedReports
        if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
        val period = vsyncPeriodNanos()
        val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val deadline = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            metrics.getMetric(FrameMetrics.DEADLINE)
        } else {
            period
        }
        val lateVsyncs = if (total > deadline) {
            ((total - deadline + period - 1) / period).toInt().coerceAtMost(MAX_PRESENTATION_DELAY_VSYNCS)
        } else {
            0
        }
        stats.measuredRenders++
        if (lateVsyncs > 0) stats.lateRenders++
        stats.maxRenderNanos = max(stats.maxRenderNanos, total)

        val delay = stats.recordLateness(lateVsyncs)
        if (delay != stats.presentationDelayVsyncs) {
            Timber.tag(TAG).i(
                "Frames reach the screen %d refresh(es) after the expected time (render %.2f ms, " +
                    "deadline %.2f ms); compensating",
                delay, total / 1e6, deadline / 1e6,
            )
            stats.presentationDelayVsyncs = delay
        }
    }

    private fun requestAudioFocus(): Boolean {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AUDIO_ATTRIBUTES)
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    stop("audio focus lost")
                }
            }, mainHandler)
            .build()
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focusRequest = request
        return true
    }

    private fun takeOverMap(frames: BadAppleFrames): Takeover {
        map.controller.stopAnimation(false)
        val openInfoWindows = InfoWindow.getOpenedInfoWindowsOn(map).mapNotNull { it.relatedObject as? Marker }
        InfoWindow.closeAllInfoWindowsOn(map)

        // The largest grid with the frames' aspect ratio that fits the map, centred.
        val cell = min(map.width * GRID_FILL / frames.width, map.height * GRID_FILL / frames.height)
        val width = cell * frames.width
        val height = cell * frames.height
        val left = ((map.width - width) / 2f).roundToInt()
        val top = ((map.height - height) / 2f).roundToInt()
        val northWest = map.projection.fromPixels(left, top).let { GeoPoint(it.latitude, it.longitude) }

        // The same pin the map uses for tracker locations, from the same context, so it looks the same.
        val pin = ContextCompat.getDrawable(context.applicationContext, R.drawable.ic_baseline_location_on_45_black)!!
            .mutate()
        val overlay = BadAppleOverlay(frames, northWest, width, height, map.zoomLevelDouble, pin)
        overlay.prepare()

        val takeover = Takeover(
            originalOrder = map.overlays.toList(),
            frames = frames,
            overlay = overlay,
            center = GeoPoint(map.mapCenter.latitude, map.mapCenter.longitude),
            zoom = map.zoomLevelDouble,
            keepScreenOn = map.keepScreenOn,
            openInfoWindows = openInfoWindows,
        )
        takeOffForeignOverlays(takeover)
        map.overlays.add(overlay)
        map.keepScreenOn = true
        return takeover
    }

    /**
     * Takes every overlay except ours, the attribution and tap handling off the map. Removed
     * overlays are neither drawn nor reachable by taps, and the map's own listeners toggling them
     * while the map moves has no visible effect. Runs on every refresh (cheaply: only when the
     * overlay count changed) so an overlay added during playback is taken off too.
     */
    private fun takeOffForeignOverlays(takeover: Takeover) {
        val overlays = map.overlays
        if (overlays.size == takeover.overlayCountAfterSweep) return
        for (overlay in overlays.toList()) {
            if (overlay === takeover.overlay || overlay is CopyrightOverlay || overlay is MapEventsOverlay) continue
            takeover.removed += RemovedOverlay(overlay, overlay.isEnabled)
            overlays.remove(overlay)
        }
        takeover.overlayCountAfterSweep = overlays.size
    }

    /**
     * Puts the overlay list back in its original order: everything that was on the map when playback
     * started (minus kept overlays someone else removed meanwhile), then overlays that were added
     * and taken off during playback, then anything else added meanwhile.
     */
    private fun restoreMap(takeover: Takeover) {
        val overlays = map.overlays
        overlays.remove(takeover.overlay)
        takeover.overlay.onDetach(map)

        val present = overlays.toList()
        val removed = takeover.removed.map { it.overlay }
        fun List<Overlay>.holds(overlay: Overlay) = any { it === overlay }
        val restored = ArrayList<Overlay>()
        takeover.originalOrder.filterTo(restored) { removed.holds(it) || present.holds(it) }
        removed.filterTo(restored) { !restored.holds(it) }
        present.filterTo(restored) { !restored.holds(it) }
        takeover.removed.forEach { it.overlay.isEnabled = it.enabled }
        overlays.clear()
        overlays.addAll(restored)

        map.controller.stopAnimation(false)
        map.controller.setZoom(takeover.zoom)
        map.controller.setCenter(takeover.center)
        map.keepScreenOn = takeover.keepScreenOn
        takeover.openInfoWindows.forEach { it.showInfoWindow() }
        map.invalidate()
    }

    private fun logSummary(reason: String, takeover: Takeover) {
        Timber.tag(TAG).i(
            "Stopped (%s): shown=%d dropped=%d resyncs=%d of %d frames, last=%d, refreshes=%d, " +
                "missedVsyncs=%d, lateRenders=%d/%d (max %.2f ms, %d metric reports lost), presentationDelay=%d, " +
                "audio-minus-frame-start avg %.2f ms max %.2f ms, overlay draw avg %.2f ms max %.2f ms",
            reason, pacer.framesShown, pacer.framesDropped, pacer.resyncs, takeover.frames.frameCount,
            pacer.shownFrame, pacer.ticks, stats.missedVsyncs, stats.lateRenders, stats.measuredRenders,
            stats.maxRenderNanos / 1e6, stats.droppedMetricReports, stats.presentationDelayVsyncs,
            stats.averageAgeMillis,
            stats.maxAgeUs / 1000.0, takeover.overlay.averageDrawMillis, takeover.overlay.maxDrawMillis,
        )
    }

    private fun scheduleVsync() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33.post(choreographer, vsyncCallback!!)
        } else {
            choreographer.postFrameCallback(frameCallback)
        }
    }

    private fun cancelVsync() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33.remove(choreographer, vsyncCallback!!)
        } else {
            choreographer.removeFrameCallback(frameCallback)
        }
    }

    private fun vsyncPeriodNanos(): Long {
        val refreshRate = map.display?.refreshRate?.takeIf { it > 1f } ?: 60f
        return (1_000_000_000L / refreshRate).toLong()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33 {
        fun vsyncCallback(player: BadApplePlayer): Any = Choreographer.VsyncCallback { data ->
            player.onVsync(data.frameTimeNanos, data.preferredFrameTimeline.expectedPresentationTimeNanos)
        }

        fun post(choreographer: Choreographer, callback: Any) =
            choreographer.postVsyncCallback(callback as Choreographer.VsyncCallback)

        fun remove(choreographer: Choreographer, callback: Any) =
            choreographer.removeVsyncCallback(callback as Choreographer.VsyncCallback)
    }

    private class RemovedOverlay(val overlay: Overlay, val enabled: Boolean)

    private class Takeover(
        val originalOrder: List<Overlay>,
        val frames: BadAppleFrames,
        val overlay: BadAppleOverlay,
        val center: GeoPoint,
        val zoom: Double,
        val keepScreenOn: Boolean,
        val openInfoWindows: List<Marker>,
        val removed: MutableList<RemovedOverlay> = mutableListOf(),
        var overlayCountAfterSweep: Int = -1,
    )

    private class Stats {
        var lastFrameTimeNanos = 0L
        var missedVsyncs = 0
        var nextProgressFrame = PROGRESS_LOG_EVERY_FRAMES
        var maxAgeUs = 0L
        var metricsListening = false
        var measuredRenders = 0
        var lateRenders = 0
        var maxRenderNanos = 0L
        var droppedMetricReports = 0
        /** Refreshes between the expected and the actual presentation, learned from frame metrics. */
        var presentationDelayVsyncs = 0
        private var ageSumUs = 0L
        private var ageCount = 0
        private val recentLateness = IntArray(LATENESS_WINDOW)
        private var recentCount = 0

        val averageAgeMillis: Double get() = if (ageCount == 0) 0.0 else ageSumUs / 1000.0 / ageCount

        fun recordShown(ageUs: Long) {
            ageSumUs += ageUs
            ageCount++
            maxAgeUs = max(maxAgeUs, ageUs)
        }

        /** Adds one frame's lateness (in refreshes) and returns the median of the recent window. */
        fun recordLateness(vsyncs: Int): Int {
            recentLateness[recentCount % LATENESS_WINDOW] = vsyncs
            recentCount++
            val window = recentLateness.copyOf(min(recentCount, LATENESS_WINDOW))
            window.sort()
            return window[window.size / 2]
        }
    }

    companion object {
        private const val TAG = "BadApple"
        private const val GRID_FILL = 0.94f
        private const val FALLBACK_PRESENT_LATENCY_VSYNCS = 2
        private const val PROGRESS_LOG_EVERY_FRAMES = 300
        private const val LATENESS_WINDOW = 15
        private const val MAX_PRESENTATION_DELAY_VSYNCS = 3
        private val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}
