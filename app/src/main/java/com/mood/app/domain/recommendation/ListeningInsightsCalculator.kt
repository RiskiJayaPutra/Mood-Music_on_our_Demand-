package com.mood.app.domain.recommendation

import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.policy.DomainTextNormalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

enum class InsightsPeriod(
    val label: String,
    val badgeLabel: String,
    val daysBack: Int?,
) {
    THIS_MONTH("Bulan Ini", "BULAN INI", 30),
    LAST_3_MONTHS("3 Bulan", "3 BULAN TERAKHIR", 90),
    THIS_YEAR("Tahun Ini", "TAHUN INI", 365),
    ALL_TIME("Semua", "SEPANJANG WAKTU", null),
}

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
    val totalListenMs: Long = 0L,
    val totalTracksPlayed: Int = 0,
    val totalPositivePlays: Int = 0,
    val peakBucket: TimeOfDayBucket? = null,
    val topTracks: List<TrackAffinity> = emptyList(),
    val topArtists: List<ArtistInsight> = emptyList(),
    val timeDistribution: List<TimeBucketShare> = emptyList(),
    val dominantVibeLabel: String = "",
    val period: InsightsPeriod = InsightsPeriod.ALL_TIME,
) {
    fun formattedMinutesValue(): String =
        if (totalListenMs in 1L until 60_000L) "< 1" else totalListeningMinutes.toString()

    fun formattedMinutesText(): String =
        if (totalListenMs in 1L until 60_000L) "< 1 menit" else "$totalListeningMinutes menit"

    fun formattedDurationSummary(): String {
        if (totalListenMs in 1L until 60_000L) return "< 1 menit"
        val hours = totalListeningMinutes / 60L
        val remainingMinutes = totalListeningMinutes % 60L
        return when {
            hours > 0L && remainingMinutes > 0L -> "$hours jam $remainingMinutes menit"
            hours > 0L -> "$hours jam"
            else -> "$totalListeningMinutes menit"
        }
    }
}

/**
 * Computes pure Kotlin listening recap metrics from an unbounded list of [TrackAffinity] records.
 * Time-of-day bucketing runs strictly in application code via [zoneIdProvider], never in SQL.
 */
class ListeningInsightsCalculator(
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    constructor(zoneId: ZoneId) : this(zoneIdProvider = { zoneId })

    fun compute(affinities: List<TrackAffinity>): ListeningInsights =
        compute(affinities = affinities, period = InsightsPeriod.ALL_TIME)

    fun compute(
        affinities: List<TrackAffinity>,
        period: InsightsPeriod,
        nowMs: Long = System.currentTimeMillis(),
    ): ListeningInsights {
        val periodFiltered = if (period.daysBack == null) {
            affinities
        } else {
            val cutoffMs = nowMs - period.daysBack.toLong() * MILLIS_PER_DAY
            affinities.filter { it.lastPlayedAt >= cutoffMs }
        }
        // Skip-only tracks (positivePlayCount == 0) must not distort Top Tracks or Peak Hours.
        val meaningful = periodFiltered.filter { it.positivePlayCount > 0 }
        if (meaningful.isEmpty()) return ListeningInsights(period = period)

        val activeZone = zoneIdProvider()
        val timeOfDayRecommender = TimeOfDayRecommender(zoneId = activeZone)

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

        fun addBucket(bucket: TimeOfDayBucket, durationMs: Long) {
            val prev = bucketCounts[bucket] ?: (0 to 0L)
            bucketCounts[bucket] = (prev.first + 1) to (prev.second + durationMs.coerceAtLeast(0L))
        }

        meaningful.forEach { affinity ->
            val cleanArtist = affinity.track.artistName
                .trim()
                .replace(DomainTextNormalizer.TOPIC_VEVO_SUFFIX_REGEX, "")
                .trim()
                .ifBlank { affinity.track.artistName }
            val key = DomainTextNormalizer.normalizeArtist(affinity.track.artistName)
                .ifEmpty { cleanArtist.lowercase(Locale.ROOT) }
            val agg = artistAggregates.getOrPut(key) {
                ArtistMutable(displayName = cleanArtist, artworkUrl = affinity.track.artworkUrl)
            }
            agg.listenMs += affinity.totalListenMs.coerceAtLeast(0L)
            agg.plays += affinity.positivePlayCount.coerceAtLeast(0)
            if (agg.artworkUrl.isNullOrBlank() && affinity.track.artworkUrl.isNotBlank()) {
                agg.artworkUrl = affinity.track.artworkUrl
            }

            val perBucketTotal = affinity.morningListenMs.coerceAtLeast(0L) +
                affinity.afternoonListenMs.coerceAtLeast(0L) +
                affinity.eveningListenMs.coerceAtLeast(0L) +
                affinity.lateNightListenMs.coerceAtLeast(0L)

            if (perBucketTotal > 0L) {
                if (affinity.morningListenMs > 0L) addBucket(TimeOfDayBucket.MORNING, affinity.morningListenMs)
                if (affinity.afternoonListenMs > 0L) addBucket(TimeOfDayBucket.AFTERNOON, affinity.afternoonListenMs)
                if (affinity.eveningListenMs > 0L) addBucket(TimeOfDayBucket.EVENING, affinity.eveningListenMs)
                if (affinity.lateNightListenMs > 0L) addBucket(TimeOfDayBucket.LATE_NIGHT, affinity.lateNightListenMs)
            } else if (affinity.lastPlayedAt > 0L) {
                val hour = Instant.ofEpochMilli(affinity.lastPlayedAt).atZone(activeZone).hour
                val bucket = timeOfDayRecommender.currentBucket(hour)
                addBucket(bucket, affinity.totalListenMs.coerceAtLeast(0L))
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

        val dominantVibeLabel = deriveDominantVibeLabel(
            peakBucket = peakBucket,
            topTracks = topTracks,
            topArtists = topArtists,
        )

        return ListeningInsights(
            totalListeningMinutes = totalMinutes,
            totalListenMs = totalListenMs,
            totalTracksPlayed = meaningful.size,
            totalPositivePlays = totalPositivePlays,
            peakBucket = peakBucket,
            topTracks = topTracks,
            topArtists = topArtists,
            timeDistribution = timeDistribution,
            dominantVibeLabel = dominantVibeLabel,
            period = period,
        )
    }

    private fun deriveDominantVibeLabel(
        peakBucket: TimeOfDayBucket?,
        topTracks: List<TrackAffinity>,
        topArtists: List<ArtistInsight>,
    ): String {
        val sampleText = topTracks.map {
            "${it.track.title} ${it.track.albumName}".lowercase(Locale.ROOT)
        }
        val threshold = ((sampleText.size + 1) / 2).coerceAtLeast(2)
        val chillMatches = sampleText.count { text ->
            CHILL_KEYWORDS.any { text.contains(it) }
        }
        val focusMatches = sampleText.count { text ->
            FOCUS_KEYWORDS.any { text.contains(it) }
        }
        val energyMatches = sampleText.count { text ->
            ENERGY_KEYWORDS.any { text.contains(it) }
        }

        if (sampleText.size >= 2) {
            when {
                energyMatches >= threshold -> return when (peakBucket) {
                    TimeOfDayBucket.MORNING -> "Energi Pagi"
                    else -> "Ritme Penuh Energi"
                }
                focusMatches >= threshold -> return when (peakBucket) {
                    TimeOfDayBucket.AFTERNOON -> "Ritme Siang Produktif"
                    else -> "Fokus & Produktif"
                }
                chillMatches >= threshold -> return when (peakBucket) {
                    TimeOfDayBucket.LATE_NIGHT -> "Late Night Vibes"
                    TimeOfDayBucket.EVENING -> "Santai Sore Hari"
                    else -> "Nuansa Akustik & Santai"
                }
            }
        }

        return when (peakBucket) {
            TimeOfDayBucket.MORNING -> "Energi Pagi"
            TimeOfDayBucket.AFTERNOON -> "Ritme Siang Produktif"
            TimeOfDayBucket.EVENING -> "Santai Sore Hari"
            TimeOfDayBucket.LATE_NIGHT -> "Late Night Vibes"
            null -> {
                val leadShare = topArtists.firstOrNull()?.shareFraction ?: 0f
                if (leadShare >= 0.55f) "Penggemar Setia" else "Eksplorasi Musik"
            }
        }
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
        const val MILLIS_PER_DAY = 86_400_000L

        val CHILL_KEYWORDS = listOf("acoustic", "akustik", "chill", "senja", "ballad", "unplugged", "galau", "rain", "sleep")
        val FOCUS_KEYWORDS = listOf("lofi", "lo-fi", "study", "focus", "instrumental", "piano", "ambient")
        val ENERGY_KEYWORDS = listOf("remix", "workout", "gym", "phonk", "party", "dance", "edm", "club")
    }
}
