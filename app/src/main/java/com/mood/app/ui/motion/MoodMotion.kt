package com.mood.app.ui.motion

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import com.mood.app.feature.player.deterministicTitlePalette
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * True when the Android device has Animator Duration Scale disabled (accessibility reduced motion).
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

/**
 * Central motion choreography tokens for MOOD v4.0.0.
 * All transforms stay draw-phase (`graphicsLayer` / `drawBehind`) to preserve 60–120fps scrolling.
 */
object MoodMotion {

    val SpringPress = spring<Float>(
        dampingRatio = 0.65f,
        stiffness = Spring.StiffnessMedium,
    )

    @OptIn(ExperimentalSharedTransitionApi::class)
    val SpatialBoundsTransform = BoundsTransform { _, _ ->
        spring(
            dampingRatio = 0.85f,
            stiffness = Spring.StiffnessMediumLow,
        )
    }

    /** Asymmetric enter/exit for docked bars (MiniPlayer / NavigationBar / NowPlaying sheet). */
    val BarEnter: EnterTransition =
        slideInVertically(
            animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
            initialOffsetY = { it },
        ) + fadeIn(animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing))

    val BarExit: ExitTransition =
        slideOutVertically(
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
            targetOffsetY = { it },
        ) + fadeOut(animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing))

    fun sectionCrossfade(): ContentTransform =
        fadeIn(animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)) togetherWith
            fadeOut(animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing))
}

/**
 * Draw-phase tactile spring press scale bound to an [InteractionSource] (zero layout churn).
 */
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.965f,
): Modifier = composed {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) return@composed this
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = MoodMotion.SpringPress,
        label = "MoodPressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Subtle one-shot staggered shelf entrance rendered strictly in the draw phase (`graphicsLayer`).
 */
fun Modifier.entranceReveal(
    staggerIndex: Int,
    enabled: Boolean = true,
): Modifier = composed {
    val reducedMotion = LocalReducedMotion.current
    if (!enabled || reducedMotion) return@composed this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val delayMs = (staggerIndex.coerceIn(0, 5) * 35L)
        if (delayMs > 0L) delay(delayMs)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        )
    }
    graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * 14.dp.toPx()
    }
}

/**
 * 60fps draw-only 3-bar equalizer indicator for active playing tracks (zero child composables).
 */
@Composable
fun AnimatedEqualizerIndicator(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val phase = if (isPlaying && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "MoodEqBars")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 920, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "MoodEqPhase",
        ).value
    } else {
        0f
    }

    Box(
        modifier = modifier
            .size(16.dp)
            .drawBehind {
                val barCount = 3
                val gap = size.width * 0.14f
                val barWidth = (size.width - gap * (barCount - 1)) / barCount
                val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
                val staticHeights = floatArrayOf(0.42f, 0.78f, 0.56f)
                val phaseOffsets = floatArrayOf(0f, 1.9f, 3.6f)
                val speedMults = floatArrayOf(1f, 1.35f, 1.15f)

                for (i in 0 until barCount) {
                    val fraction = if (isPlaying && !reducedMotion) {
                        val wave = (sin((phase * speedMults[i]) + phaseOffsets[i]) + 1f) * 0.5f
                        0.26f + wave * 0.70f
                    } else {
                        staticHeights[i]
                    }
                    val barHeight = size.height * fraction
                    val left = i * (barWidth + gap)
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, size.height - barHeight),
                        size = Size(barWidth, barHeight),
                        cornerRadius = radius,
                    )
                }
            },
    )
}

/**
 * Zero-subcomposition deterministic gradient [Painter] for [coil3.compose.AsyncImage] placeholder,
 * error, and fallback slots (`deterministic-title-placeholder-painter`).
 */
@Composable
fun rememberDeterministicArtworkPainter(seedTitle: String): Painter {
    return remember(seedTitle) { DeterministicArtworkPainter(seedTitle) }
}

private class DeterministicArtworkPainter(seedTitle: String) : Painter() {
    private val palette = deterministicTitlePalette(seedTitle)
    private val topColor = palette.accent.copy(alpha = 0.58f)
    private val bottomColor = palette.backgroundTint
    private val glyphColor = Color.White.copy(alpha = 0.78f)

    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(topColor, bottomColor),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
        )
        // Minimal centered musical note mark drawn directly without child composables.
        val unit = minOf(size.width, size.height)
        val cx = size.width * 0.5f
        val cy = size.height * 0.52f
        val headRadius = unit * 0.11f
        val stemHeight = unit * 0.30f
        val stemWidth = (unit * 0.055f).coerceAtLeast(1.5f)
        drawCircle(
            color = glyphColor,
            radius = headRadius,
            center = Offset(cx - headRadius * 0.45f, cy + stemHeight * 0.35f),
        )
        drawRoundRect(
            color = glyphColor,
            topLeft = Offset(cx + headRadius * 0.25f, cy - stemHeight * 0.65f),
            size = Size(stemWidth, stemHeight),
            cornerRadius = CornerRadius(stemWidth, stemWidth),
        )
        drawRoundRect(
            color = glyphColor,
            topLeft = Offset(cx + headRadius * 0.25f, cy - stemHeight * 0.65f),
            size = Size(unit * 0.16f, stemWidth * 1.15f),
            cornerRadius = CornerRadius(stemWidth, stemWidth),
        )
    }
}
