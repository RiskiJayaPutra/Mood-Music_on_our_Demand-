package com.mood.app.data.remote.cloud

import com.google.firebase.auth.FirebaseAuth
import com.mood.app.BuildConfig
import com.mood.app.di.MediaOkHttpClient
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Optional hybrid cloud bridge communicating with the MOOD `/v1/...` backend.
 *
 * Design guarantees:
 * - Zero network calls when [isEnabled] is `false` (blank or non-HTTPS/non-loopback base URL).
 * - Strict `1200ms` OkHttp per-call timeout on [fetchHybridRecommendations] so the on-device
 *   recommender takes over seamlessly whenever the cloud is slow or unreachable.
 * - ETag (`If-None-Match`) conditional delta sync on [fetchTrustRegistryDelta].
 * - Deterministic SHA-256 intent-based `Idempotency-Key` on [uploadPlaybackEventsBatch].
 * - Path segments and query params built exclusively via [HttpUrl.Builder] to prevent path injection.
 */
@Singleton
class MoodCloudApiClient internal constructor(
    private val okHttpClient: OkHttpClient,
    json: Json,
    private val config: MoodCloudConfig,
    private val authTokenProvider: AuthTokenProvider,
    private val appCheckTokenProvider: AppCheckTokenProvider,
) {
    @Inject
    constructor(
        @MediaOkHttpClient okHttpClient: OkHttpClient,
        json: Json,
    ) : this(
        okHttpClient = okHttpClient,
        json = json,
        config = MoodCloudConfig(baseUrl = BuildConfig.MOOD_CLOUD_API_URL),
        authTokenProvider = DefaultFirebaseAuthTokenProvider,
        appCheckTokenProvider = NoOpAppCheckTokenProvider,
    )

    @OptIn(ExperimentalSerializationApi::class)
    private val wireJson: Json = Json(from = json) {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    private val parsedBaseUrl: HttpUrl? =
        if (config.isEnabled) config.normalizedBaseUrl.toHttpUrlOrNull() else null

    /**
     * Shares connection and thread pools with [okHttpClient] while enforcing a strict 1200ms
     * end-to-end call budget for hybrid recommendations.
     */
    private val hybridRecommendClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .callTimeout(HYBRID_RECOMMENDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .connectTimeout(HYBRID_RECOMMENDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(HYBRID_RECOMMENDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(HYBRID_RECOMMENDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    val isEnabled: Boolean
        get() = parsedBaseUrl != null

    /**
     * `GET /v1/config/client`
     */
    suspend fun fetchClientRemoteConfig(): ClientRemoteConfigDto? {
        val url = buildUrl("v1", "config", "client") ?: return null
        val request = buildAuthorizedRequest(url)
            .get()
            .build()
        return executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<ClientRemoteConfigDto>(raw) }
    }

    /**
     * `GET /v1/catalog/registry/delta?since=<epochMs>&limit=<int>` with optional `If-None-Match`.
     */
    suspend fun fetchTrustRegistryDelta(
        sinceMs: Long = 0L,
        limit: Int = DEFAULT_DELTA_LIMIT,
        previousEtag: String? = null,
    ): TrustDeltaResult {
        val url = buildUrl(
            segments = arrayOf("v1", "catalog", "registry", "delta"),
            queryParams = mapOf(
                "since" to sinceMs.coerceAtLeast(0L).toString(),
                "limit" to limit.coerceIn(1, MAX_DELTA_LIMIT).toString(),
            ),
        ) ?: return TrustDeltaResult.Unavailable(REASON_NOT_CONFIGURED)

        val requestBuilder = buildAuthorizedRequest(url).get()
        previousEtag?.trim()?.takeIf { it.isNotEmpty() }?.let { etag ->
            requestBuilder.header(HEADER_IF_NONE_MATCH, etag)
        }

        return runNonCancellingCatching {
            okHttpClient.newCall(requestBuilder.build()).awaitResponse().use { response ->
                when (response.code) {
                    HTTP_NOT_MODIFIED -> TrustDeltaResult.NotModified(
                        etag = response.header(HEADER_ETAG)?.trim()?.takeIf { it.isNotEmpty() }
                            ?: previousEtag,
                    )

                    in 200..299 -> {
                        val rawBody = response.body?.string().orEmpty()
                        if (rawBody.isBlank()) {
                            return@use TrustDeltaResult.Unavailable("empty_response_body")
                        }
                        val decoded = wireJson.decodeFromString<TrustRegistryDeltaResponse>(rawBody)
                        val resolvedEtag = decoded.etag.trim().ifEmpty {
                            response.header(HEADER_ETAG)?.trim().orEmpty()
                        }
                        TrustDeltaResult.Updated(
                            etag = resolvedEtag,
                            serverTimeMs = decoded.serverTimeMs,
                            entries = decoded.entries,
                        )
                    }

                    else -> TrustDeltaResult.Unavailable("http_${response.code}")
                }
            }
        }.getOrElse { error ->
            TrustDeltaResult.Unavailable(error.message?.takeIf { it.isNotBlank() } ?: "network_error")
        }
    }

    /**
     * `POST /v1/recommendations/next` with strict `1200ms` call timeout.
     */
    suspend fun fetchHybridRecommendations(
        request: HybridRecommendRequest,
    ): HybridRecommendResponse? {
        val url = buildUrl("v1", "recommendations", "next") ?: return null
        val body = wireJson.encodeToString(request).toRequestBody(MEDIA_TYPE_JSON)
        val httpRequest = buildAuthorizedRequest(url, tokenBudgetMs = HYBRID_TOKEN_BUDGET_MS)
            .post(body)
            .build()
        return executeAndDecodeOrNull(
            client = hybridRecommendClient,
            request = httpRequest,
        ) { raw -> wireJson.decodeFromString<HybridRecommendResponse>(raw) }
    }

    /**
     * `GET /v1/streams/fallback/{videoId}?quality=AUTO|HIGH|DATA_SAVER`
     */
    suspend fun fetchStreamFallback(
        videoId: String,
        quality: StreamFallbackQuality = StreamFallbackQuality.AUTO,
    ): StreamFallbackResponse? {
        val cleanVideoId = videoId.trim()
        if (cleanVideoId.isEmpty()) return null
        val url = buildUrl(
            segments = arrayOf("v1", "streams", "fallback", cleanVideoId),
            queryParams = mapOf("quality" to quality.name),
        ) ?: return null
        val request = buildAuthorizedRequest(url)
            .get()
            .build()
        val response = executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<StreamFallbackResponse>(raw) } ?: return null

        val safeStreamUrl = response.streamUrl.trim()
        if (!MoodCloudConfig.isAllowedCloudBaseUrl(safeStreamUrl)) {
            return null
        }
        return response.copy(streamUrl = safeStreamUrl)
    }

    /**
     * `GET /v1/lyrics/{trackId}`
     */
    suspend fun fetchCloudLyrics(trackId: String): CloudLyricsResponse? {
        val cleanTrackId = trackId.trim()
        if (cleanTrackId.isEmpty()) return null
        val url = buildUrl("v1", "lyrics", cleanTrackId) ?: return null
        val request = buildAuthorizedRequest(url)
            .get()
            .build()
        return executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<CloudLyricsResponse>(raw) }
    }

    /**
     * `PUT /v1/lyrics/{trackId}/offset`
     */
    suspend fun submitLyricsOffset(
        trackId: String,
        offsetMs: Int,
    ): CloudLyricsOffsetResponse? {
        val cleanTrackId = trackId.trim()
        if (cleanTrackId.isEmpty()) return null
        val url = buildUrl("v1", "lyrics", cleanTrackId, "offset") ?: return null
        val body = wireJson.encodeToString(CloudLyricsOffsetRequest(offsetMs = offsetMs))
            .toRequestBody(MEDIA_TYPE_JSON)
        val request = buildAuthorizedRequest(url)
            .put(body)
            .build()
        return executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<CloudLyricsOffsetResponse>(raw) }
    }

    /**
     * `GET /v1/lyrics/{trackId}/translation?lang=id`
     */
    suspend fun fetchSharedLyricTranslation(
        trackId: String,
        targetLang: String = "id",
    ): CloudSharedLyricTranslationDto? {
        val cleanTrackId = trackId.trim()
        if (cleanTrackId.isEmpty()) return null
        val url = buildUrl(
            segments = arrayOf("v1", "lyrics", cleanTrackId, "translation"),
            queryParams = mapOf("lang" to targetLang.trim().lowercase().ifBlank { "id" }),
        ) ?: return null
        val request = buildAuthorizedRequest(url)
            .get()
            .build()
        return executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<CloudSharedLyricTranslationDto>(raw) }
    }

    /**
     * `PUT /v1/lyrics/{trackId}/translation`
     */
    suspend fun publishSharedLyricTranslation(
        trackId: String,
        payload: CloudSharedLyricTranslationRequest,
    ): CloudSharedLyricTranslationDto? {
        val cleanTrackId = trackId.trim()
        if (cleanTrackId.isEmpty() || payload.translatedLines.isEmpty()) return null
        val url = buildUrl("v1", "lyrics", cleanTrackId, "translation") ?: return null
        val body = wireJson.encodeToString(payload).toRequestBody(MEDIA_TYPE_JSON)
        val request = buildAuthorizedRequest(url)
            .put(body)
            .build()
        return executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<CloudSharedLyricTranslationDto>(raw) }
    }

    /**
     * `POST /v1/events/playback/batch` with stable SHA-256 intent-based `Idempotency-Key`.
     */
    suspend fun uploadPlaybackEventsBatch(
        userId: String,
        events: List<PlaybackEventDto>,
    ): PlaybackEventBatchResponse? {
        if (events.isEmpty()) return null
        val url = buildUrl("v1", "events", "playback", "batch") ?: return null
        val idempotencyKey = buildBatchIdempotencyKey(userId = userId, events = events)
        val body = wireJson.encodeToString(PlaybackEventBatchRequest(events = events))
            .toRequestBody(MEDIA_TYPE_JSON)
        val request = buildAuthorizedRequest(url)
            .header(HEADER_IDEMPOTENCY_KEY, idempotencyKey)
            .post(body)
            .build()
        return executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<PlaybackEventBatchResponse>(raw) }
    }

    /**
     * `GET /v1/insights/summary?window=30d|365d|all`
     */
    suspend fun fetchInsightsSummary(
        window: CloudInsightsWindow = CloudInsightsWindow.DAYS_30,
    ): CloudInsightsSummaryResponse? {
        val url = buildUrl(
            segments = arrayOf("v1", "insights", "summary"),
            queryParams = mapOf("window" to window.queryValue),
        ) ?: return null
        val request = buildAuthorizedRequest(url)
            .get()
            .build()
        return executeAndDecodeOrNull(
            client = okHttpClient,
            request = request,
        ) { raw -> wireJson.decodeFromString<CloudInsightsSummaryResponse>(raw) }
    }

    private fun buildUrl(
        vararg segments: String,
        queryParams: Map<String, String> = emptyMap(),
    ): HttpUrl? {
        val base = parsedBaseUrl ?: return null
        val builder = base.newBuilder()
        for (segment in segments) {
            builder.addPathSegment(segment)
        }
        for ((key, value) in queryParams) {
            builder.addQueryParameter(key, value)
        }
        return builder.build()
    }

    private suspend fun buildAuthorizedRequest(
        url: HttpUrl,
        tokenBudgetMs: Long = DEFAULT_TOKEN_BUDGET_MS,
    ): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header(HEADER_ACCEPT, MEDIA_TYPE_JSON_VALUE)

        val idToken = runNonCancellingCatching {
            withTimeoutOrNull(tokenBudgetMs) { authTokenProvider.getIdToken() }
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

        if (idToken != null) {
            builder.header(HEADER_AUTHORIZATION, "Bearer $idToken")
        }

        val appCheckToken = runNonCancellingCatching {
            withTimeoutOrNull(tokenBudgetMs) { appCheckTokenProvider.getAppCheckToken() }
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

        if (appCheckToken != null) {
            builder.header(HEADER_APP_CHECK, appCheckToken)
        }

        return builder
    }

    private suspend fun <T> executeAndDecodeOrNull(
        client: OkHttpClient,
        request: Request,
        decode: (String) -> T,
    ): T? = runNonCancellingCatching {
        client.newCall(request).awaitResponse().use { response ->
            if (!response.isSuccessful) return@use null
            val rawBody = response.body?.string().orEmpty()
            if (rawBody.isBlank()) return@use null
            decode(rawBody)
        }
    }.getOrNull()

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            },
        )
    }

    private inline fun <T> runNonCancellingCatching(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

    companion object {
        const val HYBRID_RECOMMENDER_TIMEOUT_MS = 1_200L
        const val DEFAULT_DELTA_LIMIT = 500
        private const val MAX_DELTA_LIMIT = 2_000
        private const val DEFAULT_TOKEN_BUDGET_MS = 800L
        private const val HYBRID_TOKEN_BUDGET_MS = 300L
        private const val HTTP_NOT_MODIFIED = 304
        private const val REASON_NOT_CONFIGURED = "cloud_api_not_configured"

        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_AUTHORIZATION = "Authorization"
        private const val HEADER_APP_CHECK = "X-Firebase-AppCheck"
        private const val HEADER_IF_NONE_MATCH = "If-None-Match"
        private const val HEADER_ETAG = "ETag"
        private const val HEADER_IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val MEDIA_TYPE_JSON_VALUE = "application/json; charset=utf-8"
        private val MEDIA_TYPE_JSON = MEDIA_TYPE_JSON_VALUE.toMediaType()

        /**
         * Builds a deterministic, intent-based `Idempotency-Key` from [userId] and the sorted
         * unique event IDs of [events] using SHA-256. Retries of the same batch always produce
         * the exact same key; distinct batches produce distinct keys.
         */
        fun buildBatchIdempotencyKey(
            userId: String,
            events: List<PlaybackEventDto>,
        ): String {
            val canonicalEventIds = events
                .asSequence()
                .map { it.eventId.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .joinToString(separator = "|")
            val material = "${userId.trim()}:$canonicalEventIds"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(material.toByteArray(Charsets.UTF_8))
            val hex = buildString(digest.size * 2) {
                for (byte in digest) {
                    val unsigned = byte.toInt() and 0xFF
                    if (unsigned < 16) append('0')
                    append(unsigned.toString(16))
                }
            }
            return "mood-batch-$hex"
        }

        internal object DefaultFirebaseAuthTokenProvider : AuthTokenProvider {
            override suspend fun getIdToken(): String? = try {
                val user = FirebaseAuth.getInstance().currentUser
                user?.getIdToken(false)?.await()?.token
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        }

        internal object NoOpAppCheckTokenProvider : AppCheckTokenProvider {
            override suspend fun getAppCheckToken(): String? = null
        }
    }
}
