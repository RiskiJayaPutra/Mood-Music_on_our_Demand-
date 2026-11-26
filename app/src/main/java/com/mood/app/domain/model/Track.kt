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
)
