package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SpotifyStyleTrackRecommenderTest {

    private lateinit var recommender: SpotifyStyleTrackRecommender

    @Before
    fun setUp() {
        recommender = SpotifyStyleTrackRecommender()
    }

    @Test
    fun recommendNext_filtersDuplicateUploadsExcludedIdsAndInvalidDurations() {
        val seed = sampleTrack(id = "seed", title = "Pump It", artist = "Black Eyed Peas", durationSec = 213)
        val queueDuplicate = sampleTrack(id = "in-queue", title = "Song B", artist = "Artist B", durationSec = 200)

        val candidates = listOf(
            sampleTrack(id = "seed", title = "Pump It", artist = "Black Eyed Peas", durationSec = 213),
            sampleTrack(id = "dup-lyrics", title = "Pump It (Lyrics)", artist = "Black Eyed Peas", durationSec = 215),
            sampleTrack(id = "in-queue", title = "Song B", artist = "Artist B", durationSec = 200),
            sampleTrack(id = "too-short", title = "Snippet", artist = "Artist C", durationSec = 12),
            sampleTrack(id = "too-long", title = "1 Hour Mix", artist = "DJ X", durationSec = 3600),
            sampleTrack(id = "valid-1", title = "My Humps", artist = "Black Eyed Peas", durationSec = 250),
            sampleTrack(id = "valid-2", title = "Hey Ya!", artist = "Outkast", durationSec = 235),
        )

        val recommended = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                queueTracks = listOf(seed, queueDuplicate),
                limit = 5,
            ),
            candidates = candidates,
        )

        val ids = recommended.map { it.id }
        assertEquals(listOf("valid-2", "valid-1"), ids)
        assertFalse(ids.contains("dup-lyrics"))
        assertFalse(ids.contains("too-short"))
        assertFalse(ids.contains("too-long"))
    }

    @Test
    fun recommendNext_earlySkipPenalizesArtistAnd30sPositiveRewardBoostsVibe() {
        val seed = sampleTrack(id = "seed", title = "Midnight City", artist = "M83", durationSec = 243)
        val dislikedTrack = sampleTrack(id = "skip-1", title = "Noisy Track", artist = "Bad Artist", durationSec = 210)
        val likedSessionTrack = sampleTrack(id = "pos-1", title = "Synth Wave", artist = "Good Artist", durationSec = 220)

        // User skips Bad Artist after 7 seconds, listens to Good Artist for 35 seconds.
        recommender.recordPlaybackOutcome(dislikedTrack, playedDurationMs = 7_000L, wasManualSkip = true)
        recommender.recordPlaybackOutcome(likedSessionTrack, playedDurationMs = 35_000L, wasManualSkip = false)

        val candidates = listOf(
            // Higher original YouTube rank, but same artist as early skip -> must rank below Good Artist
            sampleTrack(id = "bad-next", title = "Another Track", artist = "Bad Artist", durationSec = 205),
            sampleTrack(id = "good-next", title = "Neon Glow", artist = "Good Artist", durationSec = 215),
        )

        val recommended = recommender.recommendNext(
            context = RecommendationContext(seedTrack = seed, limit = 2),
            candidates = candidates,
        )

        assertEquals("good-next", recommended.first().id)
    }

    @Test
    fun recommendNext_prioritizesLikedAndHistoryArtistsAndSpacesConsecutiveArtists() {
        val seed = sampleTrack(id = "seed", title = "Lofi Rain", artist = "Chillhop", durationSec = 160)
        val likedArtistTrack = sampleTrack(id = "fav-track", title = "Sunday Coffee", artist = "Nujabes", durationSec = 190)
        val historyTrack = sampleTrack(id = "hist-track", title = "Night Lights", artist = "J Dilla", durationSec = 175)

        val candidates = listOf(
            sampleTrack(id = "c1", title = "Generic Track 1", artist = "Unknown A", durationSec = 180),
            sampleTrack(id = "nujabes-1", title = "Aruarian Dance", artist = "Nujabes", durationSec = 210),
            sampleTrack(id = "nujabes-2", title = "Feather", artist = "Nujabes", durationSec = 175),
            sampleTrack(id = "jdilla-1", title = "Donuts", artist = "J Dilla", durationSec = 165),
        )

        val recommended = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                likedTracks = listOf(likedArtistTrack),
                historyTracks = listOf(historyTrack),
                limit = 4,
            ),
            candidates = candidates,
        )

        // Liked artist (Nujabes) starts first, and second slot spaces to J Dilla instead of back-to-back Nujabes.
        assertEquals("nujabes-1", recommended[0].id)
        assertTrue(recommended[1].artistName != recommended[0].artistName)
        assertEquals("jdilla-1", recommended[1].id)
    }

    @Test
    fun resetSession_clearsPreviousEarlySkips() {
        val seed = sampleTrack(id = "seed", title = "Intro", artist = "Artist Seed", durationSec = 180)
        val skipped = sampleTrack(id = "skip-id", title = "Skipped Song", artist = "Artist Skipped", durationSec = 200)

        recommender.recordPlaybackOutcome(skipped, playedDurationMs = 4_000L, wasManualSkip = true)
        val beforeReset = recommender.recommendNext(
            context = RecommendationContext(seedTrack = seed, limit = 5),
            candidates = listOf(skipped),
        )
        assertTrue(beforeReset.isEmpty())

        recommender.resetSession()
        val afterReset = recommender.recommendNext(
            context = RecommendationContext(seedTrack = seed, limit = 5),
            candidates = listOf(skipped),
        )
        assertEquals(listOf("skip-id"), afterReset.map { it.id })
    }

    @Test
    fun rankFrequentlyPlayed_filtersEarlySkippedOnlyTracksAndPrefersHigherPositivePlays() {
        val now = 10_000_000_000L
        val highFreq = TrackAffinity(
            track = sampleTrack(id = "freq-top", title = "Top Repeat", artist = "Artist 1", durationSec = 210),
            positivePlayCount = 6,
            earlySkipCount = 0,
            totalListenMs = 900_000L,
            lastPlayedAt = now - 60_000L,
        )
        val moderateFreq = TrackAffinity(
            track = sampleTrack(id = "freq-mid", title = "Good Track", artist = "Artist 2", durationSec = 200),
            positivePlayCount = 2,
            earlySkipCount = 0,
            totalListenMs = 240_000L,
            lastPlayedAt = now - 60_000L,
        )
        val quickSkipOnly = TrackAffinity(
            track = sampleTrack(id = "skip-only", title = "Skipped Track", artist = "Artist 3", durationSec = 200),
            positivePlayCount = 0,
            earlySkipCount = 3,
            totalListenMs = 12_000L,
            lastPlayedAt = now - 10_000L,
        )

        val ranked = recommender.rankFrequentlyPlayed(
            affinities = listOf(quickSkipOnly, moderateFreq, highFreq),
            nowMs = now,
            limit = 5,
        )

        assertEquals(listOf("freq-top", "freq-mid"), ranked.map { it.track.id })
    }

    @Test
    fun recommendForHomeDiscovery_excludesFrequentTracksAndPersistedSkippedArtists() {
        val seedTrack = sampleTrack(id = "seed", title = "Get Lucky", artist = "Daft Punk", durationSec = 240)
        val frequentTrack = sampleTrack(id = "freq-1", title = "One More Time", artist = "Daft Punk", durationSec = 320)
        val skippedArtistAffinity = TrackAffinity(
            track = sampleTrack(id = "skipped-seed", title = "Nope", artist = "Hated Artist", durationSec = 200),
            positivePlayCount = 0,
            earlySkipCount = 2,
            totalListenMs = 8_000L,
            lastPlayedAt = 1_000L,
        )

        val candidates = listOf(
            frequentTrack,
            sampleTrack(id = "hated-new", title = "New Hated", artist = "Hated Artist", durationSec = 210),
            sampleTrack(id = "fresh-discovery", title = "Music Sounds Better With You", artist = "Stardust", durationSec = 260),
        )

        val homeDiscovery = recommender.recommendForHomeDiscovery(
            seeds = listOf(seedTrack),
            candidates = candidates,
            affinities = listOf(skippedArtistAffinity),
            likedTracks = listOf(seedTrack),
            historyTracks = emptyList(),
            frequentTracks = listOf(frequentTrack),
            limit = 5,
        )

        assertFalse(homeDiscovery.any { it.id == frequentTrack.id })
        assertEquals("fresh-discovery", homeDiscovery.first().id)
    }

    @Test
    fun recommendNext_aggregatedPersistedArtistSkipsDoNotBlacklistFavoriteArtist() {
        val now = 10_000_000_000L
        val oldPlayedMs = now - (72L * 60L * 60L * 1000L)
        val seed = sampleTrack(id = "seed", title = "Interaksi", artist = "Tulus", durationSec = 210)
        val favPlayed = sampleTrack(id = "mahalini-hit", title = "Sial", artist = "Mahalini", durationSec = 210)
        val favSkipped = sampleTrack(id = "mahalini-skip", title = "Lagu Lain", artist = "Mahalini", durationSec = 210)
        val favCandidate = sampleTrack(id = "mahalini-new", title = "Jejak Dua", artist = "Mahalini", durationSec = 210)
        val neutralCandidate = sampleTrack(id = "lyodra-new", title = "Jejak Satu", artist = "Lyodra", durationSec = 210)

        val recommended = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                persistedAffinities = listOf(
                    TrackAffinity(
                        track = favPlayed,
                        positivePlayCount = 8,
                        earlySkipCount = 0,
                        totalListenMs = 1_500_000L,
                        lastPlayedAt = oldPlayedMs,
                    ),
                    TrackAffinity(
                        track = favSkipped,
                        positivePlayCount = 0,
                        earlySkipCount = 1,
                        totalListenMs = 5_000L,
                        lastPlayedAt = oldPlayedMs,
                    ),
                ),
                nowMs = now,
                limit = 3,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(neutralCandidate, favCandidate, favSkipped),
        )

        assertFalse("Skipped track itself remains excluded", recommended.any { it.id == favSkipped.id })
        assertEquals(
            "Skipping 1 song must not blacklist a favorite artist with net positive plays",
            favCandidate.id,
            recommended.first().id,
        )
    }

    @Test
    fun recommendNext_recentArtistTailDeduplicatesQueueAndSessionRecentTracks() {
        val seed = sampleTrack(id = "seed", title = "Intro", artist = "Seed Artist", durationSec = 210)
        val prevQ = sampleTrack(id = "prev-q", title = "Prev Q", artist = "Artist Q", durationSec = 210)
        val prevR = sampleTrack(id = "prev-r", title = "Prev R", artist = "Artist R", durationSec = 210)
        val candQ = sampleTrack(id = "cand-q", title = "Track Alpha", artist = "Artist Q", durationSec = 210)
        val candR = sampleTrack(id = "cand-r", title = "Track Beta", artist = "Artist R", durationSec = 210)

        // prevQ is present in BOTH session recentTracks and queueTracks; prevR only in queueTracks.
        recommender.recordTrackImpression(prevQ)

        val recommended = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                queueTracks = listOf(seed, prevQ, prevR),
                limit = 2,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(candQ, candR),
        )

        assertEquals(
            "Track present in both queue and recent session tracks must not be double-counted",
            candQ.id,
            recommended.first().id,
        )
    }

    @Test
    fun recommendNext_discoveryPacingPreservesCollidingReserveAndRespectsArtistCap() {
        val now = 10_000_000_000L
        val oldPlayedMs = now - (72L * 60L * 60L * 1000L)
        val seed = sampleTrack(id = "seed", title = "Seed Song", artist = "Seed Artist", durationSec = 210)
        val played = listOf(
            sampleTrack(id = "p1", title = "Played One", artist = "Artist A", durationSec = 210).copy(viewCount = 50_000_000L),
            sampleTrack(id = "p2", title = "Played Two", artist = "Artist B", durationSec = 210).copy(viewCount = 50_000_000L),
            sampleTrack(id = "p3", title = "Played Three", artist = "Artist C", durationSec = 210).copy(viewCount = 50_000_000L),
            sampleTrack(id = "p4", title = "Played Four", artist = "Artist D", durationSec = 210).copy(viewCount = 50_000_000L),
            sampleTrack(id = "p5", title = "Played Five", artist = "Artist E", durationSec = 210).copy(viewCount = 50_000_000L),
        )
        // reserve1 collides with Artist D (prevArtist of slot 4) and must NOT be discarded when skipped at slot 4.
        val reserve1 = sampleTrack(id = "u1", title = "Fresh Hit D", artist = "Artist D", durationSec = 210).copy(viewCount = 10_000_000L)
        val reserve2 = sampleTrack(id = "u2", title = "Fresh Hit F", artist = "Artist F", durationSec = 210).copy(viewCount = 10_000_000L)

        val affinities = played.map { track ->
            TrackAffinity(
                track = track,
                positivePlayCount = 2,
                earlySkipCount = 0,
                totalListenMs = 420_000L,
                lastPlayedAt = oldPlayedMs,
            )
        }
        val provenance = buildMap {
            played.forEach { put(it.id, CandidateProvenance.RADIO_MIX) }
            put(reserve1.id, CandidateProvenance.CONTEXTUAL_SEARCH)
            put(reserve2.id, CandidateProvenance.CONTEXTUAL_SEARCH)
        }
        val sourceRanks = buildMap {
            played.forEachIndexed { idx, track -> put(track.id, idx) }
            put(reserve1.id, 10)
            put(reserve2.id, 11)
        }

        val recommended = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                likedTracks = played,
                historyTracks = played,
                persistedAffinities = affinities,
                nowMs = now,
                limit = 5,
                diversityTemperature = 0.0,
                candidateProvenance = provenance,
                candidateSourceRank = sourceRanks,
            ),
            candidates = played + listOf(reserve1, reserve2),
        )

        assertEquals(5, recommended.size)
        val unplayedPlaced = recommended.count { it.id == reserve1.id || it.id == reserve2.id }
        assertEquals("Both unplayed reserves must be placed without discarding colliding reserve", 2, unplayedPlaced)
        for (i in 1 until recommended.size) {
            assertTrue(
                "Adjacent slots must remain artist-spaced",
                recommended[i].artistName != recommended[i - 1].artistName,
            )
        }
        val maxArtistCount = recommended.groupingBy { it.artistName }.eachCount().values.maxOrNull() ?: 0
        assertTrue(maxArtistCount <= SpotifyStyleTrackRecommender.MAX_PER_ARTIST_IN_BATCH)
    }

    private fun sampleTrack(
        id: String,
        title: String,
        artist: String,
        durationSec: Int,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "YouTube Music",
        albumId = "",
        durationSec = durationSec,
        artworkUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
    )
}
