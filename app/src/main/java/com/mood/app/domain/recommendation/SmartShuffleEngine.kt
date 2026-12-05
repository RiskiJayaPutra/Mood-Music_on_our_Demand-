package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import java.util.Locale
import kotlin.random.Random

/**
 * Pure domain algorithms for MOOD's 3-mode Shuffle (`OFF -> BALANCED -> SMART -> OFF`):
 * - [buildBalancedOrder]: artist-spaced, recency-weighted shuffle so recently-played tracks
 *   sink toward the tail and no artist repeats back-to-back.
 * - [weaveSmartRecommendations]: interleaves fresh se-vibe/se-era recommendations every
 *   [cadence] tracks in Smart Shuffle mode.
 */
object SmartShuffleEngine {

    private const val RECENT_6H_MS = 6L * 60L * 60L * 1000L
    private const val RECENT_24H_MS = 24L * 60L * 60L * 1000L
    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")

    fun nextShuffleMode(current: ShuffleMode): ShuffleMode = when (current) {
        ShuffleMode.OFF -> ShuffleMode.BALANCED
        ShuffleMode.BALANCED -> ShuffleMode.SMART
        ShuffleMode.SMART -> ShuffleMode.OFF
    }

    /**
     * Produces a balanced, artist-spaced shuffled permutation of [upcoming] tracks.
     * Fresh / unplayed tracks float earlier; tracks heard in the last 6–24h sink slightly later;
     * consecutive tracks from the same artist are separated whenever another artist is available.
     */
    fun buildBalancedOrder(
        upcoming: List<Track>,
        anchorArtist: String = "",
        affinities: Map<String, TrackAffinity> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        random: Random = Random.Default,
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
            track to priority
        }.sortedByDescending { it.second }.map { it.first }.toMutableList()

        val result = ArrayList<Track>(upcoming.size)
        var lastArtist = normalizeArtist(anchorArtist)

        while (weightedPool.isNotEmpty()) {
            val nextIdx = weightedPool.indexOfFirst { track ->
                val artist = normalizeArtist(track.artistName)
                artist.isEmpty() || artist != lastArtist
            }
            val pickIdx = if (nextIdx >= 0) nextIdx else 0
            val chosen = weightedPool.removeAt(pickIdx)
            result += chosen
            lastArtist = normalizeArtist(chosen.artistName)
        }
        return result
    }

    /**
     * Weaves fresh [recommendations] into [baseUpcoming] every [cadence] base tracks,
     * avoiding duplicates against [existingTrackIds] and respecting artist spacing.
     */
    fun weaveSmartRecommendations(
        baseUpcoming: List<Track>,
        recommendations: List<Track>,
        existingTrackIds: Set<String> = emptySet(),
        anchorArtist: String = "",
        cadence: Int = 2,
        maxInjections: Int = 5,
    ): Pair<List<Track>, Set<String>> {
        val safeCadence = cadence.coerceAtLeast(1)
        val blockedIds = existingTrackIds.toMutableSet().apply {
            baseUpcoming.forEach { add(it.id) }
        }
        val freshRecs = ArrayDeque(
            recommendations
                .filter { it.id !in blockedIds }
                .distinctBy { it.id }
                .take(maxInjections.coerceAtLeast(0)),
        )
        if (freshRecs.isEmpty()) return baseUpcoming to emptySet()

        if (baseUpcoming.isEmpty()) {
            val injected = freshRecs.toList()
            return injected to injected.map { it.id }.toSet()
        }

        val woven = ArrayList<Track>(baseUpcoming.size + freshRecs.size)
        val injectedIds = LinkedHashSet<String>()
        var lastArtist = normalizeArtist(anchorArtist)
        var sinceLastInject = 0

        for (i in baseUpcoming.indices) {
            val track = baseUpcoming[i]
            woven += track
            lastArtist = normalizeArtist(track.artistName)
            sinceLastInject += 1

            if (sinceLastInject >= safeCadence && freshRecs.isNotEmpty()) {
                val nextBaseArtist = baseUpcoming.getOrNull(i + 1)?.let { normalizeArtist(it.artistName) }.orEmpty()
                val recIdx = freshRecs.indexOfFirst { candidate ->
                    val artist = normalizeArtist(candidate.artistName)
                    artist != lastArtist && artist != nextBaseArtist
                }.let { if (it >= 0) it else 0 }

                val rec = freshRecs.removeAt(recIdx)
                woven += rec
                injectedIds += rec.id
                lastArtist = normalizeArtist(rec.artistName)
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

    private fun normalizeArtist(artist: String): String =
        artist.lowercase(Locale.ROOT)
            .replace(TOPIC_SUFFIX_REGEX, "")
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
}
