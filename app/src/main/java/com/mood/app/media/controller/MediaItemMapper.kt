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
