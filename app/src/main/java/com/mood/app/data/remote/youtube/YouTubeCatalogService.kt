package com.mood.app.data.remote.youtube

import com.mood.app.data.remote.youtube.YouTubeSearchService.executePlaylistSearch
import com.mood.app.data.remote.youtube.YouTubeSearchService.executeTrackSearchPaged
import com.mood.app.data.remote.youtube.YouTubeSearchService.fetchSearchPageItems
import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Mood, trending, curated playlist, track, artist, and album catalog extraction service extracted
 * from [NewPipeYouTubeMusicClient].
 */
internal object YouTubeCatalogService {
    private const val TRENDING_MUSIC_QUERY = "lagu hits pop indonesia barat terpopuler 2025 2026"
    private const val CURATED_PLAYLIST_QUERY = "playlist lagu pop hits indonesia akustik santai"
    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20\\d{2})\\b")

    suspend fun NewPipeYouTubeMusicClient.performGetTracksByMoodPaged(
        mood: MoodCategory,
        page: Int,
        pageSize: Int,
    ): PagedResult<Track> = withContext(Dispatchers.IO) {
        val query = moodQuery(mood)
        val filterKey = "mood:${mood.name}"
        val rememberedFilter = if (page > 0) getActiveFilter(filterKey) else null
        if (rememberedFilter != null) {
            return@withContext executeTrackSearchPaged(
                query = query,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
                filterQualityMusic = true,
            )
        }

        val songs = executeTrackSearchPaged(
            query = query,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
            page = page,
            pageSize = pageSize,
            filterQualityMusic = true,
        )
        if (songs.items.isNotEmpty() || page > 0) {
            if (songs.items.isNotEmpty()) {
                putActiveFilter(filterKey, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
            }
            songs
        } else {
            val fallback = executeTrackSearchPaged(
                query = query,
                filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
                page = page,
                pageSize = pageSize,
                filterQualityMusic = true,
            )
            if (fallback.items.isNotEmpty()) {
                putActiveFilter(filterKey, YoutubeSearchQueryHandlerFactory.VIDEOS)
            }
            fallback
        }
    }

    suspend fun NewPipeYouTubeMusicClient.performGetTrendingTracks(
        page: Int,
        pageSize: Int,
    ): List<Track> = withContext(Dispatchers.IO) {
        executeTrackSearchPaged(
            query = TRENDING_MUSIC_QUERY,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
            page = page,
            pageSize = pageSize,
            filterQualityMusic = true,
        ).items
    }


    suspend fun NewPipeYouTubeMusicClient.performGetCuratedPlaylists(
        page: Int,
        pageSize: Int,
    ): List<Playlist> = withContext(Dispatchers.IO) {
        val filterKey = "curated_pl"
        val rememberedFilter = if (page > 0) getActiveFilter(filterKey) else null
        if (rememberedFilter != null) {
            return@withContext executePlaylistSearch(
                query = CURATED_PLAYLIST_QUERY,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        val musicPlaylists = executePlaylistSearch(
            query = CURATED_PLAYLIST_QUERY,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS,
            page = page,
            pageSize = pageSize,
        )
        if (musicPlaylists.isNotEmpty() || page > 0) {
            if (musicPlaylists.isNotEmpty()) {
                putActiveFilter(filterKey, YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS)
            }
            musicPlaylists
        } else {
            val fallback = executePlaylistSearch(
                query = CURATED_PLAYLIST_QUERY,
                filter = YoutubeSearchQueryHandlerFactory.PLAYLISTS,
                page = page,
                pageSize = pageSize,
            )
            if (fallback.isNotEmpty()) {
                putActiveFilter(filterKey, YoutubeSearchQueryHandlerFactory.PLAYLISTS)
            }
            fallback
        }
    }

    suspend fun NewPipeYouTubeMusicClient.performGetCuratedPlaylistDetail(playlistId: String): Playlist =
        withContext(Dispatchers.IO) {
            initializer.ensureInitialized()
            val url = YouTubeMapper.canonicalPlaylistUrl(playlistId)
            val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
            YouTubeMapper.toPlaylistDetail(playlistId = playlistId, info = info)
        }


    suspend fun NewPipeYouTubeMusicClient.performGetTrackById(trackId: String): Track? = withContext(Dispatchers.IO) {
        val cleaned = trackId.trim()
        if (cleaned.isBlank() || cleaned.startsWith(Track.LOCAL_TRACK_ID_PREFIX)) return@withContext null
        initializer.ensureInitialized()
        val watchUrl = YouTubeMapper.canonicalWatchUrl(cleaned)
        val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
        YouTubeMapper.toTrackFromStreamInfo(videoId = cleaned, info = info)
    }

    suspend fun NewPipeYouTubeMusicClient.performGetArtistDetail(
        artistName: String,
        channelId: String?,
    ): ArtistDetail? = withContext(Dispatchers.IO) {
        val cleanedName = artistName
            .replace(TOPIC_SUFFIX_REGEX, "")
            .trim()
        if (cleanedName.isBlank()) return@withContext null
        initializer.ensureInitialized()

        var resolvedName = cleanedName
        var resolvedChannelId: String? = channelId?.trim()?.takeIf { it.isNotBlank() }
        var avatarUrl: String? = null
        var subscriberCountText: String? = null
        val channelTracks = LinkedHashMap<String, Track>()
        val channelAlbums = LinkedHashMap<String, AlbumDetail>()

        // 1. Resolve channel URL from explicit channelId or YouTube Music artist search.
        val candidateChannelUrl = resolveChannelUrl(resolvedChannelId)
            ?: runCatching {
                val matched = searchArtists(cleanedName, page = 0, pageSize = 5)
                    .firstOrNull { summary ->
                        summary.name.equals(cleanedName, ignoreCase = true) ||
                            summary.name.contains(cleanedName, ignoreCase = true) ||
                            cleanedName.contains(summary.name, ignoreCase = true)
                    }
                    ?: searchArtists(cleanedName, page = 0, pageSize = 3).firstOrNull()
                if (matched != null) {
                    if (avatarUrl == null) avatarUrl = matched.artworkUrl
                    if (subscriberCountText == null && matched.subtitle?.contains("subscribers", ignoreCase = true) == true) {
                        subscriberCountText = matched.subtitle
                    }
                    resolveChannelUrl(matched.id)
                } else {
                    null
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        // 2. Fetch ChannelInfo when a valid YouTube channel URL is available.
        if (!candidateChannelUrl.isNullOrBlank()) {
            val channelInfo = runCatching {
                ChannelInfo.getInfo(ServiceList.YouTube, candidateChannelUrl)
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()

            if (channelInfo != null) {
                resolvedName = channelInfo.name
                    .replace(TOPIC_SUFFIX_REGEX, "")
                    .trim()
                    .ifBlank { resolvedName }
                resolvedChannelId = channelInfo.id?.takeIf { it.isNotBlank() } ?: resolvedChannelId
                avatarUrl = YouTubeMapper.selectBestThumbnailUrl(channelInfo.avatars)
                    .ifBlank { avatarUrl.orEmpty() }
                    .ifBlank { null }
                if (channelInfo.subscriberCount > 0L) {
                    subscriberCountText = "${formatCompactCount(channelInfo.subscriberCount)} subscribers"
                }

                // Inspect up to 2 channel tabs for official tracks/albums.
                channelInfo.tabs.take(2).forEach { tab ->
                    val tabItems = runCatching {
                        ChannelTabInfo.getInfo(ServiceList.YouTube, tab).relatedItems
                    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

                    tabItems.forEach { item ->
                        when (item) {
                            is StreamInfoItem -> {
                                val track = YouTubeMapper.toTrack(
                                    item = item,
                                    catalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
                                )
                                if (track != null && YouTubeMapper.isQualityMusicTrack(track)) {
                                    channelTracks.putIfAbsent(track.id, track)
                                }
                            }
                            is PlaylistInfoItem -> {
                                val albumId = YouTubeMapper.extractYouTubePlaylistId(item.url)
                                if (!albumId.isNullOrBlank()) {
                                    channelAlbums.putIfAbsent(
                                        albumId,
                                        AlbumDetail(
                                            albumId = albumId,
                                            title = item.name.trim().ifBlank { "Album" },
                                            artistName = resolvedName,
                                            artworkUrl = YouTubeMapper.selectBestThumbnailUrl(item.thumbnails).ifBlank { null },
                                            releaseYear = extractYearFromText(item.name),
                                            tracks = emptyList(),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Official YouTube Music songs search fallback/enrichment.
        val searchedTracks = runCatching {
            executeTrackSearchPaged(
                query = resolvedName,
                filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                page = 0,
                pageSize = 20,
                filterQualityMusic = true,
            ).items
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

        val mergedTracks = LinkedHashMap<String, Track>()
        searchedTracks.forEach { mergedTracks.putIfAbsent(it.id, it) }
        channelTracks.values.forEach { mergedTracks.putIfAbsent(it.id, it) }
        val normalizedArtist = resolvedName.lowercase(Locale.ROOT)
        val topTracks = mergedTracks.values
            .sortedWith(
                compareByDescending<Track> {
                    it.artistName.lowercase(Locale.ROOT).contains(normalizedArtist) ||
                        normalizedArtist.contains(it.artistName.lowercase(Locale.ROOT))
                }.thenByDescending { it.channelTrustTier.priorityRank },
            )
            .take(20)

        // 4. Official YouTube Music albums search fallback/enrichment.
        val searchedAlbums = runCatching {
            val (items, _) = fetchSearchPageItems(
                query = resolvedName,
                filter = YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS,
                page = 0,
            )
            items.filterIsInstance<PlaylistInfoItem>().mapNotNull { item ->
                val albumId = YouTubeMapper.extractYouTubePlaylistId(item.url) ?: return@mapNotNull null
                AlbumDetail(
                    albumId = albumId,
                    title = item.name.trim().ifBlank { "Album" },
                    artistName = item.uploaderName.orEmpty()
                        .replace(TOPIC_SUFFIX_REGEX, "")
                        .trim()
                        .ifBlank { resolvedName },
                    artworkUrl = YouTubeMapper.selectBestThumbnailUrl(item.thumbnails).ifBlank { null },
                    releaseYear = extractYearFromText(item.name),
                    tracks = emptyList(),
                )
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

        val mergedAlbums = LinkedHashMap<String, AlbumDetail>()
        searchedAlbums.forEach { mergedAlbums.putIfAbsent(it.albumId, it) }
        channelAlbums.values.forEach { mergedAlbums.putIfAbsent(it.albumId, it) }

        ArtistDetail(
            artistName = resolvedName,
            channelId = resolvedChannelId,
            avatarUrl = avatarUrl ?: topTracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
            subscriberCountText = subscriberCountText,
            topTracks = topTracks,
            albums = mergedAlbums.values.take(12),
        )
    }

    suspend fun NewPipeYouTubeMusicClient.performGetAlbumDetail(
        albumId: String,
        albumTitle: String,
        artistName: String,
    ): AlbumDetail? = withContext(Dispatchers.IO) {
        val cleanedId = albumId.trim()
        val cleanedTitle = albumTitle.trim()
        val cleanedArtist = artistName.replace(TOPIC_SUFFIX_REGEX, "").trim()
        if (cleanedId.isBlank() && cleanedTitle.isBlank()) return@withContext null
        initializer.ensureInitialized()

        // 1. Direct YouTube playlist/album resolution when albumId is a real YouTube list ID/URL.
        val directPlaylistUrl = resolvePlaylistUrl(cleanedId)
        if (directPlaylistUrl != null) {
            val directDetail = runCatching {
                val info = PlaylistInfo.getInfo(ServiceList.YouTube, directPlaylistUrl)
                val playlist = YouTubeMapper.toPlaylistDetail(playlistId = cleanedId, info = info)
                if (playlist.tracks.isNotEmpty()) {
                    AlbumDetail(
                        albumId = cleanedId,
                        title = playlist.name.ifBlank { cleanedTitle.ifBlank { "Album" } },
                        artistName = cleanedArtist.ifBlank {
                            playlist.description.replace(TOPIC_SUFFIX_REGEX, "").trim()
                                .ifBlank { playlist.tracks.firstOrNull()?.artistName ?: "Unknown Artist" }
                        },
                        artworkUrl = playlist.artworkUrl ?: playlist.tracks.firstOrNull()?.artworkUrl,
                        releaseYear = playlist.tracks.mapNotNull { it.releaseYear }.minOrNull()
                            ?: extractYearFromText(playlist.name),
                        tracks = playlist.tracks,
                    )
                } else {
                    null
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (directDetail != null) return@withContext directDetail
        }

        val searchQuery = listOfNotNull(
            cleanedTitle.takeIf { it.isNotBlank() },
            cleanedArtist.takeIf { it.isNotBlank() },
        ).joinToString(" ")
        if (searchQuery.isBlank()) return@withContext null

        // 2. Fallback: find matching YouTube Music album playlist and fetch its tracks.
        val resolvedAlbumFromSearch = runCatching {
            val (items, _) = fetchSearchPageItems(
                query = searchQuery,
                filter = YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS,
                page = 0,
            )
            val firstAlbum = items.filterIsInstance<PlaylistInfoItem>().firstOrNull()
            val foundPlaylistId = firstAlbum?.let { YouTubeMapper.extractYouTubePlaylistId(it.url) }
            if (!foundPlaylistId.isNullOrBlank()) {
                val info = PlaylistInfo.getInfo(
                    ServiceList.YouTube,
                    YouTubeMapper.canonicalPlaylistUrl(foundPlaylistId),
                )
                val playlist = YouTubeMapper.toPlaylistDetail(playlistId = foundPlaylistId, info = info)
                if (playlist.tracks.isNotEmpty()) {
                    AlbumDetail(
                        albumId = foundPlaylistId,
                        title = playlist.name.ifBlank { cleanedTitle.ifBlank { "Album" } },
                        artistName = cleanedArtist.ifBlank {
                            playlist.tracks.firstOrNull()?.artistName ?: "Unknown Artist"
                        },
                        artworkUrl = playlist.artworkUrl ?: playlist.tracks.firstOrNull()?.artworkUrl,
                        releaseYear = playlist.tracks.mapNotNull { it.releaseYear }.minOrNull()
                            ?: extractYearFromText(playlist.name),
                        tracks = playlist.tracks,
                    )
                } else {
                    null
                }
            } else {
                null
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        if (resolvedAlbumFromSearch != null) return@withContext resolvedAlbumFromSearch

        // 3. Final fallback: official MUSIC_SONGS search for album + artist.
        val fallbackTracks = runCatching {
            executeTrackSearchPaged(
                query = searchQuery,
                filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                page = 0,
                pageSize = 20,
                filterQualityMusic = true,
            ).items
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

        AlbumDetail(
            albumId = cleanedId.ifBlank { searchQuery },
            title = cleanedTitle.ifBlank { "Album" },
            artistName = cleanedArtist.ifBlank {
                fallbackTracks.firstOrNull()?.artistName ?: "Unknown Artist"
            },
            artworkUrl = fallbackTracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
            releaseYear = fallbackTracks.mapNotNull { it.releaseYear }.minOrNull()
                ?: extractYearFromText(cleanedTitle),
            tracks = fallbackTracks,
        )
    }

    private fun resolveChannelUrl(rawChannelIdOrUrl: String?): String? {
        val value = rawChannelIdOrUrl?.trim().orEmpty()
        if (value.isBlank()) return null
        if (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)) {
            return value
        }
        if (value.startsWith("UC") && value.length >= 16) {
            return "https://www.youtube.com/channel/$value"
        }
        if (value.startsWith("@") && value.length >= 2) {
            return "https://www.youtube.com/$value"
        }
        return null
    }

    private fun resolvePlaylistUrl(rawAlbumId: String): String? {
        if (rawAlbumId.isBlank() || rawAlbumId.startsWith("local_album:")) return null
        if (rawAlbumId.startsWith("http://", ignoreCase = true) || rawAlbumId.startsWith("https://", ignoreCase = true)) {
            return rawAlbumId
        }
        val looksLikeYouTubeList = rawAlbumId.startsWith("OLAK") ||
            rawAlbumId.startsWith("PL") ||
            rawAlbumId.startsWith("RDCLAK") ||
            rawAlbumId.startsWith("VL")
        return if (looksLikeYouTubeList && rawAlbumId.length >= 12) {
            YouTubeMapper.canonicalPlaylistUrl(rawAlbumId)
        } else {
            null
        }
    }

    private fun extractYearFromText(text: String): Int? =
        YEAR_REGEX.find(text)?.value?.toIntOrNull()?.takeIf { it in 1950..2035 }

    private fun formatCompactCount(value: Long): String = when {
        value >= 1_000_000L -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 1_000L -> String.format(Locale.US, "%.1fK", value / 1_000.0)
        else -> value.toString()
    }


    internal fun mapFilterToCatalogSource(filter: String): TrackCatalogSource = when (filter) {
        YoutubeSearchQueryHandlerFactory.MUSIC_SONGS -> TrackCatalogSource.YOUTUBE_MUSIC_SONGS
        YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS -> TrackCatalogSource.YOUTUBE_MUSIC_VIDEOS
        YoutubeSearchQueryHandlerFactory.VIDEOS -> TrackCatalogSource.YOUTUBE_WEB_VIDEOS
        else -> TrackCatalogSource.UNKNOWN
    }

    internal fun moodQuery(mood: MoodCategory): String = when (mood) {
        MoodCategory.CHILL -> "lagu pop santai akustik indonesia hits"
        MoodCategory.FOCUS -> "lagu indie pop akustik tenang terbaik"
        MoodCategory.HAPPY -> "lagu pop ceria upbeat hits terbaru"
        MoodCategory.SAD -> "lagu galau pop indonesia terpopuler"
        MoodCategory.ENERGETIC -> "lagu pop upbeat dance hits terbaik"
        MoodCategory.ROMANTIC -> "lagu romantis cinta pop akustik terbaik"
    }
}