package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity

enum class SmartAutoPlaylistKind {
    MOST_PLAYED,
    FORGOTTEN_FAVORITES,
    LATE_NIGHT_MIX,
}

/**
 * Dynamically generated smart mix built from per-user listening affinity and liked tracks.
 */
data class SmartAutoPlaylist(
    val id: String,
    val kind: SmartAutoPlaylistKind,
    val title: String,
    val subtitle: String,
    val artworkUrl: String?,
    val tracks: List<Track>,
)

/**
 * Pure domain generator producing up to 3 personalized auto-playlists:
 * 1. Paling Sering Diputar (top positive plays)
 * 2. Favorit Terlupakan (high-affinity / liked tracks not played in >= 14 days)
 * 3. Mix Malam (tracks with highest late-night listening duration)
 */
object SmartAutoPlaylistGenerator {

    const val FORGOTTEN_THRESHOLD_DAYS = 14L
    const val FORGOTTEN_THRESHOLD_MS = FORGOTTEN_THRESHOLD_DAYS * 24L * 60L * 60L * 1_000L
    const val DEFAULT_MAX_TRACKS = 20
    private const val MIN_FORGOTTEN_LISTEN_MS = 120_000L

    fun generate(
        affinities: List<TrackAffinity>,
        likedTracks: List<Track>,
        nowMs: Long = System.currentTimeMillis(),
        maxTracksPerMix: Int = DEFAULT_MAX_TRACKS,
    ): List<SmartAutoPlaylist> {
        val safeLimit = maxTracksPerMix.coerceAtLeast(1)
        if (affinities.isEmpty() && likedTracks.isEmpty()) return emptyList()

        val likedById = likedTracks.associateBy { it.id }
        val dedupedAffinities = affinities
            .groupBy { it.track.id }
            .values
            .map { entries ->
                entries.maxBy { it.lastPlayedAt }
            }

        val mixes = ArrayList<SmartAutoPlaylist>(3)

        // 1. Paling Sering Diputar
        val mostPlayed = dedupedAffinities
            .asSequence()
            .filter { it.positivePlayCount > 0 }
            .sortedWith(
                compareByDescending<TrackAffinity> { it.positivePlayCount }
                    .thenByDescending { it.totalListenMs }
                    .thenByDescending { it.lastPlayedAt },
            )
            .map { likedById[it.track.id] ?: it.track }
            .take(safeLimit)
            .toList()

        if (mostPlayed.isNotEmpty()) {
            mixes += SmartAutoPlaylist(
                id = "smart_most_played",
                kind = SmartAutoPlaylistKind.MOST_PLAYED,
                title = "Paling Sering Diputar",
                subtitle = "${mostPlayed.size} lagu andalanmu",
                artworkUrl = mostPlayed.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
                tracks = mostPlayed,
            )
        }

        // 2. Favorit Terlupakan (high-affinity / liked tracks not played in >= 14 days)
        val forgottenCutoff = nowMs - FORGOTTEN_THRESHOLD_MS
        val forgotten = dedupedAffinities
            .asSequence()
            .filter { entry ->
                val isStaleEnough = entry.lastPlayedAt in 1L..forgottenCutoff
                val isLiked = entry.track.id in likedById
                val isHighAffinity = isLiked ||
                    (entry.positivePlayCount >= 2 && entry.positivePlayCount >= entry.earlySkipCount) ||
                    entry.totalListenMs >= MIN_FORGOTTEN_LISTEN_MS
                isStaleEnough && isHighAffinity
            }
            .sortedWith(
                compareByDescending<TrackAffinity> { if (it.track.id in likedById) 1 else 0 }
                    .thenByDescending { it.positivePlayCount }
                    .thenByDescending { it.totalListenMs }
                    .thenBy { it.lastPlayedAt },
            )
            .map { likedById[it.track.id] ?: it.track }
            .take(safeLimit)
            .toList()

        if (forgotten.isNotEmpty()) {
            mixes += SmartAutoPlaylist(
                id = "smart_forgotten_favorites",
                kind = SmartAutoPlaylistKind.FORGOTTEN_FAVORITES,
                title = "Favorit Terlupakan",
                subtitle = "${forgotten.size} lagu lama yang rindu diputar",
                artworkUrl = forgotten.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
                tracks = forgotten,
            )
        }

        // 3. Mix Malam
        val lateNight = dedupedAffinities
            .asSequence()
            .filter { it.lateNightListenMs > 0L }
            .sortedWith(
                compareByDescending<TrackAffinity> { it.lateNightListenMs }
                    .thenByDescending { it.positivePlayCount }
                    .thenByDescending { it.lastPlayedAt },
            )
            .map { likedById[it.track.id] ?: it.track }
            .take(safeLimit)
            .toList()

        if (lateNight.isNotEmpty()) {
            mixes += SmartAutoPlaylist(
                id = "smart_late_night_mix",
                kind = SmartAutoPlaylistKind.LATE_NIGHT_MIX,
                title = "Mix Malam",
                subtitle = "${lateNight.size} lagu teman larut malam",
                artworkUrl = lateNight.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
                tracks = lateNight,
            )
        }

        return mixes
    }
}
