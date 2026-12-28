package com.mood.app.data.remote.cloud

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.OfficialChannelClassifier
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Wave5CloudBridgeTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    private val okHttpClient = OkHttpClient.Builder().build()

    private lateinit var server: HttpServer
    private lateinit var executor: ExecutorService
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        OfficialChannelClassifier.clearCloudTrustOverrides()
        executor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "wave5-cloud-test-http").apply { isDaemon = true }
        }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        OfficialChannelClassifier.clearCloudTrustOverrides()
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun trustDeltaSync_appliesOfficialOverride_handles304NotModified_andRemovesDeletedEntry() = runBlocking {
        val observedIfNoneMatch = CopyOnWriteArrayList<String?>()
        val observedQueries = CopyOnWriteArrayList<String?>()
        val phase = AtomicInteger(1)

        server.createContext("/v1/catalog/registry/delta") { exchange ->
            observedIfNoneMatch += exchange.requestHeaders.getFirst("If-None-Match")
            observedQueries += exchange.requestURI.rawQuery
            when (phase.get()) {
                1 -> {
                    val payload = """
                        {
                          "etag": "\"trust-v1\"",
                          "serverTimeMs": 1700000001000,
                          "entries": [
                            {
                              "channelId": "UC_INDIE_NEW_99",
                              "channelName": "Studio Baru Official",
                              "trustTier": "OFFICIAL_CHANNEL",
                              "isVerified": true,
                              "deleted": false,
                              "updatedAtMs": 1700000000500
                            }
                          ]
                        }
                    """.trimIndent()
                    exchange.responseHeaders.add("ETag", "\"trust-v1\"")
                    exchange.sendJson(200, payload)
                }

                2 -> {
                    exchange.responseHeaders.add("ETag", "\"trust-v1\"")
                    exchange.sendResponseHeaders(304, -1)
                    exchange.close()
                }

                else -> {
                    val payload = """
                        {
                          "etag": "\"trust-v2\"",
                          "serverTimeMs": 1700000005000,
                          "entries": [
                            {
                              "channelId": "UC_INDIE_NEW_99",
                              "channelName": "Studio Baru Official",
                              "trustTier": "OFFICIAL_CHANNEL",
                              "isVerified": false,
                              "deleted": true,
                              "updatedAtMs": 1700000004500
                            }
                          ]
                        }
                    """.trimIndent()
                    exchange.responseHeaders.add("ETag", "\"trust-v2\"")
                    exchange.sendJson(200, payload)
                }
            }
        }

        // Before cloud delta sync, unknown unverified channel falls back to NON_OFFICIAL.
        val beforeSync = OfficialChannelClassifier.classify(
            title = "Lagu Indie Baru",
            uploaderName = "Studio Baru",
            uploaderUrl = "https://www.youtube.com/channel/UC_INDIE_NEW_99",
            isUploaderVerified = false,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
        )
        assertEquals(ChannelTrustTier.NON_OFFICIAL, beforeSync)

        val client = MoodCloudApiClient(
            okHttpClient = okHttpClient,
            json = json,
            config = MoodCloudConfig(baseUrl = baseUrl),
            authTokenProvider = AuthTokenProvider { "token-1" },
            appCheckTokenProvider = AppCheckTokenProvider { null },
        )
        val coordinator = MoodCloudSyncCoordinator(client)

        // Step 1: 200 OK delta promotes UC_INDIE_NEW_99 to OFFICIAL_CHANNEL immediately.
        val firstOutcome = coordinator.syncTrustRegistryDelta(limit = 250)
        assertTrue(firstOutcome is CloudTrustSyncOutcome.Applied)
        val applied1 = firstOutcome as CloudTrustSyncOutcome.Applied
        assertEquals(1, applied1.appliedCount)
        assertEquals("\"trust-v1\"", applied1.etag)
        assertEquals(1_700_000_001_000L, coordinator.lastSyncMs)

        val afterSync = OfficialChannelClassifier.classify(
            title = "Lagu Indie Baru",
            uploaderName = "Studio Baru",
            uploaderUrl = "https://www.youtube.com/channel/UC_INDIE_NEW_99",
            isUploaderVerified = false,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
        )
        assertEquals(ChannelTrustTier.OFFICIAL_CHANNEL, afterSync)

        // Step 2: Second call sends If-None-Match and handles 304 Not Modified cleanly.
        phase.set(2)
        val secondOutcome = coordinator.syncTrustRegistryDelta(limit = 250)
        assertTrue(secondOutcome is CloudTrustSyncOutcome.NotModified)
        assertEquals("\"trust-v1\"", (secondOutcome as CloudTrustSyncOutcome.NotModified).etag)
        assertEquals("\"trust-v1\"", observedIfNoneMatch[1])
        assertTrue(observedQueries[1].orEmpty().contains("since=1700000001000"))

        // Override remains active after 304.
        assertEquals(
            ChannelTrustTier.OFFICIAL_CHANNEL,
            OfficialChannelClassifier.classify(
                title = "Lagu Indie Baru",
                uploaderName = "Studio Baru",
                channelId = "UC_INDIE_NEW_99",
                catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
            ),
        )

        // Step 3: Tombstone entry (deleted = true) removes override and restores local heuristics.
        phase.set(3)
        val thirdOutcome = coordinator.syncTrustRegistryDelta(limit = 250)
        assertTrue(thirdOutcome is CloudTrustSyncOutcome.Applied)
        assertEquals("\"trust-v2\"", coordinator.currentEtag)
        assertEquals(0, OfficialChannelClassifier.cloudTrustOverrideCount())

        val afterDelete = OfficialChannelClassifier.classify(
            title = "Lagu Indie Baru",
            uploaderName = "Studio Baru",
            uploaderUrl = "https://www.youtube.com/channel/UC_INDIE_NEW_99",
            isUploaderVerified = false,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
        )
        assertEquals(ChannelTrustTier.NON_OFFICIAL, afterDelete)
    }

    @Test
    fun hybridRecommendations_parsesRankedCandidates_andReturnsNullWhenServerExceeds1200msTimeout() = runBlocking {
        val stallMode = AtomicReference(false)
        val capturedAuth = AtomicReference<String?>(null)
        val capturedAppCheck = AtomicReference<String?>(null)
        val capturedBody = AtomicReference<String>("")

        server.createContext("/v1/recommendations/next") { exchange ->
            capturedAuth.set(exchange.requestHeaders.getFirst("Authorization"))
            capturedAppCheck.set(exchange.requestHeaders.getFirst("X-Firebase-AppCheck"))
            capturedBody.set(exchange.requestBody.bufferedReader(Charsets.UTF_8).readText())

            if (stallMode.get()) {
                try {
                    Thread.sleep(2_200L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    exchange.close()
                    return@createContext
                }
            }

            val payload = """
                {
                  "strategy": "hybrid_v1",
                  "candidates": [
                    {
                      "videoId": "vid-official-1",
                      "title": "Hati-Hati di Jalan",
                      "artistName": "Tulus",
                      "albumName": "Manusia",
                      "durationSec": 242,
                      "artworkUrl": "https://lh3.googleusercontent.com/tulus=w544-h544",
                      "channelId": "UC_TULUS",
                      "channelName": "Tulus - Topic",
                      "trustTier": "OFFICIAL_ART_TRACK",
                      "score": 0.94,
                      "reason": "evening_affinity"
                    }
                  ]
                }
            """.trimIndent()
            exchange.sendJson(200, payload)
        }

        val client = MoodCloudApiClient(
            okHttpClient = okHttpClient,
            json = json,
            config = MoodCloudConfig(baseUrl = baseUrl),
            authTokenProvider = AuthTokenProvider { "firebase-jwt-abc" },
            appCheckTokenProvider = AppCheckTokenProvider { "appcheck-xyz" },
        )

        val request = HybridRecommendRequest(
            seedVideoId = "seed-1",
            seedTitle = "Takut",
            seedArtist = "Idgitaf",
            recentVideoIds = listOf("recent-1"),
            likedVideoIds = listOf("liked-1"),
            skippedVideoIds = listOf("skip-1"),
            localHour = 21,
            limit = 15,
        )

        // Fast 200 response succeeds and forwards Bearer + AppCheck headers.
        val response = client.fetchHybridRecommendations(request)
        assertNotNull(response)
        assertEquals("hybrid_v1", response?.strategy)
        assertEquals(1, response?.candidates?.size)
        assertEquals("vid-official-1", response?.candidates?.first()?.videoId)
        assertEquals("Bearer firebase-jwt-abc", capturedAuth.get())
        assertEquals("appcheck-xyz", capturedAppCheck.get())
        assertTrue(capturedBody.get().contains("\"seedVideoId\":\"seed-1\""))
        assertTrue(capturedBody.get().contains("\"localHour\":21"))

        // Stalled server >1200ms MUST trip strict OkHttp callTimeout and gracefully return null.
        stallMode.set(true)
        val startMs = System.currentTimeMillis()
        val timedOutResponse = client.fetchHybridRecommendations(request)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNull(timedOutResponse)
        assertTrue(
            "Expected strict 1200ms timeout to fail fast before 2200ms stall, elapsed=${elapsedMs}ms",
            elapsedMs < 2_000L,
        )
    }

    @Test
    fun playbackEventsBatch_usesStableSha256IdempotencyKey_andParsesReplayResponse() = runBlocking {
        val batchA = listOf(
            PlaybackEventDto(
                eventId = "evt-2",
                videoId = "trk_beta02",
                title = "Monokrom",
                artistName = "Tulus",
                channelId = "UC_TULUS",
                playedMs = 210_000L,
                durationMs = 210_000L,
                localHour = 19,
                outcome = "COMPLETED",
                playedAtMs = 1_700_000_002_000L,
            ),
            PlaybackEventDto(
                eventId = "evt-1",
                videoId = "trk_alph01",
                title = "Takut",
                artistName = "Idgitaf",
                channelId = "UC_IDGITAF",
                playedMs = 45_000L,
                durationMs = 180_000L,
                localHour = 19,
                outcome = "POSITIVE",
                playedAtMs = 1_700_000_001_000L,
            ),
        )
        val batchAReordered = listOf(batchA[1], batchA[0])
        val batchB = listOf(
            PlaybackEventDto(
                eventId = "evt-3",
                videoId = "trk_gamm03",
                title = "Sial",
                artistName = "Mahalini",
                channelId = "UC_MAHALINI",
                playedMs = 8_000L,
                durationMs = 200_000L,
                localHour = 19,
                outcome = "EARLY_SKIP",
                playedAtMs = 1_700_000_003_000L,
            ),
        )

        val keyA1 = MoodCloudApiClient.buildBatchIdempotencyKey("user-42", batchA)
        val keyA2 = MoodCloudApiClient.buildBatchIdempotencyKey("user-42", batchAReordered)
        val keyB = MoodCloudApiClient.buildBatchIdempotencyKey("user-42", batchB)
        val keyOtherUser = MoodCloudApiClient.buildBatchIdempotencyKey("user-99", batchA)

        assertTrue(keyA1.startsWith("mood-batch-"))
        assertEquals("mood-batch-".length + 64, keyA1.length)
        assertEquals(keyA1, keyA2)
        assertNotEquals(keyA1, keyB)
        assertNotEquals(keyA1, keyOtherUser)

        val seenKeys = ConcurrentHashMap.newKeySet<String>()
        val capturedKeys = CopyOnWriteArrayList<String?>()

        server.createContext("/v1/events/playback/batch") { exchange ->
            val key = exchange.requestHeaders.getFirst("Idempotency-Key")
            capturedKeys += key
            val isFirstTime = key != null && seenKeys.add(key)
            val payload = if (isFirstTime) {
                """{"acceptedCount":2,"duplicateSkippedCount":0,"replayed":false}"""
            } else {
                """{"acceptedCount":0,"duplicateSkippedCount":2,"replayed":true}"""
            }
            exchange.sendJson(200, payload)
        }

        val client = MoodCloudApiClient(
            okHttpClient = okHttpClient,
            json = json,
            config = MoodCloudConfig(baseUrl = baseUrl),
            authTokenProvider = AuthTokenProvider { "jwt-events" },
            appCheckTokenProvider = AppCheckTokenProvider { null },
        )

        val firstUpload = client.uploadPlaybackEventsBatch("user-42", batchA)
        val retryUpload = client.uploadPlaybackEventsBatch("user-42", batchAReordered)

        assertNotNull(firstUpload)
        assertEquals(2, firstUpload?.acceptedCount)
        assertEquals(0, firstUpload?.duplicateSkippedCount)
        assertFalse(firstUpload?.replayed ?: true)

        assertNotNull(retryUpload)
        assertEquals(0, retryUpload?.acceptedCount)
        assertEquals(2, retryUpload?.duplicateSkippedCount)
        assertTrue(retryUpload?.replayed ?: false)

        assertEquals(listOf(keyA1, keyA1), capturedKeys)
    }

    @Test
    fun disabledAndInsecureBaseUrls_performZeroHttpRequests() = runBlocking {
        val hitCounter = AtomicInteger(0)
        server.createContext("/") { exchange ->
            hitCounter.incrementAndGet()
            exchange.sendJson(200, "{}")
        }

        val disabledConfigs = listOf(
            MoodCloudConfig(baseUrl = ""),
            MoodCloudConfig(baseUrl = "   "),
            MoodCloudConfig(baseUrl = "http://api.moodmusic.app"),
            MoodCloudConfig(baseUrl = "http://localhost.evil.com"),
            MoodCloudConfig(baseUrl = "javascript:alert(1)"),
        )

        val sampleEvent = PlaybackEventDto(
            eventId = "evt-disabled",
            videoId = "vid_0001",
            outcome = "COMPLETED",
        )
        val sampleRecommend = HybridRecommendRequest(
            seedVideoId = "vid-1",
            seedTitle = "Title",
            seedArtist = "Artist",
            localHour = 12,
        )

        for (config in disabledConfigs) {
            assertFalse("Expected disabled config for '${config.baseUrl}'", config.isEnabled)
            val client = MoodCloudApiClient(
                okHttpClient = okHttpClient,
                json = json,
                config = config,
                authTokenProvider = AuthTokenProvider { "should-not-be-sent" },
                appCheckTokenProvider = AppCheckTokenProvider { "should-not-be-sent" },
            )
            val coordinator = MoodCloudSyncCoordinator(client)

            assertFalse(client.isEnabled)
            assertNull(client.fetchClientRemoteConfig())
            assertTrue(client.fetchTrustRegistryDelta() is TrustDeltaResult.Unavailable)
            assertEquals(CloudTrustSyncOutcome.Disabled, coordinator.syncTrustRegistryDelta())
            assertNull(client.fetchHybridRecommendations(sampleRecommend))
            assertNull(client.fetchStreamFallback("vid-1"))
            assertNull(client.fetchCloudLyrics("trk-1"))
            assertNull(client.submitLyricsOffset("trk-1", 150))
            assertNull(client.uploadPlaybackEventsBatch("uid-1", listOf(sampleEvent)))
            assertNull(client.fetchInsightsSummary(CloudInsightsWindow.DAYS_30))
        }

        assertEquals(0, hitCounter.get())
    }

    @Test
    fun secondaryV1Endpoints_configStreamFallbackLyricsAndInsights_parseCleanlyAndBlockUnsafeStreamUrl() = runBlocking {
        val capturedFallbackQuery = AtomicReference<String?>(null)
        val capturedOffsetMethod = AtomicReference<String?>(null)
        val capturedOffsetBody = AtomicReference<String>("")
        val capturedInsightsQuery = AtomicReference<String?>(null)

        server.createContext("/v1/config/client") { exchange ->
            exchange.sendJson(
                200,
                """
                {
                  "minClientVersionCode": 12,
                  "streamFallbackEnabled": true,
                  "hybridRecommenderTimeoutMs": 1200,
                  "telemetryBatchMaxSize": 50,
                  "recommenderWeights": {"affinity": 0.65, "freshness": 0.35}
                }
                """.trimIndent(),
            )
        }
        server.createContext("/v1/streams/fallback/vid-ok") { exchange ->
            capturedFallbackQuery.set(exchange.requestURI.rawQuery)
            exchange.sendJson(
                200,
                """
                {
                  "videoId": "vid-ok",
                  "streamUrl": "https://cdn.moodmusic.app/audio/vid-ok.m4a",
                  "mimeType": "audio/mp4",
                  "bitrateKbps": 256,
                  "loudnessDb": -13.4,
                  "expiresAtMs": 1700009999000
                }
                """.trimIndent(),
            )
        }
        server.createContext("/v1/streams/fallback/vid-unsafe") { exchange ->
            exchange.sendJson(
                200,
                """
                {
                  "videoId": "vid-unsafe",
                  "streamUrl": "javascript:alert(1)",
                  "mimeType": "audio/mp4",
                  "bitrateKbps": 128,
                  "expiresAtMs": 1700009999000
                }
                """.trimIndent(),
            )
        }
        server.createContext("/v1/lyrics/trk-1/offset") { exchange ->
            capturedOffsetMethod.set(exchange.requestMethod)
            capturedOffsetBody.set(exchange.requestBody.bufferedReader(Charsets.UTF_8).readText())
            exchange.sendJson(
                200,
                """{"trackId":"trk-1","communityOffsetMs":-250,"offsetVoteCount":14}""",
            )
        }
        server.createContext("/v1/lyrics/trk-1") { exchange ->
            exchange.sendJson(
                200,
                """
                {
                  "trackId": "trk-1",
                  "syncedLrc": "[00:01.00]Hello",
                  "plainLyrics": "Hello",
                  "isInstrumental": false,
                  "communityOffsetMs": -200,
                  "offsetVoteCount": 13
                }
                """.trimIndent(),
            )
        }
        server.createContext("/v1/insights/summary") { exchange ->
            capturedInsightsQuery.set(exchange.requestURI.rawQuery)
            exchange.sendJson(
                200,
                """
                {
                  "window": "365d",
                  "totalListeningMinutes": 60,
                  "totalPlays": 18,
                  "peakTimeBucket": "EVENING",
                  "topArtists": [{"artistName": "Tulus", "playCount": 7, "listeningMinutes": 23}],
                  "topTracks": [{"videoId": "trk_0001", "title": "Monokrom", "artistName": "Tulus", "playCount": 5, "listeningMinutes": 16}],
                  "timeDistribution": {"EVENING": 42, "MORNING": 18}
                }
                """.trimIndent(),
            )
        }

        val client = MoodCloudApiClient(
            okHttpClient = okHttpClient,
            json = json,
            config = MoodCloudConfig(baseUrl = baseUrl),
            authTokenProvider = AuthTokenProvider { null },
            appCheckTokenProvider = AppCheckTokenProvider { null },
        )

        val remoteConfig = client.fetchClientRemoteConfig()
        assertNotNull(remoteConfig)
        assertEquals(12, remoteConfig?.minClientVersionCode)
        assertEquals(0.65, remoteConfig?.recommenderWeights?.get("affinity") ?: 0.0, 0.0001)

        val fallback = client.fetchStreamFallback("vid-ok", StreamFallbackQuality.HIGH)
        assertNotNull(fallback)
        assertEquals("quality=HIGH", capturedFallbackQuery.get())
        assertEquals("https://cdn.moodmusic.app/audio/vid-ok.m4a", fallback?.streamUrl)
        assertEquals(256, fallback?.bitrateKbps)

        // Unsafe non-HTTPS stream URL is rejected defensively.
        assertNull(client.fetchStreamFallback("vid-unsafe", StreamFallbackQuality.AUTO))

        val lyrics = client.fetchCloudLyrics("trk-1")
        assertNotNull(lyrics)
        assertEquals("[00:01.00]Hello", lyrics?.syncedLrc)
        assertEquals(-200, lyrics?.communityOffsetMs)

        val updatedOffset = client.submitLyricsOffset("trk-1", -250)
        assertNotNull(updatedOffset)
        assertEquals("PUT", capturedOffsetMethod.get())
        assertTrue(capturedOffsetBody.get().contains("\"offsetMs\":-250"))
        assertEquals(-250, updatedOffset?.communityOffsetMs)
        assertEquals(14, updatedOffset?.offsetVoteCount)

        val insights = client.fetchInsightsSummary(CloudInsightsWindow.DAYS_365)
        assertNotNull(insights)
        assertEquals("window=365d", capturedInsightsQuery.get())
        assertEquals("365d", insights?.window)
        assertEquals(60L, insights?.totalListeningMinutes)
        assertEquals(18, insights?.totalPlays)
        assertEquals("EVENING", insights?.peakTimeBucket)
        assertEquals("Tulus", insights?.topArtists?.first()?.artistName)
        assertEquals(42L, insights?.timeDistribution?.get("EVENING"))
    }

    @Test
    fun cloudApiClient_disablesRedirectsAndEnforcesHttpsOnStreamFallbackByDefault() = runBlocking {
        val redirectTargetHits = AtomicInteger(0)
        server.createContext("/v1/config/client") { exchange ->
            exchange.responseHeaders.add("Location", "$baseUrl/leaked-auth-target")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/leaked-auth-target") { exchange ->
            redirectTargetHits.incrementAndGet()
            exchange.sendJson(200, """{"minClientVersionCode": 1}""")
        }
        server.createContext("/v1/streams/fallback/vid-cleartext") { exchange ->
            exchange.sendJson(
                200,
                """
                {
                  "videoId": "vid-cleartext",
                  "streamUrl": "http://127.0.0.1:8080/internal-audio.m4a",
                  "mimeType": "audio/mp4",
                  "bitrateKbps": 128,
                  "expiresAtMs": 1700009999000
                }
                """.trimIndent(),
            )
        }

        val client = MoodCloudApiClient(
            okHttpClient = okHttpClient,
            json = json,
            config = MoodCloudConfig(baseUrl = baseUrl),
            authTokenProvider = AuthTokenProvider { "secret-bearer-token" },
            appCheckTokenProvider = AppCheckTokenProvider { null },
        )

        assertNull(client.fetchClientRemoteConfig())
        assertEquals(0, redirectTargetHits.get())
        assertNull(client.fetchStreamFallback("vid-cleartext", StreamFallbackQuality.AUTO))
    }

    private fun HttpExchange.sendJson(statusCode: Int, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        sendResponseHeaders(statusCode, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
        close()
    }
}
