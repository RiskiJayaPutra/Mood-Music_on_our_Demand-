package com.mood.app.domain.model

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin helpers for formatting shareable track links and safely parsing incoming deep-link URIs.
 */
object TrackShareHelper {

    private val TRACK_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,64}$")

    fun buildDeepLinkUri(trackId: String): String = "mood://track/${trackId.trim()}"

    fun formatShareText(track: Track): String {
        if (track.isLocalDeviceTrack) {
            return "Sedang mendengarkan \"${track.title}\" — ${track.artistName} di MOOD"
        }
        val deepLink = buildDeepLinkUri(track.id)
        val webFallback = "https://music.youtube.com/watch?v=${track.id}"
        return "Dengarkan \"${track.title}\" — ${track.artistName} di MOOD:\n$deepLink\n$webFallback"
    }

    /**
     * Extracts and validates a YouTube track id from `mood://track/<id>`, `https://mood.app/track/<id>`,
     * `https://music.youtube.com/watch?v=<id>`, or `https://youtu.be/<id>`. Rejects unsafe schemes and malformed ids.
     */
    fun parseDeepLinkTrackId(rawUri: String?): String? {
        val raw = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val segments = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }

        val candidate: String? = when (scheme) {
            "mood" -> if (host == "track") segments.firstOrNull() else null
            "https", "http" -> when {
                host == "mood.app" || host == "www.mood.app" -> {
                    if (segments.firstOrNull() == "track") segments.getOrNull(1) else null
                }
                host == "youtu.be" -> segments.firstOrNull()
                host == "youtube.com" || host.endsWith(".youtube.com") -> {
                    extractQueryParam(uri.rawQuery, "v")
                        ?: segments.getOrNull(segments.indexOfFirst { it == "shorts" || it == "live" } + 1)
                            .takeIf { segments.any { s -> s == "shorts" || s == "live" } }
                }
                else -> null
            }
            else -> null
        }

        return candidate?.takeIf { TRACK_ID_REGEX.matches(it) }
    }

    private fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eqIdx = pair.indexOf('=')
            val rawName = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val name = runCatching {
                URLDecoder.decode(rawName, StandardCharsets.UTF_8.name())
            }.getOrNull() ?: continue
            if (name == key) {
                val rawValue = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
                return runCatching {
                    URLDecoder.decode(rawValue, StandardCharsets.UTF_8.name())
                }.getOrNull()
            }
        }
        return null
    }
}
