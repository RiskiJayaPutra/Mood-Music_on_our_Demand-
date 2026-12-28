package com.mood.backend.service

import com.mood.backend.model.ApiException
import com.mood.backend.model.StreamFallbackResponse
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Locale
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
    private val allowedStreamHostSuffixes: Set<String> = MoodBackendServices.DEFAULT_ALLOWED_STREAM_HOST_SUFFIXES,
    private val validateUpstreamHosts: Boolean = true,
) : StreamFallbackResolver {

    override fun resolve(videoId: String, quality: String, nowMs: Long): StreamFallbackResponse {
        val validUpstreams = upstreamBaseUrls
            .map { it.trim().trimEnd('/') }
            .filter { url ->
                if (validateUpstreamHosts) {
                    isSafeUpstreamHostUrl(url)
                } else {
                    url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
                }
            }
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
                val requestUri = URI.create("$baseUrl/streams/$videoId")
                if (validateUpstreamHosts) {
                    val host = requestUri.host ?: continue
                    val resolvedAddrs = InetAddress.getAllByName(host)
                    if (resolvedAddrs.isEmpty() || resolvedAddrs.any { isPrivateOrReservedAddress(it) }) {
                        continue
                    }
                }

                val request = HttpRequest.newBuilder()
                    .uri(requestUri)
                    .timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/json")
                    .header("User-Agent", "MOOD-Backend/5.4")
                    .GET()
                    .build()

                val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
                val rawBody = response.body().use { input ->
                    if (response.statusCode() !in 200..299) {
                        return@use null
                    }
                    val contentLength = response.headers().firstValueAsLong("Content-Length")
                    if (contentLength.isPresent && contentLength.asLong > MAX_UPSTREAM_BODY_BYTES) {
                        return@use null
                    }
                    readBoundedUtf8(input, MAX_UPSTREAM_BODY_BYTES)
                } ?: continue

                val parsed = parsePipedStreamsJson(
                    videoId = videoId,
                    quality = quality,
                    rawJson = rawBody,
                    nowMs = nowMs,
                    json = json,
                    allowedStreamHostSuffixes = allowedStreamHostSuffixes,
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
        const val MAX_UPSTREAM_BODY_BYTES: Int = 512 * 1024

        fun fromEnvironment(
            allowedStreamHostSuffixes: Set<String> = MoodBackendServices.DEFAULT_ALLOWED_STREAM_HOST_SUFFIXES,
        ): StreamFallbackResolver {
            val rawHosts = System.getenv("STREAM_FALLBACK_HOSTS")?.trim().orEmpty()
            val hosts = rawHosts.split(',')
                .map { it.trim().trimEnd('/') }
                .filter { isSafeUpstreamHostUrl(it) }
            return PipedHttpStreamFallbackResolver(
                upstreamBaseUrls = hosts,
                allowedStreamHostSuffixes = allowedStreamHostSuffixes,
                validateUpstreamHosts = true,
            )
        }

        internal fun isSafeUpstreamHostUrl(rawUrl: String): Boolean {
            if (rawUrl.isBlank()) return false
            val uri = try {
                URI(rawUrl)
            } catch (_: Exception) {
                return false
            }
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (uri.userInfo != null) return false
            if (uri.port !in setOf(-1, 443)) return false
            if (uri.rawQuery != null || uri.rawFragment != null) return false

            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
            if (host.isEmpty()) return false
            if (isDisallowedHostname(host)) return false
            if (looksLikeIpOrNumericHost(host) && isPrivateOrReservedIp(host)) return false
            return true
        }

        internal fun validateStreamUrlReason(
            rawUrl: String,
            allowedHostSuffixes: Set<String>,
        ): String? {
            val uri = try {
                URI(rawUrl)
            } catch (_: Exception) {
                return "Upstream returned malformed stream URL"
            }
            if (!uri.scheme.equals("https", ignoreCase = true)) {
                return "Stream URL must use HTTPS"
            }
            if (uri.userInfo != null) {
                return "Stream URL must not contain userInfo"
            }
            if (uri.port !in setOf(-1, 443)) {
                return "Stream URL must use default HTTPS port 443"
            }
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
                ?: return "Stream URL missing host"
            if (host.isEmpty() || isDisallowedHostname(host)) {
                return "Disallowed stream host"
            }
            if (looksLikeIpOrNumericHost(host) && isPrivateOrReservedIp(host)) {
                return "Private IP stream host rejected"
            }
            val allowlisted = allowedHostSuffixes.any { suffix ->
                val cleanSuffix = suffix.lowercase(Locale.ROOT).trimEnd('.')
                host == cleanSuffix || host.endsWith(".$cleanSuffix")
            }
            if (!allowlisted) {
                return "Stream host is not in allowlist"
            }
            return null
        }

        internal fun isDisallowedHostname(host: String): Boolean {
            return host == "localhost" ||
                host == "169.254.169.254" ||
                host == "metadata.google.internal" ||
                host.endsWith(".localhost") ||
                host.endsWith(".local") ||
                host.endsWith(".internal")
        }

        internal fun looksLikeIpOrNumericHost(host: String): Boolean {
            val unbracketed = host.removePrefix("[").removeSuffix("]")
            if (unbracketed.contains(':')) return true
            val labels = unbracketed.split('.')
            if (labels.isEmpty()) return false
            return labels.all { label ->
                label.isNotEmpty() && (
                    label.all { it.isDigit() } ||
                        (label.startsWith("0x", ignoreCase = true) && label.length > 2 &&
                            label.substring(2).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
                    )
            }
        }

        internal fun isPrivateOrReservedIp(host: String): Boolean {
            val unbracketed = host.removePrefix("[").removeSuffix("]")
            return try {
                val addr = InetAddress.getByName(unbracketed)
                isPrivateOrReservedAddress(addr)
            } catch (_: Exception) {
                true
            }
        }

        internal fun isPrivateOrReservedAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress
            ) {
                return true
            }
            val bytes = addr.address
            if (bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                return b0 == 0 ||
                    b0 == 10 ||
                    b0 == 127 ||
                    (b0 == 100 && (b1 and 0xC0) == 64) ||
                    (b0 == 169 && b1 == 254) ||
                    (b0 == 172 && b1 in 16..31) ||
                    (b0 == 192 && b1 == 168) ||
                    (b0 == 198 && (b1 == 18 || b1 == 19)) ||
                    b0 >= 224
            }
            if (bytes.size == 16) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 Unique Local
                if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // fe80::/10 Link Local
            }
            return false
        }

        internal fun readBoundedUtf8(input: InputStream, maxBytes: Int): String? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    return null
                }
                out.write(buffer, 0, read)
            }
            return out.toString(StandardCharsets.UTF_8)
        }

        internal fun parsePipedStreamsJson(
            videoId: String,
            quality: String,
            rawJson: String,
            nowMs: Long,
            json: Json = Json { ignoreUnknownKeys = true },
            allowedStreamHostSuffixes: Set<String> = MoodBackendServices.DEFAULT_ALLOWED_STREAM_HOST_SUFFIXES,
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
                if (validateStreamUrlReason(url, allowedStreamHostSuffixes) != null) return@mapNotNull null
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
