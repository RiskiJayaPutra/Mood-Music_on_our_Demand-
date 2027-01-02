package com.mood.app.ui.motion

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.mood.app.feature.player.deterministicTitlePalette
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val EQ_STATIC_HEIGHTS = floatArrayOf(0.42f, 0.78f, 0.56f)
private val EQ_PHASE_OFFSETS = floatArrayOf(0f, 1.9f, 3.6f)
private val EQ_SPEED_MULTS = floatArrayOf(1f, 1.35f, 1.15f)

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

    /** Material Shared-Axis X forward/back transitions for detail screens (MOT-001). */
    fun detailEnter(reducedMotion: Boolean): EnterTransition = if (reducedMotion) {
        fadeIn(animationSpec = tween(durationMillis = 120))
    } else {
        slideInHorizontally(
            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
            initialOffsetX = { fullWidth -> (fullWidth * 0.16f).toInt() },
        ) + fadeIn(animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
    }

    fun detailExit(reducedMotion: Boolean): ExitTransition = if (reducedMotion) {
        fadeOut(animationSpec = tween(durationMillis = 100))
    } else {
        slideOutHorizontally(
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
            targetOffsetX = { fullWidth -> -(fullWidth * 0.08f).toInt() },
        ) + fadeOut(animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing))
    }

    fun detailPopEnter(reducedMotion: Boolean): EnterTransition = if (reducedMotion) {
        fadeIn(animationSpec = tween(durationMillis = 120))
    } else {
        slideInHorizontally(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            initialOffsetX = { fullWidth -> -(fullWidth * 0.08f).toInt() },
        ) + fadeIn(animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing))
    }

    fun detailPopExit(reducedMotion: Boolean): ExitTransition = if (reducedMotion) {
        fadeOut(animationSpec = tween(durationMillis = 100))
    } else {
        slideOutHorizontally(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            targetOffsetX = { fullWidth -> (fullWidth * 0.16f).toInt() },
        ) + fadeOut(animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing))
    }

    fun sectionCrossfade(): ContentTransform =
        fadeIn(animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)) togetherWith
            fadeOut(animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing))
}

/**
 * Draw-phase tactile spring press scale bound to an [InteractionSource] (zero subcomposition,
 * zero layout churn).
 */
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.965f,
): Modifier = this then PressScaleElement(
    interactionSource = interactionSource,
    pressedScale = pressedScale,
)

private data class PressScaleElement(
    val interactionSource: InteractionSource,
    val pressedScale: Float,
) : ModifierNodeElement<PressScaleNode>() {
    override fun create(): PressScaleNode = PressScaleNode(interactionSource, pressedScale)

    override fun update(node: PressScaleNode) {
        node.update(interactionSource, pressedScale)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "pressScale"
        properties["interactionSource"] = interactionSource
        properties["pressedScale"] = pressedScale
    }
}

private class PressScaleNode(
    private var interactionSource: InteractionSource,
    private var pressedScale: Float,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val scaleAnim = Animatable(1f)
    private var collectJob: Job? = null
    private var animJob: Job? = null
    private var isPressed = false

    override fun onAttach() {
        startObservingInteractions()
    }

    override fun onDetach() {
        collectJob?.cancel()
        collectJob = null
        animJob?.cancel()
        animJob = null
        isPressed = false
    }

    fun update(
        interactionSource: InteractionSource,
        pressedScale: Float,
    ) {
        val sourceChanged = this.interactionSource != interactionSource
        val scaleChanged = this.pressedScale != pressedScale
        this.interactionSource = interactionSource
        this.pressedScale = pressedScale
        if (sourceChanged && isAttached) {
            startObservingInteractions()
        } else if (scaleChanged && isPressed && isAttached && !currentValueOf(LocalReducedMotion)) {
            animateScaleTo(pressedScale)
        }
    }

    private fun startObservingInteractions() {
        collectJob?.cancel()
        animJob?.cancel()
        isPressed = false
        if (scaleAnim.value != 1f) {
            animJob = coroutineScope.launch { scaleAnim.snapTo(1f) }
        }
        if (currentValueOf(LocalReducedMotion)) return
        val source = interactionSource
        collectJob = coroutineScope.launch {
            val pressInteractions = mutableListOf<PressInteraction.Press>()
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> pressInteractions.add(interaction)
                    is PressInteraction.Release -> pressInteractions.remove(interaction.press)
                    is PressInteraction.Cancel -> pressInteractions.remove(interaction.press)
                }
                val nowPressed = pressInteractions.isNotEmpty()
                if (nowPressed != isPressed) {
                    isPressed = nowPressed
                    if (isAttached && !currentValueOf(LocalReducedMotion)) {
                        animateScaleTo(if (nowPressed) pressedScale else 1f)
                    }
                }
            }
        }
    }

    private fun animateScaleTo(target: Float) {
        animJob?.cancel()
        animJob = coroutineScope.launch {
            scaleAnim.animateTo(
                targetValue = target,
                animationSpec = MoodMotion.SpringPress,
            )
        }
    }

    override fun ContentDrawScope.draw() {
        if (currentValueOf(LocalReducedMotion)) {
            drawContent()
            return
        }
        val currentScale = scaleAnim.value
        if (currentScale == 1f) {
            drawContent()
        } else {
            scale(scaleX = currentScale, scaleY = currentScale, pivot = center) {
                this@draw.drawContent()
            }
        }
    }
}

/**
 * Subtle one-shot staggered shelf entrance rendered strictly in the draw phase (zero subcomposition).
 */
fun Modifier.entranceReveal(
    staggerIndex: Int,
    enabled: Boolean = true,
): Modifier = this then EntranceRevealElement(
    staggerIndex = staggerIndex,
    enabled = enabled,
)

private data class EntranceRevealElement(
    val staggerIndex: Int,
    val enabled: Boolean,
) : ModifierNodeElement<EntranceRevealNode>() {
    override fun create(): EntranceRevealNode = EntranceRevealNode(staggerIndex, enabled)

    override fun update(node: EntranceRevealNode) {
        node.update(staggerIndex, enabled)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "entranceReveal"
        properties["staggerIndex"] = staggerIndex
        properties["enabled"] = enabled
    }
}

private class EntranceRevealNode(
    private var staggerIndex: Int,
    private var enabled: Boolean,
) : Modifier.Node(), LayoutModifierNode, CompositionLocalConsumerModifierNode {
    private val progress = Animatable(if (enabled) 0f else 1f)
    private var animJob: Job? = null
    private var hasPlayed = false

    override fun onAttach() {
        if (!enabled || currentValueOf(LocalReducedMotion)) {
            hasPlayed = true
            if (progress.value < 1f) {
                animJob?.cancel()
                animJob = coroutineScope.launch { progress.snapTo(1f) }
            }
            return
        }
        if (!hasPlayed) {
            hasPlayed = true
            playEntrance()
        } else if (progress.value < 1f) {
            animJob?.cancel()
            animJob = coroutineScope.launch { progress.snapTo(1f) }
        }
    }

    override fun onDetach() {
        animJob?.cancel()
        animJob = null
    }

    override fun onReset() {
        hasPlayed = true
        animJob?.cancel()
        animJob = null
    }

    fun update(staggerIndex: Int, enabled: Boolean) {
        this.staggerIndex = staggerIndex
        val wasEnabled = this.enabled
        this.enabled = enabled
        if (!wasEnabled && enabled && !hasPlayed && isAttached && !currentValueOf(LocalReducedMotion)) {
            hasPlayed = true
            playEntrance()
        }
    }

    private fun playEntrance() {
        animJob?.cancel()
        animJob = coroutineScope.launch {
            progress.snapTo(0f)
            val delayMs = (staggerIndex.coerceIn(0, 5) * 35L)
            if (delayMs > 0L) delay(delayMs)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
            )
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            if (!enabled || currentValueOf(LocalReducedMotion)) {
                placeable.place(0, 0)
            } else {
                // Read progress strictly inside the placement/layer block (zero per-frame saveLayer).
                placeable.placeWithLayer(0, 0) {
                    val p = progress.value
                    alpha = p
                    translationY = if (p < 1f) (1f - p) * 14.dp.toPx() else 0f
                }
            }
        }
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
    val phaseState: State<Float>? = if (isPlaying && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "MoodEqBars")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 920, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "MoodEqPhase",
        )
    } else {
        null
    }

    Box(
        modifier = modifier
            .size(16.dp)
            .drawBehind {
                val barCount = 3
                val gap = size.width * 0.14f
                val barWidth = (size.width - gap * (barCount - 1)) / barCount
                val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
                val phase = phaseState?.value ?: 0f

                for (i in 0 until barCount) {
                    val fraction = if (phaseState != null) {
                        val wave = (sin((phase * EQ_SPEED_MULTS[i]) + EQ_PHASE_OFFSETS[i]) + 1f) * 0.5f
                        0.26f + wave * 0.70f
                    } else {
                        EQ_STATIC_HEIGHTS[i]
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
