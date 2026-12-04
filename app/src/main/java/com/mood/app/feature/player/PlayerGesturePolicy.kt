package com.mood.app.feature.player

import kotlin.math.abs

enum class SwipeTrackAction {
    PREVIOUS,
    NEXT,
    NONE,
}

enum class SeekDirection {
    BACKWARD,
    FORWARD,
}

data class DoubleTapSeekDecision(
    val direction: SeekDirection,
    val deltaMs: Long,
    val targetPositionMs: Long,
)

/**
 * Pure gesture decision math for Now Playing artwork swipes, double-tap seek zones,
 * and MiniPlayer swipe-to-dismiss thresholds.
 */
object PlayerGesturePolicy {

    const val DEFAULT_SEEK_STEP_MS = 10_000L
    const val MINI_PLAYER_DISMISS_FRACTION = 0.35f
    const val MINI_PLAYER_REVEAL_FRACTION = 0.16f

    fun evaluateArtworkSwipe(
        totalDragPx: Float,
        thresholdPx: Float,
    ): SwipeTrackAction {
        if (thresholdPx <= 0f) return SwipeTrackAction.NONE
        return when {
            totalDragPx <= -thresholdPx -> SwipeTrackAction.NEXT
            totalDragPx >= thresholdPx -> SwipeTrackAction.PREVIOUS
            else -> SwipeTrackAction.NONE
        }
    }

    /**
     * Left 44% of artwork seeks backward by [stepMs], right 44% seeks forward by [stepMs],
     * leaving a 12% center deadzone to prevent accidental seeks.
     */
    fun evaluateDoubleTapSeek(
        tapX: Float,
        containerWidthPx: Float,
        currentPositionMs: Long,
        durationMs: Long,
        stepMs: Long = DEFAULT_SEEK_STEP_MS,
    ): DoubleTapSeekDecision? {
        if (containerWidthPx <= 0f || durationMs <= 0L || stepMs <= 0L) return null
        val fraction = (tapX / containerWidthPx).coerceIn(0f, 1f)
        val (direction, deltaMs) = when {
            fraction < 0.44f -> SeekDirection.BACKWARD to -stepMs
            fraction > 0.56f -> SeekDirection.FORWARD to stepMs
            else -> return null
        }
        val clampedTarget = (currentPositionMs + deltaMs).coerceIn(0L, durationMs)
        return DoubleTapSeekDecision(
            direction = direction,
            deltaMs = deltaMs,
            targetPositionMs = clampedTarget,
        )
    }

    fun evaluateMiniPlayerDismiss(
        offsetX: Float,
        containerWidthPx: Float,
    ): Boolean {
        if (containerWidthPx <= 0f) return false
        return abs(offsetX) >= containerWidthPx * MINI_PLAYER_DISMISS_FRACTION
    }
}
