package com.mood.app.domain.model

/**
 * User-followed artist entry persisted locally per authenticated user.
 */
data class FollowedArtist(
    val artistKey: String,
    val artistName: String,
    val channelId: String? = null,
    val avatarUrl: String? = null,
    val followedAt: Long = 0L,
)
