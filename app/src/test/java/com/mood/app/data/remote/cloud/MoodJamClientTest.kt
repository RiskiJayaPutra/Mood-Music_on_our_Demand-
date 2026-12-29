package com.mood.app.data.remote.cloud

import com.mood.app.domain.model.JamActionType
import com.mood.app.domain.model.Track
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MoodJamClientTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    private val okHttpClient = OkHttpClient.Builder().build()

    private lateinit var server: MockWebServer
    private lateinit var client: MoodJamClient

    private val sampleTrack = Track(
        id = "fHI8X4OXluQ",
        title = "Blinding Lights",
        artistName = "The Weeknd",
        albumName = "After Hours",
        albumId = "alb_1",
        durationSec = 200,
        artworkUrl = "https://cdn.example.com/art.jpg",
        streamUrl = "",
        downloadUrl = null,
        isDownloadAllowed = false,
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val baseUrl = "http://127.0.0.1:${server.port}"
        client = MoodJamClient(
            okHttpClient = okHttpClient,
            json = json,
            baseUrl = baseUrl,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun createRoom_joinRoom_andSendAction_roundTripAgainstMockServer() = runBlocking {
        assertTrue(client.isEnabled)

        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "roomCode": "MD4K9P",
                      "hostUserId": "uid-host",
                      "hostDisplayName": "DJ Anang",
                      "currentTrack": {
                        "videoId": "fHI8X4OXluQ",
                        "title": "Blinding Lights",
                        "artistName": "The Weeknd",
                        "artworkUrl": "https://cdn.example.com/art.jpg",
                        "durationSec": 200
                      },
                      "queue": [],
                      "isPlaying": false,
                      "positionMs": 0,
                      "updatedAtMs": 1700000001000,
                      "revision": 1,
                      "participants": [
                        {
                          "userId": "uid-host",
                          "displayName": "DJ Anang",
                          "isHost": true,
                          "joinedAtMs": 1700000001000
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val created = client.createRoom(
            displayName = "DJ Anang",
            authToken = "token-host",
            initialTrack = sampleTrack,
        ).getOrThrow()

        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/v1/jam/rooms", createReq.path)
        assertEquals("Bearer token-host", createReq.getHeader("Authorization"))
        assertEquals("MD4K9P", created.roomCode)
        assertEquals("DJ Anang", created.hostDisplayName)
        assertEquals(1L, created.revision)
        assertEquals("fHI8X4OXluQ", created.currentTrack?.videoId)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "roomCode": "MD4K9P",
                      "hostUserId": "uid-host",
                      "hostDisplayName": "DJ Anang",
                      "currentTrack": {
                        "videoId": "fHI8X4OXluQ",
                        "title": "Blinding Lights",
                        "artistName": "The Weeknd",
                        "artworkUrl": "https://cdn.example.com/art.jpg",
                        "durationSec": 200
                      },
                      "queue": [],
                      "isPlaying": true,
                      "positionMs": 12000,
                      "updatedAtMs": 1700000002000,
                      "revision": 2,
                      "participants": [
                        {
                          "userId": "uid-host",
                          "displayName": "DJ Anang",
                          "isHost": true,
                          "joinedAtMs": 1700000001000
                        },
                        {
                          "userId": "uid-guest",
                          "displayName": "Rani",
                          "isHost": false,
                          "joinedAtMs": 1700000002000
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val joined = client.joinRoom(
            roomCode = "md4k9p",
            displayName = "Rani",
            authToken = "token-guest",
        ).getOrThrow()

        val joinReq = server.takeRequest()
        assertEquals("POST", joinReq.method)
        assertEquals("/v1/jam/rooms/MD4K9P/join", joinReq.path)
        assertEquals("Bearer token-guest", joinReq.getHeader("Authorization"))
        assertEquals(2, joined.participants.size)
        assertEquals(2L, joined.revision)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "roomCode": "MD4K9P",
                      "hostUserId": "uid-host",
                      "hostDisplayName": "DJ Anang",
                      "currentTrack": null,
                      "queue": [],
                      "isPlaying": true,
                      "positionMs": 30000,
                      "updatedAtMs": 1700000003000,
                      "revision": 3,
                      "participants": []
                    }
                    """.trimIndent()
                )
        )

        val afterSeek = client.sendAction(
            roomCode = "MD4K9P",
            action = JamActionType.SEEK,
            authToken = "token-host",
            positionMs = 30_000L,
        ).getOrThrow()

        val actionReq = server.takeRequest()
        assertEquals("POST", actionReq.method)
        assertEquals("/v1/jam/rooms/MD4K9P/action", actionReq.path)
        assertEquals(30_000L, afterSeek.positionMs)
        assertEquals(3L, afterSeek.revision)
    }

    @Test
    fun publishSharedPlaylist_andFetchSharedPlaylist_roundTrip() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "shareId": "AbCdEf1234",
                      "title": "Late Night Drive",
                      "creatorName": "Anang",
                      "description": "Synthwave favorites",
                      "trackCount": 1,
                      "tracks": [
                        {
                          "videoId": "fHI8X4OXluQ",
                          "title": "Blinding Lights",
                          "artistName": "The Weeknd",
                          "albumName": "After Hours",
                          "durationSec": 200,
                          "artworkUrl": "https://cdn.example.com/art.jpg"
                        }
                      ],
                      "createdAtMs": 1700000009000,
                      "shareUrl": "/share/playlist/AbCdEf1234",
                      "deepLink": "mood://playlist/shared/AbCdEf1234"
                    }
                    """.trimIndent()
                )
        )

        val link = client.publishSharedPlaylist(
            playlistName = "Late Night Drive",
            creatorName = "Anang",
            tracks = listOf(sampleTrack),
            authToken = "token-host",
            description = "Synthwave favorites",
        ).getOrThrow()

        val postReq = server.takeRequest()
        assertEquals("POST", postReq.method)
        assertEquals("/v1/playlists/shared", postReq.path)
        assertEquals("Bearer token-host", postReq.getHeader("Authorization"))
        assertEquals("AbCdEf1234", link.shareId)
        assertEquals("http://127.0.0.1:${server.port}/share/playlist/AbCdEf1234", link.shareUrl)
        assertEquals("mood://playlist/shared/AbCdEf1234", link.deepLink)
        assertEquals(1, link.trackCount)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "shareId": "AbCdEf1234",
                      "title": "Late Night Drive",
                      "creatorName": "Anang",
                      "description": "Synthwave favorites",
                      "trackCount": 1,
                      "tracks": [
                        {
                          "videoId": "fHI8X4OXluQ",
                          "title": "Blinding Lights",
                          "artistName": "The Weeknd",
                          "albumName": "After Hours",
                          "durationSec": 200,
                          "artworkUrl": "https://cdn.example.com/art.jpg"
                        }
                      ],
                      "createdAtMs": 1700000009000,
                      "shareUrl": "/share/playlist/AbCdEf1234",
                      "deepLink": "mood://playlist/shared/AbCdEf1234"
                    }
                    """.trimIndent()
                )
        )

        val snapshot = client.fetchSharedPlaylist("AbCdEf1234").getOrThrow()
        val getReq = server.takeRequest()
        assertEquals("GET", getReq.method)
        assertEquals("/v1/playlists/shared/AbCdEf1234", getReq.path)
        assertEquals("Late Night Drive", snapshot.title)
        assertEquals(1, snapshot.tracks.size)
        assertEquals("fHI8X4OXluQ", snapshot.tracks.first().id)
        assertEquals("The Weeknd", snapshot.tracks.first().artistName)
    }

    @Test
    fun unconfiguredClient_isDisabledAndFailsGracefullyWithoutNetworkCalls() = runBlocking {
        val disabledClient = MoodJamClient(
            okHttpClient = okHttpClient,
            json = json,
            baseUrl = "",
        )
        assertFalse(disabledClient.isEnabled)

        val createResult = disabledClient.createRoom("Host", "token")
        val joinResult = disabledClient.joinRoom("MD4K9P", "Guest", "token")
        val publishResult = disabledClient.publishSharedPlaylist("Mix", "Host", listOf(sampleTrack), "token")
        val fetchResult = disabledClient.fetchSharedPlaylist("AbCdEf1234")

        assertTrue(createResult.isFailure)
        assertTrue(joinResult.isFailure)
        assertTrue(publishResult.isFailure)
        assertTrue(fetchResult.isFailure)
        assertEquals(0, server.requestCount)
    }
}
