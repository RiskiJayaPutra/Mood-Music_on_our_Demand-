package com.mood.app.domain.recommendation

import com.mood.app.data.remote.youtube.YouTubeRadioService
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleArtistMonopolyPreventionTest {

    private fun officialTrack(
        id: String,
        title: String,
        artist: String,
        views: Long = 50_000_000L,
    ) = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 215,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        releaseYear = 2014,
        channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        catalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        viewCount = views,
    )

    @Test
    fun recommendNext_with20OneDirectionCandidatesInRadio_neverMonopolizesTopKOrRepeatsConsecutively() {
        val recommender = SpotifyStyleTrackRecommender()
        val seed = officialTrack("1d-seed", "Night Changes", "One Direction", 900_000_000L)

        // Simulate YouTube RDAMVM returning 20 One Direction songs at rank 0..19
        // and only 5 other pop artists at rank 20..24!
        val oneDirectionTracks = (1..20).map { i ->
            officialTrack("1d-$i", "One Direction Hit $i", "One Direction", 400_000_000L - i * 1_000_000L)
        }
        val otherArtists = listOf(
            officialTrack("jb-1", "Love Yourself", "Justin Bieber", 800_000_000L),
            officialTrack("sm-1", "Treat You Better", "Shawn Mendes", 700_000_000L),
            officialTrack("es-1", "Photograph", "Ed Sheeran", 900_000_000L),
            officialTrack("5sos-1", "Youngblood", "5 Seconds of Summer", 500_000_000L),
            officialTrack("m5-1", "Payphone", "Maroon 5", 850_000_000L),
        )
        val candidates = oneDirectionTracks + otherArtists
        val provenance = candidates.associate { it.id to CandidateProvenance.RADIO_MIX }
        val ranks = candidates.withIndex().associate { (idx, t) -> t.id to idx }

        val recs = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                queueTracks = listOf(seed),
                limit = 5,
                diversityTemperature = RecommendationContext.DEFAULT_LIVE_TEMPERATURE,
                diversitySeed = 42L,
                candidateProvenance = provenance,
                candidateSourceRank = ranks,
            ),
            candidates = candidates,
        )

        assertTrue("Expected 5 recommendations, got ${recs.size}", recs.size == 5)
        // First next song immediately after One Direction MUST be a different artist!
        assertNotEquals(
            "First Next track after One Direction should be another artist, got ${recs.map { it.artistName }}",
            "One Direction",
            recs.first().artistName,
        )
        // No two adjacent tracks may be the same artist
        for (i in 1 until recs.size) {
            assertNotEquals(
                "Adjacent duplicate artist at index $i: ${recs.map { it.artistName }}",
                recs[i - 1].artistName,
                recs[i].artistName,
            )
        }
        // Must have at least 3 distinct artists in a 5-song batch (never all One Direction!)
        val distinctArtists = recs.map { it.artistName }.toSet()
        assertTrue(
            "Expected >= 3 distinct artists, got $distinctArtists",
            distinctArtists.size >= 3,
        )
    }

    @Test
    fun buildDiverseEnrichmentQuery_avoidsSeedArtistNameWhenSameArtistAlreadyPopulated() {
        val seed = officialTrack("1d-seed", "What Makes You Beautiful", "One Direction")
        val ctx = TrackContextExtractor.extract(seed)
        val query = YouTubeRadioService.buildDiverseEnrichmentQuery(
            seedTrack = seed,
            seedContext = ctx,
            tasteSeedTracks = emptyList(),
            preferNonSeedArtistQuery = true,
        )
        assertTrue(query.isNotBlank())
        assertFalse(
            "Diverse enrichment query should not repeat seed artist when already populated: '$query'",
            query.contains("one direction", ignoreCase = true),
        )
    }
}
