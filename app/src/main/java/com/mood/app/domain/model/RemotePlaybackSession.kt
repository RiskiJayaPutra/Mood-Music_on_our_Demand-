package com.mood.app.domain.model

/**
 * Cloud-mirrored last active playback session for cross-device resume.
 */
data class RemotePlaybackSession(
    val track: Track,
    val positionMs: Long,
    val updatedAtMs: Long,
    val deviceName: String = "",
)
