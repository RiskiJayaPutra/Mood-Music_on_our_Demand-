package com.mood.app.domain.model

import java.net.URI

/**
 * Validates and canonicalizes remote track URLs at untrusted boundaries (`.mood.json` backups,
 * `shared_playlists` snapshots, and offline download requests) to block `file://` / `content://` /
 * `local:` injection and prevent expired direct CDN URLs from breaking long-term playback.
 */
object TrackUrlSanitizer {

    const val MAX_TRACKS_PER_PLAYLIST = 300
    private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    fun isSafeRemoteHttpsUrl(raw: String?): Boolean {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
    }

    /**
     * Canonicalizes a remote track stream URL. Rejects `local:` IDs and non-HTTPS schemes.
     * Direct YouTube CDN (`googlevideo.com`) or watch URLs for an 11-char YouTube ID are
     * normalized to `https://www.youtube.com/watch?v=<id>` so ExoPlayer always resolves fresh audio.
     */
    fun canonicalizeRemoteStreamUrl(trackId: String, rawStreamUrl: String): String? {
        val cleanId = trackId.trim()
        val cleanUrl = rawStreamUrl.trim()
        if (cleanId.isEmpty() || cleanId.startsWith(Track.LOCAL_TRACK_ID_PREFIX, ignoreCase = true)) {
            return null
        }
        if (!isSafeRemoteHttpsUrl(cleanUrl)) return null

        val host = runCatching { URI(cleanUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        val isYouTubeOrCdn = host.contains("youtube.com") ||
            host == "youtu.be" ||
            host.endsWith("googlevideo.com")
        if (isYouTubeOrCdn && YOUTUBE_VIDEO_ID_REGEX.matches(cleanId)) {
            return "https://www.youtube.com/watch?v=$cleanId"
        }
        return cleanUrl
    }

    fun sanitizeRemoteTrack(track: Track): Track? {
        if (track.isLocalDeviceTrack) return null
        val canonicalStream = canonicalizeRemoteStreamUrl(track.id, track.streamUrl) ?: return null
        val safeArtwork = track.artworkUrl.trim().takeIf { isSafeRemoteHttpsUrl(it) }.orEmpty()
        val safeDownload = track.downloadUrl?.trim()?.let { candidate ->
            if (isSafeRemoteHttpsUrl(candidate)) {
                canonicalizeRemoteStreamUrl(track.id, candidate) ?: candidate
            } else {
                null
            }
        }
        return track.copy(
            streamUrl = canonicalStream,
            artworkUrl = safeArtwork,
            downloadUrl = safeDownload,
            isDownloadAllowed = track.isDownloadAllowed && safeDownload != null,
        )
    }
}
