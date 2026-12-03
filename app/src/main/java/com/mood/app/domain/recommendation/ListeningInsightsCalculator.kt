package com.mood.app.domain.recommendation

import com.mood.app.domain.model.TrackAffinity
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToLong

data class ArtistInsight(
    val artistName: String,
    val totalListenMs: Long,
    val positivePlayCount: Int,
    val shareFraction: Float,
    val artworkUrl: String?,
)

data class TimeBucketShare(
    val bucket: TimeOfDayBucket,
    val trackCount: Int,
    val listenMs: Long,
    val shareFraction: Float,
)

data class ListeningInsights(
    val totalListeningMinutes: Long = 0L,
    val totalTracksPlayed: Int = 0,
    val totalPositivePlays: Int = 0,
    val peakBucket: TimeOfDayBucket? = null,
    val topTracks: List<TrackAffinity> = emptyList(),
    val topArtists: List<ArtistInsight> = emptyList(),
    val timeDistribution: List<TimeBucketShare> = emptyList(),
)

/**
 * Computes pure Kotlin listening recap metrics from an unbounded list of [TrackAffinity] records.
 * Time-of-day bucketing runs strictly in application code via [zoneId], never in SQL.
 */
class ListeningInsightsCalculator(
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    private val timeOfDayRecommender = TimeOfDayRecommender(zoneId = zoneId)

    fun compute(affinities: List<TrackAffinity>): ListeningInsights {
        val meaningful = affinities.filter { it.positivePlayCount > 0 || it.totalListenMs > 0L }
        if (meaningful.isEmpty()) return ListeningInsights()

        val totalListenMs = meaningful.sumOf { it.totalListenMs.coerceAtLeast(0L) }
        val totalPositivePlays = meaningful.sumOf { it.positivePlayCount.coerceAtLeast(0) }
        val totalMinutes = (totalListenMs / 60_000.0).roundToLong()

        val topTracks = meaningful.sortedWith(
            compareByDescending<TrackAffinity> { it.positivePlayCount }
                .thenByDescending { it.totalListenMs }
                .thenByDescending { it.lastPlayedAt },
        ).take(TOP_TRACKS_LIMIT)

        // Aggregate artist shares over the ENTIRE unbounded set so denominator stays truthful.
        val artistAggregates = LinkedHashMap<String, ArtistMutable>()
        val bucketCounts = HashMap<TimeOfDayBucket, Pair<Int, Long>>()

        meaningful.forEach { affinity ->
            val cleanArtist = affinity.track.artistName
                .replace(TOPIC_SUFFIX_REGEX, "")
                .trim()
                .ifBlank { affinity.track.artistName }
            val key = cleanArtist.lowercase()
            val agg = artistAggregates.getOrPut(key) {
                ArtistMutable(displayName = cleanArtist, artworkUrl = affinity.track.artworkUrl)
            }
            agg.listenMs += affinity.totalListenMs.coerceAtLeast(0L)
            agg.plays += affinity.positivePlayCount.coerceAtLeast(0)
            if (agg.artworkUrl.isNullOrBlank() && affinity.track.artworkUrl.isNotBlank()) {
                agg.artworkUrl = affinity.track.artworkUrl
            }

            if (affinity.lastPlayedAt > 0L) {
                val hour = Instant.ofEpochMilli(affinity.lastPlayedAt).atZone(zoneId).hour
                val bucket = timeOfDayRecommender.currentBucket(hour)
                val prev = bucketCounts[bucket] ?: (0 to 0L)
                bucketCounts[bucket] = (prev.first + 1) to (prev.second + affinity.totalListenMs.coerceAtLeast(0L))
            }
        }

        val totalArtistListenMs = artistAggregates.values.sumOf { it.listenMs }.coerceAtLeast(0L)
        val totalArtistPlays = artistAggregates.values.sumOf { it.plays }.coerceAtLeast(0)
        val topArtists = artistAggregates.values
            .sortedWith(
                compareByDescending<ArtistMutable> { it.listenMs }
                    .thenByDescending { it.plays },
            )
            .take(TOP_ARTISTS_LIMIT)
            .map { agg ->
                val share = when {
                    totalArtistListenMs > 0L -> agg.listenMs.toFloat() / totalArtistListenMs.toFloat()
                    totalArtistPlays > 0 -> agg.plays.toFloat() / totalArtistPlays.toFloat()
                    else -> 0f
                }.coerceIn(0f, 1f)
                ArtistInsight(
                    artistName = agg.displayName,
                    totalListenMs = agg.listenMs,
                    positivePlayCount = agg.plays,
                    shareFraction = share,
                    artworkUrl = agg.artworkUrl,
                )
            }

        val totalBucketMs = bucketCounts.values.sumOf { it.second }.coerceAtLeast(0L)
        val totalBucketTracks = bucketCounts.values.sumOf { it.first }.coerceAtLeast(0)
        val timeDistribution = TimeOfDayBucket.entries.map { bucket ->
            val (count, listenMs) = bucketCounts[bucket] ?: (0 to 0L)
            val share = when {
                totalBucketMs > 0L -> listenMs.toFloat() / totalBucketMs.toFloat()
                totalBucketTracks > 0 -> count.toFloat() / totalBucketTracks.toFloat()
                else -> 0f
            }.coerceIn(0f, 1f)
            TimeBucketShare(
                bucket = bucket,
                trackCount = count,
                listenMs = listenMs,
                shareFraction = share,
            )
        }
        val peakBucket = timeDistribution
            .filter { it.trackCount > 0 }
            .maxWithOrNull(compareBy<TimeBucketShare> { it.listenMs }.thenBy { it.trackCount })
            ?.bucket

        return ListeningInsights(
            totalListeningMinutes = totalMinutes,
            totalTracksPlayed = meaningful.size,
            totalPositivePlays = totalPositivePlays,
            peakBucket = peakBucket,
            topTracks = topTracks,
            topArtists = topArtists,
            timeDistribution = timeDistribution,
        )
    }

    private class ArtistMutable(
        val displayName: String,
        var artworkUrl: String?,
        var listenMs: Long = 0L,
        var plays: Int = 0,
    )

    private companion object {
        const val TOP_TRACKS_LIMIT = 5
        const val TOP_ARTISTS_LIMIT = 5
        val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    }
}
