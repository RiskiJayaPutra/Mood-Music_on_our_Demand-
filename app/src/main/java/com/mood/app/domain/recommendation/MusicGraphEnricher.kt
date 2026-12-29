package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.Track

/**
 * A high-confidence signature hit from a collaborative peer artist or artist catalog,
 * carrying real external streaming popularity ([popularityRank], 0..1,000,000 on Deezer).
 */
data class PeerHitTrack(
    val title: String,
    val artistName: String,
    val popularityRank: Int = 0,
    val releaseYear: Int? = null,
    val isTasteIntersection: Boolean = false,
)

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
 * and popularity-aware Search. Implementations must enforce strict timeouts and never throw.
 */
interface MusicGraphEnricher {
    suspend fun enrichTrack(track: Track): EnrichedTrackMetadata

    /**
     * Fetches top signature songs for [artistName] ordered by real streaming popularity,
     * used to rank artist searches (where YouTube MUSIC_SONGS reports `viewCount == 0`)
     * and to pick iconic peer hits instead of random album filler.
     */
    suspend fun getArtistTopHits(
        artistName: String,
        limit: Int = 10,
    ): List<PeerHitTrack> = emptyList()

    /**
     * Computes multi-artist collaborative taste intersections: finds peer artists shared across
     * [seedArtist] and the user's compatible [tasteArtists], rotates across candidates using
     * [rotationSalt], and returns their top-ranked signature songs so Next surfaces iconic
     * unplayed tracks the user is highly likely to love.
     */
    suspend fun discoverTasteIntersectionHits(
        seedArtist: String,
        tasteArtists: List<String> = emptyList(),
        rotationSalt: Long = 0L,
        maxHits: Int = 6,
    ): List<PeerHitTrack> = emptyList()

    /**
     * Searches external catalog tracks matching [query] ordered by real global streaming
     * popularity (`rank`), used to break ties between canonical hits and obscure spam on Search.
     */
    suspend fun searchTrackPopularityHints(
        query: String,
        limit: Int = 15,
    ): List<PeerHitTrack> = emptyList()

    /**
     * Searches external artist catalog for [query], returning verified artist summaries with
     * real artist portrait artwork (`picture_xl` / `picture_big`) and fan-count popularity.
     */
    suspend fun searchArtists(
        query: String,
        limit: Int = 10,
    ): List<ArtistSummary> = emptyList()

    /**
     * Resolves a high-resolution artist portrait URL for [artistName] from external metadata.
     */
    suspend fun resolveArtistAvatarUrl(
        artistName: String,
    ): String? = null

    /**
     * Resolves collaborative related artists for [artistName] with portraits and fan counts,
     * surfaced on Artist Profile pages.
     */
    suspend fun getRelatedArtistSummaries(
        artistName: String,
        limit: Int = 8,
    ): List<ArtistSummary> = emptyList()
}

/**
 * Default no-op enricher used in pure unit tests or offline contexts without network lookup.
 */
object NoOpMusicGraphEnricher : MusicGraphEnricher {
    override suspend fun enrichTrack(track: Track): EnrichedTrackMetadata = EnrichedTrackMetadata()
}
