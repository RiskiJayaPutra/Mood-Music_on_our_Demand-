package com.mood.backend

import com.mood.backend.model.AppReleaseResponse
import com.mood.backend.model.CreateJamRoomRequest
import com.mood.backend.model.CreateSharedPlaylistRequest
import com.mood.backend.model.JamActionRequest
import com.mood.backend.model.JamRoomSnapshot
import com.mood.backend.model.JamTrackDto
import com.mood.backend.model.JoinJamRoomRequest
import com.mood.backend.model.SharedPlaylistResponse
import com.mood.backend.model.SharedPlaylistTrackDto
import com.mood.backend.security.MoodRequestAuthVerifier
import com.mood.backend.security.RsaPublicKeyProvider
import com.mood.backend.service.JamRoomManager
import com.mood.backend.service.MoodBackendServices
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import java.security.interfaces.RSAPublicKey
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JamAndSharedPlaylistRoutesTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val testEdgeSecret = "test-edge-secret-v60-0123456789abcdef"

    private fun testAuthVerifier(): MoodRequestAuthVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = "mood-test-project",
        edgeSharedSecret = testEdgeSecret,
        rsaKeyProvider = object : RsaPublicKeyProvider {
            override fun getKey(kid: String): RSAPublicKey? = null
        },
        staticBearerTokens = mapOf(
            "host-token" to "uid-host",
            "guest-token" to "uid-guest",
        )
    )

    private val sampleTrackA = JamTrackDto(
        videoId = "fHI8X4OXluQ",
        title = "Blinding Lights",
        artistName = "The Weeknd",
        artworkUrl = "https://cdn.example.com/art1.jpg",
        durationSec = 200
    )

    private val sampleTrackB = JamTrackDto(
        videoId = "TUVcZfQe-Kw",
        title = "Levitating",
        artistName = "Dua Lipa",
        artworkUrl = "https://cdn.example.com/art2.jpg",
        durationSec = 203
    )

    @Test
    fun jamRoomLifecycle_hostVsParticipantPermissions_andMonotonicRevision() = testApplication {
        val jamManager = JamRoomManager()
        application {
            moodModule(
                services = MoodBackendServices(),
                authVerifier = testAuthVerifier(),
                jamRoomManager = jamManager
            )
        }

        // Unauthenticated create fails with 401
        val unauthResp = client.post("/v1/jam/rooms") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(CreateJamRoomRequest(displayName = "Anon")))
        }
        assertEquals(HttpStatusCode.Unauthorized, unauthResp.status)

        // Host creates room
        val createResp = client.post("/v1/jam/rooms") {
            header(HttpHeaders.Authorization, "Bearer host-token")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(CreateJamRoomRequest(displayName = "DJ Host", initialTrack = sampleTrackA)))
        }
        assertEquals(HttpStatusCode.Created, createResp.status)
        val created = json.decodeFromString(JamRoomSnapshot.serializer(), createResp.bodyAsText())
        assertTrue(created.roomCode.matches(Regex("^[A-Z0-9]{6}$")))
        assertEquals("uid-host", created.hostUserId)
        assertEquals("DJ Host", created.hostDisplayName)
        assertEquals(1L, created.revision)
        assertEquals(1, created.participants.size)
        assertEquals(sampleTrackA.videoId, created.currentTrack?.videoId)

        // Guest joins room
        val joinResp = client.post("/v1/jam/rooms/${created.roomCode}/join") {
            header(HttpHeaders.Authorization, "Bearer guest-token")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(JoinJamRoomRequest(displayName = "Listener Budi")))
        }
        assertEquals(HttpStatusCode.OK, joinResp.status)
        val joined = json.decodeFromString(JamRoomSnapshot.serializer(), joinResp.bodyAsText())
        assertEquals(2L, joined.revision)
        assertEquals(2, joined.participants.size)
        assertFalse(joined.participants.first { it.userId == "uid-guest" }.isHost)

        // Guest CANNOT send host-only actions (PLAY, PAUSE, SEEK, SET_TRACK, NEXT) -> 403
        for (hostAction in listOf(
            JamActionRequest("PLAY"),
            JamActionRequest("PAUSE"),
            JamActionRequest("SEEK", positionMs = 15_000L),
            JamActionRequest("SET_TRACK", track = sampleTrackB),
            JamActionRequest("NEXT")
        )) {
            val forbiddenResp = client.post("/v1/jam/rooms/${created.roomCode}/action") {
                header(HttpHeaders.Authorization, "Bearer guest-token")
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(hostAction))
            }
            assertEquals(HttpStatusCode.Forbidden, forbiddenResp.status)
        }

        // Guest CAN ADD_QUEUE -> 200 and revision increments
        val addQueueResp = client.post("/v1/jam/rooms/${created.roomCode}/action") {
            header(HttpHeaders.Authorization, "Bearer guest-token")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(JamActionRequest("ADD_QUEUE", track = sampleTrackB)))
        }
        assertEquals(HttpStatusCode.OK, addQueueResp.status)
        val afterQueue = json.decodeFromString(JamRoomSnapshot.serializer(), addQueueResp.bodyAsText())
        assertEquals(3L, afterQueue.revision)
        assertEquals(listOf(sampleTrackB), afterQueue.queue)

        // Host PLAY, SEEK, NEXT advance state and strictly increase revision
        val playResp = client.post("/v1/jam/rooms/${created.roomCode}/action") {
            header(HttpHeaders.Authorization, "Bearer host-token")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(JamActionRequest("PLAY", positionMs = 5_000L)))
        }
        assertEquals(HttpStatusCode.OK, playResp.status)
        val afterPlay = json.decodeFromString(JamRoomSnapshot.serializer(), playResp.bodyAsText())
        assertTrue(afterPlay.isPlaying)
        assertEquals(5_000L, afterPlay.positionMs)
        assertEquals(4L, afterPlay.revision)

        val nextResp = client.post("/v1/jam/rooms/${created.roomCode}/action") {
            header(HttpHeaders.Authorization, "Bearer host-token")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(JamActionRequest("NEXT")))
        }
        assertEquals(HttpStatusCode.OK, nextResp.status)
        val afterNext = json.decodeFromString(JamRoomSnapshot.serializer(), nextResp.bodyAsText())
        assertEquals(sampleTrackB.videoId, afterNext.currentTrack?.videoId)
        assertTrue(afterNext.queue.isEmpty())
        assertEquals(0L, afterNext.positionMs)
        assertEquals(5L, afterNext.revision)

        // GET room returns latest state; unknown room returns 404
        val getResp = client.get("/v1/jam/rooms/${created.roomCode}") {
            header(HttpHeaders.Authorization, "Bearer guest-token")
        }
        assertEquals(HttpStatusCode.OK, getResp.status)
        val fetched = json.decodeFromString(JamRoomSnapshot.serializer(), getResp.bodyAsText())
        assertEquals(5L, fetched.revision)

        val missingResp = client.get("/v1/jam/rooms/ZZZZ99") {
            header(HttpHeaders.Authorization, "Bearer guest-token")
        }
        assertEquals(HttpStatusCode.NotFound, missingResp.status)
    }

    @Test
    fun jamRoomWebSocket_broadcastsUpdatesAndCleansUpParticipantOnDisconnect() = testApplication {
        val jamManager = JamRoomManager()
        application {
            moodModule(
                services = MoodBackendServices(),
                authVerifier = testAuthVerifier(),
                jamRoomManager = jamManager
            )
        }

        val createResp = client.post("/v1/jam/rooms") {
            header(HttpHeaders.Authorization, "Bearer host-token")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(CreateJamRoomRequest(displayName = "HostDJ", initialTrack = sampleTrackA)))
        }
        assertEquals(HttpStatusCode.Created, createResp.status)
        val roomCode = json.decodeFromString(JamRoomSnapshot.serializer(), createResp.bodyAsText()).roomCode

        val wsClient = createClient {
            install(WebSockets)
        }

        // Guest connects via WebSocket with query token
        wsClient.webSocket("/v1/jam/rooms/$roomCode/ws?token=guest-token&displayName=GuestWS") {
            // 1. Initial replayed snapshot shows guest joined (2 participants)
            val firstFrame = withTimeout(3_000) { incoming.receive() as Frame.Text }
            val firstSnap = json.decodeFromString(JamRoomSnapshot.serializer(), firstFrame.readText())
            assertEquals(2, firstSnap.participants.size)

            // 2. Host triggers PLAY via REST -> WebSocket listener receives live broadcast!
            val playResp = client.post("/v1/jam/rooms/$roomCode/action") {
                header(HttpHeaders.Authorization, "Bearer host-token")
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(JamActionRequest("PLAY", positionMs = 12_345L)))
            }
            assertEquals(HttpStatusCode.OK, playResp.status)

            val playFrame = withTimeout(3_000) { incoming.receive() as Frame.Text }
            val playSnap = json.decodeFromString(JamRoomSnapshot.serializer(), playFrame.readText())
            assertTrue(playSnap.isPlaying)
            assertEquals(12_345L, playSnap.positionMs)
            assertTrue(playSnap.revision > firstSnap.revision)

            // 3. Guest sends ADD_QUEUE JSON frame directly over WebSocket -> receives updated snapshot!
            send(Frame.Text(json.encodeToString(JamActionRequest("ADD_QUEUE", track = sampleTrackB))))
            val queueFrame = withTimeout(3_000) { incoming.receive() as Frame.Text }
            val queueSnap = json.decodeFromString(JamRoomSnapshot.serializer(), queueFrame.readText())
            assertEquals(1, queueSnap.queue.size)
            assertEquals(sampleTrackB.videoId, queueSnap.queue.first().videoId)
        }

        // After guest WebSocket disconnects, wait briefly for server close frame handler to clean up participant
        withTimeout(3_000) {
            while ((jamManager.getRoom(roomCode)?.participants?.size ?: 0) != 1) {
                delay(20)
            }
        }
        val afterDisconnect = jamManager.getRoom(roomCode)
        assertNotNull(afterDisconnect)
        assertEquals(1, afterDisconnect.participants.size)
        assertEquals("uid-host", afterDisconnect.participants.first().userId)
    }

    @Test
    fun sharedPlaylist_creationFetchHtmlOpenGraphAndXssEscaping() = testApplication {
        val services = MoodBackendServices()
        application {
            moodModule(services = services, authVerifier = testAuthVerifier())
        }

        // Reject empty tracks (422)
        val emptyResp = client.post("/v1/playlists/shared") {
            header(HttpHeaders.Authorization, "Bearer host-token")
            contentType(ContentType.Application.Json)
            setBody(
                json.encodeToString(
                    CreateSharedPlaylistRequest(
                        title = "Empty List",
                        tracks = emptyList()
                    )
                )
            )
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, emptyResp.status)

        // Create shared playlist with XSS payload in title, creator, description, track title & artist
        val xssTitle = """Night Vibes <script>alert("xss")</script> & "Chill" 'Mix'"""
        val xssCreator = """<b>Hacker</b> & 'Friend'"""
        val xssTrackTitle = """<img src=x onerror=alert(1)> Track"""
        val createResp = client.post("/v1/playlists/shared") {
            header(HttpHeaders.Authorization, "Bearer host-token")
            contentType(ContentType.Application.Json)
            setBody(
                json.encodeToString(
                    CreateSharedPlaylistRequest(
                        title = xssTitle,
                        creatorName = xssCreator,
                        description = """Desc <script>evil()</script>""",
                        tracks = listOf(
                            SharedPlaylistTrackDto(
                                videoId = "fHI8X4OXluQ",
                                title = xssTrackTitle,
                                artistName = "The <Weeknd>",
                                durationSec = 200,
                                artworkUrl = "https://cdn.example.com/cover.jpg"
                            ),
                            SharedPlaylistTrackDto(
                                videoId = "TUVcZfQe-Kw",
                                title = "Safe Track",
                                artistName = "Dua Lipa",
                                durationSec = 203,
                                artworkUrl = "javascript:alert(1)"
                            )
                        )
                    )
                )
            )
        }
        assertEquals(HttpStatusCode.Created, createResp.status)
        val created = json.decodeFromString(SharedPlaylistResponse.serializer(), createResp.bodyAsText())
        assertEquals(10, created.shareId.length)
        assertEquals("/share/playlist/${created.shareId}", created.shareUrl)
        assertEquals("mood://playlist/shared/${created.shareId}", created.deepLink)
        assertEquals(2, created.trackCount)

        // Public JSON GET returns full snapshot without auth
        val jsonGet = client.get("/v1/playlists/shared/${created.shareId}")
        assertEquals(HttpStatusCode.OK, jsonGet.status)
        val fetched = json.decodeFromString(SharedPlaylistResponse.serializer(), jsonGet.bodyAsText())
        assertEquals(created.shareId, fetched.shareId)
        assertEquals(2, fetched.tracks.size)

        // Public HTML OpenGraph preview escapes all user-controlled characters and blocks javascript: artwork
        val htmlResp = client.get(created.shareUrl)
        assertEquals(HttpStatusCode.OK, htmlResp.status)
        assertTrue(htmlResp.headers[HttpHeaders.ContentType]?.startsWith("text/html") == true)
        val html = htmlResp.bodyAsText()

        assertTrue(html.contains("property=\"og:title\""))
        assertTrue(html.contains("property=\"og:description\""))
        assertTrue(html.contains("Buka di MOOD"))
        assertTrue(html.contains("href=\"mood://playlist/shared/${created.shareId}\""))

        // Strictly no raw script/HTML injection tags or javascript: URLs
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("<img src=x onerror=alert(1)>"))
        assertFalse(html.contains("<b>Hacker</b>"))
        assertFalse(html.contains("javascript:alert(1)"))

        // Escaped entities MUST be present
        assertTrue(html.contains("&lt;script&gt;alert(&quot;xss&quot;)&lt;/script&gt;"))
        assertTrue(html.contains("&amp; &quot;Chill&quot; &#39;Mix&#39;"))
        assertTrue(html.contains("&lt;b&gt;Hacker&lt;/b&gt;"))
        assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;"))
    }

    @Test
    fun appReleaseManifest_defaultsToV600VersionCode27() = testApplication {
        application {
            moodModule(services = MoodBackendServices(), authVerifier = testAuthVerifier())
        }

        val resp = client.get("/v1/app/release")
        assertEquals(HttpStatusCode.OK, resp.status)
        val release = json.decodeFromString(AppReleaseResponse.serializer(), resp.bodyAsText())
        assertEquals(27, release.versionCode)
        assertEquals("6.0.0", release.versionName)
    }
}
