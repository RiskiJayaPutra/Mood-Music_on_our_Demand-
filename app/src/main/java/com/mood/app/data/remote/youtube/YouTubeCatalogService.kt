package com.mood.app.data.remote.youtube

import com.mood.app.data.remote.youtube.YouTubeSearchService.executeArtistSearchPaged
import com.mood.app.data.remote.youtube.YouTubeSearchService.executePlaylistSearch
import com.mood.app.data.remote.youtube.YouTubeSearchService.executeTrackSearchPaged
import com.mood.app.data.remote.youtube.YouTubeSearchService.fetchSearchPageItems
import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.DomainTextNormalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private const val ARTIST_AVATAR_LOOKUP_TIMEOUT_MS = 1_800L
    private const val RELATED_ARTISTS_LOOKUP_TIMEOUT_MS = 1_200L
    private const val DEEZER_ARTIST_ID_PREFIX = "deezer_artist:"
    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val OFFICIAL_ARTIST_SUFFIX_REGEX = Regex(
        pattern = "(?:\\s*[-|•]?\\s*\\b(?:official\\s+(?:youtube\\s+)?channel|official\\s+music|official\\s+artist|official|music\\s+channel|vevo)\\b)+$",
        option = RegexOption.IGNORE_CASE,
    )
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

    suspend fun NewPipeYouTubeMusicClient.performGetArtistAvatarUrl(
        artistName: String,
        channelId: String? = null,
    ): String? = withContext(Dispatchers.IO) {
        val cleanedName = cleanArtistLookupName(artistName)
        if (cleanedName.isBlank()) return@withContext null
        val cacheKey = DomainTextNormalizer.normalizeArtist(cleanedName)
        if (cacheKey.isBlank()) return@withContext null

        getCachedArtistAvatar(cacheKey)?.let { return@withContext it }

        val (ytArtists, deezerAvatar) = coroutineScope {
            val ytDeferred = async {
                withTimeoutOrNull(ARTIST_AVATAR_LOOKUP_TIMEOUT_MS) {
                    runCatching {
                        executeArtistSearchPaged(
                            query = cleanedName,
                            filter = YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS,
                            page = 0,
                            pageSize = 3,
                        ).items
                    }.onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                }.orEmpty()
            }
            val deezerDeferred = async {
                withTimeoutOrNull(ARTIST_AVATAR_LOOKUP_TIMEOUT_MS) {
                    runCatching {
                        musicGraphEnricher.resolveArtistAvatarUrl(cleanedName)
                    }.onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
            }
            ytDeferred.await() to deezerDeferred.await()
        }

        val selected = selectPreferredArtistAvatar(
            cleanedName = cleanedName,
            youtubeArtists = ytArtists,
            deezerAvatarUrl = deezerAvatar,
        )
        if (!selected.isNullOrBlank()) {
            putCachedArtistAvatar(cacheKey, selected)
        }
        selected
    }

    suspend fun NewPipeYouTubeMusicClient.performGetArtistDetail(
        artistName: String,
        channelId: String?,
    ): ArtistDetail? = withContext(Dispatchers.IO) {
        val cleanedName = cleanArtistLookupName(artistName)
        if (cleanedName.isBlank()) return@withContext null
        initializer.ensureInitialized()

        var resolvedName = cleanedName
        var resolvedChannelId: String? = channelId?.trim()?.takeIf { it.isNotBlank() }
        var subscriberCountText: String? = null
        val channelTracks = LinkedHashMap<String, Track>()
        val channelAlbums = LinkedHashMap<String, AlbumDetail>()

        val explicitChannelUrl = resolveChannelUrl(resolvedChannelId)

        // 1. Run explicit ChannelInfo (if provided), YouTube MUSIC_ARTISTS search, and Deezer
        //    portrait resolution in parallel to keep latency low and always secure a real portrait.
        val (explicitChannelInfo, ytMusicArtists, deezerAvatar) = coroutineScope {
            val explicitInfoDeferred = async {
                if (!explicitChannelUrl.isNullOrBlank()) {
                    runCatching {
                        ChannelInfo.getInfo(ServiceList.YouTube, explicitChannelUrl)
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                } else {
                    null
                }
            }
            val ytArtistsDeferred = async {
                runCatching {
                    executeArtistSearchPaged(
                        query = cleanedName,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS,
                        page = 0,
                        pageSize = 5,
                    ).items
                }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            }
            val deezerAvatarDeferred = async {
                withTimeoutOrNull(ARTIST_AVATAR_LOOKUP_TIMEOUT_MS) {
                    runCatching {
                        musicGraphEnricher.resolveArtistAvatarUrl(cleanedName)
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                }
            }
            Triple(
                explicitInfoDeferred.await(),
                ytArtistsDeferred.await(),
                deezerAvatarDeferred.await(),
            )
        }

        val matchedYoutubeArtist = findBestMatchingYoutubeArtist(cleanedName, ytMusicArtists)

        // 2. Label-channel guard: when channelId came from a record-label upload (e.g. HITS Records,
        //    BBC Radio 1), ignore that label's ChannelInfo and resolve the real artist channel instead.
        var acceptedChannelInfo: ChannelInfo? = explicitChannelInfo?.takeIf { info ->
            isChannelMatchingArtist(channelName = info.name, targetArtistName = cleanedName)
        }

        if (acceptedChannelInfo == null) {
            if (explicitChannelInfo != null) {
                resolvedChannelId = null
            }
            val fallbackArtistChannelUrl = matchedYoutubeArtist?.let { resolveChannelUrl(it.id) }
            if (!fallbackArtistChannelUrl.isNullOrBlank() && fallbackArtistChannelUrl != explicitChannelUrl) {
                acceptedChannelInfo = runCatching {
                    ChannelInfo.getInfo(ServiceList.YouTube, fallbackArtistChannelUrl)
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                    ?.takeIf { info ->
                        isChannelMatchingArtist(channelName = info.name, targetArtistName = cleanedName)
                    }
            }
        }

        if (matchedYoutubeArtist != null &&
            matchedYoutubeArtist.subtitle?.contains("subscribers", ignoreCase = true) == true
        ) {
            subscriberCountText = matchedYoutubeArtist.subtitle
        }

        var channelInfoAvatar: String? = null
        if (acceptedChannelInfo != null) {
            resolvedName = cleanArtistLookupName(acceptedChannelInfo.name).ifBlank { resolvedName }
            resolvedChannelId = acceptedChannelInfo.id?.takeIf { it.isNotBlank() } ?: resolvedChannelId
            channelInfoAvatar = YouTubeMapper.selectBestThumbnailUrl(acceptedChannelInfo.avatars).ifBlank { null }
            if (acceptedChannelInfo.subscriberCount > 0L) {
                subscriberCountText = "${formatCompactCount(acceptedChannelInfo.subscriberCount)} subscribers"
            }

            // Inspect up to 2 channel tabs for official tracks/albums.
            acceptedChannelInfo.tabs.take(2).forEach { tab ->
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
        } else if (resolvedChannelId?.startsWith(DEEZER_ARTIST_ID_PREFIX, ignoreCase = true) == true) {
            resolvedChannelId = matchedYoutubeArtist?.id?.takeIf { resolveChannelUrl(it) != null }
        }

        // 3 & 4. Official YouTube Music songs search, albums search, and Deezer related artists
        //        enrichment in parallel (related artists strictly bounded to 1200ms).
        val (searchedTracks, searchedAlbums, relatedArtists) = coroutineScope {
            val searchedTracksDeferred = async {
                runCatching {
                    executeTrackSearchPaged(
                        query = resolvedName,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                        page = 0,
                        pageSize = 20,
                        filterQualityMusic = true,
                    ).items
                }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            }
            val searchedAlbumsDeferred = async {
                runCatching {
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
            }
            val relatedArtistsDeferred = async {
                withTimeoutOrNull(RELATED_ARTISTS_LOOKUP_TIMEOUT_MS) {
                    runCatching {
                        musicGraphEnricher.getRelatedArtistSummaries(resolvedName, limit = 8)
                    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
                }.orEmpty()
            }
            Triple(
                searchedTracksDeferred.await(),
                searchedAlbumsDeferred.await(),
                relatedArtistsDeferred.await(),
            )
        }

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

        val mergedAlbums = LinkedHashMap<String, AlbumDetail>()
        searchedAlbums.forEach { mergedAlbums.putIfAbsent(it.albumId, it) }
        channelAlbums.values.forEach { mergedAlbums.putIfAbsent(it.albumId, it) }

        val resolvedAvatarUrl = resolvePreferredDetailAvatar(
            resolvedName = resolvedName,
            youtubeArtists = ytMusicArtists,
            deezerAvatarUrl = deezerAvatar,
            channelInfoAvatarUrl = channelInfoAvatar,
            fallbackTrackArtworkUrl = topTracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
        )
        val avatarCacheKey = DomainTextNormalizer.normalizeArtist(resolvedName)
        if (avatarCacheKey.isNotBlank() && !resolvedAvatarUrl.isNullOrBlank()) {
            putCachedArtistAvatar(avatarCacheKey, resolvedAvatarUrl)
        }

        ArtistDetail(
            artistName = resolvedName,
            channelId = resolvedChannelId,
            avatarUrl = resolvedAvatarUrl,
            subscriberCountText = subscriberCountText,
            topTracks = topTracks,
            albums = mergedAlbums.values.take(12),
            relatedArtists = relatedArtists,
        )
    }

    internal fun cleanArtistLookupName(raw: String): String {
        var cleaned = raw.trim()
            .replace(TOPIC_SUFFIX_REGEX, "")
            .replace(OFFICIAL_ARTIST_SUFFIX_REGEX, "")
            .trim()
        if (cleaned.endsWith("VEVO", ignoreCase = true) && cleaned.length > 4) {
            cleaned = cleaned.dropLast(4).trim()
        }
        return cleaned.ifBlank { raw.replace(TOPIC_SUFFIX_REGEX, "").trim() }
    }

    internal fun isChannelMatchingArtist(channelName: String, targetArtistName: String): Boolean {
        val normChannel = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(channelName))
        val normTarget = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(targetArtistName))
        if (normChannel.isBlank() || normTarget.isBlank()) return false
        val compactChannel = normChannel.replace(" ", "")
        val compactTarget = normTarget.replace(" ", "")
        return normChannel == normTarget ||
            compactChannel == compactTarget ||
            normChannel.contains(normTarget) ||
            normTarget.contains(normChannel) ||
            (minOf(compactChannel.length, compactTarget.length) >= 4 &&
                (compactChannel.contains(compactTarget) || compactTarget.contains(compactChannel)))
    }

    internal fun selectPreferredArtistAvatar(
        cleanedName: String,
        youtubeArtists: List<ArtistSummary>,
        deezerAvatarUrl: String?,
    ): String? {
        val normTarget = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(cleanedName))
        if (normTarget.isBlank()) return deezerAvatarUrl?.trim()?.takeIf { it.isNotBlank() }
        val compactTarget = normTarget.replace(" ", "")

        val eligibleYoutube = youtubeArtists.filter { summary ->
            !summary.id.startsWith(DEEZER_ARTIST_ID_PREFIX, ignoreCase = true) &&
                !summary.artworkUrl.isNullOrBlank()
        }

        val exactYt = eligibleYoutube.firstOrNull { summary ->
            val rawNorm = DomainTextNormalizer.normalizeArtist(summary.name)
            rawNorm == normTarget || rawNorm.replace(" ", "") == compactTarget
        } ?: eligibleYoutube.firstOrNull { summary ->
            val normCand = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(summary.name))
            normCand == normTarget || normCand.replace(" ", "") == compactTarget
        }
        if (exactYt != null) {
            return exactYt.artworkUrl?.trim()?.takeIf { it.isNotBlank() }
        }

        val cleanDeezer = deezerAvatarUrl?.trim()?.takeIf { it.isNotBlank() }
        if (cleanDeezer != null) {
            return cleanDeezer
        }

        val containsYt = eligibleYoutube.firstOrNull { summary ->
            isChannelMatchingArtist(summary.name, cleanedName)
        }
        return containsYt?.artworkUrl?.trim()?.takeIf { it.isNotBlank() }
    }

    internal fun resolvePreferredDetailAvatar(
        resolvedName: String,
        youtubeArtists: List<ArtistSummary>,
        deezerAvatarUrl: String?,
        channelInfoAvatarUrl: String?,
        fallbackTrackArtworkUrl: String?,
    ): String? {
        val realPortrait = selectPreferredArtistAvatar(
            cleanedName = resolvedName,
            youtubeArtists = youtubeArtists,
            deezerAvatarUrl = deezerAvatarUrl,
        )
        if (!realPortrait.isNullOrBlank()) return realPortrait
        val fromChannel = channelInfoAvatarUrl?.trim()?.takeIf { it.isNotBlank() }
        if (fromChannel != null) return fromChannel
        return fallbackTrackArtworkUrl?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun findBestMatchingYoutubeArtist(
        cleanedName: String,
        youtubeArtists: List<ArtistSummary>,
    ): ArtistSummary? {
        val normTarget = DomainTextNormalizer.normalizeArtist(cleanedName)
        val compactTarget = normTarget.replace(" ", "")
        val validYoutube = youtubeArtists.filter { !it.id.startsWith(DEEZER_ARTIST_ID_PREFIX, ignoreCase = true) }
        return validYoutube.firstOrNull { summary ->
            val normCand = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(summary.name))
            normCand == normTarget || normCand.replace(" ", "") == compactTarget
        } ?: validYoutube.firstOrNull { summary ->
            isChannelMatchingArtist(summary.name, cleanedName)
        }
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

    internal fun resolveChannelUrl(rawChannelIdOrUrl: String?): String? {
        val value = rawChannelIdOrUrl?.trim().orEmpty()
        if (value.isBlank() || value.startsWith(DEEZER_ARTIST_ID_PREFIX, ignoreCase = true)) {
            return null
        }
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