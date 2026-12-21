package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track

/**
 * Lightweight external music metadata & collaborative artist-graph signals for a seed track,
 * enriching sparse YouTube Music payloads with true genre, release year, and related artists.
 */
data class EnrichedTrackMetadata(
    val primaryGenre: String? = null,
    val releaseYear: Int? = null,
    val relatedArtists: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = primaryGenre.isNullOrBlank() && releaseYear == null && relatedArtists.isEmpty()
}

/**
 * Non-blocking, best-effort metadata & artist-graph enricher used during Next / Autoplay
 * candidate retrieval. Implementations must enforce strict timeouts and never throw on failure.
 */
interface MusicGraphEnricher {
    suspend fun enrichTrack(track: Track): EnrichedTrackMetadata
}

/**
 * Default no-op enricher used in pure unit tests or offline contexts without network lookup.
 */
object NoOpMusicGraphEnricher : MusicGraphEnricher {
    override suspend fun enrichTrack(track: Track): EnrichedTrackMetadata = EnrichedTrackMetadata()
}
