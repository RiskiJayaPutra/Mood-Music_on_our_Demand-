package com.mood.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import com.mood.app.ui.motion.rememberDeterministicArtworkPainter
import com.mood.app.ui.theme.MoodSpacing

/**
 * Governed section header enforcing MOOD's 3:1 top-to-bottom spatial proximity (`24dp` top / `8dp` bottom)
 * and TalkBack `heading()` semantics.
 */
@Composable
fun MoodSectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = MoodSpacing.md,
                end = MoodSpacing.md,
                top = MoodSpacing.xl,
                bottom = MoodSpacing.xs,
            ),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Shared artwork-tinted hero backdrop for entity detail screens (`ArtistDetail`, `AlbumDetail`, `PlaylistDetail`).
 * Scoped strictly to artwork hero surfaces so utility screens remain calm.
 */
@Composable
fun MoodEntityHeroBackdrop(
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val background = MaterialTheme.colorScheme.background
    val heroGradient = remember(accentColor, background) {
        Brush.verticalGradient(
            colors = listOf(
                accentColor.copy(alpha = 0.22f),
                background,
            ),
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(heroGradient),
    ) {
        content()
    }
}

/**
 * Unified single-clock shimmer placeholder block (`MOT-007`) honoring `LocalReducedMotion` and `MoodShapes`.
 */
@Composable
fun MoodSkeletonBlock(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .shimmer(),
    )
}

/**
 * Standardized Material 3 dialog container for form, info, and confirmation flows across MOOD.
 */
@Composable
fun MoodContentDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = icon,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = titleColor,
            )
        },
        text = content,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}

/**
 * Standardized MOOD filter chip enforcing >= 48dp minimum interactive touch targets,
 * consistent pill/token shapes, and WCAG-verified contrast in Light, Dark, and AMOLED themes.
 */
@Composable
fun MoodFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CircleShape,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    useFilledSelection: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val colors = if (useFilledSelection) {
        FilterChipDefaults.filterChipColors(
            containerColor = Color.Transparent,
            selectedContainerColor = accentColor,
            labelColor = cs.onSurfaceVariant,
            selectedLabelColor = cs.onPrimary,
            iconColor = cs.onSurfaceVariant,
            selectedLeadingIconColor = cs.onPrimary,
        )
    } else {
        FilterChipDefaults.filterChipColors(
            containerColor = cs.surfaceContainerLow,
            selectedContainerColor = accentColor.copy(alpha = 0.22f),
            labelColor = cs.onSurfaceVariant,
            selectedLabelColor = cs.onSurface,
            iconColor = cs.onSurfaceVariant,
            selectedLeadingIconColor = accentColor,
        )
    }
    val border = FilterChipDefaults.filterChipBorder(
        enabled = enabled,
        selected = selected,
        borderColor = cs.outlineVariant.copy(alpha = 0.85f),
        selectedBorderColor = if (useFilledSelection) Color.Transparent else accentColor.copy(alpha = 0.50f),
        borderWidth = 1.dp,
        selectedBorderWidth = 1.dp,
    )
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        colors = colors,
        border = border,
        leadingIcon = leadingIcon,
        modifier = modifier.minimumInteractiveComponentSize(),
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/**
 * Standardized rounded linear progress bar supporting determinate ([progress] != null) and
 * indeterminate ([progress] == null) states without Material 3 trailing stop-dot clutter.
 */
@Composable
fun MoodLinearProgressBar(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    height: Dp = 4.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
) {
    val barModifier = modifier
        .fillMaxWidth()
        .height(height)
        .clip(CircleShape)
    if (progress != null) {
        LinearProgressIndicator(
            progress = { progress().coerceIn(0f, 1f) },
            modifier = barModifier,
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round,
            drawStopIndicator = {},
        )
    } else {
        LinearProgressIndicator(
            modifier = barModifier,
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round,
        )
    }
}

/**
 * Unified Coil [AsyncImage] atom with multi-URL fallback cascade ([ArtworkUrlUpgrader]),
 * deterministic fallback artwork painter, remembered [ImageRequest], and optional empty icon overlay.
 * Delegates both square/rounded covers ([TrackArtwork], [CuratedPlaylistCard]) and circular
 * portraits ([ArtistAvatar]) through one caching pipeline.
 */
@Composable
fun MoodArtwork(
    artworkUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    secondaryFallbackUrl: String? = null,
    fallbackSeed: String = contentDescription.orEmpty(),
    size: Dp = 56.dp,
    shape: Shape = MaterialTheme.shapes.small,
    highRes: Boolean = size > 72.dp,
    decodePx: Int = if (highRes) 512 else 256,
    containerColor: Color = Color.Transparent,
    emptyOverlayIcon: ImageVector? = null,
) {
    val context = LocalContext.current
    val fallbackPainter = rememberDeterministicArtworkPainter(fallbackSeed)
    val candidates = remember(artworkUrl, secondaryFallbackUrl, highRes) {
        val ordered = LinkedHashSet<String>()
        if (!artworkUrl.isNullOrBlank()) {
            val primaryCascade = if (highRes) {
                ArtworkUrlUpgrader.candidateUrlsForHighRes(artworkUrl = artworkUrl)
            } else {
                ArtworkUrlUpgrader.candidateUrlsForListThumbnail(artworkUrl = artworkUrl)
            }
            ordered.addAll(primaryCascade)
        }
        if (!secondaryFallbackUrl.isNullOrBlank()) {
            val secondaryCascade = if (highRes) {
                ArtworkUrlUpgrader.candidateUrlsForHighRes(artworkUrl = secondaryFallbackUrl)
            } else {
                ArtworkUrlUpgrader.candidateUrlsForListThumbnail(artworkUrl = secondaryFallbackUrl)
            }
            ordered.addAll(secondaryCascade)
        }
        ordered.filter { it.isNotBlank() }
    }
    var candidateIndex by remember(candidates) { mutableIntStateOf(0) }
    val resolvedUrl = candidates.getOrNull(candidateIndex)
    val imageRequest = remember(context, resolvedUrl, decodePx) {
        resolvedUrl?.takeIf { it.isNotBlank() }?.let { url ->
            ImageRequest.Builder(context)
                .data(url)
                .diskCacheKey(url)
                .memoryCacheKey("$url#$decodePx")
                .size(decodePx, decodePx)
                .crossfade(true)
                .build()
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .then(
                if (containerColor != Color.Transparent) {
                    Modifier.background(containerColor)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (imageRequest == null) {
            Image(
                painter = fallbackPainter,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (emptyOverlayIcon != null) {
                Icon(
                    imageVector = emptyOverlayIcon,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(size * 0.48f),
                )
            }
        } else {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                placeholder = fallbackPainter,
                error = fallbackPainter,
                fallback = fallbackPainter,
                onError = {
                    if (candidateIndex + 1 < candidates.size) {
                        candidateIndex += 1
                    }
                },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
