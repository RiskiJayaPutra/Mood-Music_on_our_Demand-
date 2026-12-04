package com.mood.app.domain.recommendation

import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import java.util.Locale
import kotlin.math.abs

/**
 * Configuration for blending two [MoodCategory] feeds with a continuous energy preference (`0f..1f`).
 */
data class MoodMixSpec(
    val primaryMood: MoodCategory = MoodCategory.FOCUS,
    val secondaryMood: MoodCategory = MoodCategory.CHILL,
    val energyLevel: Float = 0.5f,
) {
    val sanitizedEnergy: Float
        get() = if (energyLevel.isFinite()) energyLevel.coerceIn(0f, 1f) else 0.5f

    fun energyLabel(): String = when {
        sanitizedEnergy < 0.34f -> "Calm"
        sanitizedEnergy < 0.67f -> "Balanced"
        else -> "High Energy"
    }

    fun displayTitle(): String = if (primaryMood == secondaryMood) {
        "${primaryMood.label} Mix · ${energyLabel()}"
    } else {
        "${primaryMood.label} × ${secondaryMood.label} · ${energyLabel()}"
    }
}

/**
 * Pure Kotlin mixer that blends two mood candidate streams, weights by target energy & personal
 * listening affinities, removes duplicate uploads, and spaces tracks so the same artist does not
 * repeat back-to-back whenever alternatives exist.
 */
object MoodMixerEngine {

    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)

    private val CALM_ENERGY_TOKENS = setOf(
        "acoustic", "lofi", "ambient", "piano", "sleep", "slow", "ballad",
        "chill", "soft", "calm", "rain", "study", "lullaby", "unplugged", "stripped",
    )
    private val HIGH_ENERGY_TOKENS = setOf(
        "remix", "phonk", "edm", "rock", "metal", "workout", "club", "hype",
        "fast", "party", "dance", "beat", "sprint", "turbo", "hyper", "voltage",
        "electric", "pulse", "bass", "trap", "house", "rave",
    )

    fun intrinsicEnergy(mood: MoodCategory): Float = when (mood) {
        MoodCategory.SAD -> 0.20f
        MoodCategory.CHILL -> 0.28f
        MoodCategory.ROMANTIC -> 0.42f
        MoodCategory.FOCUS -> 0.48f
        MoodCategory.HAPPY -> 0.78f
        MoodCategory.ENERGETIC -> 0.94f
    }

    /**
     * Estimates per-track energy in `0f..1f` by blending source mood energy with track-level
     * lexical cues and duration pacing so the Energy slider smoothly re-ranks tracks across
     * the entire `0.0..1.0` range with zero dead-zone.
     */
    fun estimateTrackEnergy(track: Track, sourceMoodEnergy: Float): Float {
        val tokens = "${track.title} ${track.albumName}"
            .lowercase(Locale.ROOT)
            .split(NON_ALNUM_REGEX)
            .filter { it.isNotBlank() }
        var delta = 0f
        if (tokens.any { it in HIGH_ENERGY_TOKENS }) delta += 0.28f
        if (tokens.any { it in CALM_ENERGY_TOKENS }) delta -= 0.28f

        val durationCue = when {
            track.durationSec in 90..215 -> 0.08f
            track.durationSec >= 300 -> -0.10f
            else -> 0f
        }
        return (sourceMoodEnergy + delta + durationCue).coerceIn(0f, 1f)
    }

    fun blendTracks(
        primaryCandidates: List<Track>,
        secondaryCandidates: List<Track>,
        spec: MoodMixSpec,
        affinities: List<TrackAffinity> = emptyList(),
        limit: Int = DEFAULT_MIX_LIMIT,
    ): List<Track> {
        if (limit <= 0) return emptyList()
        val affinityByTrackId = affinities.associateBy { it.track.id }
        val targetEnergy = spec.sanitizedEnergy
        val primaryEnergy = intrinsicEnergy(spec.primaryMood)
        val secondaryEnergy = intrinsicEnergy(spec.secondaryMood)

        // Continuous interpolation ratio across 0.0..1.0 between primary & secondary moods.
        val energySpan = abs(primaryEnergy - secondaryEnergy)
        val primaryMixWeight: Double
        val secondaryMixWeight: Double
        if (energySpan > 0.05f && secondaryCandidates.isNotEmpty()) {
            val primaryCloseness = (1.0 - abs(targetEnergy - primaryEnergy).toDouble()).coerceIn(0.0, 1.0)
            val secondaryCloseness = (1.0 - abs(targetEnergy - secondaryEnergy).toDouble()).coerceIn(0.0, 1.0)
            val sum = (primaryCloseness + secondaryCloseness).coerceAtLeast(0.001)
            primaryMixWeight = (primaryCloseness / sum) * 2.2
            secondaryMixWeight = (secondaryCloseness / sum) * 2.2
        } else {
            primaryMixWeight = 0.55
            secondaryMixWeight = 0.45
        }

        data class ScoredCandidate(
            val track: Track,
            val score: Double,
        )

        val deduped = LinkedHashMap<String, ScoredCandidate>()

        fun ingest(tracks: List<Track>, sourceEnergy: Float, sourceMixBias: Double) {
            tracks.forEachIndexed { index, track ->
                val dedupKey = normalizeSignature(track)
                val rankScore = (1.0 / (1.0 + index * 0.14)) * 2.6
                val trackEnergy = estimateTrackEnergy(track, sourceEnergy)
                val trackEnergyCloseness = 1.0 - abs(targetEnergy - trackEnergy).toDouble()
                val energyScore = trackEnergyCloseness * 3.0
                val affinity = affinityByTrackId[track.id]
                val tasteScore = if (affinity != null) {
                    (affinity.positivePlayCount.coerceAtMost(8) * 0.35) -
                        (affinity.earlySkipCount.coerceAtMost(6) * 0.65)
                } else {
                    0.0
                }
                val totalScore = sourceMixBias + rankScore + energyScore + tasteScore
                val existing = deduped[dedupKey]
                if (existing == null || totalScore > existing.score) {
                    deduped[dedupKey] = ScoredCandidate(track, totalScore)
                }
            }
        }

        ingest(primaryCandidates, primaryEnergy, sourceMixBias = primaryMixWeight + 0.10)
        ingest(secondaryCandidates, secondaryEnergy, sourceMixBias = secondaryMixWeight)

        val sorted = deduped.values
            .sortedByDescending { it.score }
            .map { it.track }

        return enforceArtistSpacing(
            candidates = sorted,
            initialPreviousArtist = null,
            limit = limit,
        )
    }

    /**
     * Reorders [candidates] greedily to avoid back-to-back tracks by the same normalized artist
     * while preserving score priority as closely as possible.
     */
    fun enforceArtistSpacing(
        candidates: List<Track>,
        initialPreviousArtist: String? = null,
        limit: Int = candidates.size,
    ): List<Track> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()
        val remaining = ArrayDeque<Track>()
        val seenIds = HashSet<String>()
        val seenSignatures = HashSet<String>()
        for (track in candidates) {
            val sig = normalizeSignature(track)
            if (seenIds.add(track.id) && seenSignatures.add(sig)) {
                remaining.addLast(track)
            }
        }

        val result = ArrayList<Track>(minOf(limit, remaining.size))
        var lastArtist = initialPreviousArtist?.let(::normalizeArtist).orEmpty()

        while (remaining.isNotEmpty() && result.size < limit) {
            val pickedIndex = remaining.indexOfFirst { track ->
                val artist = normalizeArtist(track.artistName)
                artist.isEmpty() || artist != lastArtist
            }
            val chosen = if (pickedIndex >= 0) {
                remaining.removeAt(pickedIndex)
            } else {
                remaining.removeFirst()
            }
            result += chosen
            lastArtist = normalizeArtist(chosen.artistName)
        }
        return result
    }

    private fun normalizeArtist(raw: String): String = raw
        .replace(TOPIC_SUFFIX_REGEX, "")
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM_REGEX, " ")
        .trim()

    private fun normalizeSignature(track: Track): String {
        val cleanTitle = track.title.lowercase(Locale.ROOT).replace(NON_ALNUM_REGEX, " ").trim()
        val cleanArtist = normalizeArtist(track.artistName)
        return if (cleanTitle.isEmpty()) track.id else "$cleanTitle|$cleanArtist"
    }

    private const val DEFAULT_MIX_LIMIT = 20
}
