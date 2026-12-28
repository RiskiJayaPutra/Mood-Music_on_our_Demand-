package com.mood.backend

import com.mood.backend.model.APIError
import com.mood.backend.model.CanonicalTrackDto
import com.mood.backend.model.ClientConfigResponse
import com.mood.backend.model.CloudInsightsSummaryResponse
import com.mood.backend.model.CloudLyricsResponse
import com.mood.backend.model.HealthResponse
import com.mood.backend.model.HybridRecommendRequest
import com.mood.backend.model.HybridRecommendResponse
import com.mood.backend.model.LyricsOffsetVoteRequest
import com.mood.backend.model.PlaybackEventBatchRequest
import com.mood.backend.model.PlaybackEventBatchResponse
import com.mood.backend.model.PlaybackEventDto
import com.mood.backend.model.StreamFallbackResponse
import com.mood.backend.model.TrustRegistryDeltaResponse
import com.mood.backend.security.MoodRequestAuthVerifier
import com.mood.backend.security.RsaPublicKeyProvider
import com.mood.backend.service.Hashing
import com.mood.backend.service.IdempotencyRecord
import com.mood.backend.service.MoodBackendServices
import com.mood.backend.service.StreamCircuitBreaker
import com.mood.backend.service.StreamFallbackResolver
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MoodBackendApiTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val testProjectId = "mood-test-project"
    private val testEdgeSecret = "test-edge-shared-secret-value-0123456789abcdef"

    private fun testAuthVerifier(
        rsaKeyProvider: RsaPublicKeyProvider = object : RsaPublicKeyProvider {
            override fun getKey(kid: String): RSAPublicKey? = null
        },
        clock: () -> Long = System::currentTimeMillis
    ): MoodRequestAuthVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = testProjectId,
        edgeSharedSecret = testEdgeSecret,
        rsaKeyProvider = rsaKeyProvider,
        staticBearerTokens = mapOf(
            "token-user-a" to "user-a",
            "token-user-b" to "user-b",
            "token-user-c" to "user-c"
        ),
        clock = clock
    )

    private fun signTestRs256Jwt(
        privateKey: PrivateKey,
        kid: String,
        sub: String,
        projectId: String,
        nowSec: Long
    ): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = encoder.encodeToString(
            """{"alg":"RS256","typ":"JWT","kid":"$kid"}""".toByteArray(StandardCharsets.UTF_8)
        )
        val payload = encoder.encodeToString(
            """{"iss":"https://securetoken.google.com/$projectId","aud":"$projectId","sub":"$sub","iat":${nowSec - 10},"exp":${nowSec + 3600}}"""
                .toByteArray(StandardCharsets.UTF_8)
        )
        val signingInput = "$header.$payload"
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(privateKey)
        sig.update(signingInput.toByteArray(StandardCharsets.US_ASCII))
        val signature = encoder.encodeToString(sig.sign())
        return "$signingInput.$signature"
    }

    @Test
    fun `health endpoint is public and returns v4 metadata and security headers`() = testApplication {
        application { moodModule(MoodBackendServices(), testAuthVerifier()) }

        val response = client.get("/v1/health")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("nosniff", response.headers["X-Content-Type-Options"])
        assertEquals("DENY", response.headers["X-Frame-Options"])

        val body = json.decodeFromString<HealthResponse>(response.bodyAsText())
        assertEquals("ok", body.status)
        assertEquals("5.2.0", body.version)
        assertTrue(body.timestamp.isNotBlank())
    }

    @Test
    fun `client config supports ETag caching and 304 Not Modified`() = testApplication {
        application { moodModule(MoodBackendServices(), testAuthVerifier()) }

        val first = client.get("/v1/config/client")
        assertEquals(HttpStatusCode.OK, first.status)
        val etag = first.headers[HttpHeaders.ETag]
        assertNotNull(etag)

        val cfg = json.decodeFromString<ClientConfigResponse>(first.bodyAsText())
        assertEquals(12, cfg.minClientVersionCode)
        assertEquals(true, cfg.streamFallbackEnabled)
        assertEquals(1200L, cfg.hybridRecommenderTimeoutMs)
        assertEquals(100, cfg.telemetryBatchMaxSize)
        assertEquals(0.35, cfg.recommenderWeights.acoustic)
        assertEquals(0.40, cfg.recommenderWeights.coListening)
        assertEquals(0.15, cfg.recommenderWeights.era)
        assertEquals(0.10, cfg.recommenderWeights.diversity)

        val cached = client.get("/v1/config/client") {
            header(HttpHeaders.IfNoneMatch, etag)
        }
        assertEquals(HttpStatusCode.NotModified, cached.status)
    }

    @Test
    fun `trust registry delta supports since filtering and If-None-Match 304`() = testApplication {
        application { moodModule(MoodBackendServices(), testAuthVerifier()) }

        val fullResp = client.get("/v1/catalog/registry/delta?since=0&limit=50")
        assertEquals(HttpStatusCode.OK, fullResp.status)
        val delta = json.decodeFromString<TrustRegistryDeltaResponse>(fullResp.bodyAsText())
        assertTrue(delta.entries.size >= 5)
        assertEquals(fullResp.headers[HttpHeaders.ETag], delta.etag)

        // Matching If-None-Match returns 304
        val notModified = client.get("/v1/catalog/registry/delta?since=0&limit=50") {
            header(HttpHeaders.IfNoneMatch, delta.etag)
        }
        assertEquals(HttpStatusCode.NotModified, notModified.status)

        // Filtering with high since returns empty delta
        val latestTs = delta.entries.maxOf { it.updatedAtMs }
        val emptyResp = client.get("/v1/catalog/registry/delta?since=$latestTs&limit=50")
        assertEquals(HttpStatusCode.OK, emptyResp.status)
        val emptyDelta = json.decodeFromString<TrustRegistryDeltaResponse>(emptyResp.bodyAsText())
        assertTrue(emptyDelta.entries.isEmpty())

        // Invalid limit returns 422
        val badLimit = client.get("/v1/catalog/registry/delta?since=0&limit=9999")
        assertEquals(HttpStatusCode.UnprocessableEntity, badLimit.status)
        val err = json.decodeFromString<APIError>(badLimit.bodyAsText())
        assertEquals("VALIDATION_ERROR", err.error.code)
    }

    @Test
    fun `catalog resolve validates videoId regex and returns 200, 404, or 422`() = testApplication {
        application { moodModule(MoodBackendServices(), testAuthVerifier()) }

        val ok = client.get("/v1/catalog/resolve/fHI8X4OXluQ")
        assertEquals(HttpStatusCode.OK, ok.status)
        val track = json.decodeFromString<CanonicalTrackDto>(ok.bodyAsText())
        assertEquals("Blinding Lights", track.title)
        assertEquals("OFFICIAL_ART_TRACK", track.trustTier)

        val missing = client.get("/v1/catalog/resolve/UnknownId99")
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals("NOT_FOUND", json.decodeFromString<APIError>(missing.bodyAsText()).error.code)

        val invalid = client.get("/v1/catalog/resolve/bad")
        assertEquals(HttpStatusCode.UnprocessableEntity, invalid.status)
        assertEquals("VALIDATION_ERROR", json.decodeFromString<APIError>(invalid.bodyAsText()).error.code)
    }

    @Test
    fun `auth verifies real RS256 Firebase JWT and rejects spoofed edge headers`() = testApplication {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val nowMs = 1_740_000_000_000L
        val keyProvider = object : RsaPublicKeyProvider {
            override fun getKey(kid: String): RSAPublicKey? =
                if (kid == "kid-test-1") keyPair.public as RSAPublicKey else null
        }

        application {
            moodModule(
                services = MoodBackendServices(clock = { nowMs }),
                authVerifier = testAuthVerifier(rsaKeyProvider = keyProvider, clock = { nowMs })
            )
        }

        // Unauthenticated fails 401
        val unauth = client.get("/v1/insights/summary?window=30d")
        assertEquals(HttpStatusCode.Unauthorized, unauth.status)

        // Spoofed X-Mood-User-Id with wrong secret fails 401
        val spoofed = client.get("/v1/insights/summary?window=30d") {
            header("X-Mood-User-Id", "victim-uid")
            header("X-Mood-Edge-Secret", "wrong-secret")
        }
        assertEquals(HttpStatusCode.Unauthorized, spoofed.status)

        // Valid Cloudflare Edge hop succeeds
        val edgeOk = client.get("/v1/insights/summary?window=30d") {
            header("X-Mood-User-Id", "edge-verified-user")
            header("X-Mood-Edge-Secret", testEdgeSecret)
            header("X-Mood-App-Check-Verified", "true")
        }
        assertEquals(HttpStatusCode.OK, edgeOk.status)

        // Real RS256 JWT signed with private key succeeds
        val jwt = signTestRs256Jwt(
            privateKey = keyPair.private,
            kid = "kid-test-1",
            sub = "firebase-uid-42",
            projectId = testProjectId,
            nowSec = nowMs / 1000L
        )
        val jwtOk = client.get("/v1/insights/summary?window=30d") {
            header(HttpHeaders.Authorization, "Bearer $jwt")
        }
        assertEquals(HttpStatusCode.OK, jwtOk.status)
    }

    @Test
    fun `recommendations enforce Official-First or Liked-Only, core title dedup, and geometric skip-pivot`() =
        testApplication {
            application { moodModule(MoodBackendServices(), testAuthVerifier()) }

            // 1. Default seed: Blinding Lights (no liked non-official)
            val baseReq = HybridRecommendRequest(
                seedVideoId = "fHI8X4OXluQ",
                seedTitle = "Blinding Lights",
                seedArtist = "The Weeknd",
                localHour = 21,
                limit = 20
            )
            val baseResp = client.post("/v1/recommendations/next") {
                header(HttpHeaders.Authorization, "Bearer token-user-a")
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(baseReq))
            }
            assertEquals(HttpStatusCode.OK, baseResp.status)
            val baseData = json.decodeFromString<HybridRecommendResponse>(baseResp.bodyAsText())
            assertEquals("HYBRID_MULTI_CENTROID_V4", baseData.strategy)
            assertTrue(baseData.candidates.isNotEmpty())
            // Must NOT return duplicate upload of "Blinding Lights (Official Music Video)"
            assertFalse(baseData.candidates.any { it.videoId == "4NRXx6U8ABQ" })
            // Must NOT return NON_OFFICIAL track unless explicitly in likedVideoIds
            assertFalse(baseData.candidates.any { it.videoId == "UnoffReup99" })
            assertTrue(baseData.candidates.all { it.trustTier in setOf("OFFICIAL_ART_TRACK", "OFFICIAL_CHANNEL") })

            // 2. Explicitly liked NON_OFFICIAL track IS permitted
            val likedReq = baseReq.copy(likedVideoIds = listOf("UnoffReup99"))
            val likedResp = client.post("/v1/recommendations/next") {
                header(HttpHeaders.Authorization, "Bearer token-user-a")
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(likedReq))
            }
            assertEquals(HttpStatusCode.OK, likedResp.status)
            val likedData = json.decodeFromString<HybridRecommendResponse>(likedResp.bodyAsText())
            assertTrue(likedData.candidates.any { it.videoId == "UnoffReup99" })

            // 3. Geometric Skip-Pivot: skipping upbeat synthpop tracks pivots score toward acoustic "Holocene"
            val baseHoloceneScore = baseData.candidates.first { it.videoId == "TWcyIpul8OE" }.score
            val pivotReq = baseReq.copy(skippedVideoIds = listOf("TUVcZfQe-Kw", "5NV6Rdv1a3I"))
            val pivotResp = client.post("/v1/recommendations/next") {
                header(HttpHeaders.Authorization, "Bearer token-user-a")
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(pivotReq))
            }
            assertEquals(HttpStatusCode.OK, pivotResp.status)
            val pivotData = json.decodeFromString<HybridRecommendResponse>(pivotResp.bodyAsText())
            assertEquals("HYBRID_SKIP_PIVOT_V4", pivotData.strategy)
            // Skipped tracks must never be recommended back
            assertFalse(pivotData.candidates.any { it.videoId in setOf("TUVcZfQe-Kw", "5NV6Rdv1a3I") })
            val pivotedHoloceneScore = pivotData.candidates.first { it.videoId == "TWcyIpul8OE" }.score
            assertTrue(
                pivotedHoloceneScore > baseHoloceneScore,
                "Expected skip-pivot to boost orthogonal acoustic track (before=$baseHoloceneScore, after=$pivotedHoloceneScore)"
            )
        }

    @Test
    fun `stream fallback prevents SSRF via videoId validation and trips circuit breaker on repeated failures`() =
        testApplication {
            var shouldFail = false
            val failingResolver = object : StreamFallbackResolver {
                override fun resolve(videoId: String, quality: String, nowMs: Long): StreamFallbackResponse {
                    if (shouldFail) throw RuntimeException("upstream extractor timeout")
                    return StreamFallbackResponse(
                        videoId = videoId,
                        streamUrl = "https://cdn-fallback.mood-music.example.com/audio/$videoId",
                        mimeType = "audio/webm; codecs=\"opus\"",
                        bitrateKbps = 256,
                        loudnessDb = -14.0,
                        expiresAtMs = nowMs + 3600_000L
                    )
                }
            }
            val services = MoodBackendServices(
                streamFallbackResolver = failingResolver,
                circuitBreaker = StreamCircuitBreaker(failureThreshold = 2, openDurationMs = 60_000L),
                allowedStreamHostSuffixes = setOf("googlevideo.com", "mood-music.example.com")
            )
            application { moodModule(services, testAuthVerifier()) }

            // Unauthenticated -> 401
            assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/streams/fallback/fHI8X4OXluQ").status)

            // Malicious SSRF-like videoId -> 422
            val ssrfResp = client.get("/v1/streams/fallback/bad.id@169") {
                header(HttpHeaders.Authorization, "Bearer token-user-a")
            }
            assertEquals(HttpStatusCode.UnprocessableEntity, ssrfResp.status)

            // Valid call -> 200
            val okResp = client.get("/v1/streams/fallback/fHI8X4OXluQ?quality=HIGH") {
                header(HttpHeaders.Authorization, "Bearer token-user-a")
            }
            assertEquals(HttpStatusCode.OK, okResp.status)
            val stream = json.decodeFromString<StreamFallbackResponse>(okResp.bodyAsText())
            assertEquals(256, stream.bitrateKbps)

            // Trip circuit breaker (threshold = 2)
            shouldFail = true
            assertEquals(
                HttpStatusCode.BadGateway,
                client.get("/v1/streams/fallback/fHI8X4OXluQ") {
                    header(HttpHeaders.Authorization, "Bearer token-user-a")
                }.status
            )
            assertEquals(
                HttpStatusCode.BadGateway,
                client.get("/v1/streams/fallback/fHI8X4OXluQ") {
                    header(HttpHeaders.Authorization, "Bearer token-user-a")
                }.status
            )
            // 3rd call must fast-fail with 503 FALLBACK_CIRCUIT_OPEN
            val openResp = client.get("/v1/streams/fallback/fHI8X4OXluQ") {
                header(HttpHeaders.Authorization, "Bearer token-user-a")
            }
            assertEquals(HttpStatusCode.ServiceUnavailable, openResp.status)
            assertEquals("FALLBACK_CIRCUIT_OPEN", json.decodeFromString<APIError>(openResp.bodyAsText()).error.code)
        }

    @Test
    fun `lyrics offset voting enforces bounds and computes outlier-resistant robust median`() = testApplication {
        application { moodModule(MoodBackendServices(), testAuthVerifier()) }

        // Out of range vote -> 422
        val badVote = client.put("/v1/lyrics/fHI8X4OXluQ/offset") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(LyricsOffsetVoteRequest(offsetMs = 7500)))
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, badVote.status)

        // 3 users vote: 100ms, 140ms, and extreme outlier 5000ms -> median MUST be 140ms (not mean 1747ms)
        val votes = listOf("token-user-a" to 100, "token-user-b" to 140, "token-user-c" to 5000)
        var latest: CloudLyricsResponse? = null
        for ((token, offset) in votes) {
            val resp = client.put("/v1/lyrics/fHI8X4OXluQ/offset") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(LyricsOffsetVoteRequest(offsetMs = offset)))
            }
            assertEquals(HttpStatusCode.OK, resp.status)
            latest = json.decodeFromString<CloudLyricsResponse>(resp.bodyAsText())
        }
        assertNotNull(latest)
        assertEquals(140, latest.communityOffsetMs)
        assertEquals(3, latest.offsetVoteCount)

        // GET returns updated community median
        val getResp = client.get("/v1/lyrics/fHI8X4OXluQ")
        assertEquals(HttpStatusCode.OK, getResp.status)
        val fetched = json.decodeFromString<CloudLyricsResponse>(getResp.bodyAsText())
        assertEquals(140, fetched.communityOffsetMs)
        assertEquals(3, fetched.offsetVoteCount)
    }

    @Test
    fun `playback batch enforces strict idempotency contract and feeds per-user insights summary`() = testApplication {
        val nowMs = 1_740_000_000_000L
        val services = MoodBackendServices(clock = { nowMs })
        application { moodModule(services, testAuthVerifier(clock = { nowMs })) }

        val batch = PlaybackEventBatchRequest(
            events = listOf(
                PlaybackEventDto(
                    eventId = "evt-001",
                    videoId = "fHI8X4OXluQ",
                    title = "Blinding Lights",
                    artistName = "The Weeknd",
                    channelId = "UC_WEEKND_TOPIC",
                    playedMs = 180_000L,
                    durationMs = 200_000L,
                    localHour = 21,
                    outcome = "COMPLETED",
                    playedAtMs = nowMs - 60_000L
                ),
                PlaybackEventDto(
                    eventId = "evt-002",
                    videoId = "TUVcZfQe-Kw",
                    title = "Levitating",
                    artistName = "Dua Lipa",
                    channelId = "UC_DUA_OFFICIAL",
                    playedMs = 120_000L,
                    durationMs = 203_000L,
                    localHour = 22,
                    outcome = "POSITIVE",
                    playedAtMs = nowMs - 30_000L
                )
            )
        )

        // Missing Idempotency-Key -> 400
        val missingKey = client.post("/v1/events/playback/batch") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(batch))
        }
        assertEquals(HttpStatusCode.BadRequest, missingKey.status)
        assertEquals("MISSING_IDEMPOTENCY_KEY", json.decodeFromString<APIError>(missingKey.bodyAsText()).error.code)

        // First call -> 202 Accepted, replayed = false
        val firstResp = client.post("/v1/events/playback/batch") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
            header("Idempotency-Key", "batch-key-0001")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(batch))
        }
        assertEquals(HttpStatusCode.Accepted, firstResp.status)
        val firstBody = json.decodeFromString<PlaybackEventBatchResponse>(firstResp.bodyAsText())
        assertEquals(2, firstBody.acceptedCount)
        assertEquals(0, firstBody.duplicateSkippedCount)
        assertFalse(firstBody.replayed)

        // Exact retry with same key & same payload -> 200 OK, replayed = true, no double count
        val replayResp = client.post("/v1/events/playback/batch") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
            header("Idempotency-Key", "batch-key-0001")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(batch))
        }
        assertEquals(HttpStatusCode.OK, replayResp.status)
        val replayBody = json.decodeFromString<PlaybackEventBatchResponse>(replayResp.bodyAsText())
        assertEquals(2, replayBody.acceptedCount)
        assertTrue(replayBody.replayed)

        // Same key with DIFFERENT payload -> 422 IDEMPOTENCY_KEY_REUSED
        val mutatedBatch = batch.copy(events = listOf(batch.events.first()))
        val reusedResp = client.post("/v1/events/playback/batch") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
            header("Idempotency-Key", "batch-key-0001")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(mutatedBatch))
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, reusedResp.status)
        assertEquals("IDEMPOTENCY_KEY_REUSED", json.decodeFromString<APIError>(reusedResp.bodyAsText()).error.code)

        // In-flight duplicate -> 409 IDEMPOTENCY_IN_FLIGHT
        val payloadHash = Hashing.sha256Hex(json.encodeToString(batch))
        services.idempotencyStore["user-a:batch-key-inflight"] =
            IdempotencyRecord.InFlight(payloadHash = payloadHash, startedAtMs = nowMs)
        val inflightResp = client.post("/v1/events/playback/batch") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
            header("Idempotency-Key", "batch-key-inflight")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(batch))
        }
        assertEquals(HttpStatusCode.Conflict, inflightResp.status)
        assertEquals("IDEMPOTENCY_IN_FLIGHT", json.decodeFromString<APIError>(inflightResp.bodyAsText()).error.code)

        // Verify Insights Summary for user-a (exactly 2 plays, 5 minutes, EVENING peak, no double counting!)
        val insightsResp = client.get("/v1/insights/summary?window=30d") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
        }
        assertEquals(HttpStatusCode.OK, insightsResp.status)
        val insights = json.decodeFromString<CloudInsightsSummaryResponse>(insightsResp.bodyAsText())
        assertEquals("30d", insights.window)
        assertEquals(2, insights.totalPlays)
        assertEquals(5L, insights.totalListeningMinutes)
        assertEquals("EVENING", insights.peakTimeBucket)
        assertEquals(2, insights.topArtists.size)
        assertEquals(2L, insights.timeDistribution["EVENING"])

        // Verify strict user isolation: user-b sees 0 plays
        val userBInsightsResp = client.get("/v1/insights/summary?window=30d") {
            header(HttpHeaders.Authorization, "Bearer token-user-b")
        }
        assertEquals(HttpStatusCode.OK, userBInsightsResp.status)
        val userBInsights = json.decodeFromString<CloudInsightsSummaryResponse>(userBInsightsResp.bodyAsText())
        assertEquals(0, userBInsights.totalPlays)
    }
}
