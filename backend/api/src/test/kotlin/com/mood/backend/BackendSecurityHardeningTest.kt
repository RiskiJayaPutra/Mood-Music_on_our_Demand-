package com.mood.backend

import com.mood.backend.model.APIError
import com.mood.backend.model.AppReleaseResponse
import com.mood.backend.model.ChannelTrustEntryDto
import com.mood.backend.model.CloudInsightsSummaryResponse
import com.mood.backend.model.PlaybackEventBatchRequest
import com.mood.backend.model.PlaybackEventDto
import com.mood.backend.model.SharedLyricTranslationDto
import com.mood.backend.model.SharedLyricTranslationUpsertRequest
import com.mood.backend.model.StreamFallbackResponse
import com.mood.backend.model.TrustRegistryDeltaResponse
import com.mood.backend.repository.MoodPersistenceStore
import com.mood.backend.repository.PostgresMoodPersistenceStore
import com.mood.backend.security.FirebaseJwksKeyProvider
import com.mood.backend.security.MoodRequestAuthVerifier
import com.mood.backend.security.RsaPublicKeyProvider
import com.mood.backend.service.IndexedCatalogTrack
import com.mood.backend.service.MoodBackendServices
import com.mood.backend.service.PipedHttpStreamFallbackResolver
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
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackendSecurityHardeningTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val testEdgeSecret = "hardening-edge-secret-0123456789abcdef"

    private fun testAuthVerifier(
        requireEdgeSecret: Boolean = false
    ): MoodRequestAuthVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = "mood-test-project",
        edgeSharedSecret = testEdgeSecret,
        rsaKeyProvider = object : RsaPublicKeyProvider {
            override fun getKey(kid: String): RSAPublicKey? = null
        },
        staticBearerTokens = mapOf("token-user-a" to "user-a"),
        requireEdgeSecret = requireEdgeSecret,
    )

    private fun buildSingleKeyJwks(kid: String, publicKey: RSAPublicKey): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val n = encoder.encodeToString(publicKey.modulus.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
        val e = encoder.encodeToString(publicKey.publicExponent.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
        return """{"keys":[{"kty":"RSA","alg":"RS256","use":"sig","kid":"$kid","n":"$n","e":"$e"}]}"""
    }

    @Test
    fun `jwks provider enforces 30s cooldown against unknown-kid amplification and rejects oversized payloads`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pubKey = keyPair.public as RSAPublicKey
        val validJwks = buildSingleKeyJwks("kid-known-1", pubKey)

        val now = AtomicLong(100_000L)
        val fetchCount = AtomicInteger(0)
        val provider = FirebaseJwksKeyProvider(
            clock = { now.get() },
            rawJwksFetcher = {
                fetchCount.incrementAndGet()
                validJwks
            }
        )

        // First unknown kid triggers a single JWKS fetch
        assertNull(provider.getKey("kid-unknown-1"))
        assertEquals(1, fetchCount.get())

        // Repeated unknown kids inside 30s cooldown MUST NOT trigger outbound fetches
        now.set(105_000L)
        assertNull(provider.getKey("kid-unknown-2"))
        now.set(129_999L)
        assertNull(provider.getKey("kid-unknown-3"))
        assertEquals(1, fetchCount.get())

        // Known kid still resolves from cache without fetching
        assertNotNull(provider.getKey("kid-known-1"))
        assertEquals(1, fetchCount.get())

        // After 30s cooldown expires, unknown kid triggers exactly one refresh
        now.set(130_000L)
        assertNull(provider.getKey("kid-unknown-4"))
        assertEquals(2, fetchCount.get())

        // Oversized (> 64 KB) JWKS body is rejected cleanly
        val hugePayload = " ".repeat(FirebaseJwksKeyProvider.MAX_JWKS_BODY_BYTES + 1024)
        val oversizedProvider = FirebaseJwksKeyProvider(
            clock = { 200_000L },
            rawJwksFetcher = { hugePayload }
        )
        assertNull(oversizedProvider.getKey("kid-known-1"))
    }

    @Test
    fun `request exceeding 256 KB body limit is rejected with 413 PAYLOAD_TOO_LARGE`() = testApplication {
        application { moodModule(MoodBackendServices(), testAuthVerifier()) }

        val oversizedBody = """{"events":[{"title":"${"x".repeat(270_000)}"}]}"""
        val response = client.post("/v1/events/playback/batch") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
            header("Idempotency-Key", "oversized-batch-key-001")
            contentType(ContentType.Application.Json)
            setBody(oversizedBody)
        }

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        val err = json.decodeFromString<APIError>(response.bodyAsText())
        assertEquals("PAYLOAD_TOO_LARGE", err.error.code)
    }

    @Test
    fun `translation PUT validates langs, line lengths, total size, blank overwrites, and records updatedBy`() =
        testApplication {
            var capturedUpdatedBy: String? = null
            val spyStore = object : MoodPersistenceStore {
                override val backendKind: String = "in-memory"
                private val translations = HashMap<String, SharedLyricTranslationDto>()
                override fun loadTrustEntries(limit: Int): List<ChannelTrustEntryDto> = emptyList()
                override fun upsertTrustEntry(entry: ChannelTrustEntryDto) {}
                override fun upsertCanonicalTrack(indexedTrack: IndexedCatalogTrack) {}
                override fun getSharedLyricTranslation(trackId: String, targetLang: String): SharedLyricTranslationDto? =
                    translations["$trackId|$targetLang"]
                override fun upsertSharedLyricTranslation(translation: SharedLyricTranslationDto, updatedBy: String?) {
                    capturedUpdatedBy = updatedBy
                    translations["${translation.trackId}|${translation.targetLang}"] = translation
                }
                override fun getActiveRelease(): AppReleaseResponse? = null
                override fun upsertRelease(release: AppReleaseResponse) {}
                override fun appendPlaybackEvent(userId: String, event: PlaybackEventDto): Boolean = true
                override fun loadPlaybackEvents(userId: String, sinceMs: Long): List<PlaybackEventDto> = emptyList()
            }

            application {
                moodModule(
                    services = MoodBackendServices(persistenceStore = spyStore),
                    authVerifier = testAuthVerifier()
                )
            }

            suspend fun putTranslation(req: SharedLyricTranslationUpsertRequest) =
                client.put("/v1/lyrics/track_001/translation") {
                    header(HttpHeaders.Authorization, "Bearer token-user-a")
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(req))
                }

            // Invalid targetLang ("auto" or malformed) -> 422
            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                putTranslation(SharedLyricTranslationUpsertRequest(targetLang = "auto", translatedLines = listOf("Halo"))).status
            )
            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                putTranslation(SharedLyricTranslationUpsertRequest(targetLang = "en_US!", translatedLines = listOf("Halo"))).status
            )

            // Invalid sourceLang -> 422
            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                putTranslation(
                    SharedLyricTranslationUpsertRequest(
                        targetLang = "id",
                        sourceLang = "bad_lang",
                        translatedLines = listOf("Halo")
                    )
                ).status
            )

            // Blank overwrite -> 422
            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                putTranslation(
                    SharedLyricTranslationUpsertRequest(
                        targetLang = "id",
                        sourceLang = "auto",
                        translatedLines = listOf("", "   ")
                    )
                ).status
            )

            // Line > 500 chars -> 422
            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                putTranslation(
                    SharedLyricTranslationUpsertRequest(
                        targetLang = "id",
                        sourceLang = "ja",
                        translatedLines = listOf("a".repeat(501))
                    )
                ).status
            )

            // Total > 64,000 chars -> 422 (200 lines * 350 chars = 70,000 chars)
            assertEquals(
                HttpStatusCode.UnprocessableEntity,
                putTranslation(
                    SharedLyricTranslationUpsertRequest(
                        targetLang = "id",
                        sourceLang = "ja",
                        translatedLines = List(200) { "a".repeat(350) }
                    )
                ).status
            )

            // Valid request succeeds and passes updatedBy = user.uid
            val ok = putTranslation(
                SharedLyricTranslationUpsertRequest(
                    targetLang = "zh-cn",
                    sourceLang = "auto",
                    translatedLines = listOf("你好世界"),
                    romanizedLines = listOf("Ni hao shijie")
                )
            )
            assertEquals(HttpStatusCode.OK, ok.status)
            assertEquals("user-a", capturedUpdatedBy)
        }

    @Test
    fun `empty trust registry delta produces stable ETag across advancing since and returns 304`() = testApplication {
        application { moodModule(MoodBackendServices(), testAuthVerifier()) }

        val firstEmpty = client.get("/v1/catalog/registry/delta?since=9999999999000&limit=50")
        assertEquals(HttpStatusCode.OK, firstEmpty.status)
        val delta = json.decodeFromString<TrustRegistryDeltaResponse>(firstEmpty.bodyAsText())
        assertTrue(delta.entries.isEmpty())
        assertEquals(9999999999000L, delta.serverTimeMs)
        val etag = firstEmpty.headers[HttpHeaders.ETag]
        assertNotNull(etag)

        // Advancing since timestamp with no new entries MUST match the same empty ETag -> 304
        val secondEmpty = client.get("/v1/catalog/registry/delta?since=9999999999999&limit=50") {
            header(HttpHeaders.IfNoneMatch, etag)
        }
        assertEquals(HttpStatusCode.NotModified, secondEmpty.status)
    }

    @Test
    fun `requireEdgeSecret blocks direct-to-origin traffic except health endpoint`() = testApplication {
        application {
            moodModule(
                services = MoodBackendServices(),
                authVerifier = testAuthVerifier(requireEdgeSecret = true),
                requireEdgeSecret = true,
                edgeSharedSecret = testEdgeSecret,
            )
        }

        // /v1/health stays accessible for Cloud Run health probes without edge secret
        assertEquals(HttpStatusCode.OK, client.get("/v1/health").status)

        // Public config without edge secret -> 403 EDGE_SECRET_REQUIRED
        val blockedPublic = client.get("/v1/config/client")
        assertEquals(HttpStatusCode.Forbidden, blockedPublic.status)
        assertEquals("EDGE_SECRET_REQUIRED", json.decodeFromString<APIError>(blockedPublic.bodyAsText()).error.code)

        // Wrong secret -> 403
        val wrongSecret = client.get("/v1/config/client") {
            header("X-Mood-Edge-Secret", "wrong-secret")
        }
        assertEquals(HttpStatusCode.Forbidden, wrongSecret.status)

        // Direct Bearer auth without edge secret -> 403
        val directBearer = client.get("/v1/insights/summary?window=30d") {
            header(HttpHeaders.Authorization, "Bearer token-user-a")
        }
        assertEquals(HttpStatusCode.Forbidden, directBearer.status)

        // Valid edge secret unlocks public route
        val allowedPublic = client.get("/v1/config/client") {
            header("X-Mood-Edge-Secret", testEdgeSecret)
        }
        assertEquals(HttpStatusCode.OK, allowedPublic.status)

        // Valid edge secret + X-Mood-User-Id unlocks authenticated route
        val allowedAuth = client.get("/v1/insights/summary?window=30d") {
            header("X-Mood-Edge-Secret", testEdgeSecret)
            header("X-Mood-User-Id", "edge-uid-1")
        }
        assertEquals(HttpStatusCode.OK, allowedAuth.status)
    }

    @Test
    fun `external persistence store skips default catalog seeding, queries persisted insights, and releases idempotency on failure`() {
        val persistedEvents = mutableListOf<PlaybackEventDto>()
        var failWrites = true

        val externalStore = object : MoodPersistenceStore {
            override val backendKind: String = "postgresql"
            override fun loadTrustEntries(limit: Int): List<ChannelTrustEntryDto> = emptyList()
            override fun upsertTrustEntry(entry: ChannelTrustEntryDto) {}
            override fun upsertCanonicalTrack(indexedTrack: IndexedCatalogTrack) {}
            override fun getSharedLyricTranslation(trackId: String, targetLang: String): SharedLyricTranslationDto? = null
            override fun upsertSharedLyricTranslation(translation: SharedLyricTranslationDto, updatedBy: String?) {}
            override fun getActiveRelease(): AppReleaseResponse? = null
            override fun upsertRelease(release: AppReleaseResponse) {}
            override fun appendPlaybackEvent(userId: String, event: PlaybackEventDto): Boolean {
                if (failWrites) throw IllegalStateException("Simulated Postgres connection drop")
                persistedEvents += event
                return true
            }
            override fun loadPlaybackEvents(userId: String, sinceMs: Long): List<PlaybackEventDto> =
                persistedEvents.filter { it.playedAtMs >= sinceMs }
        }

        val nowMs = 1_750_000_000_000L
        val services = MoodBackendServices(
            persistenceStore = externalStore,
            clock = { nowMs },
        )

        // Production Postgres mode MUST NOT seed demo rows
        assertNull(services.resolveCanonicalTrack("UnoffReup99"))
        assertNull(services.resolveCanonicalTrack("fHI8X4OXluQ"))

        val batch = PlaybackEventBatchRequest(
            events = listOf(
                PlaybackEventDto(
                    eventId = "evt-pg-1",
                    videoId = "abcDEF12345",
                    title = "Persisted Song",
                    artistName = "Persisted Artist",
                    playedMs = 180_000L,
                    durationMs = 200_000L,
                    localHour = 14,
                    outcome = "COMPLETED",
                    playedAtMs = nowMs - 10_000L,
                )
            )
        )

        // Failing Postgres write MUST NOT be swallowed and MUST release idempotency claim
        assertFailsWith<IllegalStateException> {
            services.ingestPlaybackBatch("user-pg", "idem-pg-0001", batch)
        }
        assertFalse(services.idempotencyStore.containsKey("user-pg:idem-pg-0001"))

        // Retry with the exact same Idempotency-Key succeeds once Postgres recovers
        failWrites = false
        val (status, resp) = services.ingestPlaybackBatch("user-pg", "idem-pg-0001", batch)
        assertEquals(202, status)
        assertEquals(1, resp.acceptedCount)

        // Insights queries persistenceStore.loadPlaybackEvents()
        val summary: CloudInsightsSummaryResponse = services.getInsightsSummary("user-pg", "30d")
        assertEquals(1, summary.totalPlays)
        assertEquals(3L, summary.totalListeningMinutes)
        assertEquals("AFTERNOON", summary.peakTimeBucket)
    }

    @Test
    fun `database URL parser handles postgres URI credentials and fails fast without fallback flag`() {
        val parsed = PostgresMoodPersistenceStore.parseDatabaseUrl(
            rawUrl = "postgres://postgres.projref:p%40ss%3Aword@aws-0-us-east-1.pooler.supabase.com:6543/postgres?sslmode=require"
        )
        assertEquals(
            "jdbc:postgresql://aws-0-us-east-1.pooler.supabase.com:6543/postgres?sslmode=require",
            parsed.jdbcUrl
        )
        assertEquals("postgres.projref", parsed.username)
        assertEquals("p@ss:word", parsed.password)

        // Invalid configured DATABASE_URL fails fast by default
        assertFailsWith<IllegalStateException> {
            PostgresMoodPersistenceStore.fromEnvironmentOrNull { key ->
                when (key) {
                    "DATABASE_URL" -> "mysql://bad-scheme/db"
                    else -> null
                }
            }
        }

        // Explicit ALLOW_IN_MEMORY_FALLBACK=true permits fallback
        assertNull(
            PostgresMoodPersistenceStore.fromEnvironmentOrNull { key ->
                when (key) {
                    "DATABASE_URL" -> "mysql://bad-scheme/db"
                    "ALLOW_IN_MEMORY_FALLBACK" -> "true"
                    else -> null
                }
            }
        )
    }

    @Test
    fun `stream fallback rejects unsafe upstream hosts, userInfo, non-443 ports, and trips breaker on unsafe URLs`() {
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://127.0.0.1"))
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://169.254.169.254"))
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://10.0.0.1"))
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://192.168.1.5"))
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://metadata.internal"))
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://service.local"))
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://user:pass@piped.example.org"))
        assertFalse(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://piped.example.org:8443"))
        assertTrue(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://pipedapi.kavin.rocks"))
        assertTrue(PipedHttpStreamFallbackResolver.isSafeUpstreamHostUrl("https://pipedapi.kavin.rocks:443"))

        // Production default allowlist excludes mood-music.example.com and rejects userInfo / non-443 ports
        val unsafeResolver = object : StreamFallbackResolver {
            override fun resolve(videoId: String, quality: String, nowMs: Long): StreamFallbackResponse =
                StreamFallbackResponse(
                    videoId = videoId,
                    streamUrl = "https://user:pass@rr1---sn.googlevideo.com:8443/videoplayback",
                    mimeType = "audio/webm",
                    bitrateKbps = 128,
                    expiresAtMs = nowMs + 60_000L,
                )
        }
        val services = MoodBackendServices(
            streamFallbackResolver = unsafeResolver,
            circuitBreaker = StreamCircuitBreaker(failureThreshold = 2, openDurationMs = 60_000L),
        )
        val firstErr = assertFailsWith<com.mood.backend.model.ApiException> {
            services.resolveFallbackStream("fHI8X4OXluQ", "AUTO")
        }
        assertEquals(502, firstErr.statusCode)
        assertEquals("UNSAFE_STREAM_URL", firstErr.code)

        val secondErr = assertFailsWith<com.mood.backend.model.ApiException> {
            services.resolveFallbackStream("fHI8X4OXluQ", "AUTO")
        }
        assertEquals(502, secondErr.statusCode)

        // 3rd call must trip circuit breaker (503 FALLBACK_CIRCUIT_OPEN)
        val thirdErr = assertFailsWith<com.mood.backend.model.ApiException> {
            services.resolveFallbackStream("fHI8X4OXluQ", "AUTO")
        }
        assertEquals(503, thirdErr.statusCode)
        assertEquals("FALLBACK_CIRCUIT_OPEN", thirdErr.code)
    }
}
