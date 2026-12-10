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
import kotlin.math.roundToLong

/**
 * Separate gain line for programmatic sleep-timer fade-outs and audio-focus ducking,
 * isolated from hardware/user volume and dual-player crossfade ramps.
 *
 * Keeps [BaseAudioProcessor.isActive] = true for supported PCM formats (even at full gain
 * so Media3 never drops the processor mid-track). When [enableHighResPcm] is enabled,
 * 24-bit and 32-bit hi-res PCM streams (local FLAC/WAV) are smoothly ramped without dropping
 * samples or throwing.
 */
@OptIn(UnstableApi::class)
class MoodFadeAudioProcessor(
    private val gainSupplier: () -> Float,
    private val enableHighResPcm: Boolean = false,
) : BaseAudioProcessor() {

    constructor(gainSupplier: () -> Float) : this(
        gainSupplier = gainSupplier,
        enableHighResPcm = false,
    )

    private var lastAppliedGain: Float = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_FLOAT,
            -> inputAudioFormat
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            -> if (enableHighResPcm) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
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
            copyPassThrough(inputBuffer, outputBuffer, remaining)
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
            C.ENCODING_PCM_24BIT -> {
                val bytesPerFrame = channels * 3
                val totalFrames = remaining / bytesPerFrame
                val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
                if (totalFrames > 0) {
                    val step = if (isSmoothRamp) (targetGain - startGain) / totalFrames else 0f
                    var frameGain = startGain
                    for (frame in 0 until totalFrames) {
                        if (isSmoothRamp) {
                            frameGain = (startGain + step * (frame + 1)).coerceIn(0f, 1f)
                        }
                        for (ch in 0 until channels) {
                            val sample24 = readPcm24Sample(inputBuffer, isLittleEndian)
                            val scaled = (sample24.toDouble() * frameGain.toDouble())
                                .roundToInt()
                                .coerceIn(PCM_24_MIN, PCM_24_MAX)
                            writePcm24Sample(outputBuffer, scaled, isLittleEndian)
                        }
                    }
                }
            }
            C.ENCODING_PCM_32BIT -> {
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
                            val scaled = (inputBuffer.int.toDouble() * frameGain.toDouble())
                                .roundToLong()
                                .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                                .toInt()
                            outputBuffer.putInt(scaled)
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

    private fun copyPassThrough(src: ByteBuffer, dst: ByteBuffer, size: Int) {
        if (src === dst) {
            dst.position(0)
            dst.limit(size)
            return
        }
        dst.put(src)
    }

    private companion object {
        const val PCM_24_MIN = -8_388_608
        const val PCM_24_MAX = 8_388_607
    }
}
