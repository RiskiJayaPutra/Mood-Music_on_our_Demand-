package com.mood.app.domain.recommendation

import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.remote.metadata.HybridMusicGraphEnricher
import com.mood.app.data.remote.youtube.YouTubeRadioService
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.RelatedTrackBundle
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.net.InetAddress
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the v5.3.0 Spotify/YouTube-Music-grade Next Intelligence upgrades:
 * 1. Real external metadata & collaborative related-artist graph enrichment (iTunes + Deezer + LRU cache)
 * 2. Real GenreFamily & release-year Era scoring + Related-Artist Graph bonus
 * 3. Active Session Trajectory window (last 2-3 >=30s listens steering Next)
 * 4. Time-of-Day personal & contextual affinity scoring
 * 5. Genre/vibe-safe taste seed selection in AutoplayRadioCoordinator
 */
class V53NextIntelligenceUpgradeTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    private fun officialTrack(
        id: String,
        title: String,
        artist: String,
        releaseYear: Int? = null,
        primaryGenre: String? = null,
        viewCount: Long = 10_000_000L,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "",
        albumId = "",
        durationSec = 215,
        artworkUrl = "https://img.example/$id.jpg",
        streamUrl = "https://music.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        releaseYear = releaseYear,
        channelName = "$artist - Topic",
        catalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        viewCount = viewCount,
        primaryGenre = primaryGenre,
    )

    @Test
    fun hybridMusicGraphEnricher_parsesItunesAndDeezerAndCachesResults() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/search?term=") -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "resultCount": 1,
                              "results": [
                                {
                                  "trackName": "Night Changes",
                                  "artistName": "One Direction",
                                  "primaryGenreName": "Pop",
                                  "releaseDate": "2014-11-17T08:00:00Z"
                                }
                              ]
                            }
                            """.trimIndent(),
                        )

                    path.startsWith("/search/artist?q=") -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "data": [
                                { "id": 1445284, "name": "One Direction", "nb_fan": 8500000 }
                              ]
                            }
                            """.trimIndent(),
                        )

                    path.startsWith("/artist/1445284/related") -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "data": [
                                { "id": 1, "name": "One Direction", "nb_fan": 8500000 },
                                { "id": 2, "name": "5 Seconds of Summer", "nb_fan": 4200000 },
                                { "id": 3, "name": "ZAYN", "nb_fan": 5100000 },
                                { "id": 4, "name": "Shawn Mendes", "nb_fan": 7200000 }
                              ]
                            }
                            """.trimIndent(),
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val baseUrl = "http://127.0.0.1:${server.port}"
            val enricher = HybridMusicGraphEnricher(
                okHttpClient = OkHttpClient(),
                json = json,
                itunesBaseUrl = baseUrl,
                deezerBaseUrl = baseUrl,
            )
            val seed = officialTrack("od_nc", "Night Changes", "One Direction")

            val first = enricher.enrichTrack(seed)
            assertEquals("Pop", first.primaryGenre)
            assertEquals(2014, first.releaseYear)
            assertEquals(
                listOf("5 Seconds of Summer", "ZAYN", "Shawn Mendes"),
                first.relatedArtists,
            )
            val countAfterFirst = server.requestCount
            assertEquals(3, countAfterFirst)

            // Second call must hit LRU caches with zero additional HTTP requests
            val second = enricher.enrichTrack(seed)
            assertEquals(first, second)
            assertEquals(countAfterFirst, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun hybridMusicGraphEnricher_degradesGracefullyWhenUpstreamsFail() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(503)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val baseUrl = "http://127.0.0.1:${server.port}"
            val enricher = HybridMusicGraphEnricher(
                okHttpClient = OkHttpClient(),
                json = json,
                itunesBaseUrl = baseUrl,
                deezerBaseUrl = baseUrl,
            )
            val seed = officialTrack("t1", "Unknown Track", "Artist", releaseYear = 2021, primaryGenre = "Indie Pop")
            val result = enricher.enrichTrack(seed)
            assertEquals("Indie Pop", result.primaryGenre)
            assertEquals(2021, result.releaseYear)
            assertTrue(result.relatedArtists.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun genreFamilyAndRelatedArtistGraph_boostsTruePopPeersOverClashingRock() {
        val recommender = SpotifyStyleTrackRecommender()
        val seed = officialTrack("od_nc", "Night Changes", "One Direction")
        val seedMeta = EnrichedTrackMetadata(
            primaryGenre = "Pop",
            releaseYear = 2014,
            relatedArtists = listOf("5 Seconds of Summer", "Shawn Mendes", "Harry Styles"),
        )

        val relatedPeer = officialTrack(
            id = "5sos_slsp",
            title = "She Looks So Perfect",
            artist = "5 Seconds of Summer",
            releaseYear = 2014,
            primaryGenre = "Pop",
        )
        val unrelatedAcoustic = officialTrack(
            id = "folk_1",
            title = "Quiet Campfire",
            artist = "Unknown Folk Band",
            releaseYear = 2002,
            primaryGenre = "Classical",
        )
        val clashingMetal = officialTrack(
            id = "metal_1",
            title = "Heavy Thunder",
            artist = "Iron Scream",
            releaseYear = 2004,
            primaryGenre = "Metal",
        )

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                limit = 3,
                diversityTemperature = 0.0,
                seedMetadata = seedMeta,
                candidateProvenance = mapOf(
                    clashingMetal.id to CandidateProvenance.RADIO_MIX,
                    unrelatedAcoustic.id to CandidateProvenance.RADIO_MIX,
                    relatedPeer.id to CandidateProvenance.RELATED_ARTIST_GRAPH,
                ),
            ),
            candidates = listOf(clashingMetal, unrelatedAcoustic, relatedPeer),
        )

        assertEquals(relatedPeer.id, ranked.first().id)
    }

    @Test
    fun sessionTrajectoryWindow_steersNextTowardRecentFullListens() {
        val recommender = SpotifyStyleTrackRecommender()
        val play1 = officialTrack("t1", "Midnight Walk", "Artist A", releaseYear = 2014, primaryGenre = "Pop")
        val play2 = officialTrack("t2", "City Lights", "Artist B", releaseYear = 2014, primaryGenre = "Pop")
        val play3 = officialTrack("t3", "Golden Hour", "Artist C", releaseYear = 2014, primaryGenre = "Pop")
        recommender.recordPlaybackOutcome(play1, playedDurationMs = 90_000L, wasManualSkip = false)
        recommender.recordPlaybackOutcome(play2, playedDurationMs = 95_000L, wasManualSkip = false)
        recommender.recordPlaybackOutcome(play3, playedDurationMs = 80_000L, wasManualSkip = false)

        val trajectory = recommender.getRecentPositiveTrajectory(limit = 3)
        assertEquals(listOf("t3", "t2", "t1"), trajectory.map { it.id })

        val alignedCand = officialTrack("c_pop", "Starlight Drive", "Artist D", releaseYear = 2014, primaryGenre = "Pop")
        val offTrackCand = officialTrack("c_class", "Symphony No 9", "Artist E", releaseYear = 1998, primaryGenre = "Classical")

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = play3,
                limit = 2,
                diversityTemperature = 0.0,
                candidateProvenance = mapOf(
                    offTrackCand.id to CandidateProvenance.RADIO_MIX,
                    alignedCand.id to CandidateProvenance.RADIO_MIX,
                ),
            ),
            candidates = listOf(offTrackCand, alignedCand),
        )
        assertEquals(alignedCand.id, ranked.first().id)
    }

    @Test
    fun timeOfDayAffinity_boostsPersonalLateNightFavoriteAt1AMAndMorningFavoriteAt8AM() {
        val recommender = SpotifyStyleTrackRecommender()
        val zone = ZoneId.of("Asia/Jakarta")
        val lateNightMs = ZonedDateTime.of(2026, 12, 22, 1, 15, 0, 0, zone).toInstant().toEpochMilli()
        val morningMs = ZonedDateTime.of(2026, 12, 22, 8, 30, 0, 0, zone).toInstant().toEpochMilli()

        val seed = officialTrack("seed_neutral", "Interlude", "Artist S")
        val nightCand = officialTrack("cand_night", "Horizon", "Artist Night")
        val morningCand = officialTrack("cand_morning", "Daybreak", "Artist Morning")

        val affinities = listOf(
            TrackAffinity(
                track = nightCand,
                positivePlayCount = 2,
                earlySkipCount = 0,
                totalListenMs = 600_000L,
                lastPlayedAt = lateNightMs - (48L * 60L * 60L * 1000L),
                lateNightListenMs = 560_000L,
                morningListenMs = 40_000L,
            ),
            TrackAffinity(
                track = morningCand,
                positivePlayCount = 2,
                earlySkipCount = 0,
                totalListenMs = 600_000L,
                lastPlayedAt = lateNightMs - (48L * 60L * 60L * 1000L),
                morningListenMs = 560_000L,
                lateNightListenMs = 40_000L,
            ),
        )
        val provenance = mapOf(
            morningCand.id to CandidateProvenance.RADIO_MIX,
            nightCand.id to CandidateProvenance.RADIO_MIX,
        )

        val rankedAtNight = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                persistedAffinities = affinities,
                limit = 2,
                nowMs = lateNightMs,
                timeZoneId = zone,
                diversityTemperature = 0.0,
                candidateProvenance = provenance,
            ),
            candidates = listOf(morningCand, nightCand),
        )
        assertEquals(nightCand.id, rankedAtNight.first().id)

        val rankedAtMorning = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                persistedAffinities = affinities,
                limit = 2,
                nowMs = morningMs,
                timeZoneId = zone,
                diversityTemperature = 0.0,
                candidateProvenance = provenance,
            ),
            candidates = listOf(nightCand, morningCand),
        )
        assertEquals(morningCand.id, rankedAtMorning.first().id)
    }

    @Test
    fun selectCompatibleTasteSeeds_rejectsGenreAndVibeClashingLikesEvenWithSameLanguage() = runTest {
        val libraryDao = mockk<LibraryDao>(relaxed = true)
        every { libraryDao.observeLikedTracks(any()) } returns flowOf(emptyList())
        val repo = mockk<MusicRepository>(relaxed = true)
        val recommender = SpotifyStyleTrackRecommender()
        val coordinator = com.mood.app.media.controller.AutoplayRadioCoordinator(
            libraryDao = libraryDao,
            json = json,
            scope = this,
            musicRepository = repo,
            recommender = recommender,
            settingsRepository = null,
        )

        val acousticSeed = officialTrack(
            id = "seed_acoustic",
            title = "Quiet Acoustic Guitar",
            artist = "Folk Singer",
            primaryGenre = "Acoustic",
        )
        val clashingMetalLike = officialTrack(
            id = "like_metal",
            title = "Loud Thunder",
            artist = "Linkin Park",
            primaryGenre = "Rock",
        )
        val clashingPartyLike = officialTrack(
            id = "like_party",
            title = "Club Dance Party Remix",
            artist = "DJ Pulse",
            primaryGenre = "Electronic",
        )
        val compatiblePopLike = officialTrack(
            id = "like_compat",
            title = "Soft Sunset Coffee",
            artist = "Ed Sheeran",
            primaryGenre = "Pop",
        )

        val selected = coordinator.selectCompatibleTasteSeeds(
            seedTrack = acousticSeed,
            likedTracks = listOf(clashingMetalLike, clashingPartyLike, compatiblePopLike),
            persistedAffinities = emptyList(),
            maxSeeds = 2,
        )

        assertEquals(listOf(compatiblePopLike.id), selected.map { it.id })
        assertFalse(selected.any { it.id == clashingMetalLike.id || it.id == clashingPartyLike.id })
    }

    @Test
    fun sliceRelatedBundle_preservesSeedMetadataAndContextualQueryUsesGenreFamily() {
        val seed = officialTrack("s1", "After Hours", "The Weeknd", releaseYear = 2020, primaryGenre = "R&B/Soul")
        val meta = EnrichedTrackMetadata(
            primaryGenre = "R&B/Soul",
            releaseYear = 2020,
            relatedArtists = listOf("SZA", "Frank Ocean"),
        )
        val cand = officialTrack("c1", "Kill Bill", "SZA")
        val bundle = RelatedTrackBundle(
            tracks = listOf(cand),
            provenance = mapOf(cand.id to CandidateProvenance.RELATED_ARTIST_GRAPH),
            sourceRank = mapOf(cand.id to 0),
            seedMetadata = meta,
        )
        val sliced = YouTubeRadioService.sliceRelatedBundle(bundle, limit = 5)
        assertEquals(meta, sliced.seedMetadata)

        val ctx = TrackContextExtractor.extract(seed)
        assertEquals(GenreFamily.RNB_SOUL, ctx.genreFamily)
        val query = TrackContextExtractor.buildContextualDiscoveryQuery(seed, ctx)
        assertTrue("Expected genre query hint in '$query'", query.contains("rnb soul", ignoreCase = true))
        assertTrue("Expected 2020 era hint in '$query'", query.contains("2020"))
    }
}
