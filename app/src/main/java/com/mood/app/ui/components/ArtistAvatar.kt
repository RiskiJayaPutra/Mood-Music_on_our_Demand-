package com.mood.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import com.mood.app.ui.motion.rememberDeterministicArtworkPainter

/**
 * Circular artist portrait with multi-URL fallback cascade (`w226`/`w544`/`w1080` -> raw ->
 * optional secondary fallback) so artist profile pictures never silently stay blank on CDN resize
 * hiccups or slow networks.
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
    val context = LocalContext.current
    val fallbackPainter = rememberDeterministicArtworkPainter(artistName.ifBlank { "Artis" })
    val candidates = remember(avatarUrl, secondaryFallbackUrl, highRes) {
        val ordered = LinkedHashSet<String>()
        if (!avatarUrl.isNullOrBlank()) {
            val primaryCascade = if (highRes) {
                ArtworkUrlUpgrader.candidateUrlsForHighRes(artworkUrl = avatarUrl)
            } else {
                ArtworkUrlUpgrader.candidateUrlsForListThumbnail(artworkUrl = avatarUrl)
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
    val decodePx = if (highRes) 512 else 256

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(accentColor.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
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
        if (imageRequest == null) {
            Image(
                painter = fallbackPainter,
                contentDescription = artistName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(size * 0.48f),
            )
        } else {
            AsyncImage(
                model = imageRequest,
                contentDescription = artistName,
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
