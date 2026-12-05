package com.mood.app.data.remote.youtube

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

/**
 * Pure mapping and URL parsing helpers between NewPipeExtractor YouTube models and MOOD domain models.
 */
object YouTubeMapper {

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,}$")
    private const val MIN_QUALITY_TRACK_SEC = 60
    private const val MAX_QUALITY_TRACK_SEC = 600
    private val AMBIENT_OR_COMPILATION_REGEX = Regex(
        pattern = "\\b(\\d+\\s*(hours?|hrs?|jam)|24/7|lofi\\s+rain|rain\\s+sounds?|white\\s+noise|" +
            "brown\\s+noise|pink\\s+noise|sleep\\s+(music|sounds?)|study\\s+beats|" +
            "full\\s+album|nonstop\\s+mix|megamix|ambient\\s+rain|asmr|binaural\\s+beats|" +
            "alpha\\s+waves|meditation\\s+music|relaxing\\s+piano|lofi\\s+hip\\s*hop\\s+radio)\\b",
        option = RegexOption.IGNORE_CASE,
    )

    /**
     * Filters out multi-hour lofi/rain/ambient compilations and ultra-short clips from
     * curated mood discovery and recommendation shelves.
     */
    fun isQualityMusicTrack(track: Track): Boolean {
        if (track.durationSec > 0 && track.durationSec !in MIN_QUALITY_TRACK_SEC..MAX_QUALITY_TRACK_SEC) {
            return false
        }
        if (AMBIENT_OR_COMPILATION_REGEX.containsMatchIn(track.title)) {
            return false
        }
        return true
    }

    fun isYouTubeWatchUrl(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtu.be"
    }

    fun canonicalWatchUrl(videoId: String): String =
        "https://www.youtube.com/watch?v=$videoId"

    fun canonicalPlaylistUrl(playlistId: String): String =
        "https://www.youtube.com/playlist?list=$playlistId"

    fun extractYouTubeVideoId(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host == "youtu.be") {
            return uri.path.trim('/').split('/').firstOrNull()?.takeIf { VIDEO_ID_REGEX.matches(it) }
        }
        val queryId = parseQueryParam(uri.rawQuery, "v")
        if (!queryId.isNullOrBlank() && VIDEO_ID_REGEX.matches(queryId)) {
            return queryId
        }
        val segments = uri.path.trim('/').split('/').filter { it.isNotBlank() }
        val markerIdx = segments.indexOfFirst { it == "shorts" || it == "embed" || it == "live" }
        if (markerIdx >= 0 && markerIdx + 1 < segments.size) {
            return segments[markerIdx + 1].takeIf { VIDEO_ID_REGEX.matches(it) }
        }
        return null
    }

    fun extractYouTubePlaylistId(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        return parseQueryParam(uri.rawQuery, "list")?.takeIf { it.isNotBlank() }
    }

    fun selectBestThumbnailUrl(thumbnails: List<Image>): String {
        val sorted = thumbnails
            .filter { it.url.isNotBlank() }
            .sortedWith(
                compareByDescending<Image> { it.estimatedResolutionLevel.ordinal }
                    .thenByDescending { it.width * it.height },
            )
        return sorted.firstOrNull()?.url.orEmpty()
    }

    fun selectBestAudioStream(
        audioStreams: List<AudioStream>,
        preferLowBitrate: Boolean = false,
    ): AudioStream? {
        val candidates = audioStreams.filter { stream ->
            stream.isUrl &&
                stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                stream.content.isNotBlank()
        }
        if (candidates.isEmpty()) return null

        val m4a = candidates.filter { it.format == MediaFormat.M4A }
        val pool = m4a.ifEmpty { candidates }
        return if (preferLowBitrate) {
            pool.minWithOrNull(
                compareBy<AudioStream> {
                    it.averageBitrate.takeIf { b -> b > 0 }
                        ?: it.bitrate.takeIf { b -> b > 0 }
                        ?: Int.MAX_VALUE
                },
            )
        } else {
            pool.maxWithOrNull(
                compareBy<AudioStream> { it.averageBitrate.coerceAtLeast(0) }
                    .thenBy { it.bitrate.coerceAtLeast(0) },
            )
        }
    }

    fun toTrack(item: StreamInfoItem, fallbackAlbum: String = "YouTube Music"): Track? {
        if (item.streamType == StreamType.LIVE_STREAM || item.streamType == StreamType.AUDIO_LIVE_STREAM) {
            return null
        }
        val videoId = extractYouTubeVideoId(item.url) ?: return null
        val watchUrl = canonicalWatchUrl(videoId)
        val artwork = selectBestThumbnailUrl(item.thumbnails)
            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
        val uploadYear = runCatching { item.uploadDate?.offsetDateTime()?.year }
            .getOrNull()
            ?.takeIf { it in 1960..2030 }
        return Track(
            id = videoId,
            title = item.name.trim().ifBlank { "Unknown Track" },
            artistName = item.uploaderName.orEmpty().trim().ifBlank { "Unknown Artist" },
            albumName = fallbackAlbum,
            albumId = "",
            durationSec = item.duration.toInt().coerceAtLeast(0),
            artworkUrl = artwork,
            streamUrl = watchUrl,
            downloadUrl = watchUrl,
            isDownloadAllowed = true,
            releaseYear = uploadYear,
        )
    }

    fun toPlaylist(item: PlaylistInfoItem): Playlist? {
        val playlistId = extractYouTubePlaylistId(item.url) ?: return null
        return Playlist(
            id = playlistId,
            name = item.name.trim().ifBlank { "Mood Playlist" },
            description = item.uploaderName.orEmpty().trim(),
            artworkUrl = selectBestThumbnailUrl(item.thumbnails).ifBlank { null },
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = emptyList(),
            trackCount = item.streamCount.toInt().coerceAtLeast(0),
        )
    }

    fun toPlaylistDetail(playlistId: String, info: PlaylistInfo): Playlist {
        val tracks = info.relatedItems.mapNotNull { item ->
            toTrack(item, fallbackAlbum = info.name.trim().ifBlank { "Playlist" })
        }
        return Playlist(
            id = playlistId,
            name = info.name.trim().ifBlank { "Mood Playlist" },
            description = info.uploaderName.orEmpty().trim(),
            artworkUrl = selectBestThumbnailUrl(info.thumbnails).ifBlank {
                tracks.firstOrNull()?.artworkUrl
            },
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = tracks,
            trackCount = tracks.size.coerceAtLeast(info.streamCount.toInt().coerceAtLeast(0)),
        )
    }

    fun toArtistSummary(item: ChannelInfoItem): ArtistSummary? {
        val name = item.name.trim()
        if (name.isBlank()) return null
        val id = item.url.trim().ifBlank { name }
        val subscribers = item.subscriberCount
        val subtitle = when {
            subscribers > 0L -> "${formatCompactCount(subscribers)} subscribers"
            !item.description.isNullOrBlank() -> item.description.trim()
            else -> "Artist"
        }
        return ArtistSummary(
            id = id,
            name = name,
            subtitle = subtitle,
            artworkUrl = selectBestThumbnailUrl(item.thumbnails).ifBlank { null },
        )
    }

    private fun formatCompactCount(value: Long): String = when {
        value >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", value / 1_000.0)
        else -> value.toString()
    }

    private fun parseQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            val rawName = if (idx >= 0) pair.substring(0, idx) else pair
            val name = URLDecoder.decode(rawName, StandardCharsets.UTF_8.name())
            if (name == key) {
                val rawValue = if (idx >= 0) pair.substring(idx + 1) else ""
                return URLDecoder.decode(rawValue, StandardCharsets.UTF_8.name())
            }
        }
        return null
    }
}
