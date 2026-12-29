package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UpNextTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpNextTuningRecommenderTest {

    private lateinit var recommender: SpotifyStyleTrackRecommender

    @Before
    fun setUp() {
        recommender = SpotifyStyleTrackRecommender()
    }

    @Test
    fun upNextTuningEnum_hasExpectedLabels() {
        assertEquals("Semua", UpNextTuning.BALANCED.label)
        assertEquals("Lebih Santai", UpNextTuning.CHILLER.label)
        assertEquals("Lebih Upbeat", UpNextTuning.UPBEAT.label)
        assertEquals("Lagu Baru", UpNextTuning.DISCOVERY.label)
        assertEquals("Fokus Artis Ini", UpNextTuning.FOCUS_ARTIST.label)
    }

    @Test
    fun balanced_matchesDefaultRankingWithZeroBehaviorChange() {
        val seed = sampleTrack(id = "seed", title = "Starboy", artist = "The Weeknd")
        val candidates = listOf(
            sampleTrack(id = "en-1", title = "Dance Party Anthem", artist = "Calvin Harris"),
            sampleTrack(id = "ch-1", title = "Midnight Coffee Acoustic", artist = "John Mayer"),
            sampleTrack(id = "sd-1", title = "Heartbreak Tears", artist = "Sam Smith"),
            sampleTrack(id = "up-1", title = "Sunshine Smile", artist = "Dua Lipa"),
            sampleTrack(id = "nt-1", title = "City Horizon", artist = "Bruno Mars"),
            sampleTrack(id = "sd-2", title = "Lonely Memories", artist = "Adele"),
        )
        val baseContext = RecommendationContext(
            seedTrack = seed,
            limit = 5,
            diversityTemperature = 0.0,
        )

        val defaultRanked = recommender.recommendNext(context = baseContext, candidates = candidates)
        val balancedRanked = recommender.recommendNext(
            context = baseContext.copy(upNextTuning = UpNextTuning.BALANCED),
            candidates = candidates,
            upNextTuning = UpNextTuning.BALANCED,
        )

        assertEquals(defaultRanked.map { it.id }, balancedRanked.map { it.id })
    }

    @Test
    fun chiller_boostsChillSadRomanticAndPenalizesEnergeticTracks() {
        val seed = sampleTrack(id = "seed", title = "City Horizon", artist = "Coldplay")
        val candidates = listOf(
            // High original co-occurrence position for energetic tracks, lower for chill/sad/romantic
            sampleTrack(id = "en-1", title = "Club Party Bass", artist = "Calvin Harris"),
            sampleTrack(id = "en-2", title = "Workout Energy Power", artist = "David Guetta"),
            sampleTrack(id = "nt-1", title = "Silver Skyline", artist = "Bruno Mars"),
            sampleTrack(id = "ch-1", title = "Midnight Coffee Acoustic", artist = "John Mayer"),
            sampleTrack(id = "sd-1", title = "Heartbreak Tears", artist = "Adele"),
            sampleTrack(id = "rm-1", title = "Forever Love Romance", artist = "Ed Sheeran"),
        )

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                limit = 5,
                diversityTemperature = 0.0,
                upNextTuning = UpNextTuning.CHILLER,
            ),
            candidates = candidates,
        )
        val ids = ranked.map { it.id }

        // Top 3 must be the chill/sad/romantic tracks
        assertEquals(setOf("ch-1", "sd-1", "rm-1"), ids.take(3).toSet())
        // Neutral track must outrank penalized energetic tracks
        assertTrue(
            "Expected neutral track nt-1 ahead of energetic tracks, got $ids",
            ids.indexOf("nt-1") in 3..3,
        )
        assertTrue(
            "Energetic tracks should be pushed behind chill/neutral tracks, got $ids",
            ids.last() in setOf("en-1", "en-2"),
        )
    }

    @Test
    fun upbeat_boostsEnergeticAndHappyAndPenalizesSadAndSlowTracks() {
        val seed = sampleTrack(id = "seed", title = "City Horizon", artist = "Coldplay")
        val candidates = listOf(
            // High original co-occurrence position for sad/chill tracks, lower for upbeat/energetic
            sampleTrack(id = "sd-1", title = "Heartbreak Tears", artist = "Adele"),
            sampleTrack(id = "ch-1", title = "Slow Piano Acoustic", artist = "John Mayer"),
            sampleTrack(id = "nt-1", title = "Silver Skyline", artist = "Bruno Mars"),
            sampleTrack(id = "en-1", title = "Dance Party Anthem", artist = "Calvin Harris"),
            sampleTrack(id = "up-1", title = "Happy Summer Sunshine", artist = "Dua Lipa"),
            sampleTrack(id = "en-2", title = "Club Energy Workout", artist = "David Guetta"),
        )

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                limit = 5,
                diversityTemperature = 0.0,
                upNextTuning = UpNextTuning.UPBEAT,
            ),
            candidates = candidates,
        )
        val ids = ranked.map { it.id }

        assertEquals(setOf("en-1", "en-2", "up-1"), ids.take(3).toSet())
        assertEquals("nt-1", ids[3])
        assertTrue(
            "Sad/slow tracks must rank below neutral track, got $ids",
            ids.last() in setOf("sd-1", "ch-1"),
        )
    }

    @Test
    fun discovery_boostsFreshUnplayedTracksAndMeetsFourOfFiveUnplayedQuota() {
        val nowMs = 1_700_000_000_000L
        val oldPlayedAt = nowMs - (48L * 60L * 60L * 1000L) // Outside 24h cooldown
        val seed = sampleTrack(id = "seed", title = "Starboy", artist = "The Weeknd")

        val played1 = sampleTrack(id = "played-1", title = "Old Favorite One", artist = "Artist P1")
        val played2 = sampleTrack(id = "played-2", title = "Old Favorite Two", artist = "Artist P2")
        val played3 = sampleTrack(id = "played-3", title = "Old Favorite Three", artist = "Artist P3")
        val played4 = sampleTrack(id = "played-4", title = "Old Favorite Four", artist = "Artist P4")

        val fresh1 = sampleTrack(id = "fresh-1", title = "New Horizon", artist = "Artist F1")
        val fresh2 = sampleTrack(id = "fresh-2", title = "Neon Waves", artist = "Artist F2")
        val fresh3 = sampleTrack(id = "fresh-3", title = "Velvet Orbit", artist = "Artist F3")
        val fresh4 = sampleTrack(id = "fresh-4", title = "Glass Echo", artist = "Artist F4")

        val playedIds = setOf(played1.id, played2.id, played3.id, played4.id)
        val affinities = listOf(played1, played2, played3, played4).map {
            TrackAffinity(
                track = it,
                positivePlayCount = 2,
                earlySkipCount = 0,
                totalListenMs = 240_000L,
                lastPlayedAt = oldPlayedAt,
            )
        }
        val provenance = mapOf(
            played1.id to CandidateProvenance.TASTE_INTERSECTION_HIT,
            played2.id to CandidateProvenance.TASTE_INTERSECTION_HIT,
            played3.id to CandidateProvenance.RADIO_MIX,
            played4.id to CandidateProvenance.RADIO_MIX,
            fresh1.id to CandidateProvenance.CONTEXTUAL_SEARCH,
            fresh2.id to CandidateProvenance.CONTEXTUAL_SEARCH,
            fresh3.id to CandidateProvenance.CONTEXTUAL_SEARCH,
            fresh4.id to CandidateProvenance.CONTEXTUAL_SEARCH,
        )

        val candidates = listOf(played1, played2, played3, played4, fresh1, fresh2, fresh3, fresh4)
        val context = RecommendationContext(
            seedTrack = seed,
            historyTracks = listOf(played1, played2),
            likedTracks = listOf(played1, played2, played3),
            persistedAffinities = affinities,
            limit = 5,
            nowMs = nowMs,
            diversityTemperature = 0.0,
            candidateProvenance = provenance,
        )

        val discoveryRanked = recommender.recommendNext(
            context = context.copy(upNextTuning = UpNextTuning.DISCOVERY),
            candidates = candidates,
            upNextTuning = UpNextTuning.DISCOVERY,
        )
        val balancedRanked = recommender.recommendNext(
            context = context.copy(upNextTuning = UpNextTuning.BALANCED),
            candidates = candidates,
            upNextTuning = UpNextTuning.BALANCED,
        )

        val discoveryUnplayedCount = discoveryRanked.count { it.id !in playedIds }
        val balancedUnplayedCount = balancedRanked.count { it.id !in playedIds }

        assertEquals(5, discoveryRanked.size)
        assertTrue(
            "DISCOVERY must surface at least 4 unplayed tracks out of 5, got $discoveryUnplayedCount (${discoveryRanked.map { it.id }})",
            discoveryUnplayedCount >= 4,
        )
        assertTrue(
            "DISCOVERY should surface more fresh unplayed tracks than BALANCED ($discoveryUnplayedCount vs $balancedUnplayedCount)",
            discoveryUnplayedCount > balancedUnplayedCount,
        )
    }

    @Test
    fun focusArtist_boostsSeedArtistAndRelaxesConsecutiveCapWhileMixingPeerHits() {
        val seed = sampleTrack(id = "seed", title = "Blinding Lights", artist = "The Weeknd")
        val candidates = listOf(
            // Put peer hits first with top provenance to prove FOCUS_ARTIST overrides peer ordering
            sampleTrack(id = "peer-1", title = "Levitating", artist = "Dua Lipa"),
            sampleTrack(id = "peer-2", title = "Uptown Funk", artist = "Bruno Mars"),
            sampleTrack(id = "peer-3", title = "Circles", artist = "Post Malone"),
            sampleTrack(id = "wk-1", title = "Save Your Tears", artist = "The Weeknd"),
            sampleTrack(id = "wk-2", title = "Die For You", artist = "The Weeknd"),
            sampleTrack(id = "wk-3", title = "Starboy", artist = "The Weeknd"),
            sampleTrack(id = "wk-4", title = "After Hours", artist = "The Weeknd"),
            sampleTrack(id = "wk-5", title = "Sacrifice", artist = "The Weeknd"),
        )
        val provenance = mapOf(
            "peer-1" to CandidateProvenance.RADIO_MIX,
            "peer-2" to CandidateProvenance.RADIO_MIX,
            "peer-3" to CandidateProvenance.RADIO_MIX,
            "wk-1" to CandidateProvenance.DIRECT_RELATED,
            "wk-2" to CandidateProvenance.DIRECT_RELATED,
            "wk-3" to CandidateProvenance.DIRECT_RELATED,
            "wk-4" to CandidateProvenance.DIRECT_RELATED,
            "wk-5" to CandidateProvenance.DIRECT_RELATED,
        )
        val baseContext = RecommendationContext(
            seedTrack = seed,
            limit = 5,
            diversityTemperature = 0.0,
            candidateProvenance = provenance,
        )

        val focusRanked = recommender.recommendNext(
            context = baseContext.copy(upNextTuning = UpNextTuning.FOCUS_ARTIST),
            candidates = candidates,
            upNextTuning = UpNextTuning.FOCUS_ARTIST,
        )
        val balancedRanked = recommender.recommendNext(
            context = baseContext.copy(upNextTuning = UpNextTuning.BALANCED),
            candidates = candidates,
            upNextTuning = UpNextTuning.BALANCED,
        )

        val focusSeedCount = focusRanked.count { it.artistName == "The Weeknd" }
        val focusPeerCount = focusRanked.count { it.artistName != "The Weeknd" }
        val balancedSeedCount = balancedRanked.count { it.artistName == "The Weeknd" }

        assertEquals(5, focusRanked.size)
        assertEquals("The Weeknd", focusRanked.first().artistName)
        assertEquals("The Weeknd", focusRanked[1].artistName)
        assertEquals(4, focusSeedCount)
        assertEquals(1, focusPeerCount)
        assertTrue(
            "FOCUS_ARTIST should produce more seed-artist tracks than BALANCED ($focusSeedCount vs $balancedSeedCount)",
            focusSeedCount > balancedSeedCount,
        )
        assertNotEquals("The Weeknd", balancedRanked.first().artistName)
    }

    private fun sampleTrack(
        id: String,
        title: String,
        artist: String,
        durationSec: Int = 210,
        viewCount: Long = 20_000_000L,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "album-$id",
        durationSec = durationSec,
        artworkUrl = "https://img.example/$id.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = false,
        viewCount = viewCount,
        channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    )
}
