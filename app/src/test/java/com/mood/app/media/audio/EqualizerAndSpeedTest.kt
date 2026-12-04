package com.mood.app.media.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class EqualizerAndSpeedTest {

    @Test
    fun biquadMath_identityAtZeroDbAndSafeAboveNyquist() {
        val zeroPeak = BiquadMath.designPeaking(centerHz = 1000.0, sampleRateHz = 48_000, q = 1.41, gainDb = 0.0)
        assertEquals(BiquadCoefficients.IDENTITY, zeroPeak)

        val aboveNyquist = BiquadMath.designPeaking(centerHz = 30_000.0, sampleRateHz = 44_100, q = 1.41, gainDb = 9.0)
        assertEquals(BiquadCoefficients.IDENTITY, aboveNyquist)

        val zeroShelf = BiquadMath.designLowShelf(cutoffHz = 85.0, sampleRateHz = 48_000, gainDb = 0.0)
        assertEquals(BiquadCoefficients.IDENTITY, zeroShelf)
    }

    @Test
    fun equalizerProcessor_isolatesStereoChannelsBoostsBandAndFlushesCleanly() {
        var currentConfig = EqualizerSettings(enabled = false)
        val processor = MoodEqualizerAudioProcessor { currentConfig }

        // Reject unsupported 8-bit PCM
        assertEquals(
            AudioProcessor.AudioFormat.NOT_SET,
            processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_8BIT)),
        )
        assertFalse(processor.isActive)

        // Configure stereo 48 kHz PCM_16BIT
        val format = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertEquals(48_000, format.sampleRate)
        assertTrue(processor.isActive)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val numFrames = 2048
        fun makeStereoTestBuffer(): ByteBuffer {
            val buf = ByteBuffer.allocateDirect(numFrames * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until numFrames) {
                val sample = (sin(2.0 * PI * 910.0 * i / 48_000.0) * 6000.0).toInt().toShort()
                buf.putShort(sample)
                buf.putShort(0.toShort())
            }
            buf.flip()
            return buf
        }

        // 1. Bypassed: bit-exact passthrough
        val inputBypass = makeStereoTestBuffer()
        processor.queueInput(inputBypass)
        assertEquals(0, inputBypass.remaining())
        val outBypass = processor.output.order(ByteOrder.nativeOrder())
        val bypassLeftRms = channelRms(outBypass, numFrames, channel = 0, totalChannels = 2)
        val bypassRightRms = channelRms(outBypass, numFrames, channel = 1, totalChannels = 2)
        assertTrue(bypassLeftRms > 4000.0)
        assertEquals(0.0, bypassRightRms, 0.01)

        // 2. Flip EQ mid-stream: +10 dB on band index 2 (910 Hz), 0 dB bass boost
        currentConfig = EqualizerSettings(
            enabled = true,
            preset = EqualizerPreset.CUSTOM,
            bandGainsDb = listOf(0f, 0f, 10f, 0f, 0f),
            bassBoostDb = 0f,
        )
        val inputBoost = makeStereoTestBuffer()
        processor.queueInput(inputBoost)
        assertEquals(0, inputBoost.remaining())
        val outBoost = processor.output.order(ByteOrder.nativeOrder())
        val boostLeftRms = channelRms(outBoost, numFrames, channel = 0, totalChannels = 2)
        val boostRightRms = channelRms(outBoost, numFrames, channel = 1, totalChannels = 2)

        assertTrue(
            "Expected boosted 910 Hz RMS > bypassed RMS ($boostLeftRms vs $bypassLeftRms)",
            boostLeftRms > bypassLeftRms * 1.45,
        )
        assertEquals("Right silent channel must stay isolated at zero", 0.0, boostRightRms, 0.01)

        // 3. Flush clears delay state while preserving configured format and EQ readiness
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertTrue(processor.isActive)
        val silence = ByteBuffer.allocateDirect(512 * 4).order(ByteOrder.nativeOrder())
        processor.queueInput(silence)
        val silentOut = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(0.0, channelRms(silentOut, 512, channel = 0, totalChannels = 2), 0.01)
    }

    private fun channelRms(
        buffer: ByteBuffer,
        numFrames: Int,
        channel: Int,
        totalChannels: Int,
    ): Double {
        var sumSq = 0.0
        for (frame in 0 until numFrames) {
            val byteIdx = (frame * totalChannels + channel) * 2
            val s = buffer.getShort(byteIdx).toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / numFrames)
    }
}
