package com.mood.app.data.remote.youtube

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.TrackContextExtractor
import java.util.LinkedHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

/**
 * Abstraction over YouTube / YouTube Music discovery, search, and playlist extraction.
 */
interface YouTubeMusicClient {
    suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int): List<Track>
    suspend fun getTrendingTracks(page: Int, pageSize: Int): List<Track>
    suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Track>
    suspend fun searchPlaylists(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Playlist> = emptyList()
    suspend fun searchArtists(query: String, page: Int, pageSize: Int): List<ArtistSummary> = emptyList()
    suspend fun getCuratedPlaylists(page: Int, pageSize: Int): List<Playlist>
    suspend fun getCuratedPlaylistDetail(playlistId: String): Playlist
    suspend fun getRelatedTracks(track: Track, limit: Int = 20): List<Track> = emptyList()
    suspend fun getTrackById(trackId: String): Track? = null
}

/**
 * [YouTubeMusicClient] powered by NewPipeExtractor targeting YouTube Music songs and playlists,
 * with automatic fallback to general YouTube video search for remixes and unofficial uploads.
 */
@Singleton
class NewPipeYouTubeMusicClient @Inject constructor(
    private val initializer: NewPipeInitializer,
    private val audioStreamResolver: YouTubeAudioStreamResolver,
) : YouTubeMusicClient {

    private data class PaginationKey(
        val query: String,
        val filter: String,
        val page: Int,
    )

    private val paginationLock = Any()
    private val nextPages = object : LinkedHashMap<PaginationKey, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PaginationKey, Page>?): Boolean =
            size > MAX_PAGINATION_CACHE_ENTRIES
    }
    private val activeSearchFilter = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_PAGINATION_CACHE_ENTRIES
    }

    private fun getActiveFilter(key: String): String? = synchronized(paginationLock) { activeSearchFilter[key] }
    private fun putActiveFilter(key: String, filter: String) = synchronized(paginationLock) {
        activeSearchFilter[key] = filter
    }
    private fun getNextPage(key: PaginationKey): Page? = synchronized(paginationLock) { nextPages[key] }
    private fun putNextPage(key: PaginationKey, page: Page?) = synchronized(paginationLock) {
        if (page != null && Page.isValid(page)) {
            nextPages[key] = page
        } else {
            nextPages.remove(key)
        }
    }

    override suspend fun getTracksByMood(
        mood: MoodCategory,
        page: Int,
        pageSize: Int,
    ): List<Track> = withContext(Dispatchers.IO) {
        val query = moodQuery(mood)
        val filterKey = "mood:${mood.name}"
        val rememberedFilter = if (page > 0) getActiveFilter(filterKey) else null
        if (rememberedFilter != null) {
            return@withContext executeTrackSearch(
                query = query,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
                filterQualityMusic = true,
            )
        }

        val songs = executeTrackSearch(
            query = query,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
            page = page,
            pageSize = pageSize,
            filterQualityMusic = true,
        )
        if (songs.isNotEmpty() || page > 0) {
            if (songs.isNotEmpty()) {
                putActiveFilter(filterKey, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
            }
            songs
        } else {
            val fallback = executeTrackSearch(
                query = query,
                filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
                page = page,
                pageSize = pageSize,
                filterQualityMusic = true,
            )
            if (fallback.isNotEmpty()) {
                putActiveFilter(filterKey, YoutubeSearchQueryHandlerFactory.VIDEOS)
            }
            fallback
        }
    }

    override suspend fun getTrendingTracks(
        page: Int,
        pageSize: Int,
    ): List<Track> = withContext(Dispatchers.IO) {
        executeTrackSearch(
            query = TRENDING_MUSIC_QUERY,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
            page = page,
            pageSize = pageSize,
            filterQualityMusic = true,
        )
    }

    override suspend fun searchTracks(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): List<Track> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        val combinedQuery = listOfNotNull(
            trimmed.takeIf { it.isNotEmpty() },
            mood?.label?.lowercase(),
        ).joinToString(" ")
        if (combinedQuery.isBlank()) return@withContext emptyList()

        val rememberedFilter = if (page > 0) getActiveFilter(combinedQuery) else null
        if (rememberedFilter != null) {
            return@withContext executeTrackSearch(
                query = combinedQuery,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        val musicSongs = executeTrackSearch(
            query = combinedQuery,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
            page = page,
            pageSize = pageSize,
        )
        if (musicSongs.isNotEmpty()) {
            putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
            return@withContext musicSongs
        }

        val videoSongs = executeTrackSearch(
            query = combinedQuery,
            filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
            page = page,
            pageSize = pageSize,
        )
        if (videoSongs.isNotEmpty()) {
            putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.VIDEOS)
        }
        videoSongs
    }

    override suspend fun searchPlaylists(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): List<Playlist> = withContext(Dispatchers.IO) {
        val combinedQuery = listOfNotNull(
            query.trim().takeIf { it.isNotEmpty() },
            mood?.label?.lowercase(),
        ).joinToString(" ")
        if (combinedQuery.isBlank()) return@withContext emptyList()

        val cacheKey = "pl:$combinedQuery"
        val rememberedFilter = if (page > 0) getActiveFilter(cacheKey) else null
        if (rememberedFilter != null) {
            return@withContext executePlaylistSearch(
                query = combinedQuery,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        val musicPlaylists = executePlaylistSearch(
            query = combinedQuery,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS,
            page = page,
            pageSize = pageSize,
        )
        if (musicPlaylists.isNotEmpty()) {
            putActiveFilter(cacheKey, YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS)
            return@withContext musicPlaylists
        }

        val fallback = executePlaylistSearch(
            query = combinedQuery,
            filter = YoutubeSearchQueryHandlerFactory.PLAYLISTS,
            page = page,
            pageSize = pageSize,
        )
        if (fallback.isNotEmpty()) {
            putActiveFilter(cacheKey, YoutubeSearchQueryHandlerFactory.PLAYLISTS)
        }
        fallback
    }

    override suspend fun searchArtists(
        query: String,
        page: Int,
        pageSize: Int,
    ): List<ArtistSummary> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()

        val cacheKey = "ar:$trimmed"
        val rememberedFilter = if (page > 0) getActiveFilter(cacheKey) else null
        if (rememberedFilter != null) {
            return@withContext executeArtistSearch(
                query = trimmed,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        val musicArtists = executeArtistSearch(
            query = trimmed,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS,
            page = page,
            pageSize = pageSize,
        )
        if (musicArtists.isNotEmpty()) {
            putActiveFilter(cacheKey, YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS)
            return@withContext musicArtists
        }

        val fallbackChannels = executeArtistSearch(
            query = trimmed,
            filter = YoutubeSearchQueryHandlerFactory.CHANNELS,
            page = page,
            pageSize = pageSize,
        )
        if (fallbackChannels.isNotEmpty()) {
            putActiveFilter(cacheKey, YoutubeSearchQueryHandlerFactory.CHANNELS)
        }
        fallbackChannels
    }

    override suspend fun getCuratedPlaylists(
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

    override suspend fun getCuratedPlaylistDetail(playlistId: String): Playlist =
        withContext(Dispatchers.IO) {
            initializer.ensureInitialized()
            val url = YouTubeMapper.canonicalPlaylistUrl(playlistId)
            val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
            YouTubeMapper.toPlaylistDetail(playlistId = playlistId, info = info)
        }

    override suspend fun getRelatedTracks(
        track: Track,
        limit: Int,
    ): List<Track> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceAtLeast(1)
        initializer.ensureInitialized()

        val relatedFromStream = if (track.isLocalDeviceTrack) {
            // Never probe YouTube with a local device track ID (e.g. `local:42`).
            emptyList()
        } else {
            val cachedRelated = audioStreamResolver.getCachedRelatedTracks(track.id).orEmpty()
            if (cachedRelated.isNotEmpty()) {
                cachedRelated
            } else {
                val watchUrl = YouTubeMapper.extractYouTubeVideoId(track.streamUrl)
                    ?.let(YouTubeMapper::canonicalWatchUrl)
                    ?: YouTubeMapper.canonicalWatchUrl(track.id)
                runCatching {
                    val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
                    info.relatedItems
                        .filterIsInstance<StreamInfoItem>()
                        .mapNotNull { YouTubeMapper.toTrack(it) }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(emptyList())
            }
        }

        val combined = LinkedHashMap<String, Track>()
        val seedArtistLower = track.artistName.lowercase().trim()
        relatedFromStream.forEach { candidate ->
            if (candidate.id != track.id && YouTubeMapper.isQualityMusicTrack(candidate)) {
                combined.putIfAbsent(candidate.id, candidate)
            }
        }

        // Source 2: Contextual Vibe + Era + Language discovery query (replaces single-artist fallback
        // so candidates stay diverse across artists in the same mood & release era).
        val seedContext = TrackContextExtractor.extract(track)
        val distinctArtistsInPool = combined.values
            .map { it.artistName.lowercase().trim() }
            .filter { it.isNotBlank() && it != seedArtistLower }
            .toSet()
        if (combined.size < safeLimit || distinctArtistsInPool.size < MIN_DISTINCT_ARTISTS_IN_POOL) {
            val contextualQuery = TrackContextExtractor.buildContextualDiscoveryQuery(track, seedContext)
            val contextualResults = runCatching {
                executeTrackSearch(
                    query = contextualQuery,
                    filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                    page = 0,
                    pageSize = (safeLimit / 2).coerceAtLeast(10),
                    filterQualityMusic = true,
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(emptyList())

            contextualResults.forEach { candidate ->
                if (candidate.id != track.id && YouTubeMapper.isQualityMusicTrack(candidate)) {
                    combined.putIfAbsent(candidate.id, candidate)
                }
            }
        }

        // Source 3: 2-Hop Graph Expansion from a distinct-artist top related candidate so long
        // sessions keep branching organically instead of looping within one narrow cluster.
        val hopSeed = relatedFromStream.firstOrNull { candidate ->
            candidate.id != track.id &&
                !candidate.isLocalDeviceTrack &&
                candidate.artistName.lowercase().trim() != seedArtistLower &&
                YouTubeMapper.isQualityMusicTrack(candidate)
        }
        if (hopSeed != null && combined.size < safeLimit) {
            val hopCandidates = audioStreamResolver.getCachedRelatedTracks(hopSeed.id)
                ?: runCatching {
                    val hopUrl = YouTubeMapper.extractYouTubeVideoId(hopSeed.streamUrl)
                        ?.let(YouTubeMapper::canonicalWatchUrl)
                        ?: YouTubeMapper.canonicalWatchUrl(hopSeed.id)
                    StreamInfo.getInfo(ServiceList.YouTube, hopUrl)
                        .relatedItems
                        .filterIsInstance<StreamInfoItem>()
                        .mapNotNull { YouTubeMapper.toTrack(it) }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(emptyList())

            hopCandidates.take(8).forEach { candidate ->
                if (candidate.id != track.id && YouTubeMapper.isQualityMusicTrack(candidate)) {
                    combined.putIfAbsent(candidate.id, candidate)
                }
            }
        }

        combined.values.take(safeLimit)
    }

    override suspend fun getTrackById(trackId: String): Track? = withContext(Dispatchers.IO) {
        val cleaned = trackId.trim()
        if (cleaned.isBlank() || cleaned.startsWith(Track.LOCAL_TRACK_ID_PREFIX)) return@withContext null
        initializer.ensureInitialized()
        val watchUrl = YouTubeMapper.canonicalWatchUrl(cleaned)
        val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
        if (info.streamType == StreamType.LIVE_STREAM ||
            info.streamType == StreamType.AUDIO_LIVE_STREAM ||
            info.duration <= 0L
        ) {
            return@withContext null
        }
        val artwork = YouTubeMapper.selectBestThumbnailUrl(info.thumbnails)
            .ifBlank { "https://i.ytimg.com/vi/$cleaned/hqdefault.jpg" }
        val uploadYear = runCatching { info.uploadDate?.offsetDateTime()?.year }
            .getOrNull()
            ?.takeIf { it in 1960..2030 }
        Track(
            id = cleaned,
            title = info.name.trim().ifBlank { "Shared Track" },
            artistName = info.uploaderName.orEmpty().trim().ifBlank { "Unknown Artist" },
            albumName = "YouTube Music",
            albumId = "",
            durationSec = info.duration.toInt().coerceAtLeast(0),
            artworkUrl = artwork,
            streamUrl = watchUrl,
            downloadUrl = watchUrl,
            isDownloadAllowed = true,
            releaseYear = uploadYear,
        )
    }

    private fun executeTrackSearch(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
        filterQualityMusic: Boolean = false,
    ): List<Track> {
        val items = fetchSearchPageItems(query = query, filter = filter, page = page)
        return items.asSequence()
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { item -> YouTubeMapper.toTrack(item) }
            .filter { track -> !filterQualityMusic || YouTubeMapper.isQualityMusicTrack(track) }
            .distinctBy { it.id }
            .take(pageSize.coerceAtLeast(1))
            .toList()
    }

    private fun executePlaylistSearch(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
    ): List<Playlist> {
        val items = fetchSearchPageItems(query = query, filter = filter, page = page)
        return items.asSequence()
            .filterIsInstance<PlaylistInfoItem>()
            .mapNotNull { item -> YouTubeMapper.toPlaylist(item) }
            .distinctBy { it.id }
            .take(pageSize.coerceAtLeast(1))
            .toList()
    }

    private fun executeArtistSearch(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
    ): List<ArtistSummary> {
        val items = fetchSearchPageItems(query = query, filter = filter, page = page)
        return items.asSequence()
            .filterIsInstance<ChannelInfoItem>()
            .mapNotNull { item -> YouTubeMapper.toArtistSummary(item) }
            .distinctBy { it.id }
            .take(pageSize.coerceAtLeast(1))
            .toList()
    }

    private fun fetchSearchPageItems(
        query: String,
        filter: String,
        page: Int,
    ): List<InfoItem> {
        initializer.ensureInitialized()
        val normalizedPage = page.coerceAtLeast(0)
        val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query, listOf(filter), "")
        return if (normalizedPage == 0) {
            val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
            putNextPage(PaginationKey(query, filter, 0), info.nextPage)
            info.relatedItems
        } else {
            val previousPage = getNextPage(PaginationKey(query, filter, normalizedPage - 1))
                ?: return emptyList()
            if (!Page.isValid(previousPage)) return emptyList()
            val more = SearchInfo.getMoreItems(ServiceList.YouTube, qh, previousPage)
            putNextPage(PaginationKey(query, filter, normalizedPage), more.nextPage)
            more.items
        }
    }

    private fun moodQuery(mood: MoodCategory): String = when (mood) {
        MoodCategory.CHILL -> "lagu pop santai akustik indonesia hits"
        MoodCategory.FOCUS -> "lagu indie pop akustik tenang terbaik"
        MoodCategory.HAPPY -> "lagu pop ceria upbeat hits terbaru"
        MoodCategory.SAD -> "lagu galau pop indonesia terpopuler"
        MoodCategory.ENERGETIC -> "lagu pop upbeat dance hits terbaik"
        MoodCategory.ROMANTIC -> "lagu romantis cinta pop akustik terbaik"
    }

    private companion object {
        const val TRENDING_MUSIC_QUERY = "lagu hits pop indonesia barat terpopuler 2025 2026"
        const val CURATED_PLAYLIST_QUERY = "playlist lagu pop hits indonesia akustik santai"
        const val MIN_DISTINCT_ARTISTS_IN_POOL = 5
        const val MAX_PAGINATION_CACHE_ENTRIES = 64
    }
}
