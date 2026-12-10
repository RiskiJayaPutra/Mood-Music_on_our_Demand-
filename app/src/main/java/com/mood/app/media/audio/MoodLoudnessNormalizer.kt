package com.mood.app.media.audio

import android.media.audiofx.LoudnessEnhancer
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import kotlin.math.roundToInt

/**
 * Abstraction over Android [LoudnessEnhancer] for clean unit testing without audio HAL access.
 */
interface LoudnessEffectHandle {
    fun setEnabled(enabled: Boolean)
    fun setTargetGain(gainMb: Int)
    fun release()
}

private class PlatformLoudnessEffectHandle(
    audioSessionId: Int,
) : LoudnessEffectHandle {
    private val enhancer = LoudnessEnhancer(audioSessionId)

    override fun setEnabled(enabled: Boolean) {
        enhancer.enabled = enabled
    }

    override fun setTargetGain(gainMb: Int) {
        enhancer.setTargetGain(gainMb)
    }

    override fun release() {
        enhancer.release()
    }
}

/**
 * Manages per-session [LoudnessEnhancer] attachment for an ExoPlayer instance so every track and
 * crossfade player gets balanced perceived loudness while honoring audio session boundaries.
 */
@OptIn(UnstableApi::class)
class MoodLoudnessNormalizer(
    private val effectFactory: (Int) -> LoudnessEffectHandle = { sessionId ->
        PlatformLoudnessEffectHandle(sessionId)
    },
) {
    private var attachedSessionId: Int = AUDIO_SESSION_ID_UNSET
    private var enhancer: LoudnessEffectHandle? = null

    var lastAppliedGainMb: Int = DEFAULT_COMPRESSOR_TARGET_MB
        private set

    /**
     * Re-evaluates normalization state against [enabled] and [audioSessionId].
     * Always tears down any prior effect in its own `try` before constructing against a new session.
     */
    fun apply(
        enabled: Boolean,
        audioSessionId: Int,
        loudnessDb: Float? = null,
    ) {
        if (!enabled) {
            release()
            return
        }
        if (audioSessionId == AUDIO_SESSION_ID_UNSET) {
            release()
            return
        }

        val targetGainMb = computeTargetGainMb(loudnessDb)
        if (enhancer != null && attachedSessionId == audioSessionId) {
            val updated = runCatching {
                enhancer?.setTargetGain(targetGainMb)
                enhancer?.setEnabled(true)
            }
            if (updated.isSuccess) {
                lastAppliedGainMb = targetGainMb
                return
            }
            // Existing effect handle died on this session: release and recreate below.
            releasePriorSafely()
            attachedSessionId = AUDIO_SESSION_ID_UNSET
        }

        releasePriorSafely()
        try {
            val created = effectFactory(audioSessionId)
            created.setTargetGain(targetGainMb)
            created.setEnabled(true)
            enhancer = created
            attachedSessionId = audioSessionId
            lastAppliedGainMb = targetGainMb
        } catch (_: Throwable) {
            enhancer = null
            attachedSessionId = AUDIO_SESSION_ID_UNSET
            lastAppliedGainMb = DEFAULT_COMPRESSOR_TARGET_MB
        }
    }

    fun release() {
        releasePriorSafely()
        attachedSessionId = AUDIO_SESSION_ID_UNSET
        lastAppliedGainMb = DEFAULT_COMPRESSOR_TARGET_MB
    }

    private fun releasePriorSafely() {
        val old = enhancer
        enhancer = null
        if (old == null) return
        // Releasing an effect on an already-closed audio session may throw; do not abort next setup.
        try {
            old.setEnabled(false)
        } catch (_: Throwable) {
        }
        try {
            old.release()
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val AUDIO_SESSION_ID_UNSET: Int = C.AUDIO_SESSION_ID_UNSET
        const val DEFAULT_COMPRESSOR_TARGET_MB: Int = 0
        private const val MIN_METADATA_MB = -2000
        private const val MAX_METADATA_MB = 2000

        fun dbToMillibels(db: Float): Int = (db * 100f).roundToInt()

        /**
         * Maps optional track [loudnessDb] metadata into millibels of makeup/attenuation.
         * Out-of-range metadata values are rejected to `0` rather than clamped to avoid distortion.
         */
        fun computeTargetGainMb(loudnessDb: Float?): Int {
            if (loudnessDb == null || loudnessDb.isNaN() || loudnessDb.isInfinite()) {
                return DEFAULT_COMPRESSOR_TARGET_MB
            }
            val mb = dbToMillibels(loudnessDb)
            val rejectedOrValid = if (mb !in MIN_METADATA_MB..MAX_METADATA_MB) 0 else mb
            return -rejectedOrValid
        }
    }
}
