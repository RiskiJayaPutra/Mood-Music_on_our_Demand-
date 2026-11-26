package com.mood.app.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.AppError
import com.mood.app.ui.theme.LocalMoodSemanticColors

/** Self-measuring shimmer sweep modifier; place after `.clip(...)` and `.background(...)`. */
fun Modifier.shimmer(): Modifier = composed {
    val semanticColors = LocalMoodSemanticColors.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val transition = rememberInfiniteTransition(label = "MoodShimmer")
    val widthPx = size.width.toFloat().coerceAtLeast(1f)
    val startOffsetX by transition.animateFloat(
        initialValue = -2f * widthPx,
        targetValue = 2f * widthPx,
        animationSpec = infiniteRepeatable(animation = tween(durationMillis = 1100)),
        label = "ShimmerOffset",
    )
    background(
        brush = Brush.linearGradient(
            colors = listOf(
                semanticColors.shimmerBase,
                semanticColors.shimmerHighlight,
                semanticColors.shimmerBase,
            ),
            start = Offset(startOffsetX, 0f),
            end = Offset(startOffsetX + widthPx, size.height.toFloat()),
        ),
    ).onGloballyPositioned { coordinates ->
        size = coordinates.size
    }
}

/** Skeleton placeholder list mirroring [TrackRow] geometry with scrolling disabled. */
@Composable
fun TrackListSkeleton(
    itemCount: Int = 6,
    modifier: Modifier = Modifier,
) {
    val baseColor = LocalMoodSemanticColors.current.shimmerBase
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        userScrollEnabled = false,
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(count = itemCount, key = { index -> "track-skeleton-$index" }) {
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

/** Skeleton placeholder carousel mirroring [PlaylistCard] geometry with scrolling disabled. */
@Composable
fun PlaylistCarouselSkeleton(
    itemCount: Int = 4,
    modifier: Modifier = Modifier,
) {
    val baseColor = LocalMoodSemanticColors.current.shimmerBase
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        userScrollEnabled = false,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(count = itemCount, key = { index -> "playlist-skeleton-$index" }) {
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
            text = "Something went wrong",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (onRetry != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Button(onClick = onRetry) {
                Text(text = "Retry")
            }
        }
    }
}

/** Maps domain [AppError] and generic exceptions into concise user-facing text. */
fun Throwable.toReadableMessage(): String = when (this) {
    is AppError.MissingApiKey ->
        "Jamendo API key is missing. Add JAMENDO_CLIENT_ID in local.properties."
    is AppError.DownloadNotAllowed ->
        "This track cannot be downloaded due to artist licensing."
    is AppError.NotAuthenticated ->
        "Please sign in to continue."
    is AppError.NetworkError ->
        "Network unavailable. Check your connection and try again."
    is AppError.UnknownError ->
        cause?.localizedMessage?.takeIf { it.isNotBlank() } ?: message ?: "Unexpected error occurred."
    else -> localizedMessage?.takeIf { it.isNotBlank() } ?: "Unexpected error occurred."
}
