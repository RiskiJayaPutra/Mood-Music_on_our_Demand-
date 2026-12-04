package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Snapshot of the active user's local taste & feedback signals passed into [SpotifyStyleTrackRecommender].
 */
data class RecommendationContext(
    val seedTrack: Track,
    val queueTracks: List<Track> = emptyList(),
    val likedTracks: List<Track> = emptyList(),
    val historyTracks: List<Track> = emptyList(),
    val persistedAffinities: List<TrackAffinity> = emptyList(),
    val limit: Int = DEFAULT_RECOMMEND_LIMIT,
    val additionalSeeds: List<Track> = emptyList(),
    val excludedTracks: List<Track> = emptyList(),
) {
    companion object {
        const val DEFAULT_RECOMMEND_LIMIT = 5
    }
}

/**
 * Classification result of a single playback listening interval.
 */
data class PlaybackOutcomeEvaluation(
    val isPositivePlay: Boolean,
    val isEarlySkip: Boolean,
)

/**
 * Spotify-inspired hybrid on-device track recommender combining:
 * 1. Candidate co-occurrence ordering (crowdsourced related items from YouTube Music),
 * 2. Sequential session context (recent tracks, shared artist/style tokens, duration cohesion),
 * 3. Long-term taste profile (user Likes and Room playback history),
 * 4. Multi-armed bandit / RL real-time feedback (>= 30s positive reward vs < 30s early-skip penalty),
 * 5. Explore vs. exploit balance with artist spacing & duplicate-upload filtering.
 */
@Singleton
class SpotifyStyleTrackRecommender @Inject constructor() {

    private val lock = Any()

    private val recentSessionTracks = ArrayDeque<Track>()
    private val positiveArtistScores = mutableMapOf<String, Double>()
    private val positiveTokenScores = mutableMapOf<String, Double>()
    private val earlySkippedTrackIds = mutableSetOf<String>()
    private val earlySkippedArtistCounts = mutableMapOf<String, Int>()
    private var positivePlayCounter: Int = 0

    /**
     * Records a track start/session entry without counting it as positive engagement yet.
     */
    fun recordTrackImpression(track: Track) {
        synchronized(lock) {
            if (recentSessionTracks.lastOrNull()?.id != track.id) {
                recentSessionTracks.addLast(track)
                while (recentSessionTracks.size > MAX_SESSION_MEMORY) {
                    recentSessionTracks.removeFirst()
                }
            }
        }
    }

    /**
     * Evaluates listening engagement when leaving or staying on a track (Spotify's 30s rule):
     * - Listening >= 30s (or >= 60% of a short track) reinforces the artist and vibe tokens.
     * - Manual early skip (< 30s and < 50% of a track > 40s) penalizes the track and artist.
     */
    fun recordPlaybackOutcome(
        track: Track,
        playedDurationMs: Long,
        wasManualSkip: Boolean,
    ): PlaybackOutcomeEvaluation {
        val safePlayedMs = playedDurationMs.coerceAtLeast(0L)
        val durationMs = track.durationSec.coerceAtLeast(0) * 1000L
        val artistKey = normalizeArtist(track.artistName)

        val reachedPositiveThreshold = safePlayedMs >= POSITIVE_LISTEN_THRESHOLD_MS ||
            (durationMs in 1L until SHORT_TRACK_DURATION_MS && safePlayedMs >= (durationMs * 0.6).toLong())
        val isEarlySkip = !reachedPositiveThreshold &&
            wasManualSkip &&
            (durationMs == 0L || (durationMs > MIN_SKIP_PENALTY_DURATION_MS && safePlayedMs < durationMs / 2))

        synchronized(lock) {
            recordTrackImpression(track)

            if (reachedPositiveThreshold) {
                positivePlayCounter += 1
                if (artistKey.isNotEmpty()) {
                    positiveArtistScores[artistKey] =
                        ((positiveArtistScores[artistKey] ?: 0.0) + 1.0).coerceAtMost(MAX_POSITIVE_ARTIST_WEIGHT)
                }
                extractStyleTokens(track).forEach { token ->
                    positiveTokenScores[token] =
                        ((positiveTokenScores[token] ?: 0.0) + 0.5).coerceAtMost(MAX_POSITIVE_TOKEN_WEIGHT)
                }
                earlySkippedArtistCounts[artistKey]?.let { count ->
                    if (count <= 1) {
                        earlySkippedArtistCounts.remove(artistKey)
                    } else {
                        earlySkippedArtistCounts[artistKey] = count - 1
                    }
                }
            } else if (isEarlySkip) {
                earlySkippedTrackIds += track.id
                if (artistKey.isNotEmpty()) {
                    earlySkippedArtistCounts[artistKey] =
                        ((earlySkippedArtistCounts[artistKey] ?: 0) + 1).coerceAtMost(MAX_SKIP_COUNT)
                    positiveArtistScores[artistKey]?.let { current ->
                        val decayed = current - 0.8
                        if (decayed <= 0.0) positiveArtistScores.remove(artistKey)
                        else positiveArtistScores[artistKey] = decayed
                    }
                }
            }
        }
        return PlaybackOutcomeEvaluation(
            isPositivePlay = reachedPositiveThreshold,
            isEarlySkip = isEarlySkip,
        )
    }

    /**
     * Clears per-session reinforcement signals (e.g., on user logout).
     */
    fun resetSession() {
        synchronized(lock) {
            recentSessionTracks.clear()
            positiveArtistScores.clear()
            positiveTokenScores.clear()
            earlySkippedTrackIds.clear()
            earlySkippedArtistCounts.clear()
            positivePlayCounter = 0
        }
    }

    /**
     * Filters, scores, and diversity-spaces [candidates] for the next tracks after [RecommendationContext.seedTrack].
     */
    fun recommendNext(
        context: RecommendationContext,
        candidates: List<Track>,
    ): List<Track> {
        if (candidates.isEmpty() || context.limit <= 0) return emptyList()

        val stateSnapshot = synchronized(lock) {
            SessionStateSnapshot(
                recentTracks = recentSessionTracks.toList(),
                positiveArtists = positiveArtistScores.toMap(),
                positiveTokens = positiveTokenScores.toMap(),
                skippedIds = earlySkippedTrackIds.toSet(),
                skippedArtists = earlySkippedArtistCounts.toMap(),
                playCount = positivePlayCounter,
            )
        }

        val persistedPositiveArtists = mutableMapOf<String, Int>()
        val persistedSkippedArtists = mutableMapOf<String, Int>()
        val persistedDislikedTrackIds = mutableSetOf<String>()
        context.persistedAffinities.forEach { affinity ->
            val artistKey = normalizeArtist(affinity.track.artistName)
            val netPositive = (affinity.positivePlayCount - affinity.earlySkipCount).coerceAtLeast(0)
            val netSkips = (affinity.earlySkipCount - affinity.positivePlayCount).coerceAtLeast(0)
            if (artistKey.isNotEmpty()) {
                if (netPositive > 0) {
                    persistedPositiveArtists[artistKey] =
                        ((persistedPositiveArtists[artistKey] ?: 0) + netPositive).coerceAtMost(6)
                }
                if (netSkips > 0) {
                    persistedSkippedArtists[artistKey] =
                        ((persistedSkippedArtists[artistKey] ?: 0) + netSkips).coerceAtMost(MAX_SKIP_COUNT)
                }
            }
            if (affinity.earlySkipCount > affinity.positivePlayCount * 2) {
                persistedDislikedTrackIds += affinity.track.id
            }
        }

        val allSeeds = listOf(context.seedTrack) + context.additionalSeeds
        val excludedIds = buildSet {
            allSeeds.forEach { add(it.id) }
            context.queueTracks.forEach { add(it.id) }
            context.excludedTracks.forEach { add(it.id) }
            stateSnapshot.recentTracks.forEach { add(it.id) }
            addAll(stateSnapshot.skippedIds)
            addAll(persistedDislikedTrackIds)
        }
        val excludedNormalizedTitles = buildSet {
            allSeeds.forEach { add(normalizeSongSignature(it)) }
            context.queueTracks.forEach { add(normalizeSongSignature(it)) }
            context.excludedTracks.forEach { add(normalizeSongSignature(it)) }
            stateSnapshot.recentTracks.forEach { add(normalizeSongSignature(it)) }
        }

        val likedIds = context.likedTracks.map { it.id }.toSet()
        val likedArtistCounts = context.likedTracks
            .map { normalizeArtist(it.artistName) }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
        val historyArtistCounts = context.historyTracks
            .take(HISTORY_LOOKBACK_LIMIT)
            .map { normalizeArtist(it.artistName) }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()

        val seedArtist = normalizeArtist(context.seedTrack.artistName)
        val recentArtistTail = (context.queueTracks.takeLast(3) + stateSnapshot.recentTracks.takeLast(3))
            .map { normalizeArtist(it.artistName) }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()

        val seedTokenSets = allSeeds.map { extractStyleTokens(it) }
        val allowLongMixes = allSeeds.any { it.durationSec > MAX_STANDARD_SONG_SEC }
        val exploreRound = stateSnapshot.playCount > 0 && stateSnapshot.playCount % EXPLORE_CADENCE == 0

        val scored = mutableListOf<Pair<Track, Double>>()
        val seenSignatures = HashSet<String>(excludedNormalizedTitles)
        val totalCandidates = candidates.size.coerceAtLeast(1)

        candidates.forEachIndexed { index, candidate ->
            if (candidate.id in excludedIds) return@forEachIndexed
            val sig = normalizeSongSignature(candidate)
            if (sig.isNotEmpty() && !seenSignatures.add(sig)) return@forEachIndexed

            val duration = candidate.durationSec
            if (duration in 1 until MIN_TRACK_DURATION_SEC) return@forEachIndexed
            if (!allowLongMixes && duration > MAX_STANDARD_SONG_SEC) return@forEachIndexed

            val artistKey = normalizeArtist(candidate.artistName)
            val candidateTokens = extractStyleTokens(candidate)

            // 1. Crowdsourced co-occurrence / related order score (0.0 .. 2.2)
            val coOccurrenceScore = 2.2 * (1.0 - (index.toDouble() / totalCandidates.coerceAtLeast(10)))

            // 2. Sequential session & content continuity across ALL active seeds (0.0 .. 2.2)
            val bestSeedOverlap = if (candidateTokens.isNotEmpty()) {
                seedTokenSets.maxOfOrNull { tokens ->
                    if (tokens.isEmpty()) 0 else tokens.intersect(candidateTokens).size
                } ?: 0
            } else {
                0
            }
            val seedTokenOverlap = bestSeedOverlap.coerceAtMost(3) * 0.45
            val durationCohesion = if (duration > 0) {
                allSeeds
                    .filter { it.durationSec > 0 }
                    .maxOfOrNull { seed ->
                        val diffRatio = abs(duration - seed.durationSec).toDouble() /
                            seed.durationSec.coerceAtLeast(1)
                        (1.0 - diffRatio.coerceIn(0.0, 1.0)) * 0.5
                    }
                    ?: 0.25
            } else {
                0.25
            }
            val sessionTokenBonus = candidateTokens.sumOf { token ->
                stateSnapshot.positiveTokens[token] ?: 0.0
            }.coerceAtMost(1.2)

            // 3. Long-term taste profile: Likes, History & Persistent Positive Affinities
            val likedTrackBonus = if (candidate.id in likedIds) 0.9 else 0.0
            val likedArtistBonus = ((likedArtistCounts[artistKey] ?: 0) * 1.1).coerceAtMost(2.2)
            val historyArtistBonus = ((historyArtistCounts[artistKey] ?: 0) * 0.85).coerceAtMost(1.7)
            val persistedAffinityBonus = ((persistedPositiveArtists[artistKey] ?: 0) * 0.45).coerceAtMost(1.8)

            // 4. Multi-armed bandit / RL real-time + persistent skip feedback
            val sessionPositiveArtistBonus = (stateSnapshot.positiveArtists[artistKey] ?: 0.0) * 0.7
            val combinedSkips = maxOf(
                stateSnapshot.skippedArtists[artistKey] ?: 0,
                persistedSkippedArtists[artistKey] ?: 0,
            )
            val earlySkipPenalty = combinedSkips * 2.2

            // 5. Anti-fatigue & Explore/Exploit
            val sameAsSeedPenalty = if (artistKey.isNotEmpty() && artistKey == seedArtist) 1.3 else 0.0
            val recentRepeatPenalty = ((recentArtistTail[artistKey] ?: 0) * 0.75).coerceAtMost(2.0)
            val isFreshArtist = artistKey.isNotEmpty() &&
                artistKey != seedArtist &&
                artistKey !in recentArtistTail &&
                combinedSkips == 0
            val exploreBonus = if (exploreRound && isFreshArtist) 0.75 else if (isFreshArtist) 0.25 else 0.0

            val totalScore = coOccurrenceScore +
                seedTokenOverlap +
                durationCohesion +
                sessionTokenBonus +
                likedTrackBonus +
                likedArtistBonus +
                historyArtistBonus +
                persistedAffinityBonus +
                sessionPositiveArtistBonus -
                earlySkipPenalty -
                sameAsSeedPenalty -
                recentRepeatPenalty +
                exploreBonus

            scored += candidate to totalScore
        }

        val sorted = scored.sortedByDescending { it.second }.map { it.first }
        return spaceByArtist(sorted = sorted, limit = context.limit, seedArtist = seedArtist)
    }

    /**
     * Ranks a user's "Sering Kamu Putar" (Heavy Rotation / On Repeat) tracks using only tracks
     * that reached positive listen engagement (>= 30s), weighted by frequency and recency decay.
     */
    fun rankFrequentlyPlayed(
        affinities: List<TrackAffinity>,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = HOME_FREQUENT_LIMIT,
    ): List<TrackAffinity> {
        if (affinities.isEmpty() || limit <= 0) return emptyList()
        return affinities
            .asSequence()
            .filter { it.positivePlayCount >= 1 && it.earlySkipCount <= it.positivePlayCount * 2 }
            .sortedByDescending { affinity ->
                val ageDays = ((nowMs - affinity.lastPlayedAt).coerceAtLeast(0L) / MILLIS_PER_DAY.toDouble())
                val recencyDecay = 1.0 / (1.0 + ageDays / 14.0)
                val listenDepthBonus = (affinity.totalListenMs / 180_000.0).coerceAtMost(4.0)
                val base = (affinity.positivePlayCount * 2.0 + listenDepthBonus - affinity.earlySkipCount * 1.5)
                    .coerceAtLeast(0.1)
                base * recencyDecay
            }
            .take(limit)
            .toList()
    }

    /**
     * Selects up to [limit] distinct-artist seed tracks from positive plays and liked tracks to power
     * "Mungkin Kamu Suka" Home discovery.
     */
    fun selectHomeSeedTracks(
        affinities: List<TrackAffinity>,
        likedTracks: List<Track>,
        historyTracks: List<Track> = emptyList(),
        limit: Int = HOME_SEED_LIMIT,
    ): List<Track> {
        if (limit <= 0) return emptyList()
        val chosen = mutableListOf<Track>()
        val seenArtists = mutableSetOf<String>()
        val seenIds = mutableSetOf<String>()

        val orderedPool = buildList {
            addAll(rankFrequentlyPlayed(affinities, limit = 10).map { it.track })
            addAll(likedTracks)
            addAll(historyTracks)
        }

        for (track in orderedPool) {
            if (!seenIds.add(track.id)) continue
            val artistKey = normalizeArtist(track.artistName)
            if (artistKey.isNotEmpty() && !seenArtists.add(artistKey)) continue
            chosen += track
            if (chosen.size >= limit) break
        }
        return chosen
    }

    /**
     * Ranks "Mungkin Kamu Suka" candidates gathered from [seeds], excluding tracks already in
     * [frequentTracks] or [seeds] so Home discovery surfaces fresh tracks tailored to user taste.
     */
    fun recommendForHomeDiscovery(
        seeds: List<Track>,
        candidates: List<Track>,
        affinities: List<TrackAffinity>,
        likedTracks: List<Track>,
        historyTracks: List<Track>,
        frequentTracks: List<Track> = emptyList(),
        limit: Int = HOME_DISCOVERY_LIMIT,
    ): List<Track> {
        val primarySeed = seeds.firstOrNull() ?: return emptyList()
        return recommendNext(
            context = RecommendationContext(
                seedTrack = primarySeed,
                additionalSeeds = seeds.drop(1),
                queueTracks = emptyList(),
                excludedTracks = seeds + frequentTracks,
                likedTracks = likedTracks,
                historyTracks = historyTracks,
                persistedAffinities = affinities,
                limit = limit,
            ),
            candidates = candidates,
        )
    }

    private fun spaceByArtist(
        sorted: List<Track>,
        limit: Int,
        seedArtist: String,
    ): List<Track> {
        if (sorted.size <= 1) return sorted.take(limit)

        val remaining = sorted.toMutableList()
        val selected = mutableListOf<Track>()
        var lastArtist = seedArtist

        while (selected.size < limit && remaining.isNotEmpty()) {
            val nextIdx = remaining.indexOfFirst { track ->
                val artist = normalizeArtist(track.artistName)
                artist.isEmpty() || artist != lastArtist
            }
            val chosenIdx = if (nextIdx >= 0) nextIdx else 0
            val chosen = remaining.removeAt(chosenIdx)
            selected += chosen
            lastArtist = normalizeArtist(chosen.artistName)
        }
        return selected
    }

    private fun normalizeArtist(artist: String): String =
        artist.lowercase(Locale.ROOT)
            .replace(TOPIC_SUFFIX_REGEX, "")
            .replace(NON_ALNUM_REGEX, " ")
            .trim()

    private fun normalizeSongSignature(track: Track): String {
        val cleanTitle = track.title.lowercase(Locale.ROOT)
            .replace(BRACKETED_NOISE_REGEX, " ")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        val cleanArtist = normalizeArtist(track.artistName)
        return if (cleanTitle.isEmpty()) track.id else "$cleanTitle|$cleanArtist"
    }

    private fun extractStyleTokens(track: Track): Set<String> {
        val combined = "${track.title} ${track.artistName}".lowercase(Locale.ROOT)
        return combined.split(NON_ALNUM_REGEX)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()
    }

    private data class SessionStateSnapshot(
        val recentTracks: List<Track>,
        val positiveArtists: Map<String, Double>,
        val positiveTokens: Map<String, Double>,
        val skippedIds: Set<String>,
        val skippedArtists: Map<String, Int>,
        val playCount: Int,
    )

    companion object {
        const val POSITIVE_LISTEN_THRESHOLD_MS = 30_000L
        private const val SHORT_TRACK_DURATION_MS = 45_000L
        private const val MIN_SKIP_PENALTY_DURATION_MS = 40_000L
        private const val MIN_TRACK_DURATION_SEC = 30
        private const val MAX_STANDARD_SONG_SEC = 720
        private const val MAX_SESSION_MEMORY = 25
        private const val HISTORY_LOOKBACK_LIMIT = 40
        private const val EXPLORE_CADENCE = 4
        private const val MAX_POSITIVE_ARTIST_WEIGHT = 4.0
        private const val MAX_POSITIVE_TOKEN_WEIGHT = 2.0
        private const val MAX_SKIP_COUNT = 3
        private const val HOME_FREQUENT_LIMIT = 10
        private const val HOME_SEED_LIMIT = 3
        private const val HOME_DISCOVERY_LIMIT = 10
        private const val MILLIS_PER_DAY = 86_400_000L

        private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
        private val BRACKETED_NOISE_REGEX = Regex("\\([^)]*\\)|\\[[^\\]]*\\]")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val STOP_WORDS = setOf(
            "official", "video", "audio", "lyrics", "lyric", "music", "hd", "hq",
            "feat", "ft", "the", "and", "with", "for", "from", "you", "your",
            "version", "edit", "topic", "vevo", "mv", "visualizer",
        )
    }
}
