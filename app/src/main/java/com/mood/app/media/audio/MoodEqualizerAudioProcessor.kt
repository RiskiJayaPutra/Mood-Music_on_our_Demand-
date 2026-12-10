package com.mood.app.media.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.mood.app.domain.model.EqualizerSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

internal data class BiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    companion object {
        val IDENTITY = BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * Standard Robert Bristow-Johnson audio-EQ-cookbook biquad filter design helpers.
 */
internal object BiquadMath {
    private const val MIN_CUTOFF_HZ = 20.0

    fun designPeaking(
        centerHz: Double,
        sampleRateHz: Int,
        q: Double,
        gainDb: Double,
    ): BiquadCoefficients {
        if (sampleRateHz <= 0 || q <= 0.0 || abs(gainDb) < 1e-4) {
            return BiquadCoefficients.IDENTITY
        }
        val maxCutoff = sampleRateHz / 2.0 - 1.0
        if (centerHz >= maxCutoff) {
            // Preserve fixed stage count cleanly above Nyquist without instability.
            return BiquadCoefficients.IDENTITY
        }
        val clampedFreq = centerHz.coerceIn(MIN_CUTOFF_HZ, maxCutoff)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * clampedFreq / sampleRateHz
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        return BiquadCoefficients(
            b0 = (1.0 + alpha * a) / a0,
            b1 = (-2.0 * cosW0) / a0,
            b2 = (1.0 - alpha * a) / a0,
            a1 = (-2.0 * cosW0) / a0,
            a2 = (1.0 - alpha / a) / a0,
        )
    }

    fun designLowShelf(
        cutoffHz: Double,
        sampleRateHz: Int,
        gainDb: Double,
        slope: Double = 1.0,
    ): BiquadCoefficients {
        if (sampleRateHz <= 0 || slope <= 0.0 || abs(gainDb) < 1e-4) {
            return BiquadCoefficients.IDENTITY
        }
        val maxCutoff = sampleRateHz / 2.0 - 1.0
        if (cutoffHz >= maxCutoff) {
            return BiquadCoefficients.IDENTITY
        }
        val clampedFreq = cutoffHz.coerceIn(MIN_CUTOFF_HZ, maxCutoff)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * clampedFreq / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val shelfTerm = ((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0).coerceAtLeast(0.0)
        val alpha = (sinW0 / 2.0) * sqrt(shelfTerm)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val aPlus1 = a + 1.0
        val aMinus1 = a - 1.0
        val a0 = aPlus1 + aMinus1 * cosW0 + twoSqrtAAlpha
        return BiquadCoefficients(
            b0 = (a * (aPlus1 - aMinus1 * cosW0 + twoSqrtAAlpha)) / a0,
            b1 = (2.0 * a * (aMinus1 - aPlus1 * cosW0)) / a0,
            b2 = (a * (aPlus1 - aMinus1 * cosW0 - twoSqrtAAlpha)) / a0,
            a1 = (-2.0 * (aMinus1 + aPlus1 * cosW0)) / a0,
            a2 = (aPlus1 + aMinus1 * cosW0 - twoSqrtAAlpha) / a0,
        )
    }
}

/**
 * Pure-Kotlin per-player 6-stage real-time IIR Equalizer + Bass Boost [BaseAudioProcessor].
 *
 * Keeps a fixed stage bank regardless of per-band 0 dB gains to prevent mid-stream clicks, resets
 * delay lines cleanly on bypass transitions and flushes, and works identically across crossfade slots.
 */
@OptIn(UnstableApi::class)
class MoodEqualizerAudioProcessor(
    private val configSupplier: () -> EqualizerSettings,
) : BaseAudioProcessor() {

    private var sampleRateHz: Int = 0
    private var channelCount: Int = 0
    private var encoding: Int = C.ENCODING_INVALID

    private val stageCoeffs = Array(STAGE_COUNT) { BiquadCoefficients.IDENTITY }
    private var delayState: DoubleArray = DoubleArray(0)
    private var preampLinear: Double = 1.0
    private var lastRawConfig: EqualizerSettings? = null
    private var lastAppliedConfig: EqualizerSettings? = null
    private var cachedEffectivelyActive: Boolean = false
    private var wasBypassed: Boolean = true

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_24BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_32BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supported || inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        val formatChanged = sampleRateHz != inputAudioFormat.sampleRate ||
            channelCount != inputAudioFormat.channelCount ||
            encoding != inputAudioFormat.encoding
        sampleRateHz = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        if (formatChanged || delayState.size != STAGE_COUNT * channelCount * STATE_PER_CHANNEL) {
            delayState = DoubleArray(STAGE_COUNT * channelCount * STATE_PER_CHANNEL)
            lastRawConfig = null
            lastAppliedConfig = null
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outputBuffer = replaceOutputBuffer(remaining)
        // Zero-allocation fast path when config reference has not changed since the last buffer.
        val rawConfig = configSupplier()
        if (rawConfig !== lastRawConfig) {
            val sanitized = rawConfig.sanitized()
            lastRawConfig = rawConfig
            cachedEffectivelyActive = sanitized.isEffectivelyActive
            if (cachedEffectivelyActive && sanitized != lastAppliedConfig && sampleRateHz > 0) {
                recomputeCoefficients(sanitized)
                lastAppliedConfig = sanitized
            }
        }

        if (!cachedEffectivelyActive || channelCount <= 0 || sampleRateHz <= 0) {
            if (!wasBypassed) {
                resetDelayLines()
                wasBypassed = true
            }
            copyPassThrough(inputBuffer, outputBuffer, remaining)
            outputBuffer.flip()
            return
        }

        if (wasBypassed) {
            resetDelayLines()
            wasBypassed = false
            if (lastAppliedConfig == null) {
                val sanitized = rawConfig.sanitized()
                recomputeCoefficients(sanitized)
                lastAppliedConfig = sanitized
            }
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        when (encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, outputBuffer)
            C.ENCODING_PCM_24BIT -> processPcm24(inputBuffer, outputBuffer)
            C.ENCODING_PCM_32BIT -> processPcm32(inputBuffer, outputBuffer)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, outputBuffer)
            else -> copyPassThrough(inputBuffer, outputBuffer, remaining)
        }
        while (inputBuffer.hasRemaining()) {
            outputBuffer.put(inputBuffer.get())
        }
        outputBuffer.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        resetDelayLines()
    }

    override fun onReset() {
        resetDelayLines()
        delayState = DoubleArray(0)
        sampleRateHz = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        lastRawConfig = null
        lastAppliedConfig = null
        cachedEffectivelyActive = false
        wasBypassed = true
    }

    private fun processPcm16(inputBuffer: ByteBuffer, outputBuffer: ByteBuffer) {
        val frameBytes = channelCount * 2
        while (inputBuffer.remaining() >= frameBytes) {
            for (ch in 0 until channelCount) {
                val sampleNorm = (inputBuffer.short.toDouble() / 32768.0) * preampLinear
                val filtered = softLimit(runStagesForChannel(ch, sampleNorm))
                val outShort = (filtered * 32767.0)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                outputBuffer.putShort(outShort)
            }
        }
    }

    private fun processPcm24(inputBuffer: ByteBuffer, outputBuffer: ByteBuffer) {
        val frameBytes = channelCount * 3
        val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        while (inputBuffer.remaining() >= frameBytes) {
            for (ch in 0 until channelCount) {
                val sample24 = readPcm24Sample(inputBuffer, isLittleEndian)
                val sampleNorm = (sample24.toDouble() / PCM_24_SCALE_IN) * preampLinear
                val filtered = softLimit(runStagesForChannel(ch, sampleNorm))
                val out24 = (filtered * PCM_24_SCALE_OUT)
                    .roundToInt()
                    .coerceIn(PCM_24_MIN, PCM_24_MAX)
                writePcm24Sample(outputBuffer, out24, isLittleEndian)
            }
        }
    }

    private fun processPcm32(inputBuffer: ByteBuffer, outputBuffer: ByteBuffer) {
        val frameBytes = channelCount * 4
        while (inputBuffer.remaining() >= frameBytes) {
            for (ch in 0 until channelCount) {
                val sampleNorm = (inputBuffer.int.toDouble() / PCM_32_SCALE_IN) * preampLinear
                val filtered = softLimit(runStagesForChannel(ch, sampleNorm))
                val out32 = (filtered * PCM_32_SCALE_OUT)
                    .roundToLong()
                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                    .toInt()
                outputBuffer.putInt(out32)
            }
        }
    }

    private fun readPcm24Sample(buffer: ByteBuffer, isLittleEndian: Boolean): Int =
        if (isLittleEndian) {
            val b0 = buffer.get().toInt() and 0xFF
            val b1 = buffer.get().toInt() and 0xFF
            val b2 = buffer.get().toInt()
            (b2 shl 16) or (b1 shl 8) or b0
        } else {
            val b2 = buffer.get().toInt()
            val b1 = buffer.get().toInt() and 0xFF
            val b0 = buffer.get().toInt() and 0xFF
            (b2 shl 16) or (b1 shl 8) or b0
        }

    private fun writePcm24Sample(buffer: ByteBuffer, sample: Int, isLittleEndian: Boolean) {
        if (isLittleEndian) {
            buffer.put((sample and 0xFF).toByte())
            buffer.put(((sample ushr 8) and 0xFF).toByte())
            buffer.put(((sample ushr 16) and 0xFF).toByte())
        } else {
            buffer.put(((sample ushr 16) and 0xFF).toByte())
            buffer.put(((sample ushr 8) and 0xFF).toByte())
            buffer.put((sample and 0xFF).toByte())
        }
    }

    private fun processPcmFloat(inputBuffer: ByteBuffer, outputBuffer: ByteBuffer) {
        val frameBytes = channelCount * 4
        while (inputBuffer.remaining() >= frameBytes) {
            for (ch in 0 until channelCount) {
                val sampleNorm = inputBuffer.float.toDouble() * preampLinear
                val filtered = softLimit(runStagesForChannel(ch, sampleNorm))
                outputBuffer.putFloat(filtered.coerceIn(-1.0, 1.0).toFloat())
            }
        }
    }

    private fun runStagesForChannel(channel: Int, initialSample: Double): Double {
        var sample = initialSample
        val channels = channelCount
        val state = delayState
        for (stage in 0 until STAGE_COUNT) {
            val c = stageCoeffs[stage]
            val idx = ((stage * channels) + channel) * STATE_PER_CHANNEL
            val x1 = state[idx]
            val x2 = state[idx + 1]
            val y1 = state[idx + 2]
            val y2 = state[idx + 3]

            val y = c.b0 * sample + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
            val safeY = if (y.isFinite()) y else 0.0

            state[idx] = sample
            state[idx + 1] = x1
            state[idx + 2] = safeY
            state[idx + 3] = y1
            sample = safeY
        }
        return sample
    }

    private fun recomputeCoefficients(config: EqualizerSettings) {
        stageCoeffs[0] = BiquadMath.designLowShelf(
            cutoffHz = EqualizerSettings.BASS_SHELF_HZ.toDouble(),
            sampleRateHz = sampleRateHz,
            gainDb = config.bassBoostDb.toDouble(),
        )
        for (band in 0 until EqualizerSettings.BAND_COUNT) {
            val gainDb = config.bandGainsDb.getOrElse(band) { 0f }.toDouble()
            stageCoeffs[band + 1] = BiquadMath.designPeaking(
                centerHz = EqualizerSettings.BAND_FREQUENCIES_HZ[band].toDouble(),
                sampleRateHz = sampleRateHz,
                q = PEAKING_Q,
                gainDb = gainDb,
            )
        }
        val combinedLowEndDb = config.bassBoostDb.coerceAtLeast(0f) +
            (config.bandGainsDb.getOrElse(0) { 0f }).coerceAtLeast(0f)
        val maxPositiveDb = maxOf(
            combinedLowEndDb,
            config.bandGainsDb.maxOrNull() ?: 0f,
            0f,
        ).toDouble()
        // Reserve headroom accounting for overlapping BassBoost + Band0 shelf/peak boost.
        preampLinear = 10.0.pow(-(maxPositiveDb * 0.55) / 20.0)
    }

    private fun resetDelayLines() {
        delayState.fill(0.0)
    }

    private fun copyPassThrough(src: ByteBuffer, dst: ByteBuffer, size: Int) {
        if (src === dst) {
            dst.position(0)
            dst.limit(size)
            return
        }
        dst.put(src)
    }

    companion object {
        private const val STAGE_COUNT = 1 + EqualizerSettings.BAND_COUNT
        private const val STATE_PER_CHANNEL = 4 // x1, x2, y1, y2
        private const val PEAKING_Q = 1.41
        private const val SOFT_LIMIT_KNEE = 0.85
        private const val PCM_24_MIN = -8_388_608
        private const val PCM_24_MAX = 8_388_607
        private const val PCM_24_SCALE_IN = 8_388_608.0
        private const val PCM_24_SCALE_OUT = 8_388_607.0
        private const val PCM_32_SCALE_IN = 2_147_483_648.0
        private const val PCM_32_SCALE_OUT = 2_147_483_647.0

        /**
         * Transparent below [SOFT_LIMIT_KNEE], smoothly saturates peaks toward +/-1.0 via `tanh`
         * to prevent harsh digital clipping under extreme combined EQ + BassBoost settings.
         */
        internal fun softLimit(sample: Double): Double {
            if (!sample.isFinite()) return 0.0
            val mag = abs(sample)
            if (mag <= SOFT_LIMIT_KNEE) return sample
            val headroom = 1.0 - SOFT_LIMIT_KNEE
            val compressed = SOFT_LIMIT_KNEE + headroom * tanh((mag - SOFT_LIMIT_KNEE) / headroom)
            return sign(sample) * compressed.coerceAtMost(1.0)
        }
    }
}
