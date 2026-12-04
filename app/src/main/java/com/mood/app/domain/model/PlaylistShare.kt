package com.mood.app.domain.model

import java.net.URI

/**
 * Pure Kotlin helpers for formatting shareable MOOD playlist links (`mood://playlist/<shareId>`)
 * and safely validating incoming deep links.
 */
object PlaylistShareHelper {

    private val SHARE_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,64}$")

    fun isValidShareId(raw: String?): Boolean =
        raw != null && SHARE_ID_REGEX.matches(raw.trim())

    fun buildDeepLinkUri(shareId: String): String = "mood://playlist/${shareId.trim()}"

    fun filterShareableTracks(tracks: List<Track>): List<Track> =
        tracks.filterNot { it.isLocalDeviceTrack }

    fun formatShareText(
        playlistName: String,
        trackCount: Int,
        shareId: String,
        sharedBy: String? = null,
    ): String {
        val deepLink = buildDeepLinkUri(shareId)
        val bySuffix = sharedBy?.trim()?.takeIf { it.isNotEmpty() }?.let { " oleh $it" }.orEmpty()
        return "Dengarkan playlist \"$playlistName\" ($trackCount lagu)$bySuffix di MOOD:\n$deepLink"
    }

    /**
     * Extracts and validates a playlist share ID from `mood://playlist/<id>` or `https://mood.app/playlist/<id>`.
     */
    fun parseDeepLinkShareId(rawUri: String?): String? {
        val raw = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val segments = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }

        val candidate: String? = when (scheme) {
            "mood" -> if (host == "playlist") segments.firstOrNull() else null
            "https", "http" -> if (host == "mood.app" || host == "www.mood.app") {
                if (segments.firstOrNull() == "playlist") segments.getOrNull(1) else null
            } else {
                null
            }
            else -> null
        }
        return candidate?.takeIf { SHARE_ID_REGEX.matches(it) }
    }
}
