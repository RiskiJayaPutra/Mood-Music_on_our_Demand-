package com.mood.app.data.remote.lyrics

import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackLyrics
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class LrcLibTrackDto(
    val id: Long = 0L,
    val trackName: String = "",
    val artistName: String = "",
    val duration: Double = 0.0,
    val instrumental: Boolean = false,
    @SerialName("plainLyrics")
    val plainLyrics: String? = null,
    @SerialName("syncedLyrics")
    val syncedLyrics: String? = null,
)

/**
 * Abstraction for fetching synchronized or plain lyrics for a track from LRCLIB.
 */
interface LrcLibClient {
    suspend fun fetchLyrics(track: Track): LrcLibResponse?
}

data class LrcLibResponse(
    val syncedLrc: String?,
    val plainLyrics: String?,
    val isInstrumental: Boolean,
) {
    fun toDomain(trackId: String): TrackLyrics = TrackLyrics(
        trackId = trackId,
        syncedLines = LrcParser.parseSyncedLyrics(syncedLrc),
        plainLyrics = plainLyrics?.takeIf { it.isNotBlank() },
        isInstrumental = isInstrumental,
    )
}

/**
 * HTTP client for the public LRCLIB lyrics API (`https://lrclib.net`), cleaning YouTube Music
 * metadata noise and falling back cleanly from exact `/api/get` to fuzzy `/api/search`.
 */
@Singleton
class OkHttpLrcLibClient @Inject constructor(
    @param:MediaOkHttpClient private val okHttpClient: OkHttpClient,
    private val json: Json,
) : LrcLibClient {

    override suspend fun fetchLyrics(track: Track): LrcLibResponse? = withContext(Dispatchers.IO) {
        val (cleanTitle, cleanArtist) = LrcParser.cleanTrackQuery(track.title, track.artistName)
        if (cleanTitle.isBlank()) return@withContext null

        val exact = requestExact(cleanTitle, cleanArtist, track.durationSec)
        if (exact != null && exact.hasUsableContent()) {
            return@withContext exact.toResponse()
        }

        val candidates = requestSearch(cleanTitle, cleanArtist)
        val best = selectBestSearchMatch(candidates, targetDurationSec = track.durationSec)
        best?.takeIf { it.hasUsableContent() }?.toResponse()
    }

    private fun requestExact(
        title: String,
        artist: String,
        durationSec: Int,
    ): LrcLibTrackDto? {
        val urlBuilder = "${BASE_URL}get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
        if (durationSec > 0) {
            urlBuilder.addQueryParameter("duration", durationSec.toString())
        }
        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) {
                throw IOException("LRCLIB exact lookup failed with HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            return json.decodeFromString(LrcLibTrackDto.serializer(), body)
        }
    }

    private fun requestSearch(title: String, artist: String): List<LrcLibTrackDto> {
        val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        val url = "${BASE_URL}search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("LRCLIB search failed with HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return json.decodeFromString<List<LrcLibTrackDto>>(body)
        }
    }

    internal fun selectBestSearchMatch(
        candidates: List<LrcLibTrackDto>,
        targetDurationSec: Int,
    ): LrcLibTrackDto? {
        return candidates
            .filter { it.hasUsableContent() }
            .maxWithOrNull(
                compareBy<LrcLibTrackDto> { !it.syncedLyrics.isNullOrBlank() }
                    .thenBy {
                        if (targetDurationSec > 0 && it.duration > 0) {
                            -abs(it.duration - targetDurationSec)
                        } else {
                            0.0
                        }
                    },
            )
    }

    private fun LrcLibTrackDto.hasUsableContent(): Boolean =
        instrumental || !syncedLyrics.isNullOrBlank() || !plainLyrics.isNullOrBlank()

    private fun LrcLibTrackDto.toResponse(): LrcLibResponse = LrcLibResponse(
        syncedLrc = syncedLyrics,
        plainLyrics = plainLyrics,
        isInstrumental = instrumental,
    )

    companion object {
        private const val BASE_URL = "https://lrclib.net/api/"
        private const val USER_AGENT =
            "MOOD-Android/1.0 (https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-)"
    }
}

