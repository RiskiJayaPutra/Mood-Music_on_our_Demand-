package com.mood.app.domain.model

/**
 * Persistent per-user listening affinity for a track, capturing both positive >= 30s plays
 * and early manual skips for Home & Autoplay personalization across app restarts.
 */
data class TrackAffinity(
    val track: Track,
    val positivePlayCount: Int,
    val earlySkipCount: Int,
    val totalListenMs: Long,
    val lastPlayedAt: Long,
    val morningListenMs: Long = 0L,
    val afternoonListenMs: Long = 0L,
    val eveningListenMs: Long = 0L,
    val lateNightListenMs: Long = 0L,
)
