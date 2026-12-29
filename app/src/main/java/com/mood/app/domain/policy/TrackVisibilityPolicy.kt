package com.mood.app.domain.policy

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track

/**
 * Central visibility & ranking policy for MOOD v4.1.0:
 *
 * 1. **Discovery / Non-Search Surfaces** (Home, Pre-Search Recommendations, Time-of-Day,
 *    Mungkin Kamu Suka, Sering Kamu Putar, Autoplay/Next Music, Smart Shuffle, MOOD Radio,
 *    Curated Playlists):
 *    - Prioritize Official Art Tracks & Official Channels.
 *    - Strictly HIDE `NON_OFFICIAL` tracks UNLESS the user has explicitly liked (`track.id in likedTrackIds`).
 *
 * 2. **Explicit Search** (when the user types a query like `"terlalu cinta afgan"`,
 *    `"all i ask bruno mars"`, `"hati2 dijalan"`, or `"tulus monokrom live"`):
 *    - Non-official & live cover tracks remain searchable!
 *    - Indonesian colloquial query normalization + Levenshtein distance <= 1 fuzzy token matching.
 *    - Version-aware deduplication and unrequested sped-up/8D/karaoke/remix demotion.
 *    - 4-Tier intent-aware ranking:
 *      1) Matches requested title + artist intent AND Official,
 *      2) Matches requested title + artist intent AND Non-Official (when no official version exists),
 *      3) Official version of the song / original artist,
 *      4) Other Non-Official results.
 */
object TrackVisibilityPolicy {

    private val LEADING_REMOTE_LYRIC_REGEX = Regex(
        pattern = "^(?:(?:lirik\\s+lagu|lagu\\s+lirik|lirik|lyrics?|lyric\\s+video)\\b\\s*)+",
        option = RegexOption.IGNORE_CASE,
    )
    private val TRAILING_REMOTE_LYRIC_REGEX = Regex(
        pattern = "(?:\\s*\\b(?:lirik\\s+lagu|lagu\\s+lirik|lirik|lyrics?|lyric\\s+video))+$",
        option = RegexOption.IGNORE_CASE,
    )
    private val SEARCH_STOP_WORDS = setOf(
        "lagu", "song", "songs", "music", "musik", "official", "audio", "video", "mv",
        "lirik", "lyric", "lyrics", "the", "and", "dan", "yang", "di", "ke", "dari",
    )
    private val LONG_FORM_INTENT_TOKENS = setOf(
        "mix", "megamix", "mashup", "playlist", "asmr", "hour", "hours", "jam", "nonstop",
        "compilation", "kompilasi", "medley",
    )
    private val LONG_FORM_INTENT_PHRASES = listOf(
        "full album",
        "1 hour",
        "2 hour",
        "3 hour",
        "non stop",
    )
    private const val LONG_UNOFFICIAL_DURATION_THRESHOLD_SEC = 720

    /**
     * Normalizes Indonesian colloquialisms (`hati2` -> `hati hati`, `dijalan` -> `di jalan`,
     * `yg` -> `yang`, `gak`/`ga`/`nggak`/`ngga` -> `tidak`, etc.) while keeping words like
     * `dirimu` intact.
     */
    fun normalizeIndonesianQuery(rawQuery: String): String =
        DomainTextNormalizer.normalizeIndonesianQuery(rawQuery)

    /**
     * Strips leading/trailing `"lirik"`, `"lyrics"`, `"lirik lagu"` when other query tokens remain
     * so remote YouTube Music search returns official tracks rather than fan lyric videos.
     */
    fun sanitizeSearchQueryForRemote(rawQuery: String): String {
        val trimmed = rawQuery.replace(DomainTextNormalizer.WHITESPACE_REGEX, " ").trim()
        if (trimmed.isEmpty()) return ""

        var cleaned = trimmed
        repeat(2) {
            cleaned = cleaned
                .replace(LEADING_REMOTE_LYRIC_REGEX, "")
                .replace(TRAILING_REMOTE_LYRIC_REGEX, "")
                .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
                .trim()
        }
        return cleaned.ifBlank { trimmed }
    }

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
     * title + performer ([CoreSongTitleDeduplicator.searchDedupKey]) preferring the highest
     * [ChannelTrustTier].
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
                keySelector = CoreSongTitleDeduplicator::searchDedupKey,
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
        userArtistAffinities: Map<String, Double> = emptyMap(),
        playedTrackIds: Set<String> = emptySet(),
    ): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val requestedBucket = CoreSongTitleDeduplicator.detectVersionBucket(query)
        val preserveVersionBucket = requestedBucket != CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO
        val deduped = collapseFanReuploadsIntoOfficial(
            tracks = deduplicatePreferringOfficial(
                tracks = tracks,
                likedTrackIds = likedTrackIds,
                requestedBucket = requestedBucket,
                keySelector = { track ->
                    CoreSongTitleDeduplicator.searchDedupKey(
                        track = track,
                        preserveVersionBucket = preserveVersionBucket,
                    )
                },
            ),
            requestedBucket = requestedBucket,
        )
        val normalizedArtistAffinities: Map<String, Double> = if (userArtistAffinities.isEmpty()) {
            emptyMap()
        } else {
            buildMap<String, Double>(userArtistAffinities.size) {
                for ((artistKey, score) in userArtistAffinities) {
                    val norm = DomainTextNormalizer.normalizeArtist(artistKey)
                    if (norm.isNotBlank()) {
                        val existing = this[norm]
                        if (existing == null || score > existing) {
                            this[norm] = score
                        }
                    }
                }
            }
        }
        val queryTokens = extractSearchTokens(query)
        val wantsLongForm = hasLongFormQueryIntent(query)
        if (queryTokens.isEmpty()) {
            return deduped.withIndex()
                .sortedWith(
                    compareBy<IndexedValue<Track>> { isLongUnofficialCompilation(it.value, wantsLongForm) }
                        .thenBy { unrequestedVariantPenalty(it.value, requestedBucket) }
                        .thenByDescending { it.value.isOfficialMusic }
                        .thenByDescending { it.value.channelTrustTier.priorityRank }
                        .thenByDescending {
                            userPersonalizationBucket(
                                track = it.value,
                                likedTrackIds = likedTrackIds,
                                playedTrackIds = playedTrackIds,
                                normalizedArtistAffinities = normalizedArtistAffinities,
                            )
                        }
                        .thenByDescending { popularityTieBreakBucket(it.value) }
                        .thenByDescending { it.value.externalPopularityRank }
                        .thenBy { it.index },
                )
                .map { it.value }
        }

        return deduped.withIndex()
            .sortedWith(
                compareBy<IndexedValue<Track>> { isLongUnofficialCompilation(it.value, wantsLongForm) }
                    .thenBy { unrequestedVariantPenalty(it.value, requestedBucket) }
                    .thenByDescending { computeQueryIntentTier(queryTokens, it.value) }
                    .thenByDescending {
                        preserveVersionBucket &&
                            CoreSongTitleDeduplicator.detectVersionBucket(it.value.title) == requestedBucket
                    }
                    .thenByDescending { it.value.isOfficialMusic }
                    .thenByDescending { it.value.channelTrustTier.priorityRank }
                    .thenByDescending {
                        userPersonalizationBucket(
                            track = it.value,
                            likedTrackIds = likedTrackIds,
                            playedTrackIds = playedTrackIds,
                            normalizedArtistAffinities = normalizedArtistAffinities,
                        )
                    }
                    .thenByDescending { popularityTieBreakBucket(it.value) }
                    .thenByDescending { it.value.externalPopularityRank }
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    private fun userPersonalizationBucket(
        track: Track,
        likedTrackIds: Set<String>,
        playedTrackIds: Set<String>,
        normalizedArtistAffinities: Map<String, Double>,
    ): Int {
        if (track.id in likedTrackIds) return 3
        val normArtist = DomainTextNormalizer.normalizeArtist(track.artistName)
        val affinity = normalizedArtistAffinities[normArtist] ?: 0.0
        return when {
            track.id in playedTrackIds || affinity >= 0.5 -> 2
            affinity > 0.0 -> 1
            else -> 0
        }
    }

    private fun popularityTieBreakBucket(track: Track): Int {
        val viewBucket = when {
            track.viewCount >= 10_000_000L -> 3
            track.viewCount >= 1_000_000L -> 2
            track.viewCount >= 100_000L -> 1
            else -> 0
        }
        val externalBucket = when {
            track.externalPopularityRank >= 800_000 -> 4
            track.externalPopularityRank >= 600_000 -> 3
            track.externalPopularityRank >= 400_000 -> 2
            track.externalPopularityRank >= 200_000 -> 1
            else -> 0
        }
        return maxOf(viewBucket, externalBucket)
    }

    /**
     * Checks whether EVERY query token strictly appears in [track]'s normalized title, artist, or
     * channel WITHOUT edit-distance-1 forgiveness. Used by search UI to detect typos like
     * `"mognolia"` or `"tuls hati hati"` even when YouTube fuzzy-matched the result.
     */
    fun hasStrictTokenMatch(query: String, track: Track?): Boolean {
        if (track == null) return false
        val normalizedQuery = normalizeIndonesianQuery(query)
        if (normalizedQuery.isBlank()) return false
        val queryTokens = extractSearchTokens(query)
            .ifEmpty { normalizedQuery.split(" ").filter { it.isNotBlank() }.distinct() }
        if (queryTokens.isEmpty()) return false

        val rawHaystack = buildString {
            append(track.title)
            append(' ')
            append(track.artistName)
            append(' ')
            append(track.channelName)
        }
        val haystack = normalizeIndonesianQuery(rawHaystack)
        if (haystack.isBlank()) return false
        val haystackTokens = haystack.split(" ").filter { it.isNotBlank() }.toSet()
        val haystackCompact = haystack.replace(" ", "")
        val queryCompact = queryTokens.joinToString("")

        if (queryCompact.length >= 6 && haystackCompact.contains(queryCompact)) {
            return true
        }

        return queryTokens.all { token ->
            token in haystackTokens ||
                (token.length >= 3 && haystackTokens.any { ht -> ht.startsWith(token) }) ||
                (token.length >= 4 && haystack.contains(token)) ||
                (token.length >= 4 && haystackCompact.contains(token))
        }
    }

    /**
     * Checks how many tracks in [candidates] achieve a strong full-intent match for [query].
     */
    fun countFullIntentMatches(query: String, candidates: List<Track>): Int {
        val queryTokens = extractSearchTokens(query)
        if (queryTokens.isEmpty()) return candidates.size
        return candidates.count { computeQueryIntentTier(queryTokens, it) >= INTENT_TIER_FULL }
    }

    /**
     * Checks how many OFFICIAL tracks in [candidates] achieve a full-intent match for [query].
     * Used by `YouTubeSearchService` so standard song queries with an exact Official studio hit
     * skip unnecessary `VIDEOS` blending (preventing fan-cover/lyric clutter and 2x latency).
     */
    fun countOfficialFullIntentMatches(query: String, candidates: List<Track>): Int {
        val queryTokens = extractSearchTokens(query)
        if (queryTokens.isEmpty()) return candidates.count { it.isOfficialMusic }
        return candidates.count { it.isOfficialMusic && computeQueryIntentTier(queryTokens, it) >= INTENT_TIER_FULL }
    }

    internal fun computeQueryIntentTier(queryTokens: List<String>, track: Track): Int {
        if (queryTokens.isEmpty()) return INTENT_TIER_PARTIAL
        val rawHaystack = buildString {
            append(track.title)
            append(' ')
            append(track.artistName)
            append(' ')
            append(track.channelName)
            append(' ')
            append(track.albumName)
        }
        val haystack = normalizeIndonesianQuery(rawHaystack)
        val haystackTokens = haystack.split(" ").filter { it.isNotBlank() }.toSet()
        val haystackCompact = haystack.replace(" ", "")
        val queryCompact = queryTokens.joinToString("")

        if (queryCompact.length >= 6 && haystackCompact.contains(queryCompact)) {
            return INTENT_TIER_FULL
        }

        val matched = queryTokens.count { token ->
            token in haystackTokens ||
                (token.length >= 3 && haystackTokens.any { ht -> ht.startsWith(token) }) ||
                (token.length >= 4 && haystack.contains(token)) ||
                (token.length >= 4 && haystackCompact.contains(token)) ||
                (token.length >= 4 && haystackTokens.any { ht -> ht.length >= 4 && DomainTextNormalizer.isWithinEditDistanceOne(token, ht) })
        }
        val ratio = matched.toDouble() / queryTokens.size.toDouble()
        return when {
            matched == queryTokens.size || ratio >= 0.85 -> INTENT_TIER_FULL
            ratio >= 0.45 -> INTENT_TIER_PARTIAL
            else -> INTENT_TIER_WEAK
        }
    }

    private fun unrequestedVariantPenalty(
        track: Track,
        requestedBucket: CoreSongTitleDeduplicator.TrackVersionBucket,
    ): Int {
        if (requestedBucket != CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO) return 0
        return when (CoreSongTitleDeduplicator.detectVersionBucket(track.title)) {
            CoreSongTitleDeduplicator.TrackVersionBucket.SPED_UP_SLOWED,
            CoreSongTitleDeduplicator.TrackVersionBucket.KARAOKE_INSTRUMENTAL,
            -> 2
            CoreSongTitleDeduplicator.TrackVersionBucket.REMIX -> if (track.isOfficialMusic) 0 else 1
            else -> 0
        }
    }

    private fun hasLongFormQueryIntent(query: String): Boolean {
        val normalized = normalizeIndonesianQuery(query)
        if (normalized.isEmpty()) return false
        if (LONG_FORM_INTENT_PHRASES.any { phrase -> normalized.contains(phrase) }) {
            return true
        }
        val tokens = normalized.split(" ").filter { it.isNotBlank() }
        return tokens.any { it in LONG_FORM_INTENT_TOKENS }
    }

    private fun isLongUnofficialCompilation(track: Track, wantsLongForm: Boolean): Boolean =
        !wantsLongForm && !track.isOfficialMusic && track.durationSec > LONG_UNOFFICIAL_DURATION_THRESHOLD_SEC

    private fun extractSearchTokens(query: String): List<String> = normalizeIndonesianQuery(query)
        .split(" ")
        .filter { it.length >= 2 && it !in SEARCH_STOP_WORDS }
        .distinct()

    /**
     * Collapses non-official lyric/reupload videos (e.g. `"Hati-Hati di Jalan - Tulus | Lirik Lagu"`
     * uploaded by `"Indolirik"`) into an already-present Official studio track of the SAME song and
     * SAME artist, regardless of `"Song - Artist"` vs `"Artist - Song"` ordering, while preserving
     * genuine covers by different artists (e.g. `"All I Ask — Bruno Mars"` vs `"All I Ask — Adele"`).
     */
    private fun collapseFanReuploadsIntoOfficial(
        tracks: List<Track>,
        requestedBucket: CoreSongTitleDeduplicator.TrackVersionBucket,
    ): List<Track> {
        if (tracks.size <= 1) return tracks
        val officialPairs = tracks
            .filter { it.isOfficialMusic }
            .mapNotNull { official ->
                val core = CoreSongTitleDeduplicator.extractCoreSongTitle(official)
                val artist = CoreSongTitleDeduplicator.normalizeArtist(official.artistName)
                if (core.length >= 3 && artist.length >= 2) core to artist else null
            }
        if (officialPairs.isEmpty()) return tracks

        return tracks.filterNot { candidate ->
            if (candidate.isOfficialMusic) return@filterNot false
            if (requestedBucket != CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO &&
                CoreSongTitleDeduplicator.detectVersionBucket(candidate.title) == requestedBucket
            ) {
                return@filterNot false
            }
            val normTitle = normalizeIndonesianQuery(candidate.title)
            val normTitleCompact = normTitle.replace(" ", "")
            val hasUnofficialMarker = OfficialChannelClassifier.hasUnofficialSignal(
                title = candidate.title,
                channelOrArtist = candidate.channelName.ifBlank { candidate.artistName },
            )
            if (!hasUnofficialMarker) return@filterNot false
            officialPairs.any { (officialCore, officialArtist) ->
                val coreCompact = officialCore.replace(" ", "")
                val artistCompact = officialArtist.replace(" ", "")
                (normTitle.contains(officialCore) || normTitleCompact.contains(coreCompact)) &&
                    (normTitle.contains(officialArtist) || normTitleCompact.contains(artistCompact))
            }
        }
    }

    private fun deduplicatePreferringOfficial(
        tracks: List<Track>,
        likedTrackIds: Set<String>,
        requestedBucket: CoreSongTitleDeduplicator.TrackVersionBucket =
            CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO,
        keySelector: (Track) -> String,
    ): List<Track> {
        val chosenByKey = LinkedHashMap<String, Track>(tracks.size)
        for (track in tracks) {
            val key = keySelector(track)
            val existing = chosenByKey[key]
            if (existing == null || isPreferredOver(track, existing, likedTrackIds, requestedBucket)) {
                chosenByKey[key] = track
            }
        }
        return chosenByKey.values.toList()
    }

    private fun isPreferredOver(
        candidate: Track,
        existing: Track,
        likedTrackIds: Set<String>,
        requestedBucket: CoreSongTitleDeduplicator.TrackVersionBucket =
            CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO,
    ): Boolean {
        val candPenalty = unrequestedVariantPenalty(candidate, requestedBucket)
        val existingPenalty = unrequestedVariantPenalty(existing, requestedBucket)
        if (candPenalty != existingPenalty) {
            return candPenalty < existingPenalty
        }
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
