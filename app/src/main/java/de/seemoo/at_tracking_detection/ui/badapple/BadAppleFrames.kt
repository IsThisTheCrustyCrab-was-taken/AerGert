package de.seemoo.at_tracking_detection.ui.badapple

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Packed 1-bit Bad Apple!! frames (gzip), as written by tools/badapple/convert_bad_apple.py.
 *
 * Frame `i` covers media time [frameStartUs(i), frameStartUs(i + 1)) on the same timeline as the
 * audio track, so the frame to show for an audio position is a pure function of that position.
 */
class BadAppleFrames internal constructor(
    val width: Int,
    val height: Int,
    val frameCount: Int,
    private val fpsNum: Int,
    private val fpsDen: Int,
    /** Media time of the first audible audio sample, as ffmpeg decodes the track. */
    val audioOnsetUs: Long,
    private val data: ByteArray,
) {
    private val rowBytes = (width + 7) / 8
    private val frameBytes = rowBytes * height

    val durationUs: Long get() = frameStartUs(frameCount)

    /** Start of frame [frame] on the media timeline. */
    fun frameStartUs(frame: Int): Long = frame.toLong() * fpsDen * MICROS_PER_SECOND / fpsNum

    /** The frame whose interval contains [mediaTimeUs], clamped to the available frames. */
    fun frameAt(mediaTimeUs: Long): Int {
        if (mediaTimeUs <= 0) return 0
        val frame = mediaTimeUs * fpsNum / (fpsDen.toLong() * MICROS_PER_SECOND)
        return frame.coerceAtMost(frameCount - 1L).toInt()
    }

    fun isDark(frame: Int, x: Int, y: Int): Boolean {
        val byte = data[frame * frameBytes + y * rowBytes + x / 8].toInt()
        return byte and (0x80 ushr (x % 8)) != 0
    }

    /** Calls [block] with the coordinates of every dark pixel of [frame], row by row. */
    inline fun forEachDark(frame: Int, block: (x: Int, y: Int) -> Unit) {
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (isDark(frame, x, y)) block(x, y)
            }
        }
    }

    companion object {
        // Not named *.gz: the Android Gradle plugin would gunzip it and drop the extension.
        const val ASSET_PATH = "bad_apple/frames.bapl"
        private const val MAGIC = 0x4241504C // "BAPL"
        private const val VERSION = 1
        private const val MICROS_PER_SECOND = 1_000_000L

        @Throws(IOException::class)
        fun read(input: InputStream): BadAppleFrames {
            val stream = DataInputStream(GZIPInputStream(input.buffered()))
            if (stream.readInt() != MAGIC) throw IOException("Not a Bad Apple frame file")
            val version = stream.readUnsignedByte()
            if (version != VERSION) throw IOException("Unsupported frame file version $version")
            val width = stream.readUnsignedShort()
            val height = stream.readUnsignedShort()
            val frameCount = stream.readInt()
            val fpsNum = stream.readInt()
            val fpsDen = stream.readInt()
            val onsetUs = stream.readLong()
            if (width <= 0 || height <= 0 || frameCount <= 0 || fpsNum <= 0 || fpsDen <= 0) {
                throw IOException("Invalid frame file header")
            }
            val data = ByteArray(((width + 7) / 8) * height * frameCount)
            stream.readFully(data)
            if (stream.read() != -1) throw IOException("Trailing data after the last frame")
            return BadAppleFrames(width, height, frameCount, fpsNum, fpsDen, onsetUs, data)
        }
    }
}
