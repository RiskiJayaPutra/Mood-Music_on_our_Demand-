package com.mood.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.model.AppError
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.theme.LocalMoodSemanticColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shared single-clock shimmer progress (0f..1f) so skeleton groups pulse in unison
 * with a single animation clock instead of one coroutine per placeholder box (MOT-007).
 */
val LocalShimmerProgress = staticCompositionLocalOf<State<Float>?> { null }

@Composable
fun ProvideMoodShimmerClock(
    content: @Composable () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) {
        CompositionLocalProvider(LocalShimmerProgress provides null, content = content)
        return
    }
    val transition = rememberInfiniteTransition(label = "MoodSharedShimmerClock")
    val progressState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
        ),
        label = "MoodSharedShimmerProgress",
    )
    CompositionLocalProvider(LocalShimmerProgress provides progressState, content = content)
}

/**
 * Zero-recomposition draw-phase shimmer modifier ([ModifierNodeElement] + [DrawModifierNode]).
 * Automatically attaches to [LocalShimmerProgress] when inside [ProvideMoodShimmerClock].
 * Place after `.clip(...)` and `.background(...)`.
 */
fun Modifier.shimmer(): Modifier = this then ShimmerElement

private data object ShimmerElement : ModifierNodeElement<ShimmerNode>() {
    override fun create(): ShimmerNode = ShimmerNode()
    override fun update(node: ShimmerNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
        name = "shimmer"
    }
}

private class ShimmerNode :
    Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    private val localProgress = Animatable(0f)
    private var animJob: Job? = null

    override fun onAttach() {
        val reducedMotion = currentValueOf(LocalReducedMotion)
        val sharedClock = currentValueOf(LocalShimmerProgress)
        if (reducedMotion || sharedClock != null) return
        animJob?.cancel()
        animJob = coroutineScope.launch {
            localProgress.snapTo(0f)
            localProgress.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1150, easing = LinearEasing),
                ),
            ) {
                invalidateDraw()
            }
        }
    }

    override fun onDetach() {
        animJob?.cancel()
        animJob = null
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val width = size.width
        if (width <= 0f) return
        val semanticColors = currentValueOf(LocalMoodSemanticColors)
        val reducedMotion = currentValueOf(LocalReducedMotion)
        if (reducedMotion) {
            drawRect(color = semanticColors.shimmerBase)
            return
        }
        val phase = currentValueOf(LocalShimmerProgress)?.value ?: localProgress.value
        val startX = (-1.5f + phase * 3.0f) * width
        val brush = Brush.linearGradient(
            colors = listOf(
                Color.Transparent,
                semanticColors.shimmerHighlight.copy(alpha = 0.55f),
                Color.Transparent,
            ),
            start = Offset(startX, 0f),
            end = Offset(startX + width * 0.9f, size.height),
        )
        drawRect(brush = brush)
    }
}

/** Skeleton placeholder list mirroring [TrackRow] geometry (non-lazy so it embeds safely inside scrolling lists). */
@Composable
fun TrackListSkeleton(
    itemCount: Int = 6,
    modifier: Modifier = Modifier,
) {
    val baseColor = LocalMoodSemanticColors.current.shimmerBase
    ProvideMoodShimmerClock {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(itemCount) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(baseColor)
                            .shimmer(),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.68f)
                                .height(16.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(baseColor)
                                .shimmer(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.45f)
                                .height(13.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(baseColor)
                                .shimmer(),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(baseColor)
                            .shimmer(),
                    )
                }
            }
        }
    }
}

/** Skeleton placeholder carousel mirroring [PlaylistCard] geometry with scrolling disabled. */
@Composable
fun PlaylistCarouselSkeleton(
    itemCount: Int = 4,
    modifier: Modifier = Modifier,
) {
    val baseColor = LocalMoodSemanticColors.current.shimmerBase
    ProvideMoodShimmerClock {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(itemCount) {
                Column(
                    modifier = Modifier.width(152.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(152.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(baseColor)
                            .shimmer(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(15.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(baseColor)
                            .shimmer(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.5f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(baseColor)
                            .shimmer(),
                    )
                }
            }
        }
    }
}

/** Centered empty-state panel with optional action button. */
@Composable
fun MoodEmptyState(
    title: String,
    subtitle: String,
    icon: ImageVector = Icons.Rounded.MusicNote,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Button(onClick = onAction) {
                Text(text = actionLabel)
            }
        }
    }
}

/** Centered error-state panel with retry action. */
@Composable
fun MoodErrorState(
    message: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(36.dp),
        )
        Text(
            text = stringResource(R.string.cmp_error_state_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        if (onRetry != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Button(onClick = onRetry) {
                Text(text = stringResource(R.string.action_retry))
            }
        }
    }
}

private val LONG_OPAQUE_TOKEN_REGEX = Regex("[A-Za-z0-9+/_%=-]{40,}")
private val TECHNICAL_ERROR_MARKERS = listOf(
    "http://",
    "https://",
    "continuation=",
    "prettyprint=",
    "youtubei/",
    "exception",
    "throwable",
    "java.",
    "kotlin.",
    "okhttp",
    "org.schabi",
    "newpipe",
    "could not get",
    "could not parse",
    "failed to connect",
    "unable to resolve host",
    "socket",
    "ssl",
    "json",
    "stacktrace",
    "http 4",
    "http 5",
    "status code",
    "unexpected end of stream",
)

private val NETWORK_ERROR_MARKERS = listOf(
    "unable to resolve host",
    "failed to connect",
    "timeout",
    "timed out",
    "network",
    "connection reset",
    "connection refused",
    "no address associated",
    "socket",
    "eof",
    "ssl",
)

private fun sanitizeUserFacingErrorMessage(raw: String?): String {
    val cleaned = raw?.trim().orEmpty()
    if (cleaned.isEmpty()) return "Terjadi kesalahan tak terduga. Coba lagi sebentar."
    val lower = cleaned.lowercase()
    if (lower.contains("429") || lower.contains("too many requests") || lower.contains("rate limit")) {
        return "Terlalu banyak permintaan. Tunggu sebentar lalu coba lagi."
    }
    if (NETWORK_ERROR_MARKERS.any { lower.contains(it) }) {
        return "Koneksi internet bermasalah. Periksa jaringan lalu coba lagi."
    }
    val looksTechnical = cleaned.length > 160 ||
        cleaned.contains('\n') ||
        TECHNICAL_ERROR_MARKERS.any { lower.contains(it) } ||
        LONG_OPAQUE_TOKEN_REGEX.containsMatchIn(cleaned)
    if (looksTechnical) {
        return "Gagal memuat data musik. Coba lagi sebentar."
    }
    return cleaned
}

/** Maps domain [AppError] and generic exceptions into concise Indonesian user-facing text. */
fun Throwable.toReadableMessage(): String = when (this) {
    is AppError.MissingApiKey ->
        "Konfigurasi layanan musik belum tersedia. Coba periksa pengaturan aplikasi."
    is AppError.DownloadNotAllowed ->
        "Lagu ini tidak tersedia untuk diunduh offline."
    is AppError.NotAuthenticated ->
        "Silakan masuk terlebih dahulu untuk melanjutkan."
    is AppError.NetworkError ->
        "Koneksi internet tidak tersedia. Periksa jaringan lalu coba lagi."
    is AppError.UnknownError ->
        sanitizeUserFacingErrorMessage(cause?.localizedMessage?.takeIf { it.isNotBlank() } ?: message)
    else -> sanitizeUserFacingErrorMessage(localizedMessage?.takeIf { it.isNotBlank() } ?: message)
}
