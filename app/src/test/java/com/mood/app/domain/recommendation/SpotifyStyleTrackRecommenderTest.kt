package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track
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
