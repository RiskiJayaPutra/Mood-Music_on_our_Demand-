package com.mood.backend.routes

import com.mood.backend.model.APIError
import com.mood.backend.model.ApiException
import com.mood.backend.model.ApiValidation
import com.mood.backend.model.CreateJamRoomRequest
import com.mood.backend.model.CreateSharedPlaylistRequest
import com.mood.backend.model.ErrorDetail
import com.mood.backend.model.HealthResponse
import com.mood.backend.model.HybridRecommendRequest
import com.mood.backend.model.JamActionRequest
import com.mood.backend.model.JoinJamRoomRequest
import com.mood.backend.model.LyricsOffsetVoteRequest
import com.mood.backend.model.PlaybackEventBatchRequest
import com.mood.backend.model.SharedLyricTranslationUpsertRequest
import com.mood.backend.model.SharedPlaylistResponse
import com.mood.backend.security.RequestAuthVerifier
import com.mood.backend.security.requireAuthenticatedUser
import com.mood.backend.service.Hashing
import com.mood.backend.service.JamRoomManager
import com.mood.backend.service.MoodBackendServices
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.Locale

private val routeJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

fun Route.registerMoodV1Routes(
    services: MoodBackendServices,
    authVerifier: RequestAuthVerifier,
    jamRoomManager: JamRoomManager = JamRoomManager()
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

        // 11. MOOD Jam (Real-Time Listening Party - v6.0)
        route("/jam/rooms") {
            post {
                val user = call.requireAuthenticatedUser(authVerifier)
                val body = call.receive<CreateJamRoomRequest>()
                val snapshot = jamRoomManager.createRoom(
                    hostUserId = user.uid,
                    hostDisplayName = body.displayName,
                    initialTrack = body.initialTrack
                )
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.respond(HttpStatusCode.Created, snapshot)
            }

            get("/{code}") {
                call.requireAuthenticatedUser(authVerifier)
                val code = ApiValidation.requireValidJamRoomCode(call.parameters["code"])
                val snapshot = jamRoomManager.getRoom(code)
                    ?: throw ApiException(
                        statusCode = 404,
                        code = "NOT_FOUND",
                        message = "Jam room '$code' not found"
                    )
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.respond(HttpStatusCode.OK, snapshot)
            }

            post("/{code}/join") {
                val user = call.requireAuthenticatedUser(authVerifier)
                val code = ApiValidation.requireValidJamRoomCode(call.parameters["code"])
                val body = call.receive<JoinJamRoomRequest>()
                val snapshot = jamRoomManager.joinRoom(
                    roomCode = code,
                    userId = user.uid,
                    displayName = body.displayName
                )
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.respond(HttpStatusCode.OK, snapshot)
            }

            post("/{code}/action") {
                val user = call.requireAuthenticatedUser(authVerifier)
                val code = ApiValidation.requireValidJamRoomCode(call.parameters["code"])
                val body = call.receive<JamActionRequest>()
                val snapshot = jamRoomManager.applyAction(
                    roomCode = code,
                    userId = user.uid,
                    request = body
                )
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.respond(HttpStatusCode.OK, snapshot)
            }

            webSocket("/{code}/ws") {
                val queryToken = call.request.queryParameters["token"]?.trim()?.takeIf { it.isNotEmpty() }
                val authHeader = call.request.header(HttpHeaders.Authorization)
                    ?: queryToken?.let { "Bearer $it" }
                val user = withContext(Dispatchers.IO) {
                    authVerifier.verify(
                        authHeader = authHeader,
                        edgeUserIdHeader = call.request.header("X-Mood-User-Id"),
                        edgeSecretHeader = call.request.header("X-Mood-Edge-Secret"),
                        appCheckVerifiedHeader = call.request.header("X-Mood-App-Check-Verified")
                    )
                }
                if (user == null) {
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "UNAUTHORIZED"))
                    return@webSocket
                }

                val code = runCatching { ApiValidation.requireValidJamRoomCode(call.parameters["code"]) }
                    .getOrNull()
                if (code == null) {
                    close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "INVALID_ROOM_CODE"))
                    return@webSocket
                }

                val existingName = jamRoomManager.getRoom(code)
                    ?.participants
                    ?.firstOrNull { it.userId == user.uid }
                    ?.displayName
                val displayName = call.request.queryParameters["displayName"]
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: existingName
                    ?: "MOOD Listener"

                val joined = runCatching {
                    jamRoomManager.joinRoom(
                        roomCode = code,
                        userId = user.uid,
                        displayName = displayName
                    )
                }.getOrElse { err ->
                    val reason = if (err is ApiException) err.code else "JOIN_FAILED"
                    close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, reason))
                    return@webSocket
                }

                val updatesFlow = jamRoomManager.observeRoom(code)
                if (updatesFlow == null) {
                    close(CloseReason(CloseReason.Codes.NORMAL, "ROOM_CLOSED"))
                    return@webSocket
                }

                val broadcasterJob = launch {
                    var lastSentRevision = -1L
                    updatesFlow.collect { snapshot ->
                        if (snapshot.revision != lastSentRevision) {
                            lastSentRevision = snapshot.revision
                            send(Frame.Text(routeJson.encodeToString(snapshot)))
                        }
                    }
                }

                // Ensure the newly connected listener immediately receives the current snapshot
                if (joined.revision > 0L) {
                    // SharedFlow replay=1 already replays the latest snapshot; no duplicate push needed.
                }

                try {
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        val rawPayload = frame.readText()
                        val actionRequest = runCatching {
                            routeJson.decodeFromString(JamActionRequest.serializer(), rawPayload)
                        }.getOrElse {
                            val errPayload = APIError(
                                error = ErrorDetail(
                                    code = "BAD_REQUEST",
                                    message = "Malformed Jam action JSON frame"
                                )
                            )
                            send(Frame.Text(routeJson.encodeToString(errPayload)))
                            continue
                        }

                        runCatching {
                            jamRoomManager.applyAction(
                                roomCode = code,
                                userId = user.uid,
                                request = actionRequest
                            )
                        }.onFailure { err ->
                            val apiError = if (err is ApiException) {
                                APIError(
                                    error = ErrorDetail(
                                        code = err.code,
                                        message = err.message,
                                        details = err.details
                                    )
                                )
                            } else {
                                APIError(
                                    error = ErrorDetail(
                                        code = "INTERNAL_ERROR",
                                        message = "Failed to process Jam action"
                                    )
                                )
                            }
                            send(Frame.Text(routeJson.encodeToString(apiError)))
                        }
                    }
                } finally {
                    broadcasterJob.cancel()
                    jamRoomManager.leaveRoom(roomCode = code, userId = user.uid)
                }
            }
        }

        // 12. Universal Shared Playlist Link API (v6.0)
        route("/playlists/shared") {
            post {
                val user = call.requireAuthenticatedUser(authVerifier)
                val body = call.receive<CreateSharedPlaylistRequest>()
                validateCreateSharedPlaylist(body)
                val created = services.createSharedPlaylist(
                    request = body,
                    creatorUserId = user.uid
                )
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.respond(HttpStatusCode.Created, created)
            }

            get("/{shareId}") {
                val shareId = ApiValidation.requireValidShareId(call.parameters["shareId"])
                val playlist = services.getSharedPlaylist(shareId)
                    ?: throw ApiException(
                        statusCode = 404,
                        code = "NOT_FOUND",
                        message = "Shared playlist '$shareId' not found"
                    )
                call.response.header(HttpHeaders.CacheControl, "public, max-age=120")
                call.respond(HttpStatusCode.OK, playlist)
            }
        }
    }

    // 12b. Public HTML5 OpenGraph Preview Page for Universal Shared Playlist Links
    get("/share/playlist/{shareId}") {
        val shareId = ApiValidation.requireValidShareId(call.parameters["shareId"])
        val playlist = services.getSharedPlaylist(shareId)
            ?: throw ApiException(
                statusCode = 404,
                code = "NOT_FOUND",
                message = "Shared playlist '$shareId' not found"
            )
        call.response.header(HttpHeaders.CacheControl, "public, max-age=120")
        call.response.header(
            "Content-Security-Policy",
            "default-src 'none'; style-src 'unsafe-inline'; img-src https:; frame-ancestors 'none'"
        )
        call.respondText(
            text = renderSharedPlaylistHtml(playlist),
            contentType = ContentType.Text.Html,
            status = HttpStatusCode.OK
        )
    }
}

private fun validateCreateSharedPlaylist(req: CreateSharedPlaylistRequest) {
    val cleanTitle = req.title.trim()
    if (cleanTitle.isEmpty() || cleanTitle.length > 120) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "Playlist title must be non-empty and <= 120 characters",
            details = mapOf("title" to "Required non-blank string <= 120 chars")
        )
    }
    if (req.creatorName.trim().length > 80) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "creatorName must be <= 80 characters",
            details = mapOf("creatorName" to "Max 80 chars")
        )
    }
    if (req.description.trim().length > 500) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "description must be <= 500 characters",
            details = mapOf("description" to "Max 500 chars")
        )
    }
    if (req.tracks.isEmpty() || req.tracks.size > ApiValidation.MAX_SHARED_PLAYLIST_TRACKS) {
        throw ApiException(
            statusCode = 422,
            code = "VALIDATION_ERROR",
            message = "tracks must contain between 1 and ${ApiValidation.MAX_SHARED_PLAYLIST_TRACKS} items",
            details = mapOf("tracks" to "Size must be in range 1..${ApiValidation.MAX_SHARED_PLAYLIST_TRACKS}")
        )
    }
    req.tracks.forEachIndexed { index, track ->
        if (track.videoId.isBlank() || track.videoId.length > 64) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track at index $index has invalid videoId"
            )
        }
        if (track.title.isBlank() || track.title.length > 300) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track at index $index has invalid title"
            )
        }
        if (track.artistName.isBlank() || track.artistName.length > 200) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track at index $index has invalid artistName"
            )
        }
        if (track.durationSec < 0) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track at index $index has negative durationSec"
            )
        }
    }
}

internal fun escapeHtml(input: String): String {
    val sb = StringBuilder(input.length + 16)
    for (ch in input) {
        when (ch) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

private fun sanitizeHttpsImageUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("https://", ignoreCase = true)) return null
    if (trimmed.length > 1024 || trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
    return escapeHtml(trimmed)
}

private fun formatDurationSec(durationSec: Int): String {
    if (durationSec <= 0) return "--:--"
    val mins = durationSec / 60
    val secs = durationSec % 60
    return "%d:%02d".format(Locale.ROOT, mins, secs)
}

private fun renderSharedPlaylistHtml(playlist: SharedPlaylistResponse): String {
    val safeTitle = escapeHtml(playlist.title)
    val safeCreator = escapeHtml(playlist.creatorName)
    val safeDescription = escapeHtml(
        playlist.description.ifBlank {
            "${playlist.trackCount} lagu dikurasi oleh ${playlist.creatorName} di MOOD."
        }
    )
    val safeDeepLink = escapeHtml(playlist.deepLink)
    val safeShareUrl = escapeHtml(playlist.shareUrl)
    val safeHeroArtwork = playlist.tracks.firstNotNullOfOrNull { sanitizeHttpsImageUrl(it.artworkUrl) }

    val trackRowsHtml = buildString {
        playlist.tracks.forEachIndexed { idx, track ->
            val safeTrackTitle = escapeHtml(track.title)
            val safeArtist = escapeHtml(track.artistName)
            val safeDuration = escapeHtml(formatDurationSec(track.durationSec))
            val safeArt = sanitizeHttpsImageUrl(track.artworkUrl)
            append("<li class=\"track-row\">")
            append("<span class=\"track-idx\">").append(idx + 1).append("</span>")
            if (safeArt != null) {
                append("<img class=\"track-art\" src=\"").append(safeArt).append("\" alt=\"\" loading=\"lazy\" />")
            } else {
                append("<div class=\"track-art track-art-fallback\">&#9835;</div>")
            }
            append("<div class=\"track-meta\">")
            append("<div class=\"track-title\">").append(safeTrackTitle).append("</div>")
            append("<div class=\"track-artist\">").append(safeArtist).append("</div>")
            append("</div>")
            append("<span class=\"track-dur\">").append(safeDuration).append("</span>")
            append("</li>")
        }
    }

    val ogImageTag = if (safeHeroArtwork != null) {
        """    <meta property="og:image" content="$safeHeroArtwork" />"""
    } else {
        ""
    }

    return """<!DOCTYPE html>
<html lang="id">
<head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
    <title>$safeTitle — MOOD Playlist</title>
    <meta property="og:type" content="music.playlist" />
    <meta property="og:site_name" content="MOOD — Music On Our Demand" />
    <meta property="og:title" content="$safeTitle" />
    <meta property="og:description" content="$safeDescription" />
    <meta property="og:url" content="$safeShareUrl" />
$ogImageTag
    <style>
        :root { color-scheme: dark; }
        * { box-sizing: border-box; margin: 0; padding: 0; }
        body {
            background: radial-gradient(circle at top, #1d1533 0%, #09090f 65%);
            color: #f4f4f8;
            font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
            min-height: 100vh;
            padding: 24px 16px 48px;
        }
        .card {
            max-width: 640px;
            margin: 0 auto;
            background: rgba(20, 20, 31, 0.92);
            border: 1px solid rgba(168, 85, 247, 0.25);
            border-radius: 20px;
            padding: 24px;
            box-shadow: 0 24px 60px rgba(0, 0, 0, 0.55);
        }
        .badge {
            display: inline-block;
            font-size: 12px;
            font-weight: 700;
            letter-spacing: 0.08em;
            text-transform: uppercase;
            color: #c084fc;
            margin-bottom: 10px;
        }
        h1 { font-size: 28px; line-height: 1.2; margin-bottom: 8px; }
        .creator { color: #a1a1b5; font-size: 14px; margin-bottom: 12px; }
        .desc { color: #d4d4e0; font-size: 14px; line-height: 1.5; margin-bottom: 20px; }
        .cta {
            display: inline-block;
            background: linear-gradient(135deg, #a855f7, #ec4899);
            color: #ffffff;
            text-decoration: none;
            font-weight: 700;
            padding: 12px 24px;
            border-radius: 999px;
            margin-bottom: 24px;
        }
        .tracks { list-style: none; display: flex; flex-direction: column; gap: 10px; }
        .track-row {
            display: flex;
            align-items: center;
            gap: 12px;
            padding: 10px 12px;
            background: rgba(255, 255, 255, 0.03);
            border-radius: 12px;
        }
        .track-idx { width: 22px; text-align: right; color: #8c8ca6; font-size: 13px; }
        .track-art {
            width: 44px;
            height: 44px;
            border-radius: 8px;
            object-fit: cover;
            flex-shrink: 0;
        }
        .track-art-fallback {
            display: flex;
            align-items: center;
            justify-content: center;
            background: #27223d;
            color: #c084fc;
            font-size: 18px;
        }
        .track-meta { flex: 1; min-width: 0; }
        .track-title {
            font-size: 15px;
            font-weight: 600;
            white-space: nowrap;
            overflow: hidden;
            text-overflow: ellipsis;
        }
        .track-artist {
            font-size: 13px;
            color: #a1a1b5;
            white-space: nowrap;
            overflow: hidden;
            text-overflow: ellipsis;
        }
        .track-dur { color: #8c8ca6; font-size: 12px; font-variant-numeric: tabular-nums; }
    </style>
</head>
<body>
    <main class="card">
        <div class="badge">MOOD Playlist</div>
        <h1>$safeTitle</h1>
        <p class="creator">Oleh $safeCreator &middot; ${playlist.trackCount} lagu</p>
        <p class="desc">$safeDescription</p>
        <a class="cta" href="$safeDeepLink">Buka di MOOD</a>
        <ol class="tracks">$trackRowsHtml</ol>
    </main>
</body>
</html>"""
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
