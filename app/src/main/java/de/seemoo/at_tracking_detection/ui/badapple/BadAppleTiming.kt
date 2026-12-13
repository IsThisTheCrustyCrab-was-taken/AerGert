package de.seemoo.at_tracking_detection.ui.badapple

/**
 * A point on the audio clock: [mediaTimeUs] was being heard at [systemNanos] (System.nanoTime base)
 * and media time advances [rate] times as fast as the system clock from there.
 */
data class AudioClockAnchor(val mediaTimeUs: Long, val systemNanos: Long, val rate: Float) {
    fun mediaTimeAt(systemNanos: Long): Long =
        mediaTimeUs + ((systemNanos - this.systemNanos) / 1000.0 * rate).toLong()
}

/**
 * Decides which video frame each display refresh shows. The audio clock picks the frame; the pacer
 * only smooths clock noise of a few milliseconds and counts what had to be skipped. Rendering can
 * therefore only ever cost dropped frames, never audio/video drift.
 */
class FramePacer(private val hysteresisUs: Long = DEFAULT_HYSTERESIS_US) {
    var shownFrame = -1
        private set
    var framesShown = 0
        private set
    var framesDropped = 0
        private set
    /** Times the clock jumped back by more than a frame and the picture followed it. */
    var resyncs = 0
        private set
    var ticks = 0
        private set

    /** The last frame shown was a hysteresis pick, i.e. one frame older than the clock asked for. */
    private var heldBack = false

    /**
     * [targetFrame] is the frame whose interval contains the audio time at presentation, and
     * [usIntoTarget] how far into that interval the audio time is. Returns the frame to draw now, or
     * null if the current one stays on screen.
     */
    fun onTick(targetFrame: Int, usIntoTarget: Long): Int? {
        ticks++
        var target = targetFrame
        when {
            // A step back of one frame is clock noise around a boundary: keep the newer picture.
            target == shownFrame - 1 || target == shownFrame -> {
                heldBack = false
                return null
            }
            // A larger step back means the audio clock really moved (e.g. an output route change
            // added latency): follow it, so the picture never stays ahead of the sound.
            target < shownFrame -> {
                heldBack = false
                resyncs++
                shownFrame = target
                framesShown++
                return target
            }
            // Barely past the boundary after skipping one frame: noise in the clock, or a refresh
            // rate equal to the frame rate sampling right at the edge. Show the skipped frame
            // instead of dropping it; the picture is behind the audio by at most the margin, and
            // only for one refresh: never twice in a row, or a refresh rate equal to the frame rate
            // could keep the picture a whole frame behind for as long as the phase stays there.
            shownFrame >= 0 && target == shownFrame + 2 && usIntoTarget < hysteresisUs && !heldBack -> {
                heldBack = true
                target = shownFrame + 1
                framesShown++
                shownFrame = target
                return target
            }
        }
        heldBack = false
        framesDropped += target - shownFrame - 1
        shownFrame = target
        framesShown++
        return target
    }

    companion object {
        const val DEFAULT_HYSTERESIS_US = 3_000L
    }
}
