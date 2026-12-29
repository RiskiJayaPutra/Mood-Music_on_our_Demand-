package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UpNextTuning
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.policy.DomainTextNormalizer
import com.mood.app.domain.policy.TrackVisibilityPolicy
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random

/**
 * Source provenance of a candidate track so genuine YouTube co-occurrence (`relatedItems`)
 * and collaborative artist-graph lookups are weighted above secondary search fill.
 */
enum class CandidateProvenance(val coOccurrenceWeight: Double) {
    TASTE_INTERSECTION_HIT(2.65),
    RADIO_MIX(2.6),
    RELATED_ARTIST_GRAPH(2.5),
    DIRECT_RELATED(2.4),
    HOP2_RELATED(1.7),
    CONTEXTUAL_SEARCH(1.0),
    CATALOG(0.8),
}

/**
 * Per-track session playback signal for tiered real-time reinforcement/skip weighting.
 */
data class SessionTrackSignal(
    val track: Track,
    val playedDurationMs: Long,
    val wasManualSkip: Boolean,
    val fastSkip: Boolean = wasManualSkip && playedDurationMs < SpotifyStyleTrackRecommender.FAST_SKIP_THRESHOLD_MS,
)

/**
 * Snapshot of the active user's local taste, timing, & exploration controls passed into
 * [SpotifyStyleTrackRecommender].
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
    val nowMs: Long = System.currentTimeMillis(),
    val diversityTemperature: Double = 0.0,
    val diversitySeed: Long? = null,
    val strictNonOfficialLikedOnly: Boolean = true,
    val candidateProvenance: Map<String, CandidateProvenance> = emptyMap(),
    val candidateSourceRank: Map<String, Int> = emptyMap(),
    val blockedTrackIds: Set<String> = emptySet(),
    val blockedArtists: Set<String> = emptySet(),
    val sessionSignals: List<SessionTrackSignal> = emptyList(),
    val seedMetadata: EnrichedTrackMetadata? = null,
    val timeZoneId: ZoneId = ZoneId.systemDefault(),
    val upNextTuning: UpNextTuning = UpNextTuning.BALANCED,
) {
    companion object {
        const val DEFAULT_RECOMMEND_LIMIT = 5
        const val DEFAULT_LIVE_TEMPERATURE = 0.72
    }
}

/**
 * Classification result of a single playback listening interval.
 */
data class PlaybackOutcomeEvaluation(
    val isPositivePlay: Boolean,
    val isEarlySkip: Boolean,
    val isFastSkip: Boolean = false,
)

/**
 * Context-first hybrid on-device track recommender (`v3.5.0`) combining:
 * 1. Crowdsourced co-occurrence ordering (YouTube Music related items),
 * 2. Deep track context continuity (Mood/Vibe, Release Era e.g. Covid 2020-2021, Language, Style),
 * 3. Cross-session 6h/24h cooldown & heavy-rotation fatigue penalty (prevents echo chamber),
 * 4. Capped long-term taste tie-breaker (Likes/History capped at <= 1.6 so they never hijack vibe),
 * 5. Multi-armed bandit / RL real-time feedback (>= 30s reward, < 30s skip penalty, & 2-skip Pivot),
 * 6. Controlled temperature softmax sampling + strict artist spacing.
 */
@Singleton
class SpotifyStyleTrackRecommender @Inject constructor() {

    private val lock = Any()

    private val recentSessionTracks = ArrayDeque<Track>()
    private val recentPositiveTracks = ArrayDeque<Track>()
    private val positiveArtistScores = mutableMapOf<String, Double>()
    private val positiveTokenScores = mutableMapOf<String, Double>()
    private val earlySkippedTrackIds = mutableSetOf<String>()
    private val earlySkippedArtistCounts = mutableMapOf<String, Int>()
    private val earlySkippedArtistPenalties = mutableMapOf<String, Double>()
    private val recentSkipPivotTokens = mutableSetOf<String>()
    private var consecutiveEarlySkips: Int = 0
    private var consecutiveExploreSkips: Int = 0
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
     * Evaluates listening engagement when leaving or staying on a track (30s rule):
     * - Listening >= 30s (or >= 60% of a short track) reinforces vibe & resets skip-pivot.
     * - Manual early skip (< 30s and < 50% of a track > 40s) penalizes the track/artist and
     *   increments [consecutiveEarlySkips] to trigger Skip-Pivot diversification after 2 skips.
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
        val isFastSkip = isEarlySkip && safePlayedMs < FAST_SKIP_THRESHOLD_MS

        synchronized(lock) {
            recordTrackImpression(track)

            if (reachedPositiveThreshold) {
                positivePlayCounter += 1
                consecutiveEarlySkips = 0
                consecutiveExploreSkips = 0
                recentSkipPivotTokens.clear()
                recentPositiveTracks.removeAll { it.id == track.id }
                recentPositiveTracks.addLast(track)
                while (recentPositiveTracks.size > MAX_POSITIVE_TRAJECTORY_MEMORY) {
                    recentPositiveTracks.removeFirst()
                }
                if (artistKey.isNotEmpty()) {
                    positiveArtistScores[artistKey] =
                        ((positiveArtistScores[artistKey] ?: 0.0) + 0.85).coerceAtMost(MAX_POSITIVE_ARTIST_WEIGHT)
                }
                extractStyleTokens(track).forEach { token ->
                    positiveTokenScores[token] =
                        ((positiveTokenScores[token] ?: 0.0) + 0.4).coerceAtMost(MAX_POSITIVE_TOKEN_WEIGHT)
                }
                earlySkippedArtistCounts[artistKey]?.let { count ->
                    if (count <= 1) {
                        earlySkippedArtistCounts.remove(artistKey)
                    } else {
                        earlySkippedArtistCounts[artistKey] = count - 1
                    }
                }
                earlySkippedArtistPenalties[artistKey]?.let { penalty ->
                    val reduced = penalty - MILD_EARLY_SKIP_PENALTY
                    if (reduced <= 0.0) {
                        earlySkippedArtistPenalties.remove(artistKey)
                    } else {
                        earlySkippedArtistPenalties[artistKey] = reduced
                    }
                }
            } else if (isEarlySkip) {
                earlySkippedTrackIds += track.id
                consecutiveEarlySkips += 1
                if (artistKey.isEmpty() || (positiveArtistScores[artistKey] ?: 0.0) <= 0.0) {
                    consecutiveExploreSkips += 1
                }
                recentSkipPivotTokens += extractStyleTokens(track)
                if (recentSkipPivotTokens.size > 24) {
                    val trimmed = recentSkipPivotTokens.toList().takeLast(16)
                    recentSkipPivotTokens.clear()
                    recentSkipPivotTokens.addAll(trimmed)
                }
                if (artistKey.isNotEmpty()) {
                    val penaltyStep = tieredSkipPenalty(playedDurationMs = safePlayedMs, fastSkip = isFastSkip)
                    earlySkippedArtistCounts[artistKey] =
                        ((earlySkippedArtistCounts[artistKey] ?: 0) + 1).coerceAtMost(MAX_SKIP_COUNT)
                    earlySkippedArtistPenalties[artistKey] =
                        ((earlySkippedArtistPenalties[artistKey] ?: 0.0) + penaltyStep)
                            .coerceAtMost(MAX_SESSION_ARTIST_SKIP_PENALTY)
                    positiveArtistScores[artistKey]?.let { current ->
                        val decayed = current - 0.85
                        if (decayed <= 0.0) positiveArtistScores.remove(artistKey)
                        else positiveArtistScores[artistKey] = decayed
                    }
                }
            }
        }
        return PlaybackOutcomeEvaluation(
            isPositivePlay = reachedPositiveThreshold,
            isEarlySkip = isEarlySkip,
            isFastSkip = isFastSkip,
        )
    }

    /**
     * Returns `true` when the user has triggered 2+ consecutive early skips in the active session,
     * signaling [com.mood.app.media.controller.PlayerControllerManager] to evict the stale
     * auto-appended queue tail and fetch a fresh Skip-Pivot wave.
     */
    fun isSkipPivotActive(): Boolean = synchronized(lock) {
        consecutiveEarlySkips >= SKIP_PIVOT_THRESHOLD
    }

    /**
     * Returns the most recent tracks in this active session that achieved positive engagement
     * (`>= 30s`), newest first, so Autoplay can lock onto the user's real-time listening trajectory.
     */
    fun getRecentPositiveTrajectory(limit: Int = MAX_TRAJECTORY_SEEDS): List<Track> =
        synchronized(lock) {
            if (limit <= 0) emptyList() else recentPositiveTracks.toList().asReversed().take(limit)
        }

    /**
     * Clears per-session reinforcement signals (e.g., on user logout).
     */
    fun resetSession() {
        synchronized(lock) {
            recentSessionTracks.clear()
            recentPositiveTracks.clear()
            positiveArtistScores.clear()
            positiveTokenScores.clear()
            earlySkippedTrackIds.clear()
            earlySkippedArtistCounts.clear()
            earlySkippedArtistPenalties.clear()
            recentSkipPivotTokens.clear()
            consecutiveEarlySkips = 0
            consecutiveExploreSkips = 0
            positivePlayCounter = 0
        }
    }

    /**
     * Convenience alias for [recommendNext] allowing provenance, source rank, and block lists
     * to be passed either directly or inside [RecommendationContext].
     */
    fun rankNextTracks(
        context: RecommendationContext,
        candidates: List<Track>,
        candidateProvenance: Map<String, CandidateProvenance> = context.candidateProvenance,
        candidateSourceRank: Map<String, Int> = context.candidateSourceRank,
        blockedTrackIds: Set<String> = context.blockedTrackIds,
        blockedArtists: Set<String> = context.blockedArtists,
        upNextTuning: UpNextTuning = UpNextTuning.BALANCED,
    ): List<Track> = recommendNext(
        context = context,
        candidates = candidates,
        candidateProvenance = candidateProvenance,
        candidateSourceRank = candidateSourceRank,
        blockedTrackIds = blockedTrackIds,
        blockedArtists = blockedArtists,
        upNextTuning = if (upNextTuning != UpNextTuning.BALANCED) upNextTuning else context.upNextTuning,
    )

    /**
     * Filters, context-scores, samples with optional temperature diversity, and artist-spaces
     * [candidates] for the next tracks after [RecommendationContext.seedTrack].
     */
    fun recommendNext(
        context: RecommendationContext,
        candidates: List<Track>,
        candidateProvenance: Map<String, CandidateProvenance> = context.candidateProvenance,
        candidateSourceRank: Map<String, Int> = context.candidateSourceRank,
        blockedTrackIds: Set<String> = context.blockedTrackIds,
        blockedArtists: Set<String> = context.blockedArtists,
        upNextTuning: UpNextTuning = UpNextTuning.BALANCED,
    ): List<Track> {
        if (candidates.isEmpty() || context.limit <= 0) return emptyList()
        val effectiveUpNextTuning = if (upNextTuning != UpNextTuning.BALANCED) {
            upNextTuning
        } else {
            context.upNextTuning
        }

        val stateSnapshot = synchronized(lock) {
            SessionStateSnapshot(
                recentTracks = recentSessionTracks.toList(),
                recentPositiveTracks = recentPositiveTracks.toList(),
                positiveArtists = positiveArtistScores.toMap(),
                positiveTokens = positiveTokenScores.toMap(),
                skippedIds = earlySkippedTrackIds.toSet(),
                skippedArtists = earlySkippedArtistCounts.toMap(),
                skippedArtistPenalties = earlySkippedArtistPenalties.toMap(),
                skipPivotTokens = recentSkipPivotTokens.toSet(),
                consecutiveSkips = consecutiveEarlySkips,
                consecutiveExploreSkips = consecutiveExploreSkips,
                playCount = positivePlayCounter,
            )
        }

        val affinityByTrackId = HashMap<String, TrackAffinity>(context.persistedAffinities.size)
        val persistedPositiveArtists = mutableMapOf<String, Int>()
        val persistedSkippedArtists = mutableMapOf<String, Int>()
        val totalArtistPositives = mutableMapOf<String, Int>()
        val totalArtistSkips = mutableMapOf<String, Int>()
        val persistedDislikedTrackIds = mutableSetOf<String>()
        val hardCooldownTrackIds = mutableSetOf<String>()
        val currentTimeOfDayBucket = TimeOfDayRecommender(zoneId = context.timeZoneId)
            .bucketForTimestamp(context.nowMs)
        val artistBucketListenMs = mutableMapOf<String, Long>()
        val artistTotalBucketListenMs = mutableMapOf<String, Long>()

        context.persistedAffinities.forEach { affinity ->
            affinityByTrackId[affinity.track.id] = affinity
            val artistKey = normalizeArtist(affinity.track.artistName)
            if (artistKey.isNotEmpty()) {
                val positives = affinity.positivePlayCount.coerceAtLeast(0)
                val skips = affinity.earlySkipCount.coerceAtLeast(0)
                if (positives > 0) {
                    totalArtistPositives[artistKey] = (totalArtistPositives[artistKey] ?: 0) + positives
                }
                if (skips > 0) {
                    totalArtistSkips[artistKey] = (totalArtistSkips[artistKey] ?: 0) + skips
                }
                val perBucketSum = affinity.morningListenMs.coerceAtLeast(0L) +
                    affinity.afternoonListenMs.coerceAtLeast(0L) +
                    affinity.eveningListenMs.coerceAtLeast(0L) +
                    affinity.lateNightListenMs.coerceAtLeast(0L)
                if (perBucketSum > 0L) {
                    artistTotalBucketListenMs[artistKey] =
                        (artistTotalBucketListenMs[artistKey] ?: 0L) + perBucketSum
                    artistBucketListenMs[artistKey] =
                        (artistBucketListenMs[artistKey] ?: 0L) + listenMsForBucket(affinity, currentTimeOfDayBucket)
                }
            }
            if (affinity.earlySkipCount > affinity.positivePlayCount * 2) {
                persistedDislikedTrackIds += affinity.track.id
            }
            val ageMs = context.nowMs - affinity.lastPlayedAt
            if (affinity.lastPlayedAt > 0L && ageMs in 0L until COOLDOWN_HARD_MS) {
                hardCooldownTrackIds += affinity.track.id
            }
        }

        val allAffinityArtists = totalArtistPositives.keys + totalArtistSkips.keys
        allAffinityArtists.forEach { artistKey ->
            val totalPositives = totalArtistPositives[artistKey] ?: 0
            val totalSkips = totalArtistSkips[artistKey] ?: 0
            val netPositive = (totalPositives - totalSkips).coerceAtLeast(0).coerceAtMost(4)
            if (netPositive > 0) {
                persistedPositiveArtists[artistKey] = netPositive
            }
            val netSkips = (totalSkips - totalPositives).coerceAtLeast(0).coerceAtMost(MAX_SKIP_COUNT)
            if (netSkips > 0) {
                persistedSkippedArtists[artistKey] = netSkips
            }
        }

        val allSeeds = listOf(context.seedTrack) + context.additionalSeeds
        val primarySeedContext = TrackContextExtractor.extract(
            track = context.seedTrack,
            primaryGenreOverride = context.seedMetadata?.primaryGenre,
            releaseYearOverride = context.seedMetadata?.releaseYear,
        )
        val additionalSeedContexts = context.additionalSeeds.map { TrackContextExtractor.extract(it) }
        val seedContexts = listOf(primarySeedContext) + additionalSeedContexts
        val relatedGraphArtists = context.seedMetadata?.relatedArtists
            .orEmpty()
            .asSequence()
            .map(::normalizeArtist)
            .filter { it.isNotEmpty() }
            .toSet()
        val trajectoryTracks = (stateSnapshot.recentPositiveTracks +
            context.sessionSignals
                .filter { it.playedDurationMs >= POSITIVE_LISTEN_THRESHOLD_MS }
                .map { it.track })
            .distinctBy { it.id }
            .takeLast(MAX_TRAJECTORY_SEEDS)
        val trajectoryContexts = trajectoryTracks.map { TrackContextExtractor.extract(it) }
        val additionalSeedArtists = context.additionalSeeds
            .map { normalizeArtist(it.artistName) }
            .filter { it.isNotEmpty() }
            .toSet()
        val userLanguageProfile = TrackContextExtractor.buildUserLanguageProfile(
            likedTracks = context.likedTracks,
            persistedAffinities = context.persistedAffinities,
            historyTracks = context.historyTracks,
        )

        val contextSignalSkippedIds = mutableSetOf<String>()
        val contextSignalSkipPenalties = mutableMapOf<String, Double>()
        val contextSignalPositiveArtists = mutableMapOf<String, Double>()
        context.sessionSignals.forEach { signal ->
            val safePlayedMs = signal.playedDurationMs.coerceAtLeast(0L)
            val signalArtist = normalizeArtist(signal.track.artistName)
            if (safePlayedMs >= POSITIVE_LISTEN_THRESHOLD_MS) {
                if (signalArtist.isNotEmpty()) {
                    contextSignalPositiveArtists[signalArtist] =
                        ((contextSignalPositiveArtists[signalArtist] ?: 0.0) + 0.85)
                            .coerceAtMost(MAX_POSITIVE_ARTIST_WEIGHT)
                }
            } else if (signal.wasManualSkip) {
                contextSignalSkippedIds += signal.track.id
                if (signalArtist.isNotEmpty()) {
                    val isFast = signal.fastSkip || safePlayedMs < FAST_SKIP_THRESHOLD_MS
                    val penalty = tieredSkipPenalty(playedDurationMs = safePlayedMs, fastSkip = isFast)
                    contextSignalSkipPenalties[signalArtist] =
                        ((contextSignalSkipPenalties[signalArtist] ?: 0.0) + penalty)
                            .coerceAtMost(MAX_SESSION_ARTIST_SKIP_PENALTY)
                }
            }
        }

        val normalizedBlockedArtists = blockedArtists
            .asSequence()
            .map(::normalizeArtist)
            .filter { it.isNotEmpty() }
            .toSet()

        val hardExcludedIds = buildSet {
            allSeeds.forEach { add(it.id) }
            context.queueTracks.forEach { add(it.id) }
            context.excludedTracks.forEach { add(it.id) }
            stateSnapshot.recentTracks.forEach { add(it.id) }
            addAll(stateSnapshot.skippedIds)
            addAll(contextSignalSkippedIds)
            addAll(persistedDislikedTrackIds)
            addAll(blockedTrackIds)
        }
        val excludedNormalizedTitles = buildSet {
            allSeeds.forEach { add(normalizeSongSignature(it)) }
            context.queueTracks.forEach { add(normalizeSongSignature(it)) }
            context.excludedTracks.forEach { add(normalizeSongSignature(it)) }
            stateSnapshot.recentTracks.forEach { add(normalizeSongSignature(it)) }
        }
        val excludedCoreTitles = buildSet {
            allSeeds.forEach {
                CoreSongTitleDeduplicator.extractCoreSongTitle(it).takeIf { t -> t.length >= 2 }?.let(::add)
            }
            context.queueTracks.forEach {
                CoreSongTitleDeduplicator.extractCoreSongTitle(it).takeIf { t -> t.length >= 2 }?.let(::add)
            }
            context.excludedTracks.forEach {
                CoreSongTitleDeduplicator.extractCoreSongTitle(it).takeIf { t -> t.length >= 2 }?.let(::add)
            }
            stateSnapshot.recentTracks.forEach {
                CoreSongTitleDeduplicator.extractCoreSongTitle(it).takeIf { t -> t.length >= 2 }?.let(::add)
            }
            context.persistedAffinities.forEach { affinity ->
                if (affinity.track.id in hardCooldownTrackIds) {
                    CoreSongTitleDeduplicator.extractCoreSongTitle(affinity.track)
                        .takeIf { t -> t.length >= 2 }
                        ?.let(::add)
                }
            }
        }

        val likedIds = context.likedTracks.map { it.id }.toSet()
        val historyTrackIds = context.historyTracks.take(HISTORY_LOOKBACK_LIMIT).map { it.id }.toSet()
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
        val recentArtistTail = (context.queueTracks.takeLast(6) + stateSnapshot.recentTracks.takeLast(6))
            .distinctBy { it.id }
            .filterNot { it.id == context.seedTrack.id }
            .map { normalizeArtist(it.artistName) }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
        val recentSeedArtistTotal = (context.queueTracks.takeLast(6) + stateSnapshot.recentTracks.takeLast(6))
            .distinctBy { it.id }
            .count { normalizeArtist(it.artistName) == seedArtist && seedArtist.isNotEmpty() }

        val allowLongMixes = allSeeds.any { it.durationSec > MAX_STANDARD_SONG_SEC }
        val isSkipPivotActive = stateSnapshot.consecutiveSkips >= SKIP_PIVOT_THRESHOLD
        val effectiveExploreCadence = if (stateSnapshot.consecutiveExploreSkips >= SKIP_PIVOT_THRESHOLD) {
            REDUCED_EXPLORE_CADENCE
        } else {
            EXPLORE_CADENCE
        }
        val exploreRound = isSkipPivotActive ||
            (stateSnapshot.playCount > 0 && stateSnapshot.playCount % effectiveExploreCadence == 0)

        fun scorePool(enforceHardCooldown: Boolean): List<Pair<Track, Double>> {
            val scored = mutableListOf<Pair<Track, Double>>()
            val seenSignatures = HashSet<String>(excludedNormalizedTitles)
            val seenCoreTitleIndex = CoreSongTitleDeduplicator.MutableCoreTitleIndex(excludedCoreTitles)
            val totalCandidates = candidates.size.coerceAtLeast(1)

            // Prefer evaluating official tracks before non-official duplicates of the same core song
            val indexedCandidates = candidates.withIndex().sortedWith(
                compareByDescending<IndexedValue<Track>> { it.value.channelTrustTier.priorityRank }
                    .thenBy { it.index },
            )

            indexedCandidates.forEach { (index, candidate) ->
                if (candidate.id in hardExcludedIds) return@forEach
                if (enforceHardCooldown && candidate.id in hardCooldownTrackIds) return@forEach

                // Hard gate 1: Official-Channel First + Non-Official Liked-Only on all discovery/autoplay/radio
                if (!TrackVisibilityPolicy.isVisibleOnDiscovery(
                        track = candidate,
                        likedTrackIds = likedIds,
                        strictNonOfficialLikedOnly = context.strictNonOfficialLikedOnly,
                    )
                ) {
                    return@forEach
                }

                // Hard gate 2: Anti-same-song across different channels & within the same batch
                // (catches spacing/hyphenation, reversed "Song - Artist" on 3rd-party channels,
                // Jaccard >= 0.80, and Levenshtein <= 1 variants).
                if (seenCoreTitleIndex.matches(candidate)) {
                    return@forEach
                }
                val coreTitle = CoreSongTitleDeduplicator.extractCoreSongTitle(candidate)
                val sig = normalizeSongSignature(candidate)
                if (sig.isNotEmpty() && sig in seenSignatures) return@forEach

                val duration = candidate.durationSec
                if (duration in 1 until MIN_TRACK_DURATION_SEC) return@forEach
                if (!allowLongMixes && duration > MAX_STANDARD_SONG_SEC) return@forEach

                val artistKey = normalizeArtist(candidate.artistName)
                if (artistKey.isNotEmpty() && artistKey in normalizedBlockedArtists) return@forEach
                val candContext = TrackContextExtractor.extract(candidate)

                // 1. Crowdsourced co-occurrence / provenance-weighted score + Official Channel Priority
                val provenance = candidateProvenance[candidate.id]
                val coOccurrenceScore = if (provenance != null) {
                    val sourceRank = (candidateSourceRank[candidate.id] ?: index).coerceAtLeast(0)
                    provenance.coOccurrenceWeight * (1.0 - (sourceRank / PROVENANCE_RANK_DECAY_DIVISOR).coerceIn(0.0, 0.85))
                } else {
                    2.2 * (1.0 - (index.toDouble() / totalCandidates.coerceAtLeast(12)))
                }
                val officialPriorityBonus = when (candidate.channelTrustTier) {
                    ChannelTrustTier.OFFICIAL_ART_TRACK -> 1.25
                    ChannelTrustTier.OFFICIAL_CHANNEL -> 0.75
                    else -> 0.0
                }

                // 2. Context-First continuity: Mood/Vibe, Genre Family, Release Era, Adaptive Language Gate, Style
                val vibeScore = seedContexts.maxOf { seedCtx ->
                    TrackContextExtractor.vibeAffinityScore(seedCtx, candContext)
                }
                val genreScore = TrackContextExtractor.genreAffinityScore(
                    seed = primarySeedContext.genreFamily,
                    candidate = candContext.genreFamily,
                )
                val eraScore = seedContexts.maxOf { seedCtx ->
                    TrackContextExtractor.eraAffinityScore(seedCtx.era, candContext.era)
                }
                val isRelatedGraphArtist = artistKey.isNotEmpty() && artistKey in relatedGraphArtists
                val relatedArtistGraphBonus = if (isRelatedGraphArtist) RELATED_ARTIST_GRAPH_BONUS else 0.0
                val sameVibeOrArtist = vibeScore >= 0.65 ||
                    genreScore >= 0.45 ||
                    isRelatedGraphArtist ||
                    (artistKey.isNotEmpty() && (artistKey == seedArtist || artistKey in likedArtistCounts))
                val isStrongCoOccurrenceNeighbor = candidate.isOfficialMusic &&
                    (provenance == CandidateProvenance.TASTE_INTERSECTION_HIT ||
                        provenance == CandidateProvenance.RADIO_MIX ||
                        provenance == CandidateProvenance.RELATED_ARTIST_GRAPH ||
                        provenance == CandidateProvenance.DIRECT_RELATED)
                val languageDecision = TrackContextExtractor.evaluateLanguageCompatibility(
                    seedLanguage = primarySeedContext.language,
                    candidateLanguage = candContext.language,
                    userProfile = userLanguageProfile,
                    candidateViewCount = candidate.viewCount,
                    sameVibeOrArtist = sameVibeOrArtist,
                    isStrongCoOccurrenceNeighbor = isStrongCoOccurrenceNeighbor,
                )
                if (languageDecision == LanguageGateDecision.HARD_BLOCK && candidate.id !in likedIds) {
                    return@forEach
                }
                if (languageDecision == LanguageGateDecision.SOFT_PENALTY_UNKNOWN &&
                    candidate.id !in likedIds &&
                    candidate.viewCount in 1L until UNKNOWN_LANGUAGE_MIN_VIEWS &&
                    provenance != CandidateProvenance.TASTE_INTERSECTION_HIT &&
                    provenance != CandidateProvenance.RADIO_MIX &&
                    provenance != CandidateProvenance.RELATED_ARTIST_GRAPH &&
                    provenance != CandidateProvenance.DIRECT_RELATED
                ) {
                    return@forEach
                }
                val languageScore = when (languageDecision) {
                    LanguageGateDecision.ALLOW_MATCH -> 1.35
                    LanguageGateDecision.ALLOW_LEARNED_CROSSOVER -> if (vibeScore >= 0.65) 0.65 else 0.25
                    LanguageGateDecision.ALLOW_TRENDING_CROSSOVER -> -0.20
                    LanguageGateDecision.SOFT_PENALTY_UNKNOWN -> -1.6
                    LanguageGateDecision.HARD_BLOCK -> -2.8
                }
                val styleScore = TrackContextExtractor.styleAffinityScore(
                    seed = primarySeedContext.styleFlag,
                    candidate = candContext.styleFlag,
                )

                // 2b. Popularity / Credibility Floor (prevents obscure unknown uploads from leaking)
                val isFamiliarArtistOrLiked = candidate.id in likedIds ||
                    (artistKey.isNotEmpty() && (artistKey == seedArtist || artistKey in likedArtistCounts))
                val isObscureUnfamiliar = candidate.viewCount in 1L until OBSCURE_VIEW_THRESHOLD &&
                    !isFamiliarArtistOrLiked
                if (isObscureUnfamiliar &&
                    (provenance == CandidateProvenance.CONTEXTUAL_SEARCH ||
                        provenance == CandidateProvenance.CATALOG)
                ) {
                    return@forEach
                }
                val popularityScore = when {
                    candidate.viewCount <= 0L -> when {
                        candidate.externalPopularityRank >= DEEZER_MEGA_HIT_RANK -> 1.45
                        candidate.externalPopularityRank >= DEEZER_POPULAR_HIT_RANK -> 1.10
                        candidate.externalPopularityRank >= DEEZER_SOLID_HIT_RANK -> 0.65
                        candidate.externalPopularityRank > 0 -> 0.30
                        isStrongCoOccurrenceNeighbor -> ZERO_VIEW_RADIO_OFFICIAL_BONUS
                        !isFamiliarArtistOrLiked &&
                            (provenance == CandidateProvenance.CONTEXTUAL_SEARCH ||
                                provenance == CandidateProvenance.CATALOG) -> -ZERO_VIEW_UNVERIFIED_PENALTY
                        else -> 0.0
                    }
                    isObscureUnfamiliar -> -3.5
                    candidate.viewCount < LOW_CREDIBILITY_VIEW_THRESHOLD ->
                        if (isFamiliarArtistOrLiked) 0.0 else -1.0
                    candidate.viewCount < POPULAR_HIT_VIEW_THRESHOLD -> 0.45
                    candidate.viewCount < MAINSTREAM_HIT_VIEW_THRESHOLD -> 1.10
                    else -> 1.45
                }

                // 2c. Multi-Seed Taste Blend (A + B + C -> D): reward candidates bridging active seed + taste seeds
                val matchesPrimarySeedContext =
                    (languageDecision == LanguageGateDecision.ALLOW_MATCH ||
                        languageDecision == LanguageGateDecision.ALLOW_LEARNED_CROSSOVER) &&
                    (primarySeedContext.primaryVibe == null ||
                        TrackContextExtractor.vibeAffinityScore(primarySeedContext, candContext) >= 0.0)
                val matchesAdditionalTasteSeed = additionalSeedContexts.isNotEmpty() && (
                    additionalSeedContexts.any { extraCtx ->
                        TrackContextExtractor.vibeAffinityScore(extraCtx, candContext) >= 0.65 ||
                            extraCtx.tokens.intersect(candContext.tokens).isNotEmpty()
                    } || (artistKey.isNotEmpty() && artistKey in additionalSeedArtists)
                )
                val tasteIntersectionBonus = if (matchesPrimarySeedContext && matchesAdditionalTasteSeed) {
                    TASTE_INTERSECTION_BONUS
                } else {
                    0.0
                }

                // 2d. Session Trajectory Window: reward candidates aligned with the last 2-3 full (>=30s) listens
                val sessionTrajectoryBonus = if (trajectoryContexts.size >= 2) {
                    val alignedTrajectoryCount = trajectoryContexts.count { trajCtx ->
                        TrackContextExtractor.vibeAffinityScore(trajCtx, candContext) >= 0.65 ||
                            TrackContextExtractor.genreAffinityScore(trajCtx.genreFamily, candContext.genreFamily) >= 0.45 ||
                            TrackContextExtractor.eraAffinityScore(trajCtx.era, candContext.era) >= 0.85 ||
                            trajCtx.tokens.intersect(candContext.tokens).isNotEmpty()
                    }
                    when {
                        alignedTrajectoryCount >= 3 -> SESSION_TRAJECTORY_STRONG_BONUS
                        alignedTrajectoryCount == 2 -> SESSION_TRAJECTORY_MEDIUM_BONUS
                        else -> 0.0
                    }
                } else {
                    0.0
                }

                // 2e. Time-of-Day Personal & Contextual Affinity (uses persisted Room morning/afternoon/evening/lateNight ms)
                val timeOfDayPersonalBonus = computeTimeOfDayPersonalBonus(
                    trackAffinity = affinityByTrackId[candidate.id],
                    bucket = currentTimeOfDayBucket,
                    artistBucketMs = artistBucketListenMs[artistKey] ?: 0L,
                    artistTotalMs = artistTotalBucketListenMs[artistKey] ?: 0L,
                )
                val timeOfDayContextualBonus = if (primarySeedContext.primaryVibe == null) {
                    computeTimeOfDayVibeNudge(
                        bucket = currentTimeOfDayBucket,
                        candidateContext = candContext,
                    )
                } else {
                    0.0
                }

                val bestSeedTokenOverlap = if (candContext.tokens.isNotEmpty()) {
                    seedContexts.maxOfOrNull { seedCtx ->
                        if (seedCtx.tokens.isEmpty()) 0 else seedCtx.tokens.intersect(candContext.tokens).size
                    } ?: 0
                } else {
                    0
                }
                val seedTokenOverlap = bestSeedTokenOverlap.coerceAtMost(3) * 0.35
                val durationCohesion = if (duration > 0) {
                    allSeeds
                        .filter { it.durationSec > 0 }
                        .maxOfOrNull { seed ->
                            val diffRatio = abs(duration - seed.durationSec).toDouble() /
                                seed.durationSec.coerceAtLeast(1)
                            (1.0 - diffRatio.coerceIn(0.0, 1.0)) * 0.45
                        }
                        ?: 0.2
                } else {
                    0.2
                }
                val sessionTokenBonus = candContext.tokens.sumOf { token ->
                    stateSnapshot.positiveTokens[token] ?: 0.0
                }.coerceAtMost(0.8)

                // 3. Cross-session Cooldown, Heavy-Rotation Fatigue & Fresh Discovery Bonus
                val affinity = affinityByTrackId[candidate.id]
                val playCount = affinity?.positivePlayCount ?: 0
                val ageMs = if (affinity != null && affinity.lastPlayedAt > 0L) {
                    (context.nowMs - affinity.lastPlayedAt).coerceAtLeast(0L)
                } else {
                    Long.MAX_VALUE
                }
                val cooldownPenalty = when {
                    ageMs < COOLDOWN_HARD_MS -> 5.0
                    ageMs < COOLDOWN_SOFT_MS -> 2.2
                    else -> 0.0
                }
                val heavyRotationFatigue = if (playCount >= FATIGUE_PLAY_THRESHOLD) {
                    ((playCount - (FATIGUE_PLAY_THRESHOLD - 1)) * 0.55).coerceAtMost(MAX_FATIGUE_PENALTY)
                } else {
                    0.0
                }
                val isNeverPlayed = playCount == 0 && candidate.id !in historyTrackIds
                val isContextCompatible = vibeScore >= 0.0 && eraScore >= 0.0 && styleScore >= 0.0
                val meetsFreshViewFloor = candidate.viewCount == 0L ||
                    candidate.viewCount >= FRESH_DISCOVERY_MIN_VIEWS
                val freshDiscoveryBonus = if (isNeverPlayed &&
                    isContextCompatible &&
                    meetsFreshViewFloor &&
                    languageDecision != LanguageGateDecision.SOFT_PENALTY_UNKNOWN
                ) {
                    if (exploreRound) 1.65 else 1.25
                } else {
                    0.0
                }

                // 4. Personal Taste Soft-Nudge (STRICTLY CAPPED <= 1.6 so Likes/History never hijack vibe!)
                val likedTrackBonus = if (candidate.id in likedIds && heavyRotationFatigue == 0.0 && cooldownPenalty == 0.0) {
                    0.35
                } else {
                    0.0
                }
                val likedArtistBonus = ((likedArtistCounts[artistKey] ?: 0) * 0.85).coerceAtMost(1.15)
                val historyArtistBonus = ((historyArtistCounts[artistKey] ?: 0) * 0.6).coerceAtMost(0.9)
                val persistedArtistBonus = ((persistedPositiveArtists[artistKey] ?: 0) * 0.25).coerceAtMost(0.6)
                val personalTasteScore = (likedTrackBonus + likedArtistBonus + historyArtistBonus + persistedArtistBonus)
                    .coerceAtMost(MAX_PERSONAL_TASTE_BONUS)

                // 5. Real-time Bandit feedback (tiered fast vs mild skip penalties) + Skip-Pivot
                val sessionPositiveArtistBonus =
                    ((stateSnapshot.positiveArtists[artistKey] ?: 0.0) +
                        (contextSignalPositiveArtists[artistKey] ?: 0.0))
                        .coerceAtMost(MAX_POSITIVE_ARTIST_WEIGHT) * 0.65
                val sessionSkipPenalty =
                    ((stateSnapshot.skippedArtistPenalties[artistKey] ?: 0.0) +
                        (contextSignalSkipPenalties[artistKey] ?: 0.0))
                        .coerceAtMost(MAX_SESSION_ARTIST_SKIP_PENALTY)
                val persistedSkipPenalty = (persistedSkippedArtists[artistKey] ?: 0) * PERSISTED_SKIP_PENALTY
                val earlySkipPenalty = maxOf(sessionSkipPenalty, persistedSkipPenalty)
                val hasArtistSkips = (stateSnapshot.skippedArtists[artistKey] ?: 0) > 0 ||
                    (persistedSkippedArtists[artistKey] ?: 0) > 0 ||
                    earlySkipPenalty > 0.0
                val skipPivotPenalty = if (isSkipPivotActive && stateSnapshot.skipPivotTokens.isNotEmpty()) {
                    val overlap = candContext.tokens.intersect(stateSnapshot.skipPivotTokens).size
                    (overlap * 0.6).coerceAtMost(1.5)
                } else {
                    0.0
                }

                // 6. Anti-fatigue & Artist Freshness (allow popular hits by the same artist, spaced by 1+ other artist,
                //    but strongly break out if the seed artist already played >= 2 times recently).
                val sameAsSeedPenalty = when {
                    effectiveUpNextTuning == UpNextTuning.FOCUS_ARTIST -> 0.0
                    artistKey.isEmpty() || artistKey != seedArtist -> 0.0
                    recentSeedArtistTotal >= 3 -> 3.2
                    recentSeedArtistTotal == 2 -> 1.65
                    candidate.viewCount >= POPULAR_SAME_ARTIST_MIN_VIEWS ||
                        (candidate.viewCount == 0L && candidate.isOfficialMusic) -> 0.35
                    else -> 0.75
                }
                val recentRepeatPenalty = ((recentArtistTail[artistKey] ?: 0) * 0.95).coerceAtMost(2.4)
                val isFreshArtist = artistKey.isNotEmpty() &&
                    artistKey != seedArtist &&
                    artistKey !in recentArtistTail &&
                    !hasArtistSkips
                val freshArtistBonus = when {
                    isSkipPivotActive && isFreshArtist -> 0.95
                    exploreRound && isFreshArtist -> 0.75
                    isFreshArtist -> 0.3
                    else -> 0.0
                }
                val upNextTuningDelta = computeUpNextTuningDelta(
                    upNextTuning = effectiveUpNextTuning,
                    candidateContext = candContext,
                    artistKey = artistKey,
                    seedArtist = seedArtist,
                    isNeverPlayed = isNeverPlayed,
                    isAlreadyPlayed = playCount > 0 || candidate.id in historyTrackIds,
                )

                val totalScore = coOccurrenceScore +
                    officialPriorityBonus +
                    vibeScore +
                    genreScore +
                    eraScore +
                    relatedArtistGraphBonus +
                    languageScore +
                    styleScore +
                    popularityScore +
                    tasteIntersectionBonus +
                    sessionTrajectoryBonus +
                    timeOfDayPersonalBonus +
                    timeOfDayContextualBonus +
                    seedTokenOverlap +
                    durationCohesion +
                    sessionTokenBonus +
                    freshDiscoveryBonus +
                    personalTasteScore +
                    sessionPositiveArtistBonus +
                    freshArtistBonus +
                    upNextTuningDelta -
                    cooldownPenalty -
                    heavyRotationFatigue -
                    earlySkipPenalty -
                    skipPivotPenalty -
                    sameAsSeedPenalty -
                    recentRepeatPenalty

                if (coreTitle.length >= 2) seenCoreTitleIndex.addCoreTitle(coreTitle)
                if (sig.isNotEmpty()) seenSignatures.add(sig)
                scored += candidate to totalScore
            }
            return scored
        }

        // Enforce 6h hard cooldown first; fall back gracefully only if the entire candidate list was on cooldown.
        val scored = scorePool(enforceHardCooldown = true)
            .ifEmpty { scorePool(enforceHardCooldown = false) }
        if (scored.isEmpty()) return emptyList()

        val effectiveTemperature = if (context.diversityTemperature > 0.0) {
            (context.diversityTemperature + if (isSkipPivotActive) 0.35 else 0.0).coerceAtMost(1.35)
        } else {
            0.0
        }

        // Pre-cap every artist to MAX_PER_ARTIST_IN_BATCH BEFORE sampling top-K so a dominant
        // artist (e.g. 20 One Direction tracks in RDAMVM) can never fill all SAMPLING_TOP_K slots
        // and crowd out other artists before spaceByArtist() interleaves them.
        val sortedAllDesc = scored.sortedByDescending { it.second }
        val preCappedCounts = mutableMapOf<String, Int>()
        val artistDiverseScored = sortedAllDesc.filter { (track, _) ->
            val artist = normalizeArtist(track.artistName)
            if (artist.isEmpty()) {
                true
            } else {
                val maxPerArtist = if (effectiveUpNextTuning == UpNextTuning.FOCUS_ARTIST &&
                    seedArtist.isNotEmpty() &&
                    artist == seedArtist
                ) {
                    FOCUS_ARTIST_MAX_PER_BATCH
                } else {
                    MAX_PER_ARTIST_IN_BATCH
                }
                val count = preCappedCounts[artist] ?: 0
                if (count < maxPerArtist) {
                    preCappedCounts[artist] = count + 1
                    true
                } else {
                    false
                }
            }
        }

        val ordered = if (effectiveTemperature > 0.0 && artistDiverseScored.size > 1) {
            sampleTopKWithTemperature(
                scored = artistDiverseScored,
                limit = (context.limit * 3).coerceAtMost(artistDiverseScored.size),
                temperature = effectiveTemperature,
                random = context.diversitySeed?.let { Random(it) } ?: Random.Default,
            )
        } else {
            artistDiverseScored.map { it.first }
        }

        val spaced = spaceByArtist(
            sorted = ordered,
            limit = context.limit,
            seedArtist = seedArtist,
            upNextTuning = effectiveUpNextTuning,
        )
        if (context.limit < 4 || spaced.size < 4 || effectiveUpNextTuning == UpNextTuning.FOCUS_ARTIST) return spaced

        // 5-Slot Anti-Boring Discovery Pacing: ensure at least 2 slots in a 4-5 track wave
        // (or 4 out of 5 in UpNextTuning.DISCOVERY) surface unplayed hits when available in the
        // eligible pool, without breaking artist spacing.
        val knownPlayedOrLikedIds = HashSet<String>(historyTrackIds.size + likedIds.size + affinityByTrackId.size).apply {
            addAll(historyTrackIds)
            addAll(likedIds)
            affinityByTrackId.forEach { (id, aff) ->
                if (aff.positivePlayCount > 0) add(id)
            }
        }
        val unplayedAlreadyInBatch = spaced.count { it.id !in knownPlayedOrLikedIds }
        val targetUnplayed = if (effectiveUpNextTuning == UpNextTuning.DISCOVERY) {
            minOf(DISCOVERY_TARGET_UNPLAYED_SLOTS, context.limit)
        } else {
            minOf(2, context.limit / 2)
        }
        if (unplayedAlreadyInBatch >= targetUnplayed) return spaced

        val batchIds = spaced.mapTo(HashSet()) { it.id }
        val unplayedReserve = ordered.filter { candidate ->
            candidate.id !in batchIds &&
                candidate.id !in knownPlayedOrLikedIds &&
                (effectiveUpNextTuning == UpNextTuning.DISCOVERY || normalizeArtist(candidate.artistName) != seedArtist) &&
                (effectiveUpNextTuning == UpNextTuning.DISCOVERY ||
                    candidateProvenance[candidate.id] == CandidateProvenance.TASTE_INTERSECTION_HIT ||
                    candidateProvenance[candidate.id] == CandidateProvenance.RELATED_ARTIST_GRAPH ||
                    candidateProvenance[candidate.id] == CandidateProvenance.RADIO_MIX ||
                    candidate.externalPopularityRank >= DEEZER_SOLID_HIT_RANK ||
                    candidate.viewCount >= POPULAR_HIT_VIEW_THRESHOLD)
        }.toMutableList()
        if (unplayedReserve.isEmpty()) return spaced

        val paced = spaced.toMutableList()
        var unplayedCount = unplayedAlreadyInBatch
        val minSlot = if (effectiveUpNextTuning == UpNextTuning.DISCOVERY) 0 else 1
        for (slot in paced.lastIndex downTo minSlot) {
            if (unplayedCount >= targetUnplayed || unplayedReserve.isEmpty()) break
            if (paced[slot].id !in knownPlayedOrLikedIds) continue
            val prevArtist = paced.getOrNull(slot - 1)?.let { normalizeArtist(it.artistName) }.orEmpty()
            val nextArtist = paced.getOrNull(slot + 1)?.let { normalizeArtist(it.artistName) }.orEmpty()
            val reserveIdx = unplayedReserve.indexOfFirst { cand ->
                val candArtist = normalizeArtist(cand.artistName)
                if (candArtist.isEmpty()) return@indexOfFirst true
                if (candArtist == prevArtist || candArtist == nextArtist) return@indexOfFirst false
                val artistCountInPaced = paced.withIndex().count { (idx, existing) ->
                    idx != slot && normalizeArtist(existing.artistName) == candArtist
                }
                artistCountInPaced < MAX_PER_ARTIST_IN_BATCH
            }
            if (reserveIdx < 0) continue
            paced[slot] = unplayedReserve.removeAt(reserveIdx)
            unplayedCount++
        }
        return paced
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
        candidateProvenance: Map<String, CandidateProvenance> = emptyMap(),
        candidateSourceRank: Map<String, Int> = emptyMap(),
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
                diversityTemperature = 0.0,
            ),
            candidates = candidates,
            candidateProvenance = candidateProvenance,
            candidateSourceRank = candidateSourceRank,
        )
    }

    /**
     * Samples without replacement from the top-scoring pool using Softmax temperature weights,
     * ensuring variety across days/sessions while respecting a quality floor so poor matches
     * cannot sneak into the queue.
     */
    private fun sampleTopKWithTemperature(
        scored: List<Pair<Track, Double>>,
        limit: Int,
        temperature: Double,
        random: Random,
    ): List<Track> {
        val sortedDesc = scored.sortedByDescending { it.second }
        // For very small pools (<= 3 candidates), always preserve deterministic best-match order.
        if (sortedDesc.size <= 3) {
            return sortedDesc.take(limit).map { it.first }
        }
        val topScore = sortedDesc.first().second
        // Keep only strong contenders within TOP_SCORE_WINDOW of the best match (top-12 cap).
        val pool = sortedDesc
            .take(SAMPLING_TOP_K)
            .filter { (_, score) -> score >= topScore - TOP_SCORE_WINDOW }
            .ifEmpty { sortedDesc.take(limit) }
            .toMutableList()

        val result = mutableListOf<Track>()
        while (result.size < limit && pool.isNotEmpty()) {
            val maxS = pool.maxOf { it.second }
            val weights = pool.map { (_, score) ->
                exp(((score - maxS) / temperature).coerceIn(-12.0, 0.0))
            }
            val totalWeight = weights.sum()
            if (totalWeight <= 0.0) {
                result += pool.removeAt(0).first
                continue
            }
            var pick = random.nextDouble() * totalWeight
            var chosenIndex = pool.lastIndex
            for (i in weights.indices) {
                pick -= weights[i]
                if (pick <= 0.0) {
                    chosenIndex = i
                    break
                }
            }
            result += pool.removeAt(chosenIndex).first
        }

        // Append any overflow beyond top-K in descending order if limit wasn't reached
        if (result.size < limit) {
            val chosenIds = result.map { it.id }.toSet()
            sortedDesc.forEach { (track, _) ->
                if (result.size < limit && track.id !in chosenIds) {
                    result += track
                }
            }
        }
        return result
    }

    private fun spaceByArtist(
        sorted: List<Track>,
        limit: Int,
        seedArtist: String,
        upNextTuning: UpNextTuning = UpNextTuning.BALANCED,
    ): List<Track> {
        if (sorted.size <= 1) return sorted.take(limit)

        val focusSeedArtist = upNextTuning == UpNextTuning.FOCUS_ARTIST && seedArtist.isNotEmpty()

        // 1. Cap each artist up front to MAX_PER_ARTIST_IN_BATCH (3), or FOCUS_ARTIST_MAX_PER_BATCH (4)
        //    for the active seed artist when FOCUS_ARTIST tuning is active.
        val cappedCounts = mutableMapOf<String, Int>()
        val remaining = mutableListOf<Track>()
        for (track in sorted) {
            val artist = normalizeArtist(track.artistName)
            if (artist.isEmpty()) {
                remaining += track
            } else {
                val maxPerArtist = if (focusSeedArtist && artist == seedArtist) {
                    FOCUS_ARTIST_MAX_PER_BATCH
                } else {
                    MAX_PER_ARTIST_IN_BATCH
                }
                val count = cappedCounts[artist] ?: 0
                if (count < maxPerArtist) {
                    cappedCounts[artist] = count + 1
                    remaining += track
                }
            }
        }
        if (remaining.size <= 1) return remaining.take(limit)

        // 2. Pigeonhole-aware interleaving: keep highest-scoring order, prefer a different artist
        //    than the immediately preceding track (minGap = 1), and pull forward any multi-track
        //    artist whose remaining count reaches half the remaining slots so it never bunches at the end.
        //    In FOCUS_ARTIST mode, allow the seed artist at slot 0 and up to 2 consecutive seed-artist
        //    tracks before weaving in a peer hit.
        val selected = mutableListOf<Track>()
        val remainingByArtist = mutableMapOf<String, Int>()
        remaining.forEach { track ->
            val artist = normalizeArtist(track.artistName)
            if (artist.isNotEmpty()) {
                remainingByArtist[artist] = (remainingByArtist[artist] ?: 0) + 1
            }
        }
        var lastArtist = if (focusSeedArtist) "" else seedArtist
        var consecutiveLastArtist = 0

        while (selected.size < limit && remaining.isNotEmpty()) {
            val slotsLeft = minOf(limit - selected.size, remaining.size)
            val criticalThreshold = (slotsLeft + 1) / 2

            val allowRepeatSeedNow = focusSeedArtist &&
                lastArtist == seedArtist &&
                consecutiveLastArtist < FOCUS_ARTIST_MAX_CONSECUTIVE

            // If an eligible artist (artist != lastArtist) has >= ceil(slotsLeft / 2) tracks left
            // in the eligible pool, place its highest-scoring track now to prevent tail clustering.
            val urgentIdx = if (!focusSeedArtist && slotsLeft >= 3) {
                remaining.indexOfFirst { track ->
                    val artist = normalizeArtist(track.artistName)
                    artist.isNotEmpty() &&
                        artist != lastArtist &&
                        (remainingByArtist[artist] ?: 0) >= criticalThreshold
                }
            } else {
                -1
            }

            val chosenIdx = when {
                urgentIdx >= 0 -> urgentIdx
                allowRepeatSeedNow -> 0
                else -> {
                    val spacedIdx = remaining.indexOfFirst { track ->
                        val artist = normalizeArtist(track.artistName)
                        artist.isEmpty() || artist != lastArtist
                    }
                    if (spacedIdx >= 0) spacedIdx else 0
                }
            }

            val chosen = remaining.removeAt(chosenIdx)
            selected += chosen
            val chosenArtist = normalizeArtist(chosen.artistName)
            if (chosenArtist.isNotEmpty()) {
                val nextCount = ((remainingByArtist[chosenArtist] ?: 1) - 1).coerceAtLeast(0)
                if (nextCount == 0) remainingByArtist.remove(chosenArtist) else remainingByArtist[chosenArtist] = nextCount
            }
            consecutiveLastArtist = if (chosenArtist.isNotEmpty() && chosenArtist == lastArtist) {
                consecutiveLastArtist + 1
            } else {
                1
            }
            lastArtist = chosenArtist
        }
        return selected
    }

    private fun computeUpNextTuningDelta(
        upNextTuning: UpNextTuning,
        candidateContext: TrackContext,
        artistKey: String,
        seedArtist: String,
        isNeverPlayed: Boolean,
        isAlreadyPlayed: Boolean,
    ): Double = when (upNextTuning) {
        UpNextTuning.BALANCED -> 0.0
        UpNextTuning.CHILLER -> when {
            candidateContext.primaryVibe == VibeTag.CHILL_ACOUSTIC -> TUNING_CHILL_PRIMARY_BOOST
            candidateContext.primaryVibe == VibeTag.SAD_GALAU ||
                candidateContext.primaryVibe == VibeTag.ROMANTIC -> TUNING_CHILL_MELLOW_BOOST
            candidateContext.primaryVibe == VibeTag.ENERGETIC_DANCE ||
                candidateContext.styleFlag == TrackStyleFlag.REMIX_DJ ||
                candidateContext.styleFlag == TrackStyleFlag.SPED_UP -> -TUNING_CHILL_ENERGETIC_PENALTY
            candidateContext.vibes.any {
                it == VibeTag.CHILL_ACOUSTIC || it == VibeTag.SAD_GALAU || it == VibeTag.ROMANTIC
            } || candidateContext.styleFlag == TrackStyleFlag.ACOUSTIC -> TUNING_CHILL_SECONDARY_BOOST
            VibeTag.ENERGETIC_DANCE in candidateContext.vibes -> -TUNING_CHILL_ENERGETIC_PENALTY
            candidateContext.primaryVibe == VibeTag.UPBEAT_HAPPY -> -TUNING_CHILL_UPBEAT_PENALTY
            else -> 0.0
        }
        UpNextTuning.UPBEAT -> when {
            candidateContext.primaryVibe == VibeTag.ENERGETIC_DANCE -> TUNING_UPBEAT_ENERGETIC_BOOST
            candidateContext.primaryVibe == VibeTag.UPBEAT_HAPPY -> TUNING_UPBEAT_HAPPY_BOOST
            candidateContext.primaryVibe == VibeTag.SAD_GALAU -> -TUNING_UPBEAT_SAD_PENALTY
            candidateContext.vibes.any {
                it == VibeTag.ENERGETIC_DANCE || it == VibeTag.UPBEAT_HAPPY
            } -> TUNING_UPBEAT_SECONDARY_BOOST
            VibeTag.SAD_GALAU in candidateContext.vibes -> -TUNING_UPBEAT_SAD_PENALTY
            candidateContext.primaryVibe == VibeTag.CHILL_ACOUSTIC ||
                candidateContext.styleFlag == TrackStyleFlag.ACOUSTIC -> -TUNING_UPBEAT_SLOW_PENALTY
            else -> 0.0
        }
        UpNextTuning.DISCOVERY -> when {
            isNeverPlayed -> TUNING_DISCOVERY_UNPLAYED_BOOST
            isAlreadyPlayed -> -TUNING_DISCOVERY_PLAYED_PENALTY
            else -> 0.0
        }
        UpNextTuning.FOCUS_ARTIST -> if (seedArtist.isNotEmpty() && artistKey == seedArtist) {
            TUNING_FOCUS_ARTIST_BOOST
        } else {
            0.0
        }
    }

    private fun normalizeArtist(artist: String): String =
        DomainTextNormalizer.normalizeArtist(artist)

    private fun normalizeSongSignature(track: Track): String {
        val cleanTitle = track.title.lowercase(Locale.ROOT)
            .replace(BRACKETED_NOISE_REGEX, " ")
            .replace(DomainTextNormalizer.NON_ALNUM_REGEX, " ")
            .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
            .trim()
        val cleanArtist = normalizeArtist(track.artistName)
        return if (cleanTitle.isEmpty()) track.id else "$cleanTitle|$cleanArtist"
    }

    private fun extractStyleTokens(track: Track): Set<String> =
        TrackContextExtractor.extract(track).tokens

    private fun listenMsForBucket(
        affinity: TrackAffinity,
        bucket: TimeOfDayBucket,
    ): Long = when (bucket) {
        TimeOfDayBucket.MORNING -> affinity.morningListenMs
        TimeOfDayBucket.AFTERNOON -> affinity.afternoonListenMs
        TimeOfDayBucket.EVENING -> affinity.eveningListenMs
        TimeOfDayBucket.LATE_NIGHT -> affinity.lateNightListenMs
    }.coerceAtLeast(0L)

    private fun computeTimeOfDayPersonalBonus(
        trackAffinity: TrackAffinity?,
        bucket: TimeOfDayBucket,
        artistBucketMs: Long,
        artistTotalMs: Long,
    ): Double {
        var bestShare = 0.0
        if (trackAffinity != null) {
            val trackTotal = trackAffinity.morningListenMs.coerceAtLeast(0L) +
                trackAffinity.afternoonListenMs.coerceAtLeast(0L) +
                trackAffinity.eveningListenMs.coerceAtLeast(0L) +
                trackAffinity.lateNightListenMs.coerceAtLeast(0L)
            val trackBucket = listenMsForBucket(trackAffinity, bucket)
            if (trackTotal >= TIME_OF_DAY_MIN_LISTEN_MS && trackBucket >= TIME_OF_DAY_MIN_LISTEN_MS) {
                bestShare = maxOf(bestShare, trackBucket.toDouble() / trackTotal.toDouble())
            }
        }
        if (artistTotalMs >= TIME_OF_DAY_MIN_LISTEN_MS && artistBucketMs >= TIME_OF_DAY_MIN_LISTEN_MS) {
            bestShare = maxOf(bestShare, (artistBucketMs.toDouble() / artistTotalMs.toDouble()) * 0.85)
        }
        if (bestShare < TIME_OF_DAY_MIN_SHARE) return 0.0
        val normalized = ((bestShare - TIME_OF_DAY_MIN_SHARE) / (1.0 - TIME_OF_DAY_MIN_SHARE)).coerceIn(0.0, 1.0)
        return (TIME_OF_DAY_BASE_BONUS + normalized * (MAX_TIME_OF_DAY_PERSONAL_BONUS - TIME_OF_DAY_BASE_BONUS))
            .coerceAtMost(MAX_TIME_OF_DAY_PERSONAL_BONUS)
    }

    private fun computeTimeOfDayVibeNudge(
        bucket: TimeOfDayBucket,
        candidateContext: TrackContext,
    ): Double {
        val vibe = candidateContext.primaryVibe ?: return 0.0
        return when (bucket) {
            TimeOfDayBucket.LATE_NIGHT -> when (vibe) {
                VibeTag.CHILL_ACOUSTIC, VibeTag.SAD_GALAU, VibeTag.ROMANTIC, VibeTag.INDIE_NOSTALGIA -> 0.18
                else -> 0.0
            }
            TimeOfDayBucket.MORNING -> when (vibe) {
                VibeTag.UPBEAT_HAPPY, VibeTag.ENERGETIC_DANCE -> 0.18
                else -> 0.0
            }
            TimeOfDayBucket.EVENING -> when (vibe) {
                VibeTag.CHILL_ACOUSTIC, VibeTag.INDIE_NOSTALGIA, VibeTag.ROMANTIC -> 0.14
                else -> 0.0
            }
            TimeOfDayBucket.AFTERNOON -> 0.0
        }
    }

    private fun tieredSkipPenalty(playedDurationMs: Long, fastSkip: Boolean): Double = when {
        fastSkip || playedDurationMs < FAST_SKIP_THRESHOLD_MS -> FAST_SKIP_PENALTY
        playedDurationMs <= MILD_SKIP_MAX_MS -> MILD_EARLY_SKIP_PENALTY
        else -> LATE_EARLY_SKIP_PENALTY
    }

    private data class SessionStateSnapshot(
        val recentTracks: List<Track>,
        val recentPositiveTracks: List<Track>,
        val positiveArtists: Map<String, Double>,
        val positiveTokens: Map<String, Double>,
        val skippedIds: Set<String>,
        val skippedArtists: Map<String, Int>,
        val skippedArtistPenalties: Map<String, Double>,
        val skipPivotTokens: Set<String>,
        val consecutiveSkips: Int,
        val consecutiveExploreSkips: Int,
        val playCount: Int,
    )

    companion object {
        const val POSITIVE_LISTEN_THRESHOLD_MS = 30_000L
        const val FAST_SKIP_THRESHOLD_MS = 10_000L
        const val MILD_SKIP_MAX_MS = 25_000L
        const val DEFAULT_LIVE_TEMPERATURE = RecommendationContext.DEFAULT_LIVE_TEMPERATURE
        const val COOLDOWN_HARD_MS = 6L * 60L * 60L * 1000L // 6 hours
        const val COOLDOWN_SOFT_MS = 24L * 60L * 60L * 1000L // 24 hours
        const val MAX_PER_ARTIST_IN_BATCH = 3
        private const val FOCUS_ARTIST_MAX_PER_BATCH = 4
        private const val FOCUS_ARTIST_MAX_CONSECUTIVE = 2
        private const val DISCOVERY_TARGET_UNPLAYED_SLOTS = 4
        private const val TUNING_CHILL_PRIMARY_BOOST = 22.0
        private const val TUNING_CHILL_MELLOW_BOOST = 20.0
        private const val TUNING_CHILL_SECONDARY_BOOST = 18.0
        private const val TUNING_CHILL_ENERGETIC_PENALTY = 12.0
        private const val TUNING_CHILL_UPBEAT_PENALTY = 6.0
        private const val TUNING_UPBEAT_ENERGETIC_BOOST = 22.0
        private const val TUNING_UPBEAT_HAPPY_BOOST = 20.0
        private const val TUNING_UPBEAT_SECONDARY_BOOST = 18.0
        private const val TUNING_UPBEAT_SAD_PENALTY = 10.0
        private const val TUNING_UPBEAT_SLOW_PENALTY = 8.0
        private const val TUNING_DISCOVERY_UNPLAYED_BOOST = 22.0
        private const val TUNING_DISCOVERY_PLAYED_PENALTY = 4.0
        private const val TUNING_FOCUS_ARTIST_BOOST = 26.0
        private const val UNKNOWN_LANGUAGE_MIN_VIEWS = 500_000L
        private const val OBSCURE_VIEW_THRESHOLD = 50_000L
        private const val LOW_CREDIBILITY_VIEW_THRESHOLD = 300_000L
        private const val FRESH_DISCOVERY_MIN_VIEWS = 200_000L
        private const val POPULAR_SAME_ARTIST_MIN_VIEWS = 1_000_000L
        private const val POPULAR_HIT_VIEW_THRESHOLD = 5_000_000L
        private const val MAINSTREAM_HIT_VIEW_THRESHOLD = 30_000_000L
        private const val TASTE_INTERSECTION_BONUS = 1.15
        private const val RELATED_ARTIST_GRAPH_BONUS = 0.90
        private const val SESSION_TRAJECTORY_MEDIUM_BONUS = 0.45
        private const val SESSION_TRAJECTORY_STRONG_BONUS = 0.85
        private const val MAX_POSITIVE_TRAJECTORY_MEMORY = 5
        private const val MAX_TRAJECTORY_SEEDS = 3
        private const val TIME_OF_DAY_MIN_LISTEN_MS = 30_000L
        private const val TIME_OF_DAY_MIN_SHARE = 0.35
        private const val TIME_OF_DAY_BASE_BONUS = 0.25
        private const val MAX_TIME_OF_DAY_PERSONAL_BONUS = 0.55
        private const val FAST_SKIP_PENALTY = 3.5
        private const val MILD_EARLY_SKIP_PENALTY = 1.8
        private const val LATE_EARLY_SKIP_PENALTY = 0.8
        private const val PERSISTED_SKIP_PENALTY = 2.4
        private const val MAX_SESSION_ARTIST_SKIP_PENALTY = 10.5
        private const val PROVENANCE_RANK_DECAY_DIVISOR = 24.0
        private const val SHORT_TRACK_DURATION_MS = 45_000L
        private const val MIN_SKIP_PENALTY_DURATION_MS = 40_000L
        private const val MIN_TRACK_DURATION_SEC = 30
        private const val MAX_STANDARD_SONG_SEC = 720
        private const val MAX_SESSION_MEMORY = 25
        private const val HISTORY_LOOKBACK_LIMIT = 40
        private const val EXPLORE_CADENCE = 3
        private const val REDUCED_EXPLORE_CADENCE = 5
        private const val ZERO_VIEW_RADIO_OFFICIAL_BONUS = 0.35
        private const val ZERO_VIEW_UNVERIFIED_PENALTY = 0.45
        private const val DEEZER_SOLID_HIT_RANK = 350_000
        private const val DEEZER_POPULAR_HIT_RANK = 550_000
        private const val DEEZER_MEGA_HIT_RANK = 750_000
        private const val SKIP_PIVOT_THRESHOLD = 2
        private const val FATIGUE_PLAY_THRESHOLD = 3
        private const val MAX_FATIGUE_PENALTY = 2.8
        private const val MAX_PERSONAL_TASTE_BONUS = 1.6
        private const val MAX_POSITIVE_ARTIST_WEIGHT = 3.0
        private const val MAX_POSITIVE_TOKEN_WEIGHT = 1.6
        private const val MAX_SKIP_COUNT = 3
        private const val SAMPLING_TOP_K = 12
        private const val TOP_SCORE_WINDOW = 3.2
        private const val HOME_FREQUENT_LIMIT = 10
        private const val HOME_SEED_LIMIT = 3
        private const val HOME_DISCOVERY_LIMIT = 10
        private const val MILLIS_PER_DAY = 86_400_000L

        private val BRACKETED_NOISE_REGEX = Regex("\\([^)]*\\)|\\[[^\\]]*\\]")
    }
}
