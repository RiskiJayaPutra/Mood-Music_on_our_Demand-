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

enum class PagerSeekAction {
    NO_OP,
    NEXT,
    PREVIOUS,
    JUMP,
}

/**
 * Pure gesture decision math for Now Playing artwork pager/swipes, double-tap seek zones,
 * pull-down-to-collapse, and MiniPlayer swipe interactions.
 */
object PlayerGesturePolicy {

    const val DEFAULT_SEEK_STEP_MS = 10_000L
    const val MINI_PLAYER_DISMISS_FRACTION = 0.35f
    const val MINI_PLAYER_REVEAL_FRACTION = 0.16f
    const val MINI_PLAYER_SKIP_FRACTION = 0.22f
    const val MINI_PLAYER_SKIP_REVEAL_FRACTION = 0.10f
    const val PULL_DOWN_COLLAPSE_THRESHOLD_PX = 160f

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
     * Resolves a settled [HorizontalPager] page against the active player [currentIndex]
     * without triggering redundant seeks when the pager was synced programmatically.
     */
    fun computePagerSeekAction(
        settledPage: Int,
        currentIndex: Int,
    ): PagerSeekAction = when {
        settledPage < 0 || currentIndex < 0 -> PagerSeekAction.NO_OP
        settledPage == currentIndex -> PagerSeekAction.NO_OP
        settledPage == currentIndex + 1 -> PagerSeekAction.NEXT
        settledPage == currentIndex - 1 -> PagerSeekAction.PREVIOUS
        else -> PagerSeekAction.JUMP
    }

    /**
     * Horizontal swipe on MiniPlayer skips track: swipe left -> [SwipeTrackAction.NEXT],
     * swipe right -> [SwipeTrackAction.PREVIOUS].
     */
    fun evaluateMiniPlayerSwipe(
        offsetX: Float,
        containerWidthPx: Float,
    ): SwipeTrackAction {
        if (containerWidthPx <= 0f) return SwipeTrackAction.NONE
        val threshold = containerWidthPx * MINI_PLAYER_SKIP_FRACTION
        return when {
            offsetX <= -threshold -> SwipeTrackAction.NEXT
            offsetX >= threshold -> SwipeTrackAction.PREVIOUS
            else -> SwipeTrackAction.NONE
        }
    }

    /**
     * Pull-down gesture on Now Playing collapses the sheet when dragged past [thresholdPx].
     */
    fun evaluatePullDownCollapse(
        offsetY: Float,
        thresholdPx: Float = PULL_DOWN_COLLAPSE_THRESHOLD_PX,
    ): Boolean = thresholdPx > 0f && offsetY >= thresholdPx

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
