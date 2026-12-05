package com.mood.app.domain.model

/**
 * Pure domain representation of a playable music track.
 */
data class Track(
    val id: String,
    val title: String,
    val artistName: String,
    val albumName: String,
    val albumId: String,
    val durationSec: Int,
    val artworkUrl: String,
    val streamUrl: String,
    val downloadUrl: String?,
    val isDownloadAllowed: Boolean,
    val releaseYear: Int? = null,
) {
    val isLocalDeviceTrack: Boolean
        get() = id.startsWith(LOCAL_TRACK_ID_PREFIX) ||
            streamUrl.startsWith("content://", ignoreCase = true) ||
            streamUrl.startsWith("file://", ignoreCase = true)

    companion object {
        const val LOCAL_TRACK_ID_PREFIX = "local:"
    }
}
