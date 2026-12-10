package com.mood.app.media.audio

import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.UserSettings
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Pure policy and equal-power math helpers for dual-player crossfading.
 */
object CrossfadePolicy {
    const val MIN_CROSSFADE_TRACK_MS: Long = 20_000L

    private val GENERIC_ALBUM_TITLES = setOf(
        "single",
        "youtube music",
        "unknown album",
        "unknown",
        "playlist",
    )

    fun computeFadeWindowMs(crossfadeDurationSec: Int): Long =
        crossfadeDurationSec.coerceAtLeast(0) * 1_000L

    /**
     * Computes remaining wall-clock milliseconds adjusted for active playback speed.
     */
    fun computeWallClockRemainingMs(
        durationMs: Long,
        positionMs: Long,
        playbackSpeed: Float,
    ): Long {
        if (durationMs <= 0L) return Long.MAX_VALUE
        val mediaRemaining = (durationMs - positionMs.coerceAtLeast(0L)).coerceAtLeast(0L)
        val safeSpeed = playbackSpeed.coerceAtLeast(0.1f)
        return (mediaRemaining / safeSpeed).roundToLong()
    }

    /**
     * Returns `true` when two consecutive tracks share the same non-blank, non-generic album title
     * (excluding placeholders like `"Single"` or `"YouTube Music"`) and the same non-blank artist,
     * so gapless album transitions are not interrupted by crossfade.
     */
    fun isSameAlbumTransition(
        currentAlbumTitle: String?,
        currentArtist: String?,
        nextAlbumTitle: String?,
        nextArtist: String?,
    ): Boolean {
        val currentAlbum = currentAlbumTitle?.trim().orEmpty()
        val nextAlbum = nextAlbumTitle?.trim().orEmpty()
        if (currentAlbum.isEmpty() || nextAlbum.isEmpty()) return false
        if (currentAlbum.lowercase() in GENERIC_ALBUM_TITLES) return false
        if (!currentAlbum.equals(nextAlbum, ignoreCase = true)) return false

        val currentArtistNorm = currentArtist?.trim().orEmpty()
        val nextArtistNorm = nextArtist?.trim().orEmpty()
        if (currentArtistNorm.isEmpty() || nextArtistNorm.isEmpty()) return false
        return currentArtistNorm.equals(nextArtistNorm, ignoreCase = true)
    }

    /**
     * Evaluates whether crossfade is permitted under exclusion rules: disabled setting,
     * [RepeatMode.ONE], non-linearized shuffle mode, same-album gapless transition,
     * missing next track, unknown duration, or track shorter than `max(20s, 3 * fade)`.
     */
    fun shouldCrossfade(
        crossfadeDurationSec: Int,
        repeatMode: RepeatMode,
        hasNextMediaItem: Boolean,
        trackDurationMs: Long,
        suppressCrossfade: Boolean = false,
        shuffleEnabled: Boolean = false,
        allowLinearizedShuffle: Boolean = false,
        isSameAlbumTransition: Boolean = false,
    ): Boolean {
        if (suppressCrossfade) return false
        if (shuffleEnabled && !allowLinearizedShuffle) return false
        if (isSameAlbumTransition) return false
        val fadeMs = computeFadeWindowMs(crossfadeDurationSec)
        if (fadeMs <= 0L) return false
        if (repeatMode == RepeatMode.ONE) return false
        if (!hasNextMediaItem) return false
        if (trackDurationMs <= 0L) return false
        return trackDurationMs >= maxOf(MIN_CROSSFADE_TRACK_MS, fadeMs * 3L)
    }

    /**
     * Returns `(outgoingGain, incomingGain)` along a constant-power cosine/sine curve (`out^2 + in^2 = 1`).
     */
    fun computeEqualPowerGains(progress: Float): Pair<Float, Float> {
        val clamped = progress.coerceIn(0f, 1f)
        val angle = clamped * (PI / 2.0)
        return cos(angle).toFloat() to sin(angle).toFloat()
    }
}

/**
 * Single-process audio coordination bridge connecting [UserSettingsDataSource], sleep-timer fade gain,
 * and [MoodPlaybackService] audio effects (`LoudnessEnhancer`, `MoodFadeAudioProcessor`, crossfade).
 */
@Singleton
class PlaybackAudioCoordinator internal constructor(
    val loudnessNormalizationEnabled: StateFlow<Boolean>,
    val crossfadeDurationSec: StateFlow<Int>,
    val equalizer: StateFlow<EqualizerSettings> = MutableStateFlow(EqualizerSettings()),
    val playbackSpeed: StateFlow<Float> = MutableStateFlow(1.0f),
    val playbackPitch: StateFlow<Float> = MutableStateFlow(1.0f),
) {
    @Inject
    constructor(
        userSettingsDataSource: UserSettingsDataSource,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        loudnessNormalizationEnabled = userSettingsDataSource.settings
            .map { it.loudnessNormalizationEnabled }
            .stateIn(scope, SharingStarted.Eagerly, true),
        crossfadeDurationSec = userSettingsDataSource.settings
            .map { it.crossfadeDurationSec }
            .stateIn(scope, SharingStarted.Eagerly, 0),
        equalizer = userSettingsDataSource.settings
            .map { it.equalizer }
            .stateIn(scope, SharingStarted.Eagerly, EqualizerSettings()),
        playbackSpeed = userSettingsDataSource.settings
            .map { UserSettings.sanitizeSpeed(it.playbackSpeed) }
            .stateIn(scope, SharingStarted.Eagerly, 1.0f),
        playbackPitch = userSettingsDataSource.settings
            .map { UserSettings.sanitizePitch(it.playbackPitch) }
            .stateIn(scope, SharingStarted.Eagerly, 1.0f),
    )

    @Volatile
    var sleepFadeGain: Float = 1f
        private set

    @Volatile
    var duckGain: Float = 1f
        private set

    @Volatile
    private var pendingCrossfadeMediaId: String? = null

    val effectiveFadeGain: Float
        get() = (sleepFadeGain * duckGain).coerceIn(0f, 1f)

    private val _sleepTimerState = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    val suppressCrossfadeForSleepTimer: Boolean
        get() = _sleepTimerState.value is SleepTimerState.EndOfTrack

    fun createFadeAudioProcessor(): MoodFadeAudioProcessor =
        MoodFadeAudioProcessor(
            gainSupplier = { effectiveFadeGain },
            enableHighResPcm = true,
        )

    fun createEqualizerAudioProcessor(): MoodEqualizerAudioProcessor =
        MoodEqualizerAudioProcessor(configSupplier = { equalizer.value })

    fun updateSleepTimerState(state: SleepTimerState) {
        _sleepTimerState.value = state
    }

    fun setSleepFadeGain(gain: Float) {
        sleepFadeGain = gain.coerceIn(0f, 1f)
    }

    fun resetSleepFadeGain() {
        sleepFadeGain = 1f
    }

    fun setDuckGain(gain: Float) {
        duckGain = gain.coerceIn(0f, 1f)
    }

    fun resetDuckGain() {
        duckGain = 1f
    }

    fun markCrossfadeTransition(targetMediaId: String) {
        pendingCrossfadeMediaId = targetMediaId
    }

    fun consumeCrossfadeTransition(mediaId: String?): Boolean {
        if (mediaId == null) return false
        val pending = pendingCrossfadeMediaId ?: return false
        if (pending == mediaId) {
            pendingCrossfadeMediaId = null
            return true
        }
        return false
    }

    /**
     * Smoothly ramps [sleepFadeGain] down to `0f` using a cosine curve and holds a short silence tail
     * so downstream audio buffers drain without clicking before `player.pause()` is called.
     * Both fade and tail durations are clamped inside [totalWindowMs].
     */
    suspend fun fadeOutAndHoldTail(
        totalWindowMs: Long,
        nominalFadeMs: Long = SLEEP_FADE_DURATION_MS,
        tailSilenceMs: Long = SLEEP_TAIL_SILENCE_MS,
    ) {
        val safeWindow = totalWindowMs.coerceAtLeast(0L)
        val fadeMs = nominalFadeMs.coerceAtMost(safeWindow)
        val tailMs = tailSilenceMs.coerceAtMost((safeWindow - fadeMs).coerceAtLeast(0L))
        val steps = SLEEP_FADE_STEPS.toLong().coerceAtMost(fadeMs).toInt()
        if (steps > 0) {
            val stepDelayMs = (fadeMs / steps).coerceAtLeast(1L)
            for (step in 1..steps) {
                val progress = step.toFloat() / steps.toFloat()
                sleepFadeGain = cos(progress * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
                delay(stepDelayMs)
            }
        }
        sleepFadeGain = 0f
        if (tailMs > 0L) {
            delay(tailMs)
        }
    }

    companion object {
        const val SLEEP_FADE_DURATION_MS: Long = 3_500L
        const val SLEEP_TAIL_SILENCE_MS: Long = 220L
        const val SLEEP_FADE_WINDOW_MS: Long = SLEEP_FADE_DURATION_MS + SLEEP_TAIL_SILENCE_MS
        private const val SLEEP_FADE_STEPS: Int = 35
    }
}
