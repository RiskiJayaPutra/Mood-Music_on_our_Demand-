package com.mood.app.data.remote.cloud

import com.mood.app.BuildConfig
import com.mood.app.data.remote.awaitCancellableResponse
import com.mood.app.data.remote.runNonCancellingCatching
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.model.JamActionType
import com.mood.app.domain.model.JamParticipant
import com.mood.app.domain.model.JamRoomState
import com.mood.app.domain.model.JamTrack
import com.mood.app.domain.model.SharedPlaylistLink
import com.mood.app.domain.model.SharedPlaylistSnapshot
import com.mood.app.domain.model.Track
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * OkHttp REST + WebSocket client for MOOD Jam real-time listening parties and
 * Universal Shared Playlist Links (`/v1/jam/...` and `/v1/playlists/shared/...`).
 *
 * Performs zero network calls when [isEnabled] is `false`.
 */
@Singleton
class MoodJamClient internal constructor(
    private val okHttpClient: OkHttpClient,
    json: Json,
    baseUrl: String,
) {
    @Inject
    constructor(
        @MediaOkHttpClient okHttpClient: OkHttpClient,
        json: Json,
    ) : this(
        okHttpClient = okHttpClient,
        json = json,
        baseUrl = BuildConfig.MOOD_CLOUD_API_URL,
    )

    @OptIn(ExperimentalSerializationApi::class)
    private val wireJson: Json = Json(from = json) {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    private val config: MoodCloudConfig = MoodCloudConfig(baseUrl = baseUrl)

    private val parsedBaseUrl: HttpUrl? =
        if (config.isEnabled) config.normalizedBaseUrl.toHttpUrlOrNull() else null

    private val apiClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    val isEnabled: Boolean
        get() = parsedBaseUrl != null

    /**
     * `POST /v1/jam/rooms`
     */
    suspend fun createRoom(
        displayName: String,
        authToken: String,
        initialTrack: Track? = null,
    ): Result<JamRoomState> {
        val url = buildUrl("v1", "jam", "rooms")
            ?: return Result.failure(IllegalStateException(ERROR_NOT_CONFIGURED))
        val payload = CreateJamRoomWireRequest(
            displayName = displayName.trim().ifBlank { DEFAULT_DISPLAY_NAME },
            initialTrack = initialTrack?.toJamTrackWire(),
        )
        val request = buildRequest(url, authToken)
            .post(wireJson.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeJson(request) { raw ->
            wireJson.decodeFromString<JamRoomWireSnapshot>(raw).toDomain()
        }
    }

    /**
     * `GET /v1/jam/rooms/{code}`
     */
    suspend fun getRoom(
        roomCode: String,
        authToken: String,
    ): Result<JamRoomState> {
        val normalizedCode = roomCode.trim().uppercase()
        val url = buildUrl("v1", "jam", "rooms", normalizedCode)
            ?: return Result.failure(IllegalStateException(ERROR_NOT_CONFIGURED))
        val request = buildRequest(url, authToken)
            .get()
            .build()
        return executeJson(request) { raw ->
            wireJson.decodeFromString<JamRoomWireSnapshot>(raw).toDomain()
        }
    }

    /**
     * `POST /v1/jam/rooms/{code}/join`
     */
    suspend fun joinRoom(
        roomCode: String,
        displayName: String,
        authToken: String,
    ): Result<JamRoomState> {
        val normalizedCode = roomCode.trim().uppercase()
        val url = buildUrl("v1", "jam", "rooms", normalizedCode, "join")
            ?: return Result.failure(IllegalStateException(ERROR_NOT_CONFIGURED))
        val payload = JoinJamRoomWireRequest(
            displayName = displayName.trim().ifBlank { DEFAULT_DISPLAY_NAME },
        )
        val request = buildRequest(url, authToken)
            .post(wireJson.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeJson(request) { raw ->
            wireJson.decodeFromString<JamRoomWireSnapshot>(raw).toDomain()
        }
    }

    /**
     * `POST /v1/jam/rooms/{code}/action`
     */
    suspend fun sendAction(
        roomCode: String,
        action: JamActionType,
        authToken: String,
        positionMs: Long? = null,
        track: Track? = null,
    ): Result<JamRoomState> {
        val normalizedCode = roomCode.trim().uppercase()
        val url = buildUrl("v1", "jam", "rooms", normalizedCode, "action")
            ?: return Result.failure(IllegalStateException(ERROR_NOT_CONFIGURED))
        val payload = JamActionWireRequest(
            action = action.name,
            positionMs = positionMs,
            track = track?.toJamTrackWire(),
        )
        val request = buildRequest(url, authToken)
            .post(wireJson.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeJson(request) { raw ->
            wireJson.decodeFromString<JamRoomWireSnapshot>(raw).toDomain()
        }
    }

    /**
     * `WS /v1/jam/rooms/{code}/ws`
     * Streams live [JamRoomState] snapshots and cleanly closes the socket on flow cancellation.
     */
    fun observeRoom(
        roomCode: String,
        authToken: String,
        displayName: String? = null,
    ): Flow<JamRoomState> = callbackFlow {
        val normalizedCode = roomCode.trim().uppercase()
        val queryParams = buildMap {
            displayName?.trim()?.takeIf { it.isNotEmpty() }?.let { put("displayName", it) }
        }
        val httpUrl = buildUrl(
            segments = arrayOf("v1", "jam", "rooms", normalizedCode, "ws"),
            queryParams = queryParams,
        )
        if (httpUrl == null) {
            close(IllegalStateException(ERROR_NOT_CONFIGURED))
            return@callbackFlow
        }

        val request = buildRequest(httpUrl, authToken)
            .get()
            .build()

        val socket = apiClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val snapshot = runCatching {
                        wireJson.decodeFromString<JamRoomWireSnapshot>(text).toDomain()
                    }.getOrNull() ?: return
                    trySend(snapshot)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(WS_NORMAL_CLOSURE, null)
                    close()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    close(t)
                }
            },
        )

        awaitClose {
            socket.close(WS_NORMAL_CLOSURE, "Flow cancelled")
        }
    }

    /**
     * `POST /v1/playlists/shared`
     */
    suspend fun publishSharedPlaylist(
        playlistName: String,
        creatorName: String,
        tracks: List<Track>,
        authToken: String,
        description: String = "",
    ): Result<SharedPlaylistLink> {
        val url = buildUrl("v1", "playlists", "shared")
            ?: return Result.failure(IllegalStateException(ERROR_NOT_CONFIGURED))
        val payload = CreateSharedPlaylistWireRequest(
            title = playlistName.trim(),
            creatorName = creatorName.trim().ifBlank { DEFAULT_DISPLAY_NAME },
            description = description.trim(),
            tracks = tracks.map { it.toSharedPlaylistTrackWire() },
        )
        val request = buildRequest(url, authToken)
            .post(wireJson.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeJson(request) { raw ->
            val wire = wireJson.decodeFromString<SharedPlaylistWireResponse>(raw)
            SharedPlaylistLink(
                shareId = wire.shareId,
                title = wire.title,
                creatorName = wire.creatorName,
                trackCount = wire.trackCount,
                shareUrl = resolveShareUrl(wire.shareUrl),
                deepLink = wire.deepLink,
                createdAtMs = wire.createdAtMs,
            )
        }
    }

    /**
     * `GET /v1/playlists/shared/{shareId}`
     */
    suspend fun fetchSharedPlaylist(shareId: String): Result<SharedPlaylistSnapshot> {
        val normalizedId = shareId.trim()
        val url = buildUrl("v1", "playlists", "shared", normalizedId)
            ?: return Result.failure(IllegalStateException(ERROR_NOT_CONFIGURED))
        val request = Request.Builder()
            .url(url)
            .header(HEADER_ACCEPT, CONTENT_TYPE_JSON)
            .get()
            .build()
        return executeJson(request) { raw ->
            val wire = wireJson.decodeFromString<SharedPlaylistWireResponse>(raw)
            SharedPlaylistSnapshot(
                shareId = wire.shareId,
                title = wire.title,
                creatorName = wire.creatorName,
                description = wire.description,
                tracks = wire.tracks.map { it.toDomainTrack() },
                createdAtMs = wire.createdAtMs,
                shareUrl = resolveShareUrl(wire.shareUrl),
                deepLink = wire.deepLink,
            )
        }
    }

    private fun buildUrl(
        vararg segments: String,
        queryParams: Map<String, String> = emptyMap(),
    ): HttpUrl? {
        val base = parsedBaseUrl ?: return null
        val builder = base.newBuilder()
        for (segment in segments) {
            if (segment.isBlank()) return null
            builder.addPathSegment(segment)
        }
        for ((key, value) in queryParams) {
            builder.addQueryParameter(key, value)
        }
        return builder.build()
    }

    private fun buildRequest(url: HttpUrl, authToken: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header(HEADER_ACCEPT, CONTENT_TYPE_JSON)
        val trimmedToken = authToken.trim()
        if (trimmedToken.isNotEmpty()) {
            builder.header(HEADER_AUTHORIZATION, "Bearer $trimmedToken")
        }
        return builder
    }

    private suspend fun <T> executeJson(
        request: Request,
        decode: (String) -> T,
    ): Result<T> = runNonCancellingCatching {
        apiClient.newCall(request).awaitCancellableResponse().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (response.code !in 200..299) {
                throw IllegalStateException("HTTP ${response.code}: ${rawBody.take(256)}")
            }
            if (rawBody.isBlank()) {
                throw IllegalStateException("Empty response body")
            }
            decode(rawBody)
        }
    }

    private fun resolveShareUrl(rawShareUrl: String): String {
        val trimmed = rawShareUrl.trim()
        if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return trimmed
        }
        val base = config.normalizedBaseUrl
        if (base.isBlank()) return trimmed
        val normalizedPath = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return "$base$normalizedPath"
    }

    companion object {
        private const val ERROR_NOT_CONFIGURED = "MOOD Cloud API is not configured"
        private const val DEFAULT_DISPLAY_NAME = "MOOD Listener"
        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_AUTHORIZATION = "Authorization"
        private const val CONTENT_TYPE_JSON = "application/json"
        private const val WS_NORMAL_CLOSURE = 1000
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

@Serializable
private data class JamTrackWireDto(
    val videoId: String,
    val title: String,
    val artistName: String,
    val artworkUrl: String = "",
    val durationSec: Int = 0,
)

@Serializable
private data class JamParticipantWireDto(
    val userId: String,
    val displayName: String,
    val isHost: Boolean,
    val joinedAtMs: Long,
)

@Serializable
private data class JamRoomWireSnapshot(
    val roomCode: String,
    val hostUserId: String,
    val hostDisplayName: String,
    val currentTrack: JamTrackWireDto? = null,
    val queue: List<JamTrackWireDto> = emptyList(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val updatedAtMs: Long,
    val revision: Long,
    val participants: List<JamParticipantWireDto> = emptyList(),
)

@Serializable
private data class CreateJamRoomWireRequest(
    val displayName: String,
    val initialTrack: JamTrackWireDto? = null,
)

@Serializable
private data class JoinJamRoomWireRequest(
    val displayName: String,
)

@Serializable
private data class JamActionWireRequest(
    val action: String,
    val positionMs: Long? = null,
    val track: JamTrackWireDto? = null,
)

@Serializable
private data class SharedPlaylistTrackWireDto(
    val videoId: String,
    val title: String,
    val artistName: String,
    val albumName: String = "",
    val durationSec: Int = 0,
    val artworkUrl: String = "",
)

@Serializable
private data class CreateSharedPlaylistWireRequest(
    val title: String,
    val creatorName: String,
    val description: String = "",
    val tracks: List<SharedPlaylistTrackWireDto>,
)

@Serializable
private data class SharedPlaylistWireResponse(
    val shareId: String,
    val title: String,
    val creatorName: String,
    val description: String = "",
    val trackCount: Int,
    val tracks: List<SharedPlaylistTrackWireDto>,
    val createdAtMs: Long,
    val shareUrl: String,
    val deepLink: String,
)

private fun Track.toJamTrackWire(): JamTrackWireDto = JamTrackWireDto(
    videoId = id,
    title = title,
    artistName = artistName,
    artworkUrl = artworkUrl,
    durationSec = durationSec,
)

private fun JamTrackWireDto.toDomain(): JamTrack = JamTrack(
    videoId = videoId,
    title = title,
    artistName = artistName,
    artworkUrl = artworkUrl,
    durationSec = durationSec,
)

private fun JamParticipantWireDto.toDomain(): JamParticipant = JamParticipant(
    userId = userId,
    displayName = displayName,
    isHost = isHost,
    joinedAtMs = joinedAtMs,
)

private fun JamRoomWireSnapshot.toDomain(): JamRoomState = JamRoomState(
    roomCode = roomCode,
    hostUserId = hostUserId,
    hostDisplayName = hostDisplayName,
    currentTrack = currentTrack?.toDomain(),
    queue = queue.map { it.toDomain() },
    isPlaying = isPlaying,
    positionMs = positionMs,
    updatedAtMs = updatedAtMs,
    revision = revision,
    participants = participants.map { it.toDomain() },
)

private fun Track.toSharedPlaylistTrackWire(): SharedPlaylistTrackWireDto = SharedPlaylistTrackWireDto(
    videoId = id,
    title = title,
    artistName = artistName,
    albumName = albumName,
    durationSec = durationSec,
    artworkUrl = artworkUrl,
)

private fun SharedPlaylistTrackWireDto.toDomainTrack(): Track = Track(
    id = videoId,
    title = title,
    artistName = artistName,
    albumName = albumName,
    albumId = "",
    durationSec = durationSec,
    artworkUrl = artworkUrl,
    streamUrl = "",
    downloadUrl = null,
    isDownloadAllowed = false,
)
