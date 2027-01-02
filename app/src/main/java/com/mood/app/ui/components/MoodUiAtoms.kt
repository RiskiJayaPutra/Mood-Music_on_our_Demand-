package com.mood.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
