package com.mood.backend.service

import com.mood.backend.model.ApiException
import com.mood.backend.model.StreamFallbackResponse
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Production HTTPS fallback audio stream resolver querying an explicit allowlist of
 * Piped-compatible `/streams/{videoId}` endpoints configured via `STREAM_FALLBACK_HOSTS`.
 * Never returns dummy `example.com` URLs in production.
 */
class PipedHttpStreamFallbackResolver(
    private val upstreamBaseUrls: List<String>,
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : StreamFallbackResolver {

    override fun resolve(videoId: String, quality: String, nowMs: Long): StreamFallbackResponse {
        val validUpstreams = upstreamBaseUrls
            .map { it.trim().trimEnd('/') }
            .filter { it.startsWith("https://", ignoreCase = true) }
        if (validUpstreams.isEmpty()) {
            throw ApiException(
                statusCode = 503,
                code = "STREAM_FALLBACK_NOT_CONFIGURED",
                message = "No upstream stream fallback hosts configured on this server",
            )
        }

        var lastError: Throwable? = null
        for (baseUrl in validUpstreams) {
            try {
                val request = HttpRequest.newBuilder()
                    .uri(URI.create("$baseUrl/streams/$videoId"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/json")
                    .header("User-Agent", "MOOD-Backend/5.2")
                    .GET()
                    .build()

                val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
                if (response.statusCode() !in 200..299) {
                    continue
                }
                val parsed = parsePipedStreamsJson(
                    videoId = videoId,
                    quality = quality,
                    rawJson = response.body(),
                    nowMs = nowMs,
                    json = json,
                )
                if (parsed != null) {
                    return parsed
                }
            } catch (ex: ApiException) {
                throw ex
            } catch (t: Throwable) {
                lastError = t
            }
        }

        throw RuntimeException(
            "All configured fallback upstreams failed for $videoId",
            lastError,
        )
    }

    companion object {
        fun fromEnvironment(): StreamFallbackResolver {
            val rawHosts = System.getenv("STREAM_FALLBACK_HOSTS")?.trim().orEmpty()
            val hosts = rawHosts.split(',')
                .map { it.trim() }
                .filter { it.startsWith("https://", ignoreCase = true) }
            return PipedHttpStreamFallbackResolver(upstreamBaseUrls = hosts)
        }

        internal fun parsePipedStreamsJson(
            videoId: String,
            quality: String,
            rawJson: String,
            nowMs: Long,
            json: Json = Json { ignoreUnknownKeys = true },
        ): StreamFallbackResponse? {
            val root = json.parseToJsonElement(rawJson) as? JsonObject ?: return null
            val streams = root["audioStreams"] as? JsonArray ?: return null
            val loudnessDb = root["loudness"]?.jsonPrimitive?.doubleOrNull

            data class Candidate(
                val url: String,
                val mimeType: String,
                val bitrateKbps: Int,
                val itag: Int,
            )

            val candidates = streams.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val url = obj["url"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (!url.startsWith("https://", ignoreCase = true)) return@mapNotNull null
                val mimeType = obj["mimeType"]?.jsonPrimitive?.content?.trim().orEmpty()
                    .ifBlank { "audio/webm" }
                val rawBitrate = obj["bitrate"]?.jsonPrimitive?.intOrNull ?: 0
                val kbps = if (rawBitrate > 1_000) rawBitrate / 1_000 else rawBitrate
                val itag = obj["itag"]?.jsonPrimitive?.intOrNull ?: -1
                Candidate(url = url, mimeType = mimeType, bitrateKbps = kbps.coerceAtLeast(32), itag = itag)
            }
            if (candidates.isEmpty()) return null

            val chosen = when (quality) {
                "DATA_SAVER" -> candidates.minByOrNull { c ->
                    when (c.itag) {
                        250 -> 0
                        140 -> 1
                        251 -> 2
                        else -> 10 + c.bitrateKbps
                    }
                }
                else -> candidates.maxByOrNull { c ->
                    val opusBonus = if (c.mimeType.contains("opus", ignoreCase = true)) 40 else 0
                    c.bitrateKbps + opusBonus
                }
            } ?: return null

            return StreamFallbackResponse(
                videoId = videoId,
                streamUrl = chosen.url,
                mimeType = chosen.mimeType,
                bitrateKbps = chosen.bitrateKbps,
                loudnessDb = loudnessDb,
                expiresAtMs = nowMs + 4L * 60L * 60L * 1000L,
            )
        }
    }
}
