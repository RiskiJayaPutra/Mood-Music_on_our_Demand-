package com.mood.app.ui.components

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Circular artist portrait with multi-URL fallback cascade (`w226`/`w544`/`w1080` -> raw ->
 * optional secondary fallback) delegated to [MoodArtwork].
 */
@Composable
fun ArtistAvatar(
    artistName: String,
    avatarUrl: String?,
    modifier: Modifier = Modifier,
    secondaryFallbackUrl: String? = null,
    size: Dp = 54.dp,
    highRes: Boolean = size > 72.dp,
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    MoodArtwork(
        artworkUrl = avatarUrl,
        contentDescription = artistName,
        modifier = modifier,
        secondaryFallbackUrl = secondaryFallbackUrl,
        fallbackSeed = artistName.ifBlank { "Artis" },
        size = size,
        shape = CircleShape,
        highRes = highRes,
        decodePx = if (highRes) 512 else 256,
        containerColor = accentColor.copy(alpha = 0.16f),
        emptyOverlayIcon = Icons.Rounded.Person,
    )
}
