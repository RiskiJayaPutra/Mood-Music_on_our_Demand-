package com.mood.app.domain.recommendation

import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.policy.TrackVisibilityPolicy
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.ln

/**
 * Local-clock listening periods computed strictly in application code rather than SQL.
 */
enum class TimeOfDayBucket(
    val title: String,
    val subtitle: String,
    val preferredMood: MoodCategory,
) {
    MORNING(
        title = "Morning Boost",
        subtitle = "Energi pagi untuk memulai hari",
        preferredMood = MoodCategory.HAPPY,
    ),
    AFTERNOON(
        title = "Focus Afternoon",
        subtitle = "Ritme fokus menemani aktivitas siang",
        preferredMood = MoodCategory.FOCUS,
    ),
    EVENING(
        title = "Evening Sunset Mix",
        subtitle = "Pilihan santai menemani sore hingga malam",
        preferredMood = MoodCategory.CHILL,
    ),
    LATE_NIGHT(
        title = "Late Night Chill",
        subtitle = "Nuansa tenang untuk larut malam",
        preferredMood = MoodCategory.ROMANTIC,
    ),
}

data class TimeOfDayMix(
    val bucket: TimeOfDayBucket,
    val tracks: List<Track>,
)

/**
 * Builds a context-aware Time-of-Day mix by bucketing affinity timestamps by the user's
 * local [ZoneId] in pure Kotlin code and blending matching-hour favorites with current mood candidates.
 */
class TimeOfDayRecommender(
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    private val hourProvider: () -> Int = { LocalTime.now(zoneIdProvider()).hour },
) {
    constructor(
        zoneId: ZoneId,
        hourProvider: () -> Int = { LocalTime.now(zoneId).hour },
    ) : this(
        zoneIdProvider = { zoneId },
        hourProvider = hourProvider,
    )

    fun currentBucket(hour: Int = hourProvider()): TimeOfDayBucket {
        val safeHour = ((hour % 24) + 24) % 24
        return when (safeHour) {
            in 5..11 -> TimeOfDayBucket.MORNING
            in 12..16 -> TimeOfDayBucket.AFTERNOON
            in 17..21 -> TimeOfDayBucket.EVENING
            else -> TimeOfDayBucket.LATE_NIGHT
        }
    }

    fun bucketForTimestamp(timestampMs: Long): TimeOfDayBucket {
        val localHour = Instant.ofEpochMilli(timestampMs.coerceAtLeast(0L))
            .atZone(zoneIdProvider())
            .hour
        return currentBucket(localHour)
    }

    fun buildMix(
        affinities: List<TrackAffinity>,
        likedTracks: List<Track>,
        fallbackTracks: List<Track>,
        limit: Int = DEFAULT_LIMIT,
    ): TimeOfDayMix {
        val activeBucket = currentBucket()
        val safeLimit = limit.coerceAtLeast(1)
        val likedIds = likedTracks.map { it.id }.toSet()
        val scoredCandidates = LinkedHashMap<String, Pair<Track, Double>>()

        affinities.forEach { affinity ->
            if (!TrackVisibilityPolicy.isVisibleOnDiscovery(affinity.track, likedIds)) return@forEach
            val netPlays = (affinity.positivePlayCount - affinity.earlySkipCount).coerceAtLeast(0)
            if (netPlays == 0 && affinity.positivePlayCount == 0) return@forEach
            val baseScore = 1.0 + ln((netPlays + 1).toDouble())
            val bucketBoost = if (affinity.lastPlayedAt > 0L &&
                bucketForTimestamp(affinity.lastPlayedAt) == activeBucket
            ) {
                2.5
            } else {
                0.8
            }
            val officialBoost = if (affinity.track.isOfficialMusic) 0.4 else 0.0
            val score = baseScore * bucketBoost + officialBoost
            val existing = scoredCandidates[affinity.track.id]
            if (existing == null || score > existing.second) {
                scoredCandidates[affinity.track.id] = affinity.track to score
            }
        }

        likedTracks.forEach { track ->
            val prev = scoredCandidates[track.id]
            val officialBoost = if (track.isOfficialMusic) 0.4 else 0.0
            if (prev != null) {
                scoredCandidates[track.id] = prev.first to (prev.second + 1.2)
            } else {
                scoredCandidates[track.id] = track to (1.4 + officialBoost)
            }
        }

        fallbackTracks.forEachIndexed { index, track ->
            if (!TrackVisibilityPolicy.isVisibleOnDiscovery(track, likedIds)) return@forEachIndexed
            if (track.id !in scoredCandidates) {
                val positionWeight = (fallbackTracks.size - index).coerceAtLeast(1).toDouble() /
                    fallbackTracks.size.coerceAtLeast(1).toDouble()
                val officialBoost = if (track.isOfficialMusic) 0.35 else 0.0
                scoredCandidates[track.id] = track to (0.6 + positionWeight * 0.6 + officialBoost)
            }
        }

        val sorted = scoredCandidates.values
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { CoreSongTitleDeduplicator.extractCoreSongTitle(it).ifBlank { it.id } }

        // Enforce artist diversity (max 2 tracks per artist) while filling up to limit.
        val artistCounts = HashMap<String, Int>()
        val selected = ArrayList<Track>(safeLimit)
        val deferred = ArrayList<Track>()
        sorted.forEach { track ->
            val artistKey = track.artistName.trim().lowercase()
            val count = artistCounts[artistKey] ?: 0
            if (count < MAX_PER_ARTIST) {
                artistCounts[artistKey] = count + 1
                selected += track
                if (selected.size >= safeLimit) return TimeOfDayMix(activeBucket, selected)
            } else {
                deferred += track
            }
        }
        deferred.forEach { track ->
            if (selected.size < safeLimit) {
                selected += track
            }
        }
        return TimeOfDayMix(bucket = activeBucket, tracks = selected)
    }

    private companion object {
        const val DEFAULT_LIMIT = 12
        const val MAX_PER_ARTIST = 2
    }
}
