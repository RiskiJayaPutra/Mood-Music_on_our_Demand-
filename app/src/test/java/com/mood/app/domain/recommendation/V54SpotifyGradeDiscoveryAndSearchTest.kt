package com.mood.app.domain.recommendation

import com.mood.app.data.remote.metadata.HybridMusicGraphEnricher
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.data.remote.youtube.YouTubeRadioService
import com.mood.app.data.remote.youtube.YouTubeSearchService
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.OfficialChannelClassifier
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.repository.RelatedTrackBundle
import java.net.InetAddress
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
 * Verifies every v5.4.0 live-QA-discovered fix and Spotify-grade discovery/search upgrade:
 * 1. P0 Bug #1: RDAMVM (`YOUTUBE_RADIO_MIX`) clean artist channels classify as OFFICIAL_CHANNEL
 *    while unofficial lyric/cover/remix channels remain hard-demoted to NON_OFFICIAL.
 * 2. P0 Bug #2: Stratified `sliceRelatedBundle` preserves `TASTE_INTERSECTION_HIT` &
 *    `RELATED_ARTIST_GRAPH` official tracks even when `RADIO_MIX` fills 20+ slots first.
 * 3. P1 Bug #3: Label-uploaded MVs (`HITS Records` / `"HITS Records and Mahalini"`) extract
 *    the real performing artist (`"Mahalini"`) instead of collapsing under the record label.
 * 4. Multi-Artist Taste Intersection & Popularity-Ranked Peer Hits (`discoverTasteIntersectionHits`
 *    & `getArtistTopHits`) via MockWebServer.
 * 5. 5-Slot Anti-Boring Discovery Pacing guaranteeing unplayed iconic hits in Next waves.
 * 6. Smart Search fixes: prefix matching (`"night chan"` -> `"Night Changes"`), reverse-order
 *    fan lyric collapse (`Indolirik`), popularity ranking via `externalPopularityRank`, and
 *    clean music-only autocomplete filtering.
 */
class V54SpotifyGradeDiscoveryAndSearchTest {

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
        viewCount: Long = 0L,
        externalPopularityRank: Int = 0,
        tier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        channelName: String = "$artist - Topic",
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "",
        albumId = "",
        durationSec = 210,
        artworkUrl = "https://img.example/$id.jpg",
        streamUrl = "https://music.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        channelName = channelName,
        catalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        channelTrustTier = tier,
        viewCount = viewCount,
        externalPopularityRank = externalPopularityRank,
    )

    @Test
    fun rdamvmRadioMix_classifiesCleanArtistsAsOfficialWhileBlockingFanLyrics() {
        val oneDirectionRadio = OfficialChannelClassifier.classify(
            title = "Story of My Life",
            uploaderName = "One Direction",
            isUploaderVerified = false,
            catalogSource = TrackCatalogSource.YOUTUBE_RADIO_MIX,
            artworkUrl = "https://i.ytimg.com/vi/8M3Vlnu_i3c/hqdefault.jpg",
        )
        assertEquals(ChannelTrustTier.OFFICIAL_CHANNEL, oneDirectionRadio)

        val kingGnuRadio = OfficialChannelClassifier.classify(
            title = "King Gnu - 逆夢",
            uploaderName = "King Gnu official YouTube channel",
            isUploaderVerified = false,
            catalogSource = TrackCatalogSource.YOUTUBE_RADIO_MIX,
            artworkUrl = "https://i.ytimg.com/vi/M6gcoDN9jBc/hqdefault.jpg",
        )
        assertEquals(ChannelTrustTier.OFFICIAL_CHANNEL, kingGnuRadio)

        val fanLyricInRadio = OfficialChannelClassifier.classify(
            title = "Hati-Hati di Jalan - Tulus | Lirik Lagu",
            uploaderName = "Indolirik",
            isUploaderVerified = true,
            catalogSource = TrackCatalogSource.YOUTUBE_RADIO_MIX,
            artworkUrl = "https://i.ytimg.com/vi/fake/hqdefault.jpg",
        )
        assertEquals(ChannelTrustTier.NON_OFFICIAL, fanLyricInRadio)

        val collabLabel = OfficialChannelClassifier.classify(
            title = "MAHALINI - PERCUMA (OFFICIAL MUSIC VIDEO)",
            uploaderName = "HITS Records and Mahalini",
            isUploaderVerified = false,
            catalogSource = TrackCatalogSource.YOUTUBE_RELATED,
        )
        assertEquals(ChannelTrustTier.OFFICIAL_CHANNEL, collabLabel)
    }

    @Test
    fun labelUploadArtistExtraction_extractsRealPerformerInsteadOfRecordLabel() {
        assertEquals(
            "Mahalini",
            YouTubeMapper.resolveDisplayArtist(
                rawUploader = "HITS Records",
                rawTitle = "MAHALINI - BOHONGI HATI (OFFICIAL MUSIC VIDEO)",
            ),
        )
        assertEquals(
            "Mahalini",
            YouTubeMapper.resolveDisplayArtist(
                rawUploader = "HITS Records and Mahalini",
                rawTitle = "MAHALINI - PERCUMA (OFFICIAL MUSIC VIDEO)",
            ),
        )
        assertEquals(
            "Samuel Cipta",
            YouTubeMapper.resolveDisplayArtist(
                rawUploader = "HITS Records and Samuel Cipta Official",
                rawTitle = "SAMUEL CIPTA - SENJA SUDUT KOTA (OFFICIAL MUSIC VIDEO)",
            ),
        )
        assertEquals(
            "King Gnu",
            YouTubeMapper.resolveDisplayArtist(
                rawUploader = "King Gnu official YouTube channel",
                rawTitle = "Hakujitsu",
            ),
        )
    }

    @Test
    fun sliceRelatedBundle_stratifiesProvenancesSoPeerGraphTracksAreNeverDropped() {
        val radioTracks = (1..22).map { i ->
            officialTrack("r_$i", "Radio Song $i", "Radio Artist $i", tier = ChannelTrustTier.OFFICIAL_CHANNEL)
        }
        val intersectionTracks = (1..4).map { i ->
            officialTrack("ti_$i", "Intersection Hit $i", "Peer Artist $i", externalPopularityRank = 880_000)
        }
        val graphTracks = (1..4).map { i ->
            officialTrack("rg_$i", "Graph Hit $i", "Related Artist $i", externalPopularityRank = 760_000)
        }
        val all = radioTracks + intersectionTracks + graphTracks
        val prov = buildMap {
            radioTracks.forEach { put(it.id, CandidateProvenance.RADIO_MIX) }
            intersectionTracks.forEach { put(it.id, CandidateProvenance.TASTE_INTERSECTION_HIT) }
            graphTracks.forEach { put(it.id, CandidateProvenance.RELATED_ARTIST_GRAPH) }
        }
        val bundle = RelatedTrackBundle(tracks = all, provenance = prov)

        val sliced = YouTubeRadioService.sliceRelatedBundle(bundle, limit = 24)
        assertEquals(24, sliced.tracks.size)
        val slicedIds = sliced.tracks.map { it.id }.toSet()
        assertTrue(
            "All TASTE_INTERSECTION_HIT tracks must survive slicing",
            intersectionTracks.all { it.id in slicedIds },
        )
        assertTrue(
            "All RELATED_ARTIST_GRAPH tracks must survive slicing",
            graphTracks.all { it.id in slicedIds },
        )
    }

    @Test
    fun hybridMusicGraphEnricher_discoversTasteIntersectionTopHitsWithRealPopularityRank() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search/artist?q=Tulus") -> MockResponse().setBody(
                        """{"data":[{"id":10,"name":"Tulus","nb_fan":900000}]}""",
                    )
                    path.contains("/search/artist?q=Mahalini") -> MockResponse().setBody(
                        """{"data":[{"id":20,"name":"Mahalini","nb_fan":850000}]}""",
                    )
                    path.startsWith("/artist/10/related") -> MockResponse().setBody(
                        """{"data":[{"id":30,"name":"Yura Yunita"},{"id":40,"name":"Pamungkas"}]}""",
                    )
                    path.startsWith("/artist/20/related") -> MockResponse().setBody(
                        """{"data":[{"id":30,"name":"Yura Yunita"},{"id":50,"name":"Tiara Andini"}]}""",
                    )
                    path.startsWith("/artist/30/top") -> MockResponse().setBody(
                        """{"data":[{"id":301,"title":"Tutur Batin","rank":890000,"duration":215,"artist":{"id":30,"name":"Yura Yunita"}}]}""",
                    )
                    path.startsWith("/artist/40/top") -> MockResponse().setBody(
                        """{"data":[{"id":401,"title":"To The Bone","rank":820000,"duration":340,"artist":{"id":40,"name":"Pamungkas"}}]}""",
                    )
                    path.startsWith("/artist/50/top") -> MockResponse().setBody(
                        """{"data":[{"id":501,"title":"Janji Setia","rank":780000,"duration":245,"artist":{"id":50,"name":"Tiara Andini"}}]}""",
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

            // Yura Yunita appears in BOTH Tulus's and Mahalini's related graphs -> #1 intersection hit!
            val hits = enricher.discoverTasteIntersectionHits(
                seedArtist = "Tulus",
                tasteArtists = listOf("Mahalini"),
                rotationSalt = 1L,
                maxHits = 4,
            )
            assertTrue(hits.isNotEmpty())
            assertEquals("Tutur Batin", hits.first().title)
            assertEquals("Yura Yunita", hits.first().artistName)
            assertEquals(890_000, hits.first().popularityRank)
            assertTrue(hits.first().isTasteIntersection)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun antiBoringDiscoveryPacing_guaranteesUnplayedIconicHitsEvenWhenUserHasHeavyHistory() {
        val recommender = SpotifyStyleTrackRecommender()
        val seed = officialTrack("seed", "Hati-Hati di Jalan", "Tulus")
        val played1 = officialTrack("h1", "Sial", "Mahalini")
        val played2 = officialTrack("h2", "Tak Segampang Itu", "Anggi Marito")
        val played3 = officialTrack("h3", "Pesan Terakhir", "Lyodra")
        val played4 = officialTrack("h4", "Bohongi Hati", "Rizky Febian")
        val unplayed1 = officialTrack("u1", "Tutur Batin", "Yura Yunita", externalPopularityRank = 890_000)
        val unplayed2 = officialTrack("u2", "Lantas", "Juicy Luicy", externalPopularityRank = 870_000)

        val oldPlayedMs = System.currentTimeMillis() - (72L * 60L * 60L * 1000L)
        val affinities = listOf(played1, played2, played3, played4).map { t ->
            TrackAffinity(
                track = t,
                positivePlayCount = 2,
                earlySkipCount = 0,
                totalListenMs = 420_000L,
                lastPlayedAt = oldPlayedMs,
            )
        }

        val candidates = listOf(played1, played2, played3, played4, unplayed1, unplayed2)
        val provenance = mapOf(
            played1.id to CandidateProvenance.RADIO_MIX,
            played2.id to CandidateProvenance.RADIO_MIX,
            played3.id to CandidateProvenance.RADIO_MIX,
            played4.id to CandidateProvenance.RADIO_MIX,
            unplayed1.id to CandidateProvenance.TASTE_INTERSECTION_HIT,
            unplayed2.id to CandidateProvenance.TASTE_INTERSECTION_HIT,
        )

        val next = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                likedTracks = listOf(played1, played2, played3, played4),
                historyTracks = listOf(played1, played2, played3, played4),
                persistedAffinities = affinities,
                limit = 5,
                diversityTemperature = 0.0,
                candidateProvenance = provenance,
            ),
            candidates = candidates,
        )

        assertEquals(5, next.size)
        val unplayedCount = next.count { it.id == unplayed1.id || it.id == unplayed2.id }
        assertTrue("Expected >= 2 unplayed iconic hits in 5-track wave, got $unplayedCount", unplayedCount >= 2)
    }

    @Test
    fun smartSearch_prefixMatchesPartialQueryCollapsesFanLyricsAndRanksByExternalPopularity() {
        val officialNightChanges = officialTrack("od_nc", "Night Changes", "One Direction")
        assertEquals(
            1,
            TrackVisibilityPolicy.countOfficialFullIntentMatches("night chan", listOf(officialNightChanges)),
        )

        // Reverse-order fan lyric upload ("Hati-Hati di Jalan - Tulus | Lirik Lagu" by "Indolirik")
        // must collapse cleanly into Tulus's Official Art Track!
        val officialHati = officialTrack("tulus_hhdj", "Hati-Hati di Jalan", "Tulus")
        val fanIndolirik = Track(
            id = "fan_indolirik",
            title = "Hati-Hati di Jalan - Tulus | Lirik Lagu",
            artistName = "Indolirik",
            albumName = "",
            albumId = "",
            durationSec = 242,
            artworkUrl = "",
            streamUrl = "https://youtube.com/watch?v=fan_indolirik",
            downloadUrl = null,
            isDownloadAllowed = true,
            channelName = "Indolirik",
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
            channelTrustTier = ChannelTrustTier.NON_OFFICIAL,
            viewCount = 854_219L,
        )
        val rankedHati = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "hati hati dijalan",
            tracks = listOf(fanIndolirik, officialHati),
        )
        assertEquals(listOf("tulus_hhdj"), rankedHati.map { it.id })

        // Artist search with zero YouTube viewCount ranks signature hits above deep cuts via externalPopularityRank
        val deepCut = officialTrack("wk_hk", "Hong Kong", "The Weeknd", viewCount = 0L)
        val megaHit = officialTrack("wk_bl", "Blinding Lights", "The Weeknd", viewCount = 0L)
        val enriched = YouTubeSearchService.applyPopularityHints(
            tracks = listOf(deepCut, megaHit),
            topHits = listOf(
                PeerHitTrack("Blinding Lights", "The Weeknd", popularityRank = 950_000),
            ),
        )
        val rankedArtist = TrackVisibilityPolicy.rankExplicitSearchResults("the weeknd", enriched)
        assertEquals("wk_bl", rankedArtist.first().id)

        // Clean autocomplete filters karaoke, reactions, and foreign Arabic mashups for Latin queries
        val cleanSuggestions = YouTubeSearchService.filterCleanMusicSuggestions(
            query = "night chan",
            rawSuggestions = listOf(
                "night changes",
                "night changes x shayad",
                "night changes - يوه محلا الحب كمال العزي",
                "night changes x arabic",
                "night changes karaoke",
                "night changes lyrics",
                "night changes one direction",
            ),
        )
        assertEquals(listOf("night changes", "night changes one direction"), cleanSuggestions)
        assertFalse(cleanSuggestions.any { it.contains("karaoke") || it.contains("arabic") || it.contains("shayad") })
    }
}
