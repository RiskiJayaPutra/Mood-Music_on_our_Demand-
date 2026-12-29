package com.mood.app.data.remote.metadata

import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridMusicGraphEnricherTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun searchTrackPopularityHints_parsesSortsDescendingByRankAndCachesFor6Hours() = runTest {
        val requestCount = AtomicInteger(0)
        val clock = AtomicLong(1_000_000L)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/search/track")) {
                    requestCount.incrementAndGet()
                    return MockResponse().setBody(
                        """
                        {
                          "data": [
                            {"id": 1, "title": "Magnolia", "rank": 740000, "duration": 180, "artist": {"id": 11, "name": "Laufey"}},
                            {"id": 2, "title": "Magnolia", "rank": 925000, "duration": 181, "artist": {"id": 12, "name": "Playboi Carti"}},
                            {"id": 3, "title": "Magnolia", "rank": -50, "duration": 190, "artist": {"id": 13, "name": "Obscure"}},
                            {"id": 4, "title": "Magnolia", "rank": 600000, "duration": 181, "artist": {"id": 12, "name": "Playboi Carti"}}
                          ]
                        }
                        """.trimIndent(),
                    )
                }
                return MockResponse().setResponseCode(404)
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
                clockMs = { clock.get() },
            )

            val first = enricher.searchTrackPopularityHints("magnolia", limit = 15)
            assertEquals(3, first.size)
            assertEquals("Playboi Carti", first[0].artistName)
            assertEquals(925_000, first[0].popularityRank)
            assertEquals("Laufey", first[1].artistName)
            assertEquals(740_000, first[1].popularityRank)
            assertEquals("Obscure", first[2].artistName)
            assertEquals(0, first[2].popularityRank)
            assertEquals(1, requestCount.get())

            // Within 6h TTL -> cached hit, zero extra HTTP requests
            clock.addAndGet(5L * 60L * 60L * 1000L)
            val cached = enricher.searchTrackPopularityHints("  Magnolia ", limit = 15)
            assertEquals(first, cached)
            assertEquals(1, requestCount.get())

            // Past 6h TTL -> refreshes from Deezer
            clock.addAndGet(2L * 60L * 60L * 1000L)
            enricher.searchTrackPopularityHints("magnolia", limit = 15)
            assertEquals(2, requestCount.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun searchTrackPopularityHints_returnsEmptyOnTimeoutOrServerError() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("slow") -> MockResponse()
                        .setBodyDelay(1_500L, TimeUnit.MILLISECONDS)
                        .setBody("""{"data":[{"id":1,"title":"Slow","rank":900000,"artist":{"id":1,"name":"A"}}]}""")
                    else -> MockResponse().setResponseCode(500)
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

            assertTrue(enricher.searchTrackPopularityHints("slow song").isEmpty())
            assertTrue(enricher.searchTrackPopularityHints("failing song").isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun searchArtists_mapsBestPictureSkippingPlaceholdersAndFormatsFanLabels() = runTest {
        val requestCount = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().startsWith("/search/artist")) {
                    requestCount.incrementAndGet()
                    return MockResponse().setBody(
                        """
                        {
                          "data": [
                            {
                              "id": 101,
                              "name": "Tulus",
                              "nb_fan": 1240000,
                              "picture_xl": "https://cdn-images.dzcdn.net/images/artist/abc123/1000x1000.jpg",
                              "picture_big": "https://cdn-images.dzcdn.net/images/artist/abc123/500x500.jpg",
                              "picture_medium": "https://cdn-images.dzcdn.net/images/artist/abc123/250x250.jpg"
                            },
                            {
                              "id": 102,
                              "name": "Idgitaf",
                              "nb_fan": 45300,
                              "picture_xl": "https://e-cdns-images.dzcdn.net/images/artist//1000x1000-000000-80-0-0.jpg",
                              "picture_big": "https://cdn-images.dzcdn.net/images/artist/def456/500x500.jpg",
                              "picture_medium": "https://cdn-images.dzcdn.net/images/artist/def456/250x250.jpg"
                            },
                            {
                              "id": 103,
                              "name": "Indie Newcomer",
                              "nb_fan": 0,
                              "picture_xl": "https://e-cdns-images.dzcdn.net/images/artist/d41d8cd98f00b204e9800998ecf8427e/1000x1000.jpg",
                              "picture_big": "",
                              "picture_medium": "   "
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                }
                return MockResponse().setResponseCode(404)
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

            val artists = enricher.searchArtists("tulus", limit = 10)
            assertEquals(3, artists.size)

            assertEquals("deezer_artist:101", artists[0].id)
            assertEquals("Tulus", artists[0].name)
            assertEquals("1.2M penggemar", artists[0].subtitle)
            assertEquals("https://cdn-images.dzcdn.net/images/artist/abc123/1000x1000.jpg", artists[0].artworkUrl)

            // Placeholder picture_xl with empty hash "//" skipped -> falls back to picture_big
            assertEquals("deezer_artist:102", artists[1].id)
            assertEquals("45.3K penggemar", artists[1].subtitle)
            assertEquals("https://cdn-images.dzcdn.net/images/artist/def456/500x500.jpg", artists[1].artworkUrl)

            // MD5 empty-string placeholder & blank fallbacks -> null artwork, 0 fans -> "Artis"
            assertEquals("deezer_artist:103", artists[2].id)
            assertEquals("Artis", artists[2].subtitle)
            assertNull(artists[2].artworkUrl)

            // Cached search + warmed artist avatar cache -> zero extra HTTP calls
            val cachedArtists = enricher.searchArtists("tulus", limit = 10)
            assertEquals(artists, cachedArtists)
            val warmedAvatar = enricher.resolveArtistAvatarUrl("Tulus")
            assertEquals("https://cdn-images.dzcdn.net/images/artist/abc123/1000x1000.jpg", warmedAvatar)
            assertEquals(1, requestCount.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun resolveArtistAvatarUrl_cachesHdPortraitFor12HoursAndPrefersPopularExactMatch() = runTest {
        val requestCount = AtomicInteger(0)
        val clock = AtomicLong(5_000_000L)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().startsWith("/search/artist")) {
                    requestCount.incrementAndGet()
                    return MockResponse().setBody(
                        """
                        {
                          "data": [
                            {
                              "id": 201,
                              "name": "Laufey",
                              "nb_fan": 12,
                              "picture_xl": "https://cdn-images.dzcdn.net/images/artist/obscure/1000x1000.jpg"
                            },
                            {
                              "id": 202,
                              "name": "Laufey",
                              "nb_fan": 2500000,
                              "picture_xl": "https://cdn-images.dzcdn.net/images/artist/real_laufey/1000x1000.jpg"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                }
                return MockResponse().setResponseCode(404)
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
                clockMs = { clock.get() },
            )

            val url = enricher.resolveArtistAvatarUrl("Laufey")
            assertEquals("https://cdn-images.dzcdn.net/images/artist/real_laufey/1000x1000.jpg", url)
            assertEquals(1, requestCount.get())

            // Cached for 12h
            clock.addAndGet(11L * 60L * 60L * 1000L)
            assertEquals(url, enricher.resolveArtistAvatarUrl("laufey"))
            assertEquals(1, requestCount.get())

            // Expires after 12h
            clock.addAndGet(2L * 60L * 60L * 1000L)
            assertEquals(url, enricher.resolveArtistAvatarUrl("Laufey"))
            assertEquals(2, requestCount.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun getRelatedArtistSummaries_preservesBestPicturesFormatsFanCountsAndCachesInRelatedGraph() = runTest {
        val searchRequests = AtomicInteger(0)
        val relatedRequests = AtomicInteger(0)
        val clock = AtomicLong(10_000_000L)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/search/artist") -> {
                        searchRequests.incrementAndGet()
                        MockResponse().setBody(
                            """
                            {
                              "data": [
                                {
                                  "id": 500,
                                  "name": "Tulus",
                                  "nb_fan": 1500000,
                                  "picture_xl": "https://cdn-images.dzcdn.net/images/artist/tulus/1000x1000.jpg"
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    }
                    path.startsWith("/artist/500/related") -> {
                        relatedRequests.incrementAndGet()
                        MockResponse().setBody(
                            """
                            {
                              "data": [
                                {
                                  "id": 501,
                                  "name": "Hindia",
                                  "nb_fan": 1240000,
                                  "picture_xl": "https://cdn-images.dzcdn.net/images/artist/hindia/1000x1000.jpg",
                                  "picture_big": "https://cdn-images.dzcdn.net/images/artist/hindia/500x500.jpg",
                                  "picture_medium": "https://cdn-images.dzcdn.net/images/artist/hindia/250x250.jpg"
                                },
                                {
                                  "id": 502,
                                  "name": "Nadin Amizah",
                                  "nb_fan": 890500,
                                  "picture_xl": "https://e-cdns-images.dzcdn.net/images/artist//1000x1000.jpg",
                                  "picture_big": "https://cdn-images.dzcdn.net/images/artist/nadin/500x500.jpg",
                                  "picture_medium": "https://cdn-images.dzcdn.net/images/artist/nadin/250x250.jpg"
                                },
                                {
                                  "id": 503,
                                  "name": "Pamungkas",
                                  "nb_fan": 650,
                                  "picture_xl": "",
                                  "picture_big": "",
                                  "picture_medium": "https://cdn-images.dzcdn.net/images/artist/pamungkas/250x250.jpg"
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    }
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
                clockMs = { clock.get() },
            )

            val related = enricher.getRelatedArtistSummaries("Tulus", limit = 8)
            assertEquals(3, related.size)
            assertEquals("deezer_artist:501", related[0].id)
            assertEquals("Hindia", related[0].name)
            assertEquals("1.2M penggemar", related[0].subtitle)
            assertEquals("https://cdn-images.dzcdn.net/images/artist/hindia/1000x1000.jpg", related[0].artworkUrl)

            assertEquals("Nadin Amizah", related[1].name)
            assertEquals("890.5K penggemar", related[1].subtitle)
            assertEquals("https://cdn-images.dzcdn.net/images/artist/nadin/500x500.jpg", related[1].artworkUrl)

            assertEquals("Pamungkas", related[2].name)
            assertEquals("650 penggemar", related[2].subtitle)
            assertEquals("https://cdn-images.dzcdn.net/images/artist/pamungkas/250x250.jpg", related[2].artworkUrl)

            assertEquals(1, searchRequests.get())
            assertEquals(1, relatedRequests.get())

            // Cached hit respects limit and makes zero additional HTTP calls
            clock.addAndGet(6L * 60L * 60L * 1000L)
            val cachedLimited = enricher.getRelatedArtistSummaries("tulus", limit = 2)
            assertEquals(2, cachedLimited.size)
            assertEquals("Hindia", cachedLimited[0].name)
            assertEquals("Nadin Amizah", cachedLimited[1].name)
            assertEquals(1, searchRequests.get())
            assertEquals(1, relatedRequests.get())

            // Expired after 12h -> refreshes
            clock.addAndGet(7L * 60L * 60L * 1000L)
            val refreshed = enricher.getRelatedArtistSummaries("Tulus", limit = 8)
            assertEquals(3, refreshed.size)
            assertEquals(2, relatedRequests.get())
        } finally {
            server.shutdown()
        }
    }
}
