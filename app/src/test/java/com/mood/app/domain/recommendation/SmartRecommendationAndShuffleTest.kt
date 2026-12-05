package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRecommendationAndShuffleTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String = "",
        releaseYear: Int? = null,
        durationSec: Int = 215,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumId = "alb-$id",
        albumName = album,
        durationSec = durationSec,
        artworkUrl = "https://img.mood.test/$id.jpg",
        streamUrl = "https://stream.mood.test/$id.m4a",
        downloadUrl = null,
        isDownloadAllowed = true,
        releaseYear = releaseYear,
    )

    @Test
    fun trackContextExtractor_detectsCovidEraAndMatchesCloserEras() {
        val covidSeed = track(
            id = "s-covid",
            title = "Pesan Terakhir",
            artist = "Lyodra",
            releaseYear = 2021,
        )
        val covidCandidate = track(
            id = "c-covid",
            title = "Lathi",
            artist = "Weird Genius",
            releaseYear = 2020,
        )
        val classicCandidate = track(
            id = "c-classic",
            title = "Kangen",
            artist = "Dewa 19",
            releaseYear = 1992,
        )

        val seedCtx = TrackContextExtractor.extract(covidSeed)
        val covidCtx = TrackContextExtractor.extract(covidCandidate)
        val classicCtx = TrackContextExtractor.extract(classicCandidate)

        assertEquals(EraBucket.ERA_COVID, seedCtx.era)
        assertEquals(EraBucket.ERA_COVID, covidCtx.era)
        assertEquals(EraBucket.CLASSIC_PRE_2010, classicCtx.era)
        assertTrue(
            "Same Covid era must score strictly higher than distant pre-2010 era",
            TrackContextExtractor.eraAffinityScore(seedCtx.era, covidCtx.era) >
                TrackContextExtractor.eraAffinityScore(seedCtx.era, classicCtx.era),
        )
        assertTrue(TrackContextExtractor.eraAffinityScore(seedCtx.era, covidCtx.era) > 0.0)
        assertTrue(TrackContextExtractor.eraAffinityScore(seedCtx.era, classicCtx.era) < 0.0)
    }

    @Test
    fun trackContextExtractor_rejectsSpedUpAndDjRemixesForStudioAcousticSeeds() {
        val sadAcoustic = track(
            id = "s-sad",
            title = "Berharap Kau Kembali (Acoustic)",
            artist = "Fabio Asher",
            releaseYear = 2022,
        )
        val studioMatch = track(
            id = "c-studio",
            title = "Sial",
            artist = "Mahalini",
            releaseYear = 2023,
        )
        val djSpedUp = track(
            id = "c-dj",
            title = "DJ Sial Jedag Jedug Viral Remix (Sped Up)",
            artist = "DJ Remix Official",
            releaseYear = 2023,
        )

        val seedCtx = TrackContextExtractor.extract(sadAcoustic)
        val studioCtx = TrackContextExtractor.extract(studioMatch)
        val djCtx = TrackContextExtractor.extract(djSpedUp)

        assertEquals(TrackStyleFlag.ACOUSTIC, seedCtx.styleFlag)
        assertEquals(TrackStyleFlag.SPED_UP, djCtx.styleFlag)
        assertTrue(TrackContextExtractor.styleAffinityScore(seedCtx.styleFlag, djCtx.styleFlag) <= -1.5)
        assertTrue(TrackContextExtractor.styleAffinityScore(seedCtx.styleFlag, studioCtx.styleFlag) >= 0.0)
    }

    @Test
    fun contextFirstRecommender_prioritizesMatchingSadVibeAndEraOverOverplayedFavoriteArtist() {
        val nowMs = 1_750_000_000_000L
        val recommender = SpotifyStyleTrackRecommender()

        val sadIndonesianSeed = track(
            id = "seed-sad-2021",
            title = "Berharap Kau Kembali - Lagu Galau Sedih",
            artist = "Fabio Asher",
            releaseYear = 2021,
        )
        val overplayedFavoriteArtist = track(
            id = "fav-hist-1",
            title = "Party Club Dance Anthem Hype",
            artist = "Favorite EDM DJ",
            releaseYear = 2012,
        )
        val matchingSadCandidate = track(
            id = "cand-sad-match",
            title = "Patah Hati Rindu Sendiri",
            artist = "Mahalini",
            releaseYear = 2021,
        )
        val overplayedFavoriteCandidate = track(
            id = "cand-fav-mismatch",
            title = "Workout Gym Party Club Dance",
            artist = "Favorite EDM DJ",
            releaseYear = 2012,
        )

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = sadIndonesianSeed,
                likedTracks = listOf(overplayedFavoriteArtist, overplayedFavoriteCandidate),
                historyTracks = List(6) { overplayedFavoriteCandidate },
                persistedAffinities = listOf(
                    TrackAffinity(
                        track = overplayedFavoriteCandidate,
                        positivePlayCount = 12,
                        earlySkipCount = 0,
                        totalListenMs = 2_400_000L,
                        lastPlayedAt = nowMs - 10L * 60L * 60L * 1000L, // 10h ago
                    ),
                ),
                limit = 2,
                nowMs = nowMs,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(overplayedFavoriteCandidate, matchingSadCandidate),
        )

        assertEquals(
            "Matching Sad + Covid-era Indonesian track must beat overplayed mismatched favorite",
            matchingSadCandidate.id,
            ranked.first().id,
        )
    }

    @Test
    fun cooldownAndFatigue_excludesRecentlyPlayedWithin6hAndDemotesHeavyRotation() {
        val nowMs = 1_750_000_000_000L
        val recommender = SpotifyStyleTrackRecommender()

        val seed = track(
            id = "seed-1",
            title = "Rindu Dalam Luka",
            artist = "Seed Singer",
            releaseYear = 2021,
        )
        val played2HoursAgo = track(
            id = "cand-2h",
            title = "Luka Yang Hilang",
            artist = "Artist A",
            releaseYear = 2021,
        )
        val heavyRotation12HoursAgo = track(
            id = "cand-heavy",
            title = "Hati Yang Sepi",
            artist = "Artist B",
            releaseYear = 2021,
        )
        val freshDiscovery = track(
            id = "cand-fresh",
            title = "Menunggu Pergi Rindu",
            artist = "Artist C",
            releaseYear = 2021,
        )

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                persistedAffinities = listOf(
                    TrackAffinity(
                        track = played2HoursAgo,
                        positivePlayCount = 2,
                        earlySkipCount = 0,
                        totalListenMs = 400_000L,
                        lastPlayedAt = nowMs - 2L * 60L * 60L * 1000L, // 2h ago -> 6h hard cooldown!
                    ),
                    TrackAffinity(
                        track = heavyRotation12HoursAgo,
                        positivePlayCount = 10,
                        earlySkipCount = 0,
                        totalListenMs = 2_000_000L,
                        lastPlayedAt = nowMs - 12L * 60L * 60L * 1000L, // 12h ago + heavy rotation
                    ),
                ),
                limit = 3,
                nowMs = nowMs,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(played2HoursAgo, heavyRotation12HoursAgo, freshDiscovery),
        )

        assertFalse(
            "Track played 2 hours ago must be excluded by 6h hard cooldown when fresh tracks exist",
            ranked.any { it.id == played2HoursAgo.id },
        )
        assertEquals(
            "Fresh matching discovery must outrank 12h-recent heavy-rotation track",
            freshDiscovery.id,
            ranked.first().id,
        )
    }

    @Test
    fun temperatureSampling_producesVarietyAcrossSessionsWhileProtectingQualityFloor() {
        val recommender = SpotifyStyleTrackRecommender()
        val seed = track(
            id = "seed-sad",
            title = "Sakit Hati Rindu",
            artist = "Fabio Asher",
            releaseYear = 2021,
        )
        val goodPool = (1..8).map { idx ->
            track(
                id = "good-$idx",
                title = "Lagu Galau Rindu $idx",
                artist = "Indonesian Singer $idx",
                releaseYear = 2021,
            )
        }
        val badClash = track(
            id = "bad-dj",
            title = "DJ Workout Phonk Party Remix Sped Up",
            artist = "DJ Clashing",
            releaseYear = 2005,
        )

        val topPicks = (1L..16L).map { seedNum ->
            val picks = recommender.recommendNext(
                context = RecommendationContext(
                    seedTrack = seed,
                    limit = 4,
                    diversityTemperature = RecommendationContext.DEFAULT_LIVE_TEMPERATURE,
                    diversitySeed = seedNum * 9973L,
                ),
                candidates = goodPool + badClash,
            )
            assertFalse(
                "Bad clashing remix must never be picked as top track",
                picks.first().id == badClash.id,
            )
            picks.first().id
        }.toSet()

        assertTrue(
            "Temperature softmax sampling across sessions should yield > 1 distinct top pick, got $topPicks",
            topPicks.size >= 2,
        )
    }

    @Test
    fun twoSkipPivot_diversifiesAwayFromSkippedArtistAndTokens() {
        val recommender = SpotifyStyleTrackRecommender()
        val skipped1 = track(id = "sk-1", title = "Sunset Acoustic Guitar", artist = "Boring Acoustic")
        val skipped2 = track(id = "sk-2", title = "Sunset Guitar Chords", artist = "Boring Acoustic")
        recommender.recordPlaybackOutcome(skipped1, playedDurationMs = 5_000L, wasManualSkip = true)
        recommender.recordPlaybackOutcome(skipped2, playedDurationMs = 4_000L, wasManualSkip = true)

        val seed = track(id = "seed-x", title = "Malam Tenang", artist = "Tulus", releaseYear = 2021)
        val similarToSkipped = track(id = "c-boring", title = "Sunset Guitar Mellow", artist = "Boring Acoustic", releaseYear = 2021)
        val freshPivot = track(id = "c-fresh", title = "Hati Di Jalan", artist = "Pamungkas", releaseYear = 2021)

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                limit = 2,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(similarToSkipped, freshPivot),
        )

        assertEquals(freshPivot.id, ranked.first().id)
    }

    @Test
    fun smartShuffleEngine_cyclesModesSeparatesArtistsAndWeavesStripsCleanly() {
        assertEquals(ShuffleMode.BALANCED, SmartShuffleEngine.nextShuffleMode(ShuffleMode.OFF))
        assertEquals(ShuffleMode.SMART, SmartShuffleEngine.nextShuffleMode(ShuffleMode.BALANCED))
        assertEquals(ShuffleMode.OFF, SmartShuffleEngine.nextShuffleMode(ShuffleMode.SMART))

        val upcoming = listOf(
            track("t1", "Song 1", "Artist A"),
            track("t2", "Song 2", "Artist A"),
            track("t3", "Song 3", "Artist B"),
            track("t4", "Song 4", "Artist B"),
            track("t5", "Song 5", "Artist C"),
            track("t6", "Song 6", "Artist D"),
        )
        val balanced = SmartShuffleEngine.buildBalancedOrder(
            upcoming = upcoming,
            anchorArtist = "Artist A",
            random = Random(42L),
        )
        assertEquals(upcoming.size, balanced.size)
        assertNotEquals("First shuffled track should avoid repeating anchor artist", "Artist A", balanced.first().artistName)
        for (i in 1 until balanced.size) {
            assertNotEquals(
                "Adjacent balanced-shuffled tracks should avoid consecutive same artist",
                balanced[i - 1].artistName,
                balanced[i].artistName,
            )
        }

        val recs = listOf(
            track("r1", "Rec 1", "Artist X"),
            track("r2", "Rec 2", "Artist Y"),
        )
        val (woven, injectedIds) = SmartShuffleEngine.weaveSmartRecommendations(
            baseUpcoming = balanced,
            recommendations = recs,
            existingTrackIds = setOf("anchor-0"),
            anchorArtist = "Artist A",
            cadence = 2,
            maxInjections = 2,
        )
        assertEquals(setOf("r1", "r2"), injectedIds)
        assertEquals(balanced.size + 2, woven.size)
        // Recs injected after index 1 (position 2) and after 2 more base tracks (position 5)
        assertTrue(woven[2].id in injectedIds)
        assertTrue(woven[5].id in injectedIds)

        val stripped = SmartShuffleEngine.stripSmartInjections(woven, injectedIds)
        assertEquals(balanced.map { it.id }, stripped.map { it.id })
    }
}
