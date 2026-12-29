package com.mood.app.domain.policy

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackVisibilityPolicyTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        channelName: String = "$artist - Topic",
        trustTier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        externalPopularityRank: Int = 0,
        viewCount: Long = 0L,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 205,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w544-h544",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        channelName = channelName,
        catalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        channelTrustTier = trustTier,
        viewCount = viewCount,
        externalPopularityRank = externalPopularityRank,
    )

    @Test
    fun popularityBeatsZeroPopularityAiTopicSpamOnAmbiguousQuery() {
        val aiSpam = track(
            id = "ai-spam",
            title = "Magnolia",
            artist = "Yiozeja Riosmu",
            externalPopularityRank = 0,
        )
        val obscureCelebration = track(
            id = "obscure-cel",
            title = "Magnolia Celebration",
            artist = "Unknown Topic",
            externalPopularityRank = 0,
        )
        val playboiCarti = track(
            id = "carti-mag",
            title = "Magnolia",
            artist = "Playboi Carti",
            externalPopularityRank = 920_000,
        )
        val laufey = track(
            id = "laufey-mag",
            title = "Magnolia",
            artist = "Laufey",
            externalPopularityRank = 740_000,
        )

        val ranked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "magnolia",
            tracks = listOf(aiSpam, obscureCelebration, laufey, playboiCarti),
        )

        assertEquals(
            listOf("carti-mag", "laufey-mag", "ai-spam", "obscure-cel"),
            ranked.map { it.id },
        )
    }

    @Test
    fun personalizationBoostsLikedPlayedAndHighAffinityArtistsWhileKeepingIntentAndOfficialFirst() {
        val playboiCarti = track(
            id = "carti-mag",
            title = "Magnolia",
            artist = "Playboi Carti",
            externalPopularityRank = 920_000,
        )
        val laufey = track(
            id = "laufey-mag",
            title = "Magnolia",
            artist = "Laufey",
            externalPopularityRank = 740_000,
        )
        val keshi = track(
            id = "keshi-mag",
            title = "Magnolia",
            artist = "Keshi",
            externalPopularityRank = 450_000,
        )
        val fanCoverLiked = track(
            id = "fan-liked",
            title = "Magnolia (Acoustic Cover)",
            artist = "Random Cover",
            channelName = "Random Cover",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
        )

        // User with high affinity for Laufey (>= 0.5 -> bucket 2) sees Laufey #1 over higher-global-pop Carti
        val rankedForLaufeyFan = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "magnolia",
            tracks = listOf(fanCoverLiked, playboiCarti, keshi, laufey),
            likedTrackIds = setOf(fanCoverLiked.id),
            userArtistAffinities = mapOf("Laufey" to 0.85, "Keshi" to 0.25),
        )
        // Official intent ALWAYS stays above non-official liked fan cover; within Official:
        // Laufey (bucket 2) -> Keshi (bucket 1) -> Playboi Carti (bucket 0) -> fanCoverLiked (non-official)
        assertEquals(
            listOf("laufey-mag", "keshi-mag", "carti-mag", "fan-liked"),
            rankedForLaufeyFan.map { it.id },
        )

        // Liked Official track (bucket 3) beats played track (bucket 2) and unplayed track (bucket 0)
        val rankedWithLikedAndPlayed = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "magnolia",
            tracks = listOf(playboiCarti, laufey, keshi),
            likedTrackIds = setOf(keshi.id),
            playedTrackIds = setOf(laufey.id),
        )
        assertEquals(
            listOf("keshi-mag", "laufey-mag", "carti-mag"),
            rankedWithLikedAndPlayed.map { it.id },
        )
    }

    @Test
    fun hasStrictTokenMatch_detectsTyposWithoutEditDistanceForgiveness() {
        val magnolia = track("carti", "Magnolia", "Playboi Carti")
        val hatiHati = track("tulus", "Hati-Hati di Jalan", "Tulus")
        val nightChanges = track("od", "Night Changes", "One Direction")

        // Typos must return false so SearchViewModel can surface "Did you mean?"
        assertFalse(TrackVisibilityPolicy.hasStrictTokenMatch("mognolia", magnolia))
        assertFalse(TrackVisibilityPolicy.hasStrictTokenMatch("tuls hati hati", hatiHati))
        assertFalse(TrackVisibilityPolicy.hasStrictTokenMatch("playboy carti", magnolia))
        assertFalse(TrackVisibilityPolicy.hasStrictTokenMatch("magnolia", null))

        // Exact, prefix, and normalized Indonesian colloquial spellings must return true
        assertTrue(TrackVisibilityPolicy.hasStrictTokenMatch("magnolia", magnolia))
        assertTrue(TrackVisibilityPolicy.hasStrictTokenMatch("tulus hati hati", hatiHati))
        assertTrue(TrackVisibilityPolicy.hasStrictTokenMatch("hati hati dijalan", hatiHati))
        assertTrue(TrackVisibilityPolicy.hasStrictTokenMatch("hati2 dijalan", hatiHati))
        assertTrue(TrackVisibilityPolicy.hasStrictTokenMatch("night chan", nightChanges))
    }
}
