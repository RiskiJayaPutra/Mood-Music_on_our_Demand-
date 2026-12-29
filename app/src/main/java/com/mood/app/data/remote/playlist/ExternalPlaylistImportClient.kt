package com.mood.app.data.remote.playlist

import com.mood.app.data.remote.awaitCancellableResponse
import com.mood.app.data.remote.runNonCancellingCatching
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.data.remote.youtube.YouTubeMusicClient
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.model.ExternalPlaylistSeed
import com.mood.app.domain.model.ExternalPlaylistSource
import com.mood.app.domain.model.ExternalTrackSeed
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches external public playlists from Spotify (via public embed `__NEXT_DATA__` payload)
 * and YouTube / YouTube Music (via [YouTubeMusicClient]) using a strict HTTPS host allowlist.
 */
@Singleton
class ExternalPlaylistImportClient internal constructor(
    okHttpClient: OkHttpClient,
    private val json: Json,
    private val youTubeMusicClient: YouTubeMusicClient,
    private val spotifyEmbedBaseUrl: String,
) {

    @Inject
    constructor(
        @MediaOkHttpClient okHttpClient: OkHttpClient,
        json: Json,
        youTubeMusicClient: YouTubeMusicClient,
    ) : this(
        okHttpClient = okHttpClient,
        json = json,
        youTubeMusicClient = youTubeMusicClient,
        spotifyEmbedBaseUrl = DEFAULT_SPOTIFY_EMBED_BASE_URL,
    )

    private val importHttpClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    internal data class ParsedExternalPlaylistUrl(
        val source: ExternalPlaylistSource,
        val playlistId: String,
    )

    suspend fun fetchPlaylist(rawUrl: String): Result<ExternalPlaylistSeed> = withContext(Dispatchers.IO) {
        val parsed = parsePlaylistUrl(rawUrl)
            ?: return@withContext Result.failure(
                IllegalArgumentException(
                    "Tautan tidak didukung. Gunakan tautan HTTPS playlist Spotify atau YouTube / YouTube Music.",
                ),
            )

        when (parsed.source) {
            ExternalPlaylistSource.SPOTIFY -> fetchSpotifyPlaylist(parsed.playlistId)
            ExternalPlaylistSource.YOUTUBE -> fetchYouTubePlaylist(parsed.playlistId)
        }
    }

    internal fun parsePlaylistUrl(rawUrl: String): ParsedExternalPlaylistUrl? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != 443) return null

        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        return when {
            host == SPOTIFY_HOST -> parseSpotifyPlaylistId(uri.path)?.let { id ->
                ParsedExternalPlaylistUrl(source = ExternalPlaylistSource.SPOTIFY, playlistId = id)
            }

            host in YOUTUBE_ALLOWED_HOSTS -> parseYouTubePlaylistId(trimmed)?.let { id ->
                ParsedExternalPlaylistUrl(source = ExternalPlaylistSource.YOUTUBE, playlistId = id)
            }

            else -> null
        }
    }

    private fun parseSpotifyPlaylistId(rawPath: String?): String? {
        val segments = rawPath.orEmpty()
            .trim('/')
            .split('/')
            .filter { it.isNotBlank() }
        val playlistIdx = segments.indexOf("playlist")
        if (playlistIdx < 0 || playlistIdx + 1 >= segments.size) return null

        // Allow only /playlist/{id}, /embed/playlist/{id}, or /intl-xx/playlist/{id}
        val prefixValid = when (playlistIdx) {
            0 -> true
            1 -> segments[0].equals("embed", ignoreCase = true) ||
                SPOTIFY_INTL_SEGMENT_REGEX.matches(segments[0])
            else -> false
        }
        if (!prefixValid || playlistIdx + 2 != segments.size) return null

        val candidateId = segments[playlistIdx + 1]
        return candidateId.takeIf { SPOTIFY_PLAYLIST_ID_REGEX.matches(it) }
    }

    private fun parseYouTubePlaylistId(url: String): String? {
        val listId = YouTubeMapper.extractYouTubePlaylistId(url)?.trim() ?: return null
        return listId.takeIf { YOUTUBE_PLAYLIST_ID_REGEX.matches(it) }
    }

    private suspend fun fetchSpotifyPlaylist(playlistId: String): Result<ExternalPlaylistSeed> =
        runNonCancellingCatching {
            val embedUrl = "${spotifyEmbedBaseUrl.trimEnd('/')}/embed/playlist/$playlistId"
            val request = Request.Builder()
                .url(embedUrl)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("User-Agent", SPOTIFY_EMBED_USER_AGENT)
                .get()
                .build()

            val html = importHttpClient.newCall(request).awaitCancellableResponse().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Spotify mengembalikan status ${response.code}")
                }
                val body = response.body ?: throw IOException("Respons Spotify kosong")
                val contentLength = body.contentLength()
                if (contentLength > MAX_HTML_BYTES) {
                    throw IOException("Respons halaman Spotify terlalu besar")
                }
                body.string().take(MAX_HTML_BYTES)
            }

            parseSpotifyEmbedHtml(html)
                ?: throw IOException("Tidak dapat membaca daftar lagu dari playlist Spotify publik ini.")
        }

    internal fun parseSpotifyEmbedHtml(html: String): ExternalPlaylistSeed? {
        if (html.isBlank()) return null

        val nextDataJson = NEXT_DATA_SCRIPT_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
        if (!nextDataJson.isNullOrBlank()) {
            parseSpotifyNextDataJson(nextDataJson)?.let { return it }
        }

        return parseSpotifyEmbedFallbackRegex(html)
    }

    private fun parseSpotifyNextDataJson(rawJson: String): ExternalPlaylistSeed? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val entity = root["props"]?.asJsonObjectOrNull()
            ?.get("pageProps")?.asJsonObjectOrNull()
            ?.get("state")?.asJsonObjectOrNull()
            ?.get("data")?.asJsonObjectOrNull()
            ?.get("entity")?.asJsonObjectOrNull()
            ?: return null

        val title = entity["name"]?.jsonPrimitive?.contentOrNull?.cleanSpotifyText()
            ?.takeIf { it.isNotBlank() }
            ?: entity["title"]?.jsonPrimitive?.contentOrNull?.cleanSpotifyText()
                ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SPOTIFY_PLAYLIST_TITLE

        val trackArray = entity["trackList"]?.asJsonArrayOrNull() ?: return null
        val seeds = trackArray.asSequence()
            .mapNotNull { element ->
                val obj = element.asJsonObjectOrNull() ?: return@mapNotNull null
                val trackTitle = obj["title"]?.jsonPrimitive?.contentOrNull?.cleanSpotifyText()
                    ?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val artistName = obj["subtitle"]?.jsonPrimitive?.contentOrNull?.cleanSpotifyText().orEmpty()
                val rawDuration = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L
                ExternalTrackSeed(
                    title = trackTitle,
                    artistName = artistName,
                    durationSec = normalizeDurationSec(rawDuration),
                )
            }
            .take(MAX_IMPORT_TRACKS)
            .toList()

        if (seeds.isEmpty()) return null
        return ExternalPlaylistSeed(
            source = ExternalPlaylistSource.SPOTIFY,
            title = title,
            tracks = seeds,
        )
    }

    private fun parseSpotifyEmbedFallbackRegex(html: String): ExternalPlaylistSeed? {
        val playlistName = FALLBACK_ENTITY_NAME_REGEX.find(html)
            ?.groupValues?.getOrNull(1)
            ?.unescapeBasicJson()
            ?.cleanSpotifyText()
            ?.takeIf { it.isNotBlank() }
            ?: FALLBACK_HTML_TITLE_REGEX.find(html)
                ?.groupValues?.getOrNull(1)
                ?.replace(SPOTIFY_TITLE_SUFFIX_REGEX, "")
                ?.cleanSpotifyText()
                ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SPOTIFY_PLAYLIST_TITLE

        val seeds = FALLBACK_TRACK_ITEM_REGEX.findAll(html)
            .mapNotNull { match ->
                val trackTitle = match.groupValues[1].unescapeBasicJson().cleanSpotifyText()
                val artistName = match.groupValues[2].unescapeBasicJson().cleanSpotifyText()
                if (trackTitle.isBlank()) return@mapNotNull null
                val rawDuration = match.groupValues.getOrNull(3)?.toLongOrNull() ?: 0L
                ExternalTrackSeed(
                    title = trackTitle,
                    artistName = artistName,
                    durationSec = normalizeDurationSec(rawDuration),
                )
            }
            .take(MAX_IMPORT_TRACKS)
            .toList()

        if (seeds.isEmpty()) return null
        return ExternalPlaylistSeed(
            source = ExternalPlaylistSource.SPOTIFY,
            title = playlistName,
            tracks = seeds,
        )
    }

    private suspend fun fetchYouTubePlaylist(playlistId: String): Result<ExternalPlaylistSeed> =
        runNonCancellingCatching {
            val playlist = youTubeMusicClient.getCuratedPlaylistDetail(playlistId)
            val cappedTracks = playlist.tracks.take(MAX_IMPORT_TRACKS)
            if (cappedTracks.isEmpty()) {
                throw IOException("Playlist YouTube kosong atau bersifat privat.")
            }
            ExternalPlaylistSeed(
                source = ExternalPlaylistSource.YOUTUBE,
                title = playlist.name.trim().ifBlank { DEFAULT_YOUTUBE_PLAYLIST_TITLE },
                tracks = cappedTracks.map { track ->
                    ExternalTrackSeed(
                        title = track.title,
                        artistName = track.artistName,
                        durationSec = track.durationSec,
                    )
                },
                resolvedTracks = cappedTracks,
            )
        }

    private fun normalizeDurationSec(rawDuration: Long): Int = when {
        rawDuration <= 0L -> 0
        rawDuration >= 10_000L -> (rawDuration / 1_000L).toInt().coerceAtLeast(0)
        else -> rawDuration.toInt().coerceAtLeast(0)
    }

    private fun String.cleanSpotifyText(): String =
        replace('\u00A0', ' ').replace(WHITESPACE_REGEX, " ").trim()

    private fun String.unescapeBasicJson(): String =
        replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\/", "/")
            .replace("\\u00A0", " ")
            .replace("\\u00a0", " ")

    private fun kotlinx.serialization.json.JsonElement.asJsonObjectOrNull(): JsonObject? =
        this as? JsonObject

    private fun kotlinx.serialization.json.JsonElement.asJsonArrayOrNull(): JsonArray? =
        this as? JsonArray

    companion object {
        const val MAX_IMPORT_TRACKS = 100
        private const val MAX_URL_LENGTH = 2_048
        private const val MAX_HTML_BYTES = 2 * 1024 * 1024
        private const val HTTP_TIMEOUT_MS = 8_000L
        private const val CALL_TIMEOUT_MS = 12_000L
        private const val DEFAULT_SPOTIFY_EMBED_BASE_URL = "https://open.spotify.com"
        private const val SPOTIFY_HOST = "open.spotify.com"
        private const val DEFAULT_SPOTIFY_PLAYLIST_TITLE = "Spotify Playlist"
        private const val DEFAULT_YOUTUBE_PLAYLIST_TITLE = "YouTube Playlist"
        private const val SPOTIFY_EMBED_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

        private val YOUTUBE_ALLOWED_HOSTS = setOf(
            "youtube.com",
            "www.youtube.com",
            "m.youtube.com",
            "music.youtube.com",
            "youtu.be",
        )
        private val SPOTIFY_INTL_SEGMENT_REGEX = Regex("^intl-[a-z]{2}(?:-[a-z]{2})?$", RegexOption.IGNORE_CASE)
        private val SPOTIFY_PLAYLIST_ID_REGEX = Regex("^[A-Za-z0-9]{22}$")
        private val YOUTUBE_PLAYLIST_ID_REGEX = Regex("^[A-Za-z0-9_-]{10,128}$")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val NEXT_DATA_SCRIPT_REGEX = Regex(
            pattern = "<script[^>]*\\bid\\s*=\\s*[\"']__NEXT_DATA__[\"'][^>]*>([\\s\\S]*?)</script>",
            option = RegexOption.IGNORE_CASE,
        )
        private val FALLBACK_ENTITY_NAME_REGEX = Regex("\"name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)+)\"")
        private val FALLBACK_HTML_TITLE_REGEX = Regex("<title>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val SPOTIFY_TITLE_SUFFIX_REGEX = Regex("\\s*[-|]\\s*playlist\\s+by.*$|\\s*\\|\\s*Spotify.*$", RegexOption.IGNORE_CASE)
        private val FALLBACK_TRACK_ITEM_REGEX = Regex(
            "\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)+)\"\\s*,\\s*\"subtitle\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"(?:\\s*,\\s*\"duration\"\\s*:\\s*(\\d+))?",
        )
    }
}
