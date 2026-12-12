package de.seemoo.at_tracking_detection

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.seemoo.at_tracking_detection.ui.badapple.BadAppleFrames
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * The frames are timed against the audio as ffmpeg decodes it. This checks that the platform
 * decoder places the same audio at the same media time (no unhandled encoder delay), because the
 * player derives the frame to show from that media time.
 */
@RunWith(AndroidJUnit4::class)
class BadAppleAudioAlignmentTest {

    @Test
    fun platformDecoderMatchesTheFramesTimeline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val frames = context.assets.open(BadAppleFrames.ASSET_PATH).use { BadAppleFrames.read(it) }
        val onsetUs = decodedOnsetUs(context.resources.openRawResourceFd(R.raw.bad_apple_audio))
        val differenceUs = onsetUs - frames.audioOnsetUs
        android.util.Log.i("BadApple", "audio onset: platform ${onsetUs} us, ffmpeg ${frames.audioOnsetUs} us, difference $differenceUs us")
        assertTrue("Audio onset differs by $differenceUs us", abs(differenceUs) <= MAX_DIFFERENCE_US)
    }

    /** Media time of the first sample whose channel mean exceeds 1 % of full scale. */
    private fun decodedOnsetUs(file: android.content.res.AssetFileDescriptor): Long {
        val extractor = MediaExtractor()
        file.use { extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
        extractor.selectTrack(0)
        val format = extractor.getTrackFormat(0)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(inIndex)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex < 0) continue
                val output = codec.outputFormat
                val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val samples = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                val frameCount = info.size / 2 / channels
                for (i in 0 until frameCount) {
                    var sum = 0
                    for (c in 0 until channels) sum += samples.get(i * channels + c)
                    if (abs(sum / channels) > LEVEL) {
                        return info.presentationTimeUs + i * 1_000_000L / rate
                    }
                }
                codec.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) error("Audio is silent")
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }
    }

    private companion object {
        /** Same threshold as tools/badapple/convert_bad_apple.py (1 % of full scale). */
        const val LEVEL = 327
        /** Well below one video frame (33 ms); an unhandled AAC priming delay would be 23-48 ms. */
        const val MAX_DIFFERENCE_US = 3_000L
    }
}
