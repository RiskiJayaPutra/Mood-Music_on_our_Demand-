package com.mood.app.domain.policy

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import java.util.Locale

/**
 * Central visibility & ranking policy for MOOD v4.0.0:
 *
 * 1. **Discovery / Non-Search Surfaces** (Home, Pre-Search Recommendations, Time-of-Day,
 *    Mungkin Kamu Suka, Sering Kamu Putar, Autoplay/Next Music, Smart Shuffle, MOOD Radio,
 *    Curated Playlists):
 *    - Prioritize Official Art Tracks & Official Channels.
 *    - Strictly HIDE `NON_OFFICIAL` tracks UNLESS the user has explicitly liked (`track.id in likedTrackIds`).
 *
 * 2. **Explicit Search** (when the user types a query like `"terlalu cinta afgan"` or
 *    `"all i ask bruno mars"` or `"lagu indie daerah"`):
 *    - Non-official & live cover tracks remain searchable!
 *    - 4-Tier intent-aware ranking:
 *      1) Matches requested title + artist intent AND Official,
 *      2) Matches requested title + artist intent AND Non-Official (when no official version exists),
 *      3) Official version of the song / original artist,
 *      4) Other Non-Official results.
 */
object TrackVisibilityPolicy {

    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val SEARCH_STOP_WORDS = setOf(
        "lagu", "song", "songs", "music", "musik", "official", "audio", "video", "mv",
        "lirik", "lyric", "lyrics", "the", "and", "dan", "yang", "di", "ke", "dari",
    )

    /**
     * Returns `true` if [track] is allowed to appear on discovery, Home, recommendation,
     * Autoplay, Smart Shuffle, or Radio surfaces.
     */
    fun isVisibleOnDiscovery(
        track: Track,
        likedTrackIds: Set<String> = emptySet(),
        strictNonOfficialLikedOnly: Boolean = true,
    ): Boolean {
        if (track.isLocalDeviceTrack) return true
        if (!strictNonOfficialLikedOnly) return true
        return when (track.channelTrustTier) {
            ChannelTrustTier.OFFICIAL_ART_TRACK,
            ChannelTrustTier.OFFICIAL_CHANNEL,
            ChannelTrustTier.LOCAL_DEVICE,
            -> true

            ChannelTrustTier.NON_OFFICIAL -> track.id in likedTrackIds

            ChannelTrustTier.UNKNOWN_LEGACY -> {
                if (track.id in likedTrackIds) {
                    true
                } else {
                    !OfficialChannelClassifier.hasUnofficialSignal(
                        title = track.title,
                        channelOrArtist = track.channelName.ifBlank { track.artistName },
                    )
                }
            }
        }
    }

    /**
     * Filters and ranks tracks for discovery surfaces (Home feeds, pre-search recommendations,
     * curated playlists): strictly official + liked non-official only, deduplicated by core song
     * title preferring the highest [ChannelTrustTier].
     */
    fun filterAndRankForDiscovery(
        tracks: List<Track>,
        likedTrackIds: Set<String> = emptySet(),
        strictNonOfficialLikedOnly: Boolean = true,
        deduplicateByCoreTitle: Boolean = true,
    ): List<Track> {
        val visible = tracks.filter { isVisibleOnDiscovery(it, likedTrackIds, strictNonOfficialLikedOnly) }
        val deduped = if (deduplicateByCoreTitle) {
            deduplicatePreferringOfficial(
                tracks = visible,
                likedTrackIds = likedTrackIds,
                keySelector = { track ->
                    CoreSongTitleDeduplicator.extractCoreSongTitle(track).ifBlank { track.id }
                },
            )
        } else {
            visible.distinctBy { it.id }
        }
        return deduped.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Track>> { it.value.channelTrustTier.priorityRank }
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    /**
     * Ranks explicit user search results using 4-Tier intent-aware Official-First ordering:
     * 1. Full query intent match + Official
     * 2. Full query intent match + Non-Official (e.g., `"All I Ask Bruno Mars"`, `"Terlalu Cinta Afgan"`,
     *    or regional indie tracks with no official Art Track)
     * 3. Partial match + Official (e.g., `"All I Ask Adele"`)
     * 4. Other Non-Official results
     *
     * Deduplicates by `(coreTitle | performer)` so fan reuploads of the same artist collapse into
     * the official version WITHOUT collapsing a requested cover by a different artist.
     */
    fun rankExplicitSearchResults(
        query: String,
        tracks: List<Track>,
        likedTrackIds: Set<String> = emptySet(),
    ): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val deduped = deduplicatePreferringOfficial(
            tracks = tracks,
            likedTrackIds = likedTrackIds,
            keySelector = { track -> CoreSongTitleDeduplicator.searchDedupKey(track) },
        )
        val queryTokens = extractSearchTokens(query)
        if (queryTokens.isEmpty()) {
            return deduped.withIndex()
                .sortedWith(
                    compareByDescending<IndexedValue<Track>> { it.value.channelTrustTier.priorityRank }
                        .thenByDescending { it.value.id in likedTrackIds }
                        .thenBy { it.index },
                )
                .map { it.value }
        }

        return deduped.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Track>> { computeQueryIntentTier(queryTokens, it.value) }
                    .thenByDescending { it.value.channelTrustTier.priorityRank }
                    .thenByDescending { it.value.id in likedTrackIds }
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    /**
     * Checks how many tracks in [candidates] achieve a strong full-intent match for [query].
     * Used by `NewPipeYouTubeMusicClient.searchTracks` to decide whether to augment `MUSIC_SONGS`
     * with `VIDEOS` (e.g. when searching `"All I Ask Bruno Mars"` or `"Terlalu Cinta Afgan"`
     * where no licensed studio Art Track exists).
     */
    fun countFullIntentMatches(query: String, candidates: List<Track>): Int {
        val queryTokens = extractSearchTokens(query)
        if (queryTokens.isEmpty()) return candidates.size
        return candidates.count { computeQueryIntentTier(queryTokens, it) >= INTENT_TIER_FULL }
    }

    internal fun computeQueryIntentTier(queryTokens: List<String>, track: Track): Int {
        if (queryTokens.isEmpty()) return INTENT_TIER_PARTIAL
        val haystack = buildString {
            append(track.title)
            append(' ')
            append(track.artistName)
            append(' ')
            append(track.channelName)
            append(' ')
            append(track.albumName)
        }.lowercase(Locale.ROOT).replace(NON_ALNUM_REGEX, " ")
        val haystackTokens = haystack.split(" ").filter { it.isNotBlank() }.toSet()

        val matched = queryTokens.count { token ->
            token in haystackTokens || (token.length >= 4 && haystack.contains(token))
        }
        val ratio = matched.toDouble() / queryTokens.size.toDouble()
        return when {
            matched == queryTokens.size || ratio >= 0.85 -> INTENT_TIER_FULL
            ratio >= 0.45 -> INTENT_TIER_PARTIAL
            else -> INTENT_TIER_WEAK
        }
    }

    private fun extractSearchTokens(query: String): List<String> = query
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM_REGEX, " ")
        .split(" ")
        .filter { it.length >= 2 && it !in SEARCH_STOP_WORDS }
        .distinct()

    private fun deduplicatePreferringOfficial(
        tracks: List<Track>,
        likedTrackIds: Set<String>,
        keySelector: (Track) -> String,
    ): List<Track> {
        val chosenByKey = LinkedHashMap<String, Track>(tracks.size)
        for (track in tracks) {
            val key = keySelector(track)
            val existing = chosenByKey[key]
            if (existing == null || isPreferredOver(track, existing, likedTrackIds)) {
                chosenByKey[key] = track
            }
        }
        return chosenByKey.values.toList()
    }

    private fun isPreferredOver(
        candidate: Track,
        existing: Track,
        likedTrackIds: Set<String>,
    ): Boolean {
        if (candidate.channelTrustTier.priorityRank != existing.channelTrustTier.priorityRank) {
            return candidate.channelTrustTier.priorityRank > existing.channelTrustTier.priorityRank
        }
        val candLiked = candidate.id in likedTrackIds
        val existingLiked = existing.id in likedTrackIds
        if (candLiked != existingLiked) return candLiked
        return false
    }

    private const val INTENT_TIER_FULL = 2
    private const val INTENT_TIER_PARTIAL = 1
    private const val INTENT_TIER_WEAK = 0
}
