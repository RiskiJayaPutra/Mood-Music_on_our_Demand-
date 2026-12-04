package com.mood.app.media.controller

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.mood.app.domain.model.Track

/**
 * Maps a domain [Track] to a Media3 [MediaItem] with stable `mediaId`, `customCacheKey`,
 * `RequestMetadata`, and display metadata for system media notifications.
 */
@OptIn(UnstableApi::class)
fun Track.toMediaItem(): MediaItem {
    val parsedUri = Uri.parse(streamUrl)
    val metadataBuilder = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artistName)
        .setAlbumTitle(albumName)

    if (artworkUrl.isNotBlank()) {
        metadataBuilder.setArtworkUri(Uri.parse(artworkUrl))
    }
    if (durationSec > 0) {
        metadataBuilder.setDurationMs(durationSec * 1000L)
    }

    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(parsedUri)
        .setCustomCacheKey(id)
        .setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setMediaUri(parsedUri)
                .build(),
        )
        .setMediaMetadata(metadataBuilder.build())
        .build()
}

/**
 * Reconstructs a domain [Track] from a live Media3 [MediaItem] when playback is initiated by an
 * external MediaSession client (e.g. Android Auto or Google Assistant) outside the app UI.
 */
@OptIn(UnstableApi::class)
fun MediaItem.toDomainTrackOrNull(): Track? {
    val id = mediaId.trim()
    if (id.isEmpty()) return null
    val resolvedUri = localConfiguration?.uri?.toString()
        ?: requestMetadata.mediaUri?.toString().orEmpty()
    val durationSec = ((mediaMetadata.durationMs ?: 0L) / 1000L).toInt().coerceAtLeast(0)
    return Track(
        id = id,
        title = mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: id,
        artistName = mediaMetadata.artist?.toString().orEmpty(),
        albumName = mediaMetadata.albumTitle?.toString().orEmpty(),
        albumId = "",
        durationSec = durationSec,
        artworkUrl = mediaMetadata.artworkUri?.toString().orEmpty(),
        streamUrl = resolvedUri,
        downloadUrl = null,
        isDownloadAllowed = false,
    )
}
