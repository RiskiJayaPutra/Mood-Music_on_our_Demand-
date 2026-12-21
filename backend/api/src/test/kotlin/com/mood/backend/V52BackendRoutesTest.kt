package com.mood.backend

import com.mood.backend.model.AppReleaseResponse
import com.mood.backend.model.CanonicalTrackDto
import com.mood.backend.model.PlaybackEventBatchRequest
import com.mood.backend.model.PlaybackEventDto
import com.mood.backend.model.SharedLyricTranslationDto
import com.mood.backend.model.SharedLyricTranslationUpsertRequest
import com.mood.backend.security.MoodRequestAuthVerifier
import com.mood.backend.security.RsaPublicKeyProvider
import com.mood.backend.service.MoodBackendServices
import com.mood.backend.service.PipedHttpStreamFallbackResolver
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.security.interfaces.RSAPublicKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class V52BackendRoutesTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val testEdgeSecret = "test-edge-secret-v52-0123456789abcdef"

    private fun testAuthVerifier(): MoodRequestAuthVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = "mood-test-project",
        edgeSharedSecret = testEdgeSecret,
        rsaKeyProvider = object : RsaPublicKeyProvider {
            override fun getKey(kid: String): RSAPublicKey? = null
        },
    )

    @Test
    fun sharedLyricTranslation_putThenGetRoundTripAndValidation() = testApplication {
        val services = MoodBackendServices()
        application {
            moodModule(services = services, authVerifier = testAuthVerifier())
        }

        // Initially 404
        val miss = client.get("/v1/lyrics/hakujitsu_01/translation?lang=id")
        assertEquals(HttpStatusCode.NotFound, miss.status)

        // Reject mismatched romanizedLines length
        val badReq = SharedLyricTranslationUpsertRequest(
            targetLang = "id",
            sourceLang = "ja",
            translatedLines = listOf("Baris satu", "Baris dua"),
            romanizedLines = listOf("Hanya satu"),
        )
        val badResp = client.put("/v1/lyrics/hakujitsu_01/translation") {
            header("X-Mood-Edge-Secret", testEdgeSecret)
            header("X-Mood-User-Id", "uid-tester")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(badReq))
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, badResp.status)

        // Valid PUT
        val validReq = SharedLyricTranslationUpsertRequest(
            targetLang = "id",
            sourceLang = "ja",
            translatedLines = listOf("Tersenyum seperti biasa", "Mari melangkah maju"),
            romanizedLines = listOf("Itsumo no you ni warattetanda", "Mae ni susumou"),
        )
        val putResp = client.put("/v1/lyrics/hakujitsu_01/translation") {
            header("X-Mood-Edge-Secret", testEdgeSecret)
            header("X-Mood-User-Id", "uid-tester")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(validReq))
        }
        assertEquals(HttpStatusCode.OK, putResp.status)

        // Public GET returns cached shared translation
        val hit = client.get("/v1/lyrics/hakujitsu_01/translation?lang=id")
        assertEquals(HttpStatusCode.OK, hit.status)
        val decoded = json.decodeFromString(SharedLyricTranslationDto.serializer(), hit.bodyAsText())
        assertEquals("ja", decoded.sourceLang)
        assertEquals(listOf("Tersenyum seperti biasa", "Mari melangkah maju"), decoded.translatedLines)
        assertEquals(listOf("Itsumo no you ni warattetanda", "Mae ni susumou"), decoded.romanizedLines)
    }

    @Test
    fun appReleaseEndpoint_returnsManifestWithEtagAnd304() = testApplication {
        val services = MoodBackendServices()
        application {
            moodModule(services = services, authVerifier = testAuthVerifier())
        }

        val first = client.get("/v1/app/release")
        assertEquals(HttpStatusCode.OK, first.status)
        val etag = first.headers[HttpHeaders.ETag]
        assertNotNull(etag)
        val release = json.decodeFromString(AppReleaseResponse.serializer(), first.bodyAsText())
        assertTrue(release.versionCode >= 21)
        assertTrue(release.streamConfig.dataSaverItags.contains(250))

        val second = client.get("/v1/app/release") {
            header(HttpHeaders.IfNoneMatch, etag)
        }
        assertEquals(HttpStatusCode.NotModified, second.status)
    }

    @Test
    fun playbackBatch_lazyIngestsUnknownTrackIntoCanonicalCatalog() = testApplication {
        val services = MoodBackendServices()
        application {
            moodModule(services = services, authVerifier = testAuthVerifier())
        }

        val batch = PlaybackEventBatchRequest(
            events = listOf(
                PlaybackEventDto(
                    eventId = "evt-lazy-001",
                    videoId = "newTrack9988",
                    title = "Hati-Hati di Jalan",
                    artistName = "Tulus",
                    channelId = "UCtulusOfficial",
                    playedMs = 195_000L,
                    durationMs = 242_000L,
                    localHour = 21,
                    outcome = "COMPLETED",
                    playedAtMs = System.currentTimeMillis(),
                ),
            ),
        )

        val ingest = client.post("/v1/events/playback/batch") {
            header("X-Mood-Edge-Secret", testEdgeSecret)
            header("X-Mood-User-Id", "uid-lazy")
            header("Idempotency-Key", "batch-lazy-ingest-001")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(batch))
        }
        assertEquals(HttpStatusCode.Accepted, ingest.status)

        val resolved = client.get("/v1/catalog/resolve/newTrack9988")
        assertEquals(HttpStatusCode.OK, resolved.status)
        val canonical = json.decodeFromString(CanonicalTrackDto.serializer(), resolved.bodyAsText())
        assertEquals("Hati-Hati di Jalan", canonical.title)
        assertEquals("Tulus", canonical.artistName)
    }

    @Test
    fun pipedStreamFallbackResolver_parsesDataSaverAndHighQualityStreams() {
        val pipedJson = """
            {
              "loudness": -8.2,
              "audioStreams": [
                {"url": "https://rr1---sn.googlevideo.com/videoplayback?itag=251", "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "itag": 251},
                {"url": "https://rr1---sn.googlevideo.com/videoplayback?itag=250", "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 70000, "itag": 250},
                {"url": "https://rr1---sn.googlevideo.com/videoplayback?itag=140", "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "itag": 140}
              ]
            }
        """.trimIndent()

        val saver = PipedHttpStreamFallbackResolver.parsePipedStreamsJson(
            videoId = "vid123456",
            quality = "DATA_SAVER",
            rawJson = pipedJson,
            nowMs = 1_000L,
        )
        assertNotNull(saver)
        assertTrue(saver.streamUrl.contains("itag=250"))
        assertEquals(-8.2, saver.loudnessDb)

        val high = PipedHttpStreamFallbackResolver.parsePipedStreamsJson(
            videoId = "vid123456",
            quality = "HIGH",
            rawJson = pipedJson,
            nowMs = 1_000L,
        )
        assertNotNull(high)
        assertTrue(high.streamUrl.contains("itag=251"))
    }
}
