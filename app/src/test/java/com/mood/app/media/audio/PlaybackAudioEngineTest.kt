package com.mood.app.media.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.mood.app.domain.model.RepeatMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAudioEngineTest {

    private class FakeLoudnessEffect(val throwOnRelease: Boolean = false) : LoudnessEffectHandle {
        var enabledCalls = mutableListOf<Boolean>()
        var targetGainsMb = mutableListOf<Int>()
        var released = false

        override fun setEnabled(enabled: Boolean) {
            enabledCalls += enabled
            if (throwOnRelease && !enabled) throw IllegalStateException("dead session")
        }

        override fun setTargetGain(gainMb: Int) {
            targetGainsMb += gainMb
        }

        override fun release() {
            released = true
            if (throwOnRelease) throw IllegalStateException("dead session on release")
        }
    }

    @Test
    fun loudnessNormalizer_recreatesPerAudioSessionGuardsUnsetAndReleasesSafely() {
        val createdSessions = mutableListOf<Int>()
        val createdHandles = mutableListOf<FakeLoudnessEffect>()
        val normalizer = MoodLoudnessNormalizer { sessionId ->
            createdSessions += sessionId
            FakeLoudnessEffect(throwOnRelease = sessionId == 10).also { createdHandles += it }
        }

        // Guard unset session id (0 / C.AUDIO_SESSION_ID_UNSET)
        normalizer.apply(enabled = true, audioSessionId = MoodLoudnessNormalizer.AUDIO_SESSION_ID_UNSET)
        assertTrue(createdSessions.isEmpty())

        // First track / audio session 10
        normalizer.apply(enabled = true, audioSessionId = 10)
        assertEquals(listOf(10), createdSessions)
        assertEquals(listOf(MoodLoudnessNormalizer.DEFAULT_COMPRESSOR_TARGET_MB), createdHandles[0].targetGainsMb)
        assertEquals(listOf(true), createdHandles[0].enabledCalls)

        // New track / audio session 22 -> releases old session (swallowing throw) and creates new
        normalizer.apply(enabled = true, audioSessionId = 22, loudnessDb = -5.5f)
        assertTrue(createdHandles[0].released)
        assertEquals(listOf(10, 22), createdSessions)
        assertEquals(listOf(550), createdHandles[1].targetGainsMb)

        // Disabling releases and disables handle
        normalizer.apply(enabled = false, audioSessionId = 22)
        assertTrue(createdHandles[1].released)
        assertEquals(listOf(true, false), createdHandles[1].enabledCalls)
    }

    @Test
    fun loudnessNormalizer_rejectsOutOfWindowMetadataInsteadOfClamping() {
        assertEquals(250, MoodLoudnessNormalizer.computeTargetGainMb(null))
        assertEquals(650, MoodLoudnessNormalizer.computeTargetGainMb(-6.5f))
        assertEquals(-400, MoodLoudnessNormalizer.computeTargetGainMb(4.0f))
        assertEquals(0, MoodLoudnessNormalizer.computeTargetGainMb(-25.0f))
        assertEquals(0, MoodLoudnessNormalizer.computeTargetGainMb(25.0f))
        assertEquals(250, MoodLoudnessNormalizer.computeTargetGainMb(Float.NaN))
    }

    @Test
    fun crossfadePolicy_enforcesExclusionsSpeedWallClockAndEqualPowerCurve() {
        assertFalse(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 0,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 180_000L,
            ),
        )
        assertFalse(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 5,
                repeatMode = RepeatMode.ONE,
                hasNextMediaItem = true,
                trackDurationMs = 180_000L,
            ),
        )
        assertFalse(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 5,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = false,
                trackDurationMs = 180_000L,
            ),
        )
        assertFalse(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 5,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 180_000L,
                suppressCrossfade = true,
            ),
        )
        // Minimum track bar: max(20s, 3 * fade)
        assertFalse(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 8,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 23_999L,
            ),
        )
        assertTrue(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 8,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 24_000L,
            ),
        )
        assertEquals(
            4_000L,
            CrossfadePolicy.computeWallClockRemainingMs(
                durationMs = 10_000L,
                positionMs = 4_000L,
                playbackSpeed = 1.5f,
            ),
        )

        listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { progress ->
            val (outGain, inGain) = CrossfadePolicy.computeEqualPowerGains(progress)
            val powerSum = outGain * outGain + inGain * inGain
            assertEquals(1f, powerSum, 1e-4f)
        }
    }

    @Test
    fun moodFadeAudioProcessor_remainsAlwaysActiveAndScalesPcm16Samples() {
        var currentGain = 1f
        val processor = MoodFadeAudioProcessor { currentGain }
        assertTrue(processor.isActive())

        val format = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).apply {
            putShort(1000)
            putShort(-2000)
            flip()
        }
        currentGain = 0.5f
        processor.queueInput(input)
        val out = processor.getOutput().order(ByteOrder.nativeOrder())

        assertFalse(input.hasRemaining())
        assertEquals(4, out.remaining())
        assertEquals(500.toShort(), out.short)
        assertEquals((-1000).toShort(), out.short)
    }

    @Test
    fun playbackAudioCoordinator_fadeOutAndHoldTailReachesZeroWithinTightWindow() = runTest {
        val coordinator = PlaybackAudioCoordinator(
            loudnessNormalizationEnabled = MutableStateFlow(true),
            crossfadeDurationSec = MutableStateFlow(0),
        )

        coordinator.fadeOutAndHoldTail(
            totalWindowMs = 400L,
            nominalFadeMs = 3_500L,
            tailSilenceMs = 220L,
        )

        assertEquals(0f, coordinator.sleepFadeGain, 1e-5f)
        coordinator.resetSleepFadeGain()
        assertEquals(1f, coordinator.sleepFadeGain, 1e-5f)
    }
}
