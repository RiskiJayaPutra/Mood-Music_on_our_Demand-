package com.mood.app.data.remote.playlist

import com.mood.app.data.remote.youtube.YouTubeMusicClient
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.ExternalPlaylistSource
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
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

class ExternalPlaylistImportClientTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun fetchPlaylist_validSpotifyEmbedNextData_parsesTitleTracksAndCapsAt100() = runTest {
        val requestCount = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount.incrementAndGet()
                if (request.path == "/embed/playlist/37i9dQZF1DXcBWIGoYBM5M") {
                    val trackItemsJson = (1..105).joinToString(",") { idx ->
                        val title = if (idx == 1) "Hati-Hati di Jalan" else "Song $idx"
                        val subtitle = if (idx == 1) "Tulus\u00A0" else "Artist $idx"
                        val duration = 180_000 + idx * 1_000
                        """{"title":"$title","subtitle":"$subtitle","duration":$duration}"""
                    }
                    val html = """
                        <!doctype html>
                        <html>
                        <head><title>Today's Top Hits | Spotify</title></head>
                        <body>
                          <script id="__NEXT_DATA__" type="application/json">
                          {
                            "props": {
                              "pageProps": {
                                "state": {
                                  "data": {
                                    "entity": {
                                      "name": "Late Night\u00A0Indo Pop",
                                      "trackList": [$trackItemsJson]
                                    }
                                  }
                                }
                              }
                            }
                          }
                          </script>
                        </body>
                        </html>
                    """.trimIndent()
                    return MockResponse().setResponseCode(200).setBody(html)
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val ytClient = mockk<YouTubeMusicClient>(relaxed = true)
            val client = ExternalPlaylistImportClient(
                okHttpClient = OkHttpClient(),
                json = json,
                youTubeMusicClient = ytClient,
                spotifyEmbedBaseUrl = "http://127.0.0.1:${server.port}",
            )

            val result = client.fetchPlaylist(
                "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc123",
            )

            assertTrue(result.isSuccess)
            val seed = result.getOrThrow()
            assertEquals(ExternalPlaylistSource.SPOTIFY, seed.source)
            assertEquals("Late Night Indo Pop", seed.title)
            assertEquals(ExternalPlaylistImportClient.MAX_IMPORT_TRACKS, seed.tracks.size)
            assertEquals("Hati-Hati di Jalan", seed.tracks[0].title)
            assertEquals("Tulus", seed.tracks[0].artistName)
            assertEquals(181, seed.tracks[0].durationSec)
            assertEquals(1, requestCount.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchPlaylist_validYouTubeAndYouTubeMusicUrls_delegatesToYouTubeClient() = runTest {
        val sampleTracks = (1..3).map { idx ->
            Track(
                id = "yt_$idx",
                title = "Track $idx",
                artistName = "Artist $idx",
                albumName = "Album",
                albumId = "",
                durationSec = 210,
                artworkUrl = "https://i.ytimg.com/vi/yt_$idx/hqdefault.jpg",
                streamUrl = "https://www.youtube.com/watch?v=yt_$idx",
                downloadUrl = null,
                isDownloadAllowed = true,
                catalogSource = TrackCatalogSource.YOUTUBE_PLAYLIST,
                channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
            )
        }
        val ytClient = mockk<YouTubeMusicClient>()
        coEvery {
            ytClient.getCuratedPlaylistDetail("PL1234567890abcdef")
        } returns Playlist(
            id = "PL1234567890abcdef",
            name = "My Chill Mix",
            description = "Curated",
            artworkUrl = null,
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = sampleTracks,
            trackCount = sampleTracks.size,
        )

        val client = ExternalPlaylistImportClient(
            okHttpClient = OkHttpClient(),
            json = json,
            youTubeMusicClient = ytClient,
            spotifyEmbedBaseUrl = "http://127.0.0.1:1",
        )

        val urls = listOf(
            "https://www.youtube.com/playlist?list=PL1234567890abcdef",
            "https://music.youtube.com/playlist?list=PL1234567890abcdef",
            "https://youtu.be/dQw4w9WgXcQ?list=PL1234567890abcdef",
        )

        for (url in urls) {
            val result = client.fetchPlaylist(url)
            assertTrue("Expected success for $url", result.isSuccess)
            val seed = result.getOrThrow()
            assertEquals(ExternalPlaylistSource.YOUTUBE, seed.source)
            assertEquals("My Chill Mix", seed.title)
            assertEquals(3, seed.tracks.size)
            assertEquals(3, seed.resolvedTracks.size)
            assertEquals("yt_1", seed.resolvedTracks.first().id)
        }

        coVerify(exactly = 3) { ytClient.getCuratedPlaylistDetail("PL1234567890abcdef") }
    }

    @Test
    fun fetchPlaylist_rejectsInvalidNonHttpsAndSsrfHostsWithoutNetworkCalls() = runTest {
        val requestCount = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount.incrementAndGet()
                return MockResponse().setResponseCode(200).setBody("ok")
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val ytClient = mockk<YouTubeMusicClient>(relaxed = true)
            val client = ExternalPlaylistImportClient(
                okHttpClient = OkHttpClient(),
                json = json,
                youTubeMusicClient = ytClient,
                spotifyEmbedBaseUrl = "http://127.0.0.1:${server.port}",
            )

            val rejectedUrls = listOf(
                "",
                "http://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
                "http://www.youtube.com/playlist?list=PL1234567890abcdef",
                "https://evil.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
                "https://open.spotify.com.evil.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
                "https://youtube.com.evil.com/playlist?list=PL1234567890abcdef",
                "https://127.0.0.1/playlist/37i9dQZF1DXcBWIGoYBM5M",
                "https://169.254.169.254/latest/meta-data/",
                "https://open.spotify.com@127.0.0.1/playlist/37i9dQZF1DXcBWIGoYBM5M",
                "https://open.spotify.com:8443/playlist/37i9dQZF1DXcBWIGoYBM5M",
                "https://open.spotify.com/track/37i9dQZF1DXcBWIGoYBM5M",
                "https://open.spotify.com/playlist/shortid",
                "https://open.spotify.com/playlist/../../etc/passwd",
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "file:///etc/passwd",
            )

            for (badUrl in rejectedUrls) {
                assertNull("Expected parsePlaylistUrl to reject: $badUrl", client.parsePlaylistUrl(badUrl))
                val result = client.fetchPlaylist(badUrl)
                assertTrue("Expected failure for: $badUrl", result.isFailure)
            }

            assertEquals(0, requestCount.get())
            coVerify(exactly = 0) { ytClient.getCuratedPlaylistDetail(any()) }
        } finally {
            server.shutdown()
        }
    }
}
