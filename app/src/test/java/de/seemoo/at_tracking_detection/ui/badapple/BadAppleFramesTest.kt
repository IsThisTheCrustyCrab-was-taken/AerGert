package de.seemoo.at_tracking_detection.ui.badapple

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream
import kotlin.math.abs

class BadAppleFramesTest {

    private fun encode(
        width: Int, height: Int, frames: List<ByteArray>, fpsNum: Int = 30, fpsDen: Int = 1,
        magic: Int = 0x4241504C, trailing: ByteArray = ByteArray(0),
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(magic)
            out.writeByte(1)
            out.writeShort(width)
            out.writeShort(height)
            out.writeInt(frames.size)
            out.writeInt(fpsNum)
            out.writeInt(fpsDen)
            out.writeLong(1234)
            frames.forEach { out.write(it) }
            out.write(trailing)
        }
        return bytes.toByteArray()
    }

    @Test
    fun parsesHeaderAndPixels() {
        // 10x2: rows take two bytes each. Frame 0 has (0,0) and (9,1) dark, frame 1 is empty.
        val frame0 = byteArrayOf(0x80.toByte(), 0x00, 0x00, 0x40)
        val frame1 = ByteArray(4)
        val frames = BadAppleFrames.read(ByteArrayInputStream(encode(10, 2, listOf(frame0, frame1))))

        assertEquals(10, frames.width)
        assertEquals(2, frames.height)
        assertEquals(2, frames.frameCount)
        assertEquals(1234, frames.audioOnsetUs)
        assertTrue(frames.isDark(0, 0, 0))
        assertTrue(frames.isDark(0, 9, 1))
        assertFalse(frames.isDark(0, 1, 0))
        assertFalse(frames.isDark(1, 0, 0))

        val dark = mutableListOf<Pair<Int, Int>>()
        frames.forEachDark(0) { x, y -> dark += x to y }
        assertEquals(listOf(0 to 0, 9 to 1), dark)
    }

    @Test(expected = IOException::class)
    fun rejectsWrongMagic() {
        BadAppleFrames.read(ByteArrayInputStream(encode(8, 1, listOf(ByteArray(1)), magic = 0x12345678)))
    }

    @Test(expected = IOException::class)
    fun rejectsTruncatedFrames() {
        // An 8x2 frame needs two bytes; only one is present.
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(0x4241504C); out.writeByte(1); out.writeShort(8); out.writeShort(2)
            out.writeInt(1); out.writeInt(30); out.writeInt(1); out.writeLong(0); out.writeByte(0)
        }
        BadAppleFrames.read(ByteArrayInputStream(bytes.toByteArray()))
    }

    @Test(expected = IOException::class)
    fun rejectsTrailingData() {
        BadAppleFrames.read(ByteArrayInputStream(encode(8, 1, listOf(ByteArray(1)), trailing = byteArrayOf(1))))
    }

    @Test
    fun frameBoundariesFollowTheMediaClock() {
        val frames = BadAppleFrames.read(ByteArrayInputStream(encode(8, 1, List(100) { ByteArray(1) })))
        assertEquals(0, frames.frameAt(-5_000))
        assertEquals(0, frames.frameAt(0))
        assertEquals(0, frames.frameAt(33_333))
        assertEquals(1, frames.frameAt(33_334))
        assertEquals(29, frames.frameAt(999_999))
        assertEquals(30, frames.frameAt(1_000_000))
        assertEquals(99, frames.frameAt(10_000_000)) // clamped to the last frame
        assertEquals(1_000_000, frames.frameStartUs(30))
        assertEquals(3_333_333, frames.durationUs)
    }

    @Test
    fun ntscRatesUseTheExactRational() {
        val frames = BadAppleFrames.read(
            ByteArrayInputStream(encode(8, 1, List(1000) { ByteArray(1) }, fpsNum = 30000, fpsDen = 1001))
        )
        assertEquals(1_001_000, frames.frameStartUs(30))
        assertEquals(29, frames.frameAt(1_000_999))
        assertEquals(30, frames.frameAt(1_001_000))
    }

    @Test
    fun pacerAdvancesAndCountsSkippedFrames() {
        val pacer = FramePacer()
        assertEquals(0, pacer.onTick(0, 0))
        assertNull(pacer.onTick(0, 16_000)) // same frame on the next refresh: nothing to draw
        assertEquals(1, pacer.onTick(1, 500))
        assertEquals(4, pacer.onTick(4, 10_000)) // 2 and 3 were never on screen
        assertEquals(5, pacer.onTick(5, 0))
        assertEquals(4, pacer.framesShown)
        assertEquals(2, pacer.framesDropped)
        assertEquals(0, pacer.resyncs)
        assertEquals(5, pacer.ticks)
        assertEquals(5, pacer.shownFrame)
    }

    @Test
    fun pacerHoldsAOneFrameStepBackButFollowsLargerOnes() {
        val pacer = FramePacer()
        for (frame in 0..10) pacer.onTick(frame, 0)
        assertNull(pacer.onTick(9, 32_000)) // jitter around the boundary keeps the newer picture
        assertEquals(10, pacer.shownFrame)
        // The clock moved back 200 ms (e.g. a higher-latency output): the picture must follow.
        assertEquals(4, pacer.onTick(4, 0))
        assertEquals(1, pacer.resyncs)
        assertEquals(5, pacer.onTick(5, 0))
        assertEquals(0, pacer.framesDropped)
    }

    @Test
    fun pacerShowsTheSkippedFrameWhenBarelyPastTheBoundary() {
        val pacer = FramePacer(hysteresisUs = 3_000)
        pacer.onTick(0, 0)
        assertEquals(1, pacer.onTick(2, 2_000)) // 2 ms into frame 2: show 1 rather than drop it
        assertEquals(0, pacer.framesDropped)
        assertEquals(3, pacer.onTick(3, 2_000)) // never two picks in a row: catch up, dropping 2
        assertEquals(1, pacer.framesDropped)
        assertEquals(4, pacer.onTick(4, 20_000)) // a regular step
        assertEquals(6, pacer.onTick(6, 3_000)) // past the margin: frame 5 is dropped
        assertEquals(2, pacer.framesDropped)
    }

    @Test
    fun hysteresisNeverKeepsThePictureBehindForMoreThanOneRefresh() {
        // A 30 Hz display sampling 0.5 ms past each frame boundary: every refresh, the clock asks
        // for the next frame. One reading of clock noise lands just before the boundary.
        val pacer = FramePacer(hysteresisUs = 3_000)
        for (frame in 0..10) assertEquals(frame, pacer.onTick(frame, 500))
        assertNull(pacer.onTick(10, 33_000)) // noise: still in frame 10, held
        assertEquals(11, pacer.onTick(12, 500)) // hysteresis shows 11 instead of dropping it
        assertEquals(13, pacer.onTick(13, 500)) // ...but not again: back in step with the clock
        for (frame in 14..40) assertEquals(frame, pacer.onTick(frame, 500))
        assertEquals(40, pacer.shownFrame)
        assertEquals(1, pacer.framesDropped)
    }

    @Test
    fun pacerCountsFramesSkippedBeforeTheFirstOne() {
        val pacer = FramePacer()
        assertEquals(3, pacer.onTick(3, 0))
        assertEquals(3, pacer.framesDropped)
    }

    @Test
    fun clockAnchorExtrapolatesAtItsRate() {
        val anchor = AudioClockAnchor(mediaTimeUs = 10_000_000, systemNanos = 5_000_000_000, rate = 1f)
        assertEquals(10_016_666, anchor.mediaTimeAt(5_016_666_667))
        assertEquals(9_990_000, anchor.mediaTimeAt(4_990_000_000))
        val paused = anchor.copy(rate = 0f)
        assertEquals(10_000_000, paused.mediaTimeAt(9_000_000_000))
    }

    @Test
    fun bundledFramesCoverTheBundledAudio() {
        // Gradle runs unit tests with the module directory as the working directory.
        val asset = File("src/main/assets/${BadAppleFrames.ASSET_PATH}")
        val audio = File("src/main/res/raw/bad_apple_audio.m4a")
        assertTrue("frames asset missing: ${asset.absolutePath}", asset.exists())
        assertTrue("audio missing: ${audio.absolutePath}", audio.exists())

        val frames = asset.inputStream().use { BadAppleFrames.read(it) }
        assertEquals(64, frames.width)
        assertEquals(48, frames.height)
        assertEquals(6572, frames.frameCount)
        assertEquals(1_000_000, frames.frameStartUs(30))

        // Both tracks start at media time 0 (checked by the converter); they must also end together.
        // The source's audio runs 83 ms (2.5 frames) past its last video frame; allow 3 frames.
        val audioUs = mp4AudioDurationUs(audio.readBytes())
        assertTrue(
            "video ${frames.durationUs} us vs audio $audioUs us",
            abs(audioUs - frames.durationUs) <= 100_000,
        )
        assertTrue(frames.audioOnsetUs in 0L..frames.durationUs)
    }

    /** Duration of the first track in an MP4 file, from its mdhd box (timescale and duration). */
    private fun mp4AudioDurationUs(file: ByteArray): Long {
        val buffer = ByteBuffer.wrap(file)
        fun find(type: String, from: Int, to: Int): Int {
            var offset = from
            while (offset + 8 <= to) {
                val size = buffer.getInt(offset).toLong() and 0xffffffffL
                val name = String(file, offset + 4, 4, Charsets.US_ASCII)
                if (name == type) return offset
                if (size < 8) break
                offset += size.toInt()
            }
            return -1
        }
        fun end(box: Int) = box + buffer.getInt(box)
        val moov = find("moov", 0, file.size)
        val trak = find("trak", moov + 8, end(moov))
        val mdia = find("mdia", trak + 8, end(trak))
        val mdhd = find("mdhd", mdia + 8, end(mdia))
        assertTrue("no mdhd box", moov >= 0 && trak >= 0 && mdia >= 0 && mdhd >= 0)
        val version = file[mdhd + 8].toInt()
        return if (version == 1) {
            val timescale = buffer.getInt(mdhd + 28).toLong()
            buffer.getLong(mdhd + 32) * 1_000_000 / timescale
        } else {
            val timescale = buffer.getInt(mdhd + 20).toLong() and 0xffffffffL
            (buffer.getInt(mdhd + 24).toLong() and 0xffffffffL) * 1_000_000 / timescale
        }
    }
}
