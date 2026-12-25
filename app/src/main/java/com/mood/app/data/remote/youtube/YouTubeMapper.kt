package com.mood.app.data.remote.youtube

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.OfficialChannelClassifier
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

/**
 * Pure mapping and URL parsing helpers between NewPipeExtractor YouTube models and MOOD domain models.
 */
object YouTubeMapper {

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,}$")
    const val RADIO_PLAYLIST_PREFIX = "RDAMVM"
    const val STANDARD_MIX_PREFIX = "RD"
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

    fun canonicalRadioPlaylistUrl(videoId: String): String =
        canonicalPlaylistUrl("$RADIO_PLAYLIST_PREFIX${videoId.trim()}")

    fun canonicalMixPlaylistUrl(videoId: String): String =
        canonicalPlaylistUrl("$STANDARD_MIX_PREFIX${videoId.trim()}")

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
                compareByDescending<Image> { resolutionRank(it) }
                    .thenByDescending { pixelArea(it) },
            )
        val bestUrl = sorted.firstOrNull()?.url?.trim().orEmpty()
        return if (bestUrl.isEmpty()) "" else ArtworkUrlUpgrader.upgradeGoogleArtUrl(bestUrl)
    }

    private fun resolutionRank(image: Image): Int {
        // NewPipeExtractor defines ResolutionLevel in descending order: HIGH(0), MEDIUM(1), LOW(2), UNKNOWN(3).
        val explicitRank = when (image.estimatedResolutionLevel) {
            Image.ResolutionLevel.HIGH -> 3
            Image.ResolutionLevel.MEDIUM -> 2
            Image.ResolutionLevel.LOW -> 1
            Image.ResolutionLevel.UNKNOWN -> 0
        }
        if (explicitRank > 0) return explicitRank
        val maxDim = maxOf(image.width, image.height)
        return when {
            maxDim >= 720 -> 3
            maxDim >= 240 -> 2
            maxDim > 0 -> 1
            else -> 0
        }
    }

    private fun pixelArea(image: Image): Long =
        if (image.width > 0 && image.height > 0) {
            image.width.toLong() * image.height.toLong()
        } else {
            0L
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

    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val OFFICIAL_UPLOADER_SUFFIX_REGEX = Regex(
        pattern = "\\s+official(\\s+youtube)?(\\s+channel)?$",
        option = RegexOption.IGNORE_CASE,
    )
    private val TITLE_ARTIST_DASH_REGEX = Regex("\\s+[-–—]\\s+")
    private val PRESERVED_UPPERCASE_ARTISTS = setOf(
        "BTS", "EXO", "TXT", "NCT", "IVE", "IU", "SZA", "NIKI", "NOAH", "HIVI!", "GAC",
        "ST12", "JKT48", "AKB48", "RADWIMPS", "YOASOBI", "ONE OK ROCK", "AIMER", "MFS",
    )

    /**
     * Resolves a clean performer display name from YouTube's [rawUploader] and [rawTitle].
     * When a record label uploads a music video (e.g. `"HITS Records"` uploading
     * `"MAHALINI - BOHONGI HATI (OFFICIAL MUSIC VIDEO)"` or `"HITS Records and Mahalini"`),
     * extracts the actual performing artist so artist-spacing, cooldowns, and Deezer/iTunes
     * lookups target the real musician rather than the record label.
     */
    internal fun resolveDisplayArtist(rawUploader: String, rawTitle: String): String {
        val strippedTopic = rawUploader.replace(TOPIC_SUFFIX_REGEX, "").trim()
        if (strippedTopic.isNotBlank() && OfficialChannelClassifier.isTrustedLabelChannel(strippedTopic)) {
            OfficialChannelClassifier.extractCollabArtistFromLabelUploader(strippedTopic)?.let { collab ->
                return formatExtractedArtistCase(collab)
            }
            extractPerformerFromLabelTitle(rawTitle)?.let { performer ->
                return formatExtractedArtistCase(performer)
            }
        }
        val cleaned = strippedTopic
            .replace(OFFICIAL_UPLOADER_SUFFIX_REGEX, "")
            .trim()
        return cleaned.ifBlank { strippedTopic.ifBlank { rawUploader.ifBlank { "Unknown Artist" } } }
    }

    private fun extractPerformerFromLabelTitle(rawTitle: String): String? {
        val parts = rawTitle.trim().split(TITLE_ARTIST_DASH_REGEX)
        if (parts.size < 2) return null
        val left = parts.first().trim()
        if (left.length !in 2..48) return null
        val lower = left.lowercase()
        if (lower.startsWith("official") || lower.startsWith("mv") || lower.startsWith("teaser") ||
            lower.startsWith("trailer") || lower.startsWith("ost")
        ) {
            return null
        }
        val wordCount = left.split(Regex("\\s+")).count { it.isNotBlank() }
        if (wordCount > 6) return null
        return left
    }

    private fun formatExtractedArtistCase(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val upper = trimmed.uppercase()
        if (upper in PRESERVED_UPPERCASE_ARTISTS) return upper
        val letters = trimmed.filter { it.isLetter() }
        if (letters.length >= 4 && letters.all { it.isUpperCase() }) {
            return trimmed.lowercase().split(' ').joinToString(" ") { word ->
                if (word.isEmpty()) word
                else word.replaceFirstChar { it.titlecase() }
            }
        }
        return trimmed
    }

    fun toTrack(
        item: StreamInfoItem,
        fallbackAlbum: String = "YouTube Music",
        catalogSource: TrackCatalogSource = TrackCatalogSource.UNKNOWN,
    ): Track? {
        if (item.streamType == StreamType.LIVE_STREAM || item.streamType == StreamType.AUDIO_LIVE_STREAM) {
            return null
        }
        val isShort = runCatching { item.isShortFormContent }.getOrDefault(false)
        if (isShort) return null
        val availability = runCatching { item.contentAvailability }.getOrNull()
        if (availability == ContentAvailability.MEMBERSHIP || availability == ContentAvailability.UPCOMING) {
            return null
        }

        val videoId = extractYouTubeVideoId(item.url) ?: return null
        val watchUrl = canonicalWatchUrl(videoId)
        val artwork = selectBestThumbnailUrl(item.thumbnails)
            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
        val isSquareArt = item.thumbnails.any { it.width >= 120 && it.width == it.height }
        val uploadYear = runCatching { item.uploadDate?.offsetDateTime()?.year }
            .getOrNull()
            ?.takeIf { it in 1960..2030 }
        val rawTitle = item.name.trim().ifBlank { "Unknown Track" }
        val rawUploader = item.uploaderName.orEmpty().trim()
        val displayArtist = resolveDisplayArtist(rawUploader = rawUploader, rawTitle = rawTitle)
        val uploaderUrl = runCatching { item.uploaderUrl }.getOrNull()
        val isVerified = runCatching { item.isUploaderVerified }.getOrDefault(false)
        val viewCount = runCatching { item.viewCount }.getOrDefault(0L).coerceAtLeast(0L)
        val trustTier = OfficialChannelClassifier.classify(
            title = rawTitle,
            uploaderName = rawUploader,
            uploaderUrl = uploaderUrl,
            isUploaderVerified = isVerified,
            catalogSource = catalogSource,
            artworkUrl = artwork,
            isSquareArtThumbnail = isSquareArt,
        )
        return Track(
            id = videoId,
            title = rawTitle,
            artistName = displayArtist,
            albumName = fallbackAlbum,
            albumId = "",
            durationSec = item.duration.toInt().coerceAtLeast(0),
            artworkUrl = artwork,
            streamUrl = watchUrl,
            downloadUrl = watchUrl,
            isDownloadAllowed = true,
            releaseYear = uploadYear,
            channelId = OfficialChannelClassifier.extractChannelId(uploaderUrl),
            channelName = rawUploader,
            isUploaderVerified = isVerified,
            catalogSource = catalogSource,
            channelTrustTier = trustTier,
            viewCount = viewCount,
        )
    }

    fun toTrackFromStreamInfo(
        videoId: String,
        info: StreamInfo,
        fallbackTitle: String = "Shared Track",
    ): Track? {
        if (info.streamType == StreamType.LIVE_STREAM ||
            info.streamType == StreamType.AUDIO_LIVE_STREAM ||
            info.duration <= 0L
        ) {
            return null
        }
        val isShort = runCatching { info.isShortFormContent }.getOrDefault(false)
        if (isShort) return null

        val watchUrl = canonicalWatchUrl(videoId)
        val artwork = selectBestThumbnailUrl(info.thumbnails)
            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
        val isSquareArt = info.thumbnails.any { it.width >= 120 && it.width == it.height }
        val uploadYear = runCatching { info.uploadDate?.offsetDateTime()?.year }
            .getOrNull()
            ?.takeIf { it in 1960..2030 }
        val rawTitle = info.name.trim().ifBlank { fallbackTitle }
        val rawUploader = info.uploaderName.orEmpty().trim()
        val displayArtist = resolveDisplayArtist(rawUploader = rawUploader, rawTitle = rawTitle)
        val uploaderUrl = runCatching { info.uploaderUrl }.getOrNull()
        val isVerified = runCatching { info.isUploaderVerified }.getOrDefault(false)
        val description = runCatching { info.description?.content }.getOrNull()
        val category = runCatching { info.category }.getOrNull()
        val subCount = runCatching { info.uploaderSubscriberCount }.getOrDefault(-1L)
        val viewCount = runCatching { info.viewCount }.getOrDefault(0L).coerceAtLeast(0L)
        val trustTier = OfficialChannelClassifier.classify(
            title = rawTitle,
            uploaderName = rawUploader,
            uploaderUrl = uploaderUrl,
            isUploaderVerified = isVerified,
            catalogSource = TrackCatalogSource.YOUTUBE_STREAM_INFO,
            artworkUrl = artwork,
            isSquareArtThumbnail = isSquareArt,
            description = description,
            category = category,
            subscriberCount = subCount,
        )
        return Track(
            id = videoId,
            title = rawTitle,
            artistName = displayArtist,
            albumName = "YouTube Music",
            albumId = "",
            durationSec = info.duration.toInt().coerceAtLeast(0),
            artworkUrl = artwork,
            streamUrl = watchUrl,
            downloadUrl = watchUrl,
            isDownloadAllowed = true,
            releaseYear = uploadYear,
            channelId = OfficialChannelClassifier.extractChannelId(uploaderUrl),
            channelName = rawUploader,
            isUploaderVerified = isVerified,
            catalogSource = TrackCatalogSource.YOUTUBE_STREAM_INFO,
            channelTrustTier = trustTier,
            viewCount = viewCount,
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
            toTrack(
                item = item,
                fallbackAlbum = info.name.trim().ifBlank { "Playlist" },
                catalogSource = TrackCatalogSource.YOUTUBE_PLAYLIST,
            )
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
