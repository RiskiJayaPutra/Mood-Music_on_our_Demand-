package com.mood.backend.routes

import com.mood.backend.model.ApiException
import com.mood.backend.model.ApiValidation
import com.mood.backend.model.HealthResponse
import com.mood.backend.model.HybridRecommendRequest
import com.mood.backend.model.LyricsOffsetVoteRequest
import com.mood.backend.model.PlaybackEventBatchRequest
import com.mood.backend.model.SharedLyricTranslationUpsertRequest
import com.mood.backend.security.RequestAuthVerifier
import com.mood.backend.security.requireAuthenticatedUser
import com.mood.backend.service.Hashing
import com.mood.backend.service.MoodBackendServices
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Locale

fun Route.registerMoodV1Routes(
    services: MoodBackendServices,
    authVerifier: RequestAuthVerifier
) {
    route("/v1") {
        // 1. Public Health Check
        get("/health") {
            call.respond(
                HttpStatusCode.OK,
                HealthResponse(
                    status = "ok",
                    version = "5.2.0",
                    timestamp = Instant.now().toString()
                )
            )
        }

        // 1b. Public Dynamic App Release & Stream Itag Config (ETag + 304)
        get("/app/release") {
            val release = withContext(Dispatchers.IO) { services.getActiveAppRelease() }
            val etag = services.activeReleaseEtag(release)
            call.response.header(HttpHeaders.ETag, etag)
            call.response.header(HttpHeaders.CacheControl, "public, max-age=180, stale-while-revalidate=600")
            if (Hashing.etagMatches(call.request.header(HttpHeaders.IfNoneMatch), etag)) {
                call.respond(HttpStatusCode.NotModified)
                return@get
            }
            call.respond(HttpStatusCode.OK, release)
        }

        // 2. Public Client Config (ETag cached)
        get("/config/client") {
            val etag = services.clientConfigEtag()
            call.response.header(HttpHeaders.ETag, etag)
            call.response.header(HttpHeaders.CacheControl, "public, max-age=300, stale-while-revalidate=600")

            if (Hashing.etagMatches(call.request.header(HttpHeaders.IfNoneMatch), etag)) {
                call.respond(HttpStatusCode.NotModified)
                return@get
            }
            call.respond(HttpStatusCode.OK, services.clientConfig)
        }

        // 3. Public Channel Trust Registry Delta (ETag + 304)
        get("/catalog/registry/delta") {
            val sinceRaw = call.request.queryParameters["since"]
            val sinceMs = if (sinceRaw == null) {
                0L
            } else {
                sinceRaw.toLongOrNull()?.takeIf { it >= 0L }
                    ?: throw ApiException(
                        statusCode = 422,
                        code = "VALIDATION_ERROR",
                        message = "Query parameter 'since' must be a non-negative epoch millisecond timestamp",
                        details = mapOf("since" to "Must be an integer >= 0")
                    )
            }

            val limitRaw = call.request.queryParameters["limit"]
            val limit = if (limitRaw == null) {
                500
            } else {
                limitRaw.toIntOrNull()?.takeIf { it in 1..1000 }
                    ?: throw ApiException(
                        statusCode = 422,
                        code = "VALIDATION_ERROR",
                        message = "Query parameter 'limit' must be between 1 and 1000",
                        details = mapOf("limit" to "Must be in range 1..1000")
                    )
            }

            val delta = services.getTrustRegistryDelta(sinceMs = sinceMs, limit = limit)
            call.response.header(HttpHeaders.ETag, delta.etag)
            call.response.header(HttpHeaders.CacheControl, "public, max-age=120, stale-while-revalidate=300")

            if (Hashing.etagMatches(call.request.header(HttpHeaders.IfNoneMatch), delta.etag)) {
                call.respond(HttpStatusCode.NotModified)
                return@get
            }
            call.respond(HttpStatusCode.OK, delta)
        }

        // 4. Public Canonical Track Resolver
        get("/catalog/resolve/{videoId}") {
            val videoId = ApiValidation.requireValidVideoId(call.parameters["videoId"])
            val track = services.resolveCanonicalTrack(videoId)
                ?: throw ApiException(
                    statusCode = 404,
                    code = "NOT_FOUND",
                    message = "Canonical track not found for videoId '$videoId'"
                )
            call.response.header(HttpHeaders.CacheControl, "public, max-age=300")
            call.respond(HttpStatusCode.OK, track)
        }

        // 5. Authenticated Hybrid Recommendations (Multi-Centroid + Skip-Pivot + Official-First/Liked-Only)
        post("/recommendations/next") {
            call.requireAuthenticatedUser(authVerifier)
            val req = call.receive<HybridRecommendRequest>()
            validateRecommendRequest(req)
            val result = services.recommendNext(req)
            call.respond(HttpStatusCode.OK, result)
        }

        // 6. Authenticated Stream Fallback (SSRF-safe validation + Circuit Breaker)
        get("/streams/fallback/{videoId}") {
            call.requireAuthenticatedUser(authVerifier)
            val videoId = ApiValidation.requireValidVideoId(call.parameters["videoId"])
            val quality = call.request.queryParameters["quality"] ?: "AUTO"
            if (quality !in ApiValidation.ALLOWED_QUALITIES) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Unsupported audio quality '$quality'",
                    details = mapOf("quality" to "Allowed values: AUTO, HIGH, DATA_SAVER")
                )
            }
            val stream = withContext(Dispatchers.IO) {
                services.resolveFallbackStream(videoId = videoId, quality = quality)
            }
            call.response.header(HttpHeaders.CacheControl, "private, no-store")
            call.respond(HttpStatusCode.OK, stream)
        }

        // 7a. Public Cloud Lyrics Lookup
        get("/lyrics/{trackId}") {
            val trackId = ApiValidation.requireValidTrackId(call.parameters["trackId"])
            val lyrics = services.getLyrics(trackId)
                ?: throw ApiException(
                    statusCode = 404,
                    code = "NOT_FOUND",
                    message = "Lyrics not found for trackId '$trackId'"
                )
            call.response.header(HttpHeaders.CacheControl, "public, max-age=60")
            call.respond(HttpStatusCode.OK, lyrics)
        }

        // 7b. Authenticated Community Lyrics Offset Vote (Robust Median)
        put("/lyrics/{trackId}/offset") {
            val user = call.requireAuthenticatedUser(authVerifier)
            val trackId = ApiValidation.requireValidTrackId(call.parameters["trackId"])
            val body = call.receive<LyricsOffsetVoteRequest>()
            if (body.offsetMs !in -5000..5000) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Lyrics timing offset must be within -5000..5000 ms",
                    details = mapOf("offsetMs" to "Must be between -5000 and 5000")
                )
            }
            val updated = services.upsertLyricsOffsetVote(
                trackId = trackId,
                userId = user.uid,
                offsetMs = body.offsetMs
            )
            call.respond(HttpStatusCode.OK, updated)
        }

        // 7c. Public Shared Lyric Translation & Romanization Lookup
        get("/lyrics/{trackId}/translation") {
            val trackId = ApiValidation.requireValidTrackId(call.parameters["trackId"])
            val lang = call.request.queryParameters["lang"]?.trim()?.lowercase(Locale.ROOT)?.ifBlank { "id" } ?: "id"
            if (!ApiValidation.TARGET_LANGUAGE_REGEX.matches(lang)) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Invalid language code '$lang'",
                    details = mapOf("lang" to "Must match ^[a-z]{2,3}(-[a-z0-9]{2,4})?$"),
                )
            }
            val translation = withContext(Dispatchers.IO) {
                services.getSharedLyricTranslation(trackId, lang)
            } ?: throw ApiException(
                statusCode = 404,
                code = "NOT_FOUND",
                message = "Shared lyric translation not found for trackId '$trackId' ($lang)",
            )
            call.response.header(HttpHeaders.CacheControl, "public, max-age=3600")
            call.respond(HttpStatusCode.OK, translation)
        }

        // 7d. Authenticated Shared Lyric Translation Upsert
        put("/lyrics/{trackId}/translation") {
            val user = call.requireAuthenticatedUser(authVerifier)
            val trackId = ApiValidation.requireValidTrackId(call.parameters["trackId"])
            val body = call.receive<SharedLyricTranslationUpsertRequest>()
            val normalizedTargetLang = body.targetLang.trim().lowercase(Locale.ROOT)
            val normalizedSourceLang = body.sourceLang.trim().lowercase(Locale.ROOT)
            if (!ApiValidation.TARGET_LANGUAGE_REGEX.matches(normalizedTargetLang)) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Invalid targetLang '$normalizedTargetLang'",
                    details = mapOf("targetLang" to "Must match ^[a-z]{2,3}(-[a-z0-9]{2,4})?$"),
                )
            }
            if (!ApiValidation.SOURCE_LANGUAGE_REGEX.matches(normalizedSourceLang)) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Invalid sourceLang '$normalizedSourceLang'",
                    details = mapOf("sourceLang" to "Must match ^[a-z]{2,3}(-[a-z0-9]{2,4})?$|^auto$"),
                )
            }
            if (body.translatedLines.isEmpty() || body.translatedLines.size > 500) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "translatedLines must contain between 1 and 500 lines",
                    details = mapOf("translatedLines" to "Must have size in 1..500"),
                )
            }
            if (body.translatedLines.none { it.isNotBlank() }) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "translatedLines must contain at least one non-blank line",
                    details = mapOf("translatedLines" to "Blank overwrites are rejected"),
                )
            }
            if (body.romanizedLines.isNotEmpty() && body.romanizedLines.size != body.translatedLines.size) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "romanizedLines size must match translatedLines size when provided",
                    details = mapOf("romanizedLines" to "Length mismatch"),
                )
            }
            if (body.translatedLines.any { it.length > ApiValidation.MAX_LYRIC_TRANSLATION_LINE_CHARS } ||
                body.romanizedLines.any { it.length > ApiValidation.MAX_LYRIC_TRANSLATION_LINE_CHARS }
            ) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Each translation line must be <= ${ApiValidation.MAX_LYRIC_TRANSLATION_LINE_CHARS} characters",
                    details = mapOf("translatedLines" to "Max ${ApiValidation.MAX_LYRIC_TRANSLATION_LINE_CHARS} chars per line"),
                )
            }
            val totalChars = body.translatedLines.sumOf { it.length } + body.romanizedLines.sumOf { it.length }
            if (totalChars > ApiValidation.MAX_LYRIC_TRANSLATION_TOTAL_CHARS) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Total translation payload exceeds ${ApiValidation.MAX_LYRIC_TRANSLATION_TOTAL_CHARS} characters",
                    details = mapOf("translatedLines" to "Total chars must be <= ${ApiValidation.MAX_LYRIC_TRANSLATION_TOTAL_CHARS}"),
                )
            }
            val saved = withContext(Dispatchers.IO) {
                services.upsertSharedLyricTranslation(
                    trackId = trackId,
                    request = body.copy(
                        targetLang = normalizedTargetLang,
                        sourceLang = normalizedSourceLang,
                    ),
                    updatedBy = user.uid,
                )
            }
            call.respond(HttpStatusCode.OK, saved)
        }

        // 8. Authenticated Playback Telemetry Batch (Strict Idempotency Contract)
        post("/events/playback/batch") {
            val user = call.requireAuthenticatedUser(authVerifier)
            val idempotencyKey = call.request.header("Idempotency-Key")?.trim()
            if (idempotencyKey.isNullOrEmpty()) {
                throw ApiException(
                    statusCode = 400,
                    code = "MISSING_IDEMPOTENCY_KEY",
                    message = "Idempotency-Key header is required for playback telemetry batches"
                )
            }
            if (!ApiValidation.IDEMPOTENCY_KEY_REGEX.matches(idempotencyKey)) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Invalid Idempotency-Key header format",
                    details = mapOf("Idempotency-Key" to "Must match ^[A-Za-z0-9_.:-]{8,128}$")
                )
            }

            val body = call.receive<PlaybackEventBatchRequest>()
            validatePlaybackBatch(body, services.clientConfig.telemetryBatchMaxSize)

            val (statusCode, result) = withContext(Dispatchers.IO) {
                services.ingestPlaybackBatch(
                    userId = user.uid,
                    idempotencyKey = idempotencyKey,
                    request = body
                )
            }
            call.respond(HttpStatusCode.fromValue(statusCode), result)
        }

        // 9. Authenticated Cloud Insights Summary
        get("/insights/summary") {
            val user = call.requireAuthenticatedUser(authVerifier)
            val window = call.request.queryParameters["window"] ?: "30d"
            if (window !in ApiValidation.ALLOWED_INSIGHT_WINDOWS) {
                throw ApiException(
                    statusCode = 422,
                    code = "VALIDATION_ERROR",
                    message = "Invalid insights window '$window'",
                    details = mapOf("window" to "Allowed values: 30d, 365d, all")
                )
            }
            val summary = withContext(Dispatchers.IO) {
                services.getInsightsSummary(userId = user.uid, window = window)
            }
            call.response.header(HttpHeaders.CacheControl, "private, no-store")
            call.respond(HttpStatusCode.OK, summary)
        }
    }
}

private fun validateRecommendRequest(req: HybridRecommendRequest) {
    ApiValidation.requireValidVideoId(req.seedVideoId, "seedVideoId")
    if (req.seedTitle.isBlank() || req.seedTitle.length > 300) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "seedTitle must be non-blank and <= 300 characters",
            details = mapOf("seedTitle" to "Required non-blank string")
        )
    }
    if (req.seedArtist.isBlank() || req.seedArtist.length > 200) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "seedArtist must be non-blank and <= 200 characters",
            details = mapOf("seedArtist" to "Required non-blank string")
        )
    }
    if (req.localHour !in 0..23) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "localHour must be between 0 and 23",
            details = mapOf("localHour" to "Must be in range 0..23")
        )
    }
    if (req.limit !in 1..50) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "limit must be between 1 and 50",
            details = mapOf("limit" to "Must be in range 1..50")
        )
    }
    if (req.recentVideoIds.size > 100 || req.likedVideoIds.size > 500 || req.skippedVideoIds.size > 100) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "Context video ID list exceeds maximum allowed size"
        )
    }
    req.recentVideoIds.forEach { ApiValidation.requireValidVideoId(it, "recentVideoIds") }
    req.likedVideoIds.forEach { ApiValidation.requireValidVideoId(it, "likedVideoIds") }
    req.skippedVideoIds.forEach { ApiValidation.requireValidVideoId(it, "skippedVideoIds") }
}

private fun validatePlaybackBatch(batch: PlaybackEventBatchRequest, maxBatchSize: Int) {
    if (batch.events.isEmpty() || batch.events.size > maxBatchSize) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "Batch must contain between 1 and $maxBatchSize events",
            details = mapOf("events" to "Size must be in range 1..$maxBatchSize")
        )
    }

    batch.events.forEachIndexed { index, event ->
        if (event.eventId.isBlank() || event.eventId.length > 128) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Event at index $index has invalid eventId",
                details = mapOf("events[$index].eventId" to "Required non-blank string <= 128 chars")
            )
        }
        ApiValidation.requireValidVideoId(event.videoId, "events[$index].videoId")
        if (event.title.isBlank() || event.artistName.isBlank()) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Event at index $index must include non-blank title and artistName"
            )
        }
        if (event.playedMs < 0L) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Event at index $index has negative playedMs",
                details = mapOf("events[$index].playedMs" to "Must be >= 0")
            )
        }
        if (event.durationMs < 0L) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Event at index $index has negative durationMs",
                details = mapOf("events[$index].durationMs" to "Must be >= 0")
            )
        }
        if (event.localHour !in 0..23) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Event at index $index has invalid localHour",
                details = mapOf("events[$index].localHour" to "Must be in range 0..23")
            )
        }
        if (event.outcome !in ApiValidation.ALLOWED_OUTCOMES) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Event at index $index has invalid outcome '${event.outcome}'",
                details = mapOf("events[$index].outcome" to "Allowed: COMPLETED, POSITIVE, EARLY_SKIP, PARTIAL")
            )
        }
        if (event.playedAtMs <= 0L) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Event at index $index has invalid playedAtMs",
                details = mapOf("events[$index].playedAtMs" to "Must be > 0")
            )
        }
    }
}
