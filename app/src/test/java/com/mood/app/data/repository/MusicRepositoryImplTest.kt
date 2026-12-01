package com.mood.app.data.repository

import com.mood.app.data.remote.jamendo.JamendoApiService
import com.mood.app.data.remote.jamendo.JamendoAuthInterceptor
import com.mood.app.data.remote.jamendo.JamendoMapper
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PlaylistSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class MusicRepositoryImplTest {

    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setUp() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
    }

    @After
    fun tearDown() {
        mockWebServer.shutdown()
    }

    private fun createRepository(clientId: String = "test-client-id"): MusicRepositoryImpl {
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = true
            explicitNulls = false
        }
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(JamendoAuthInterceptor { clientId })
            .build()
        val apiService = Retrofit.Builder()
            .baseUrl(mockWebServer.url("/"))
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(JamendoApiService::class.java)
        return MusicRepositoryImpl(apiService = apiService, mapper = JamendoMapper())
    }

    @Test
    fun getTracksByMood_attachesClientIdFuzzyTagAndAudioFormatMp32() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {
                        "status": "success",
                        "code": 0,
                        "error_message": "",
                        "results_count": 1
                      },
                      "results": [
                        {
                          "id": "101",
                          "name": "Morning Mist",
                          "duration": 185,
                          "artist_name": "LoFi Horizon",
                          "album_name": "Dawn",
                          "album_id": "55",
                          "album_image": "https://img.jamendo.com/albums/55.jpg",
                          "image": "https://img.jamendo.com/tracks/101.jpg",
                          "audio": "https://mp3d.jamendo.com/track/101.mp3",
                          "audiodownload": "https://mp3d.jamendo.com/download/101.mp3",
                          "audiodownload_allowed": true
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val repository = createRepository(clientId = "jamendo-abc")

        val result = repository.getTracksByMood(
            mood = MoodCategory.CHILL,
            page = 2,
            pageSize = 15,
        )

        assertTrue(result.isSuccess)
        val tracks = result.getOrThrow()
        assertEquals(1, tracks.size)
        val track = tracks.first()
        assertEquals("101", track.id)
        assertEquals("Morning Mist", track.title)
        assertEquals("LoFi Horizon", track.artistName)
        assertEquals("Dawn", track.albumName)
        assertEquals("55", track.albumId)
        assertEquals(185, track.durationSec)
        assertEquals("https://img.jamendo.com/albums/55.jpg", track.artworkUrl)
        assertEquals("https://mp3d.jamendo.com/track/101.mp3", track.streamUrl)
        assertEquals("https://mp3d.jamendo.com/download/101.mp3", track.downloadUrl)
        assertTrue(track.isDownloadAllowed)

        val request = mockWebServer.takeRequest()
        val requestUrl = request.requestUrl!!
        assertEquals("/tracks/", requestUrl.encodedPath)
        assertEquals("jamendo-abc", requestUrl.queryParameter("client_id"))
        assertEquals("json", requestUrl.queryParameter("format"))
        assertEquals("chill", requestUrl.queryParameter("fuzzytags"))
        assertEquals("mp32", requestUrl.queryParameter("audioformat"))
        assertEquals("popularity_total", requestUrl.queryParameter("order"))
        assertEquals("15", requestUrl.queryParameter("limit"))
        assertEquals("30", requestUrl.queryParameter("offset"))
    }

    @Test
    fun getTracksByMood_whenClientIdBlank_returnsMissingApiKeyWithoutNetworkCall() = runTest {
        val repository = createRepository(clientId = "   ")

        val result = repository.getTracksByMood(MoodCategory.FOCUS)

        assertTrue(result.isFailure)
        assertEquals(AppError.MissingApiKey, result.exceptionOrNull())
        assertEquals(0, mockWebServer.requestCount)
    }

    @Test
    fun trackMapping_setsIsDownloadAllowedFalseWhenJsonFlagFalseOrUrlBlank() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 2},
                      "results": [
                        {
                          "id": "201",
                          "name": "Flag False",
                          "duration": 120,
                          "artist_name": "Artist A",
                          "album_name": "Album A",
                          "album_id": "10",
                          "album_image": "",
                          "image": "https://img.jamendo.com/tracks/201.jpg",
                          "audio": "https://mp3d.jamendo.com/track/201.mp3",
                          "audiodownload": "https://mp3d.jamendo.com/download/201.mp3",
                          "audiodownload_allowed": false
                        },
                        {
                          "id": "202",
                          "name": "Url Blank",
                          "duration": 140,
                          "artist_name": "Artist B",
                          "album_name": "Album B",
                          "album_id": "11",
                          "album_image": "https://img.jamendo.com/albums/11.jpg",
                          "image": "",
                          "audio": "https://mp3d.jamendo.com/track/202.mp3",
                          "audiodownload": "   ",
                          "audiodownload_allowed": true
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val repository = createRepository()

        val tracks = repository.getTrendingTracks(page = 0, pageSize = 20).getOrThrow()

        assertEquals(2, tracks.size)
        assertFalse(tracks[0].isDownloadAllowed)
        assertEquals("https://mp3d.jamendo.com/download/201.mp3", tracks[0].downloadUrl)
        assertEquals("https://img.jamendo.com/tracks/201.jpg", tracks[0].artworkUrl)

        assertFalse(tracks[1].isDownloadAllowed)
        assertNull(tracks[1].downloadUrl)
    }

    @Test
    fun getCuratedPlaylistDetail_mapsTracksWithRemoteJamendoSource() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 1},
                      "results": [
                        {
                          "id": "pl-9",
                          "name": "Night Coding",
                          "description": "Deep ambient beats",
                          "image": "https://img.jamendo.com/playlists/pl-9.jpg",
                          "tracks": [
                            {
                              "id": "301",
                              "name": "Zero Latency",
                              "duration": 210,
                              "artist_name": "Synthwave",
                              "album_name": "Compiler",
                              "album_id": "88",
                              "album_image": "https://img.jamendo.com/albums/88.jpg",
                              "image": "",
                              "audio": "https://mp3d.jamendo.com/track/301.mp3",
                              "audiodownload": "",
                              "audiodownload_allowed": false
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val repository = createRepository()

        val result = repository.getCuratedPlaylistDetail("pl-9")

        assertTrue(result.isSuccess)
        val playlist = result.getOrThrow()
        assertEquals("pl-9", playlist.id)
        assertEquals("Night Coding", playlist.name)
        assertEquals("Deep ambient beats", playlist.description)
        assertEquals("https://img.jamendo.com/playlists/pl-9.jpg", playlist.artworkUrl)
        assertEquals(PlaylistSource.REMOTE_JAMENDO, playlist.source)
        assertEquals(1, playlist.trackCount)
        assertEquals(1, playlist.tracks.size)
        assertEquals("301", playlist.tracks.first().id)

        val requestUrl = mockWebServer.takeRequest().requestUrl!!
        assertEquals("/playlists/tracks/", requestUrl.encodedPath)
        assertEquals("pl-9", requestUrl.queryParameter("id"))
        assertEquals("mp32", requestUrl.queryParameter("audioformat"))
    }

    @Test
    fun searchTracks_propagatesCancellationExceptionAndMapsHttpErrorToNetworkError() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody("Server Error"))
        val repository = createRepository()

        val errorResult = repository.searchTracks(query = "ambient", mood = MoodCategory.FOCUS)
        assertTrue(errorResult.isFailure)
        assertTrue(errorResult.exceptionOrNull() is AppError.NetworkError)

        val cancellationGate = CompletableDeferred<Unit>()
        val slowApiService = object : JamendoApiService {
            override suspend fun getTracks(
                limit: Int,
                offset: Int,
                fuzzyTags: String?,
                order: String?,
                search: String?,
                audioFormat: String,
                include: String?,
            ) = throw CancellationException("Cancelled mid-flight").also {
                cancellationGate.complete(Unit)
            }

            override suspend fun getPlaylists(
                limit: Int,
                offset: Int,
                order: String,
                nameSearch: String?,
            ) = error("unused")

            override suspend fun getPlaylistTracks(
                id: String,
                audioFormat: String,
                limit: Int,
                offset: Int,
            ) = error("unused")
        }
        val cancellingRepo = MusicRepositoryImpl(slowApiService, JamendoMapper())

        var caughtCancellation: CancellationException? = null
        val job = launch {
            try {
                cancellingRepo.searchTracks(query = "lofi")
            } catch (ce: CancellationException) {
                caughtCancellation = ce
                throw ce
            }
        }
        cancellationGate.await()
        job.join()

        assertTrue(caughtCancellation != null)
    }

    @Test
    fun getCuratedPlaylists_mapsRemoteJamendoSourceAndPagination() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 1},
                      "results": [
                        {
                          "id": "pl-1",
                          "name": "Late Night Lo-Fi",
                          "description": "Warm beats",
                          "image": "https://img.jamendo.com/playlists/pl-1.jpg",
                          "tracks_count": 18
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val repository = createRepository()

        val result = repository.getCuratedPlaylists(page = 1, pageSize = 10)

        assertTrue(result.isSuccess)
        val playlist = result.getOrThrow().single()
        assertEquals("pl-1", playlist.id)
        assertEquals("Late Night Lo-Fi", playlist.name)
        assertEquals(PlaylistSource.REMOTE_JAMENDO, playlist.source)
        assertEquals(18, playlist.trackCount)
        assertTrue(playlist.tracks.isEmpty())

        val requestUrl = mockWebServer.takeRequest().requestUrl!!
        assertEquals("/playlists/", requestUrl.encodedPath)
        assertEquals("creationdate_desc", requestUrl.queryParameter("order"))
        assertEquals("10", requestUrl.queryParameter("limit"))
        assertEquals("10", requestUrl.queryParameter("offset"))
    }

    @Test
    fun getTracksByMood_whenPrimaryTracksEmpty_fallsBackToMoodPlaylistsTracks() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"headers":{"status":"success","code":0,"results_count":0},"results":[]}"""),
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 1},
                      "results": [
                        {"id": "19208", "name": "Chille", "description": ""}
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 1},
                      "results": [
                        {
                          "id": "19208",
                          "name": "Chille",
                          "tracks": [
                            {
                              "id": "4644",
                              "name": "la belle histoire",
                              "duration": "154",
                              "artist_name": "Sylvain Piron",
                              "album_id": "720",
                              "album_image": "https://usercontent.jamendo.com?type=album&id=720",
                              "image": "",
                              "audio": "https://prod-1.storage.jamendo.com/?trackid=4644",
                              "audiodownload": "https://prod-1.storage.jamendo.com/download/track/4644/mp32/",
                              "audiodownload_allowed": true
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val repository = createRepository()

        val tracks = repository.getTracksByMood(MoodCategory.CHILL, page = 0, pageSize = 20).getOrThrow()

        assertEquals(1, tracks.size)
        assertEquals("4644", tracks.first().id)
        assertEquals(154, tracks.first().durationSec)
        assertEquals("la belle histoire", tracks.first().title)

        mockWebServer.takeRequest()
        val playlistReq = mockWebServer.takeRequest().requestUrl!!
        assertEquals("/playlists/", playlistReq.encodedPath)
        assertEquals("chill", playlistReq.queryParameter("namesearch"))
        assertEquals("creationdate_desc", playlistReq.queryParameter("order"))
    }

    @Test
    fun searchTracks_whenPrimaryTracksEmpty_fallsBackToPlaylistNameSearch() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"headers":{"status":"success","code":0,"results_count":0},"results":[]}"""),
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 1},
                      "results": [{"id": "555", "name": "Focus Ambient"}]
                    }
                    """.trimIndent(),
                ),
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 1},
                      "results": [
                        {
                          "id": "555",
                          "name": "Focus Ambient",
                          "tracks": [
                            {
                              "id": "901",
                              "name": "Deep Work",
                              "duration": 180,
                              "artist_name": "Calm Node",
                              "audio": "https://prod-1.storage.jamendo.com/?trackid=901",
                              "audiodownload_allowed": false
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val repository = createRepository()

        val tracks = repository.searchTracks(query = "focus", mood = null, page = 0, pageSize = 20).getOrThrow()

        assertEquals(1, tracks.size)
        assertEquals("901", tracks.first().id)
    }

    @Test
    fun getTrendingTracks_whenPopularityWeekEmpty_fallsBackToOrderIdDesc() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"headers":{"status":"success","code":0,"results_count":0},"results":[]}"""),
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "headers": {"status": "success", "code": 0, "results_count": 1},
                      "results": [
                        {
                          "id": "777",
                          "name": "Latest Jam",
                          "duration": 120,
                          "artist_name": "Artist Z",
                          "audio": "https://prod-1.storage.jamendo.com/?trackid=777",
                          "audiodownload_allowed": true,
                          "audiodownload": "https://prod-1.storage.jamendo.com/download/track/777/mp32/"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        val repository = createRepository()

        val tracks = repository.getTrendingTracks(page = 0, pageSize = 20).getOrThrow()

        assertEquals(1, tracks.size)
        assertEquals("777", tracks.first().id)
        mockWebServer.takeRequest()
        val fallbackReq = mockWebServer.takeRequest().requestUrl!!
        assertEquals("id_desc", fallbackReq.queryParameter("order"))
    }

    @Test
    fun getCuratedPlaylistDetail_whenResultsEmpty_returnsUnknownError() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"headers": {"status": "success", "code": 0, "results_count": 0}, "results": []}"""),
        )
        val repository = createRepository()

        val result = repository.getCuratedPlaylistDetail("missing-id")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AppError.UnknownError)
    }
}
