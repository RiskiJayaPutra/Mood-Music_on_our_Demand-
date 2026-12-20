package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import java.util.Locale
import kotlin.random.Random

/**
 * Pure domain algorithms for MOOD's 3-mode Shuffle (`OFF -> BALANCED -> SMART -> OFF`):
 * - [buildBalancedOrder]: sliding-window artist-spaced, recency-weighted shuffle so recently-played
 *   tracks sink toward the tail and artists avoid repeating within a 3-track hard window (and 5-track
 *   soft window) to prevent `A-B-A-B` clustering.
 * - [weaveSmartRecommendations]: interleaves fresh se-vibe/se-era recommendations every
 *   [cadence] tracks in Smart Shuffle mode while deduplicating core songs across versions/channels.
 */
object SmartShuffleEngine {

    private const val RECENT_6H_MS = 6L * 60L * 60L * 1000L
    private const val RECENT_24H_MS = 24L * 60L * 60L * 1000L
    private const val HARD_ARTIST_COOLDOWN_WINDOW = 3
    private const val SOFT_ARTIST_COOLDOWN_WINDOW = 5
    private const val SOFT_COOLDOWN_PENALTY_4 = 1.25
    private const val SOFT_COOLDOWN_PENALTY_5 = 0.85
    private const val VIBE_CONTINUITY_WEIGHT = 0.28
    private const val MAX_VIBE_CONTINUITY_BONUS = 0.35
    private const val MAX_VIBE_CONTINUITY_PENALTY = -0.30
    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")

    fun nextShuffleMode(current: ShuffleMode): ShuffleMode = when (current) {
        ShuffleMode.OFF -> ShuffleMode.BALANCED
        ShuffleMode.BALANCED -> ShuffleMode.SMART
        ShuffleMode.SMART -> ShuffleMode.OFF
    }

    /**
     * Produces a balanced, sliding-window artist-spaced shuffled permutation of [upcoming] tracks.
     * Fresh / unplayed tracks float earlier; tracks heard in the last 6–24h sink slightly later;
     * artists in the last 3 tracks are strongly avoided (preventing `A-B-A-B` clustering), and
     * artists in the last 5 tracks receive a soft cooldown penalty whenever fresher artists exist.
     */
    fun buildBalancedOrder(
        upcoming: List<Track>,
        anchorArtist: String = "",
        affinities: Map<String, TrackAffinity> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        random: Random = Random.Default,
        anchorTrack: Track? = null,
    ): List<Track> {
        if (upcoming.size <= 1) return upcoming

        // Assign each track a randomized priority score biased toward fresh/less-recent tracks.
        val weightedPool = upcoming.map { track ->
            val affinity = affinities[track.id]
            val recencyPenalty = if (affinity != null && affinity.lastPlayedAt > 0L) {
                val ageMs = (nowMs - affinity.lastPlayedAt).coerceAtLeast(0L)
                when {
                    ageMs < RECENT_6H_MS -> 1.1
                    ageMs < RECENT_24H_MS -> 0.55
                    else -> 0.0
                }
            } else {
                0.0
            }
            val fatiguePenalty = ((affinity?.positivePlayCount ?: 0) * 0.08).coerceAtMost(0.6)
            val priority = random.nextDouble(0.0, 2.0) - recencyPenalty - fatiguePenalty
            WeightedCandidate(
                track = track,
                artistKey = normalizeArtist(track.artistName),
                basePriority = priority,
                context = TrackContextExtractor.extract(track),
            )
        }.sortedByDescending { it.basePriority }.toMutableList()

        val result = ArrayList<Track>(upcoming.size)
        val recentArtists = ArrayDeque<String>(SOFT_ARTIST_COOLDOWN_WINDOW + 1)
        val normalizedAnchor = normalizeArtist(anchorArtist)
        if (normalizedAnchor.isNotEmpty()) {
            recentArtists.addLast(normalizedAnchor)
        }
        var lastContext: TrackContext? = anchorTrack?.let(TrackContextExtractor::extract)

        while (weightedPool.isNotEmpty()) {
            val hardWindow = recentArtists.takeLast(HARD_ARTIST_COOLDOWN_WINDOW)
            val softWindow = recentArtists.takeLast(SOFT_ARTIST_COOLDOWN_WINDOW)

            // 1. Strongly prefer any candidate outside the 3-track hard cooldown window,
            //    applying a soft penalty for artists seen 4–5 tracks ago and gentle vibe continuity.
            var bestIdx = -1
            var bestScore = Double.NEGATIVE_INFINITY
            for (idx in weightedPool.indices) {
                val candidate = weightedPool[idx]
                if (candidate.artistKey.isNotEmpty() && candidate.artistKey in hardWindow) continue
                val softPenalty = softWindowPenalty(candidate.artistKey, softWindow)
                val vibeContinuity = if (lastContext != null) {
                    (TrackContextExtractor.vibeAffinityScore(lastContext, candidate.context) * VIBE_CONTINUITY_WEIGHT)
                        .coerceIn(MAX_VIBE_CONTINUITY_PENALTY, MAX_VIBE_CONTINUITY_BONUS)
                } else {
                    0.0
                }
                val effectiveScore = candidate.basePriority - softPenalty + vibeContinuity
                if (effectiveScore > bestScore) {
                    bestScore = effectiveScore
                    bestIdx = idx
                }
            }

            // 2. Graceful fallback when remaining tracks only have artists inside the hard window:
            //    maximize distance from the most recent appearance (never back-to-back if avoidable).
            if (bestIdx < 0) {
                val immediateLast = recentArtists.lastOrNull().orEmpty()
                bestIdx = weightedPool.indices.maxWith(
                    compareBy<Int>(
                        { idx -> if (weightedPool[idx].artistKey != immediateLast) 1 else 0 },
                        { idx ->
                            val artist = weightedPool[idx].artistKey
                            val lastSeenPos = hardWindow.lastIndexOf(artist)
                            if (lastSeenPos < 0) Int.MAX_VALUE else hardWindow.size - lastSeenPos
                        },
                        { idx -> weightedPool[idx].basePriority },
                    ),
                )
            }

            val chosen = weightedPool.removeAt(bestIdx)
            result += chosen.track
            lastContext = chosen.context
            if (chosen.artistKey.isNotEmpty()) {
                recentArtists.addLast(chosen.artistKey)
                while (recentArtists.size > SOFT_ARTIST_COOLDOWN_WINDOW) {
                    recentArtists.removeFirst()
                }
            }
        }
        return result
    }

    /**
     * Weaves fresh [recommendations] into [baseUpcoming] every [cadence] base tracks,
     * avoiding duplicates against [existingTrackIds] and deduplicating core songs across
     * acoustic/live/alternate-channel uploads while respecting artist spacing.
     */
    fun weaveSmartRecommendations(
        baseUpcoming: List<Track>,
        recommendations: List<Track>,
        existingTrackIds: Set<String> = emptySet(),
        anchorArtist: String = "",
        cadence: Int = 2,
        maxInjections: Int = 5,
        existingTracks: List<Track> = emptyList(),
    ): Pair<List<Track>, Set<String>> {
        val safeCadence = cadence.coerceAtLeast(1)
        val blockedIds = existingTrackIds.toMutableSet().apply {
            baseUpcoming.forEach { add(it.id) }
            existingTracks.forEach { add(it.id) }
        }
        val seenCoreTitles = HashSet<String>().apply {
            baseUpcoming.forEach { track ->
                CoreSongTitleDeduplicator.extractCoreSongTitle(track)
                    .takeIf { it.length >= 2 }
                    ?.let(::add)
            }
            existingTracks.forEach { track ->
                CoreSongTitleDeduplicator.extractCoreSongTitle(track)
                    .takeIf { it.length >= 2 }
                    ?.let(::add)
            }
        }

        val freshRecs = ArrayDeque<Track>()
        val targetMax = maxInjections.coerceAtLeast(0)
        for (rec in recommendations) {
            if (freshRecs.size >= targetMax) break
            if (!blockedIds.add(rec.id)) continue
            if (CoreSongTitleDeduplicator.matchesAnyCoreTitle(rec, seenCoreTitles)) continue
            val coreTitle = CoreSongTitleDeduplicator.extractCoreSongTitle(rec)
            if (coreTitle.length >= 2 && !seenCoreTitles.add(coreTitle)) continue
            freshRecs.addLast(rec)
        }
        if (freshRecs.isEmpty()) return baseUpcoming to emptySet()

        if (baseUpcoming.isEmpty()) {
            val injected = freshRecs.toList()
            return injected to injected.map { it.id }.toSet()
        }

        val woven = ArrayList<Track>(baseUpcoming.size + freshRecs.size)
        val injectedIds = LinkedHashSet<String>()
        val recentArtists = ArrayDeque<String>(HARD_ARTIST_COOLDOWN_WINDOW + 1)
        normalizeArtist(anchorArtist).takeIf { it.isNotEmpty() }?.let(recentArtists::addLast)
        var sinceLastInject = 0

        for (i in baseUpcoming.indices) {
            val track = baseUpcoming[i]
            woven += track
            val trackArtist = normalizeArtist(track.artistName)
            if (trackArtist.isNotEmpty()) {
                recentArtists.addLast(trackArtist)
                while (recentArtists.size > HARD_ARTIST_COOLDOWN_WINDOW) recentArtists.removeFirst()
            }
            sinceLastInject += 1

            if (sinceLastInject >= safeCadence && freshRecs.isNotEmpty()) {
                val nextBaseArtist = baseUpcoming.getOrNull(i + 1)?.let { normalizeArtist(it.artistName) }.orEmpty()
                val immediateLast = recentArtists.lastOrNull().orEmpty()
                val recIdx = freshRecs.indexOfFirst { candidate ->
                    val artist = normalizeArtist(candidate.artistName)
                    artist.isEmpty() || (artist !in recentArtists && artist != nextBaseArtist)
                }.takeIf { it >= 0 }
                    ?: freshRecs.indexOfFirst { candidate ->
                        val artist = normalizeArtist(candidate.artistName)
                        artist != immediateLast && artist != nextBaseArtist
                    }.let { if (it >= 0) it else 0 }

                val rec = freshRecs.removeAt(recIdx)
                woven += rec
                injectedIds += rec.id
                val recArtist = normalizeArtist(rec.artistName)
                if (recArtist.isNotEmpty()) {
                    recentArtists.addLast(recArtist)
                    while (recentArtists.size > HARD_ARTIST_COOLDOWN_WINDOW) recentArtists.removeFirst()
                }
                sinceLastInject = 0
            }
        }

        // If base queue was very short (< cadence), append one fresh rec at the tail
        if (injectedIds.isEmpty() && freshRecs.isNotEmpty()) {
            val rec = freshRecs.removeFirst()
            woven += rec
            injectedIds += rec.id
        }

        return woven to injectedIds
    }

    /**
     * Removes unplayed smart-injected tracks from [upcoming] when exiting Smart Shuffle.
     */
    fun stripSmartInjections(
        upcoming: List<Track>,
        injectedIds: Set<String>,
    ): List<Track> = if (injectedIds.isEmpty()) {
        upcoming
    } else {
        upcoming.filterNot { it.id in injectedIds }
    }

    private fun softWindowPenalty(artistKey: String, softWindow: List<String>): Double {
        if (artistKey.isEmpty()) return 0.0
        val lastIdx = softWindow.lastIndexOf(artistKey)
        if (lastIdx < 0) return 0.0
        val distanceFromEnd = softWindow.size - lastIdx
        return when {
            distanceFromEnd <= HARD_ARTIST_COOLDOWN_WINDOW + 1 -> SOFT_COOLDOWN_PENALTY_4
            else -> SOFT_COOLDOWN_PENALTY_5
        }
    }

    private data class WeightedCandidate(
        val track: Track,
        val artistKey: String,
        val basePriority: Double,
        val context: TrackContext,
    )

    private fun normalizeArtist(artist: String): String =
        artist.lowercase(Locale.ROOT)
            .replace(TOPIC_SUFFIX_REGEX, "")
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
}
