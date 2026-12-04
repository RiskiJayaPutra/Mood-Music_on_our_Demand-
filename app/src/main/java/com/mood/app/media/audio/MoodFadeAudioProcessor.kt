package com.mood.app.media.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Separate gain line for programmatic sleep-timer fade-outs and audio-focus ducking,
 * isolated from hardware/user volume and dual-player crossfade ramps.
 *
 * Keeps [BaseAudioProcessor.isActive] = true for PCM 16-bit and float streams (even at full gain
 * so Media3 never drops the processor mid-track), while safely returning [AudioProcessor.AudioFormat.NOT_SET]
 * for 24-bit/32-bit/other PCM encodings so hi-res local FLAC/WAV tracks bypass cleanly without crashing.
 */
@OptIn(UnstableApi::class)
class MoodFadeAudioProcessor(
    private val gainSupplier: () -> Float,
) : BaseAudioProcessor() {

    private var lastAppliedGain: Float = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_FLOAT,
            -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        lastAppliedGain = gainSupplier().coerceIn(0f, 1f)
    }

    override fun onReset() {
        lastAppliedGain = 1f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outputBuffer = replaceOutputBuffer(remaining)
        val targetGain = gainSupplier().coerceIn(0f, 1f)
        val startGain = lastAppliedGain

        if (startGain >= 1f && targetGain >= 1f) {
            lastAppliedGain = 1f
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val isSmoothRamp = abs(targetGain - startGain) > 1e-4f

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                val bytesPerFrame = channels * 2
                val totalFrames = remaining / bytesPerFrame
                if (totalFrames > 0) {
                    val step = if (isSmoothRamp) (targetGain - startGain) / totalFrames else 0f
                    var frameGain = startGain
                    for (frame in 0 until totalFrames) {
                        if (isSmoothRamp) {
                            frameGain = (startGain + step * (frame + 1)).coerceIn(0f, 1f)
                        }
                        for (ch in 0 until channels) {
                            val scaled = (inputBuffer.short * frameGain).roundToInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            outputBuffer.putShort(scaled.toShort())
                        }
                    }
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                val bytesPerFrame = channels * 4
                val totalFrames = remaining / bytesPerFrame
                if (totalFrames > 0) {
                    val step = if (isSmoothRamp) (targetGain - startGain) / totalFrames else 0f
                    var frameGain = startGain
                    for (frame in 0 until totalFrames) {
                        if (isSmoothRamp) {
                            frameGain = (startGain + step * (frame + 1)).coerceIn(0f, 1f)
                        }
                        for (ch in 0 until channels) {
                            val scaled = (inputBuffer.float * frameGain).coerceIn(-1f, 1f)
                            outputBuffer.putFloat(scaled)
                        }
                    }
                }
            }
        }
        while (inputBuffer.hasRemaining()) {
            outputBuffer.put(inputBuffer.get())
        }
        lastAppliedGain = targetGain
        outputBuffer.flip()
    }
}
