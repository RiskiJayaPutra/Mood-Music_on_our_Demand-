package com.mood.app.data.remote.youtube

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.TrackVisibilityPolicy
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
    suspend fun getTracksByMoodPaged(mood: MoodCategory, page: Int, pageSize: Int): PagedResult<Track> {
        val items = getTracksByMood(mood, page, pageSize)
        return PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }
    fun hasMoreTracksForMood(mood: MoodCategory, page: Int): Boolean? = null
    suspend fun getTrendingTracks(page: Int, pageSize: Int): List<Track>
    suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Track>
    suspend fun searchTracksPaged(query: String, mood: MoodCategory?, page: Int, pageSize: Int): PagedResult<Track> {
        val items = searchTracks(query, mood, page, pageSize)
        return PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }
    fun hasMoreSearchTracks(query: String, mood: MoodCategory?, page: Int): Boolean? = null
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
    ): List<Track> = getTracksByMoodPaged(mood, page, pageSize).items

    override fun hasMoreTracksForMood(mood: MoodCategory, page: Int): Boolean? {
        val filterKey = "mood:${mood.name}"
        val filter = getActiveFilter(filterKey) ?: YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
        val next = getNextPage(PaginationKey(moodQuery(mood), filter, page.coerceAtLeast(0)))
        return next != null && Page.isValid(next)
    }

    override suspend fun getTracksByMoodPaged(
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

    override suspend fun getTrendingTracks(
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

    override suspend fun searchTracks(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): List<Track> = searchTracksPaged(query, mood, page, pageSize).items

    override fun hasMoreSearchTracks(query: String, mood: MoodCategory?, page: Int): Boolean? {
        val combinedQuery = listOfNotNull(
            query.trim().takeIf { it.isNotEmpty() },
            mood?.label?.lowercase(),
        ).joinToString(" ")
        if (combinedQuery.isBlank()) return false
        val safePage = page.coerceAtLeast(0)
        val filter = getActiveFilter(combinedQuery) ?: YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
        val primaryNext = getNextPage(PaginationKey(combinedQuery, filter, safePage))
        if (primaryNext != null && Page.isValid(primaryNext)) return true
        val songsNext = getNextPage(PaginationKey(combinedQuery, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS, safePage))
        val videosNext = getNextPage(PaginationKey(combinedQuery, YoutubeSearchQueryHandlerFactory.VIDEOS, safePage))
        return (songsNext != null && Page.isValid(songsNext)) || (videosNext != null && Page.isValid(videosNext))
    }

    override suspend fun searchTracksPaged(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): PagedResult<Track> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        val combinedQuery = listOfNotNull(
            trimmed.takeIf { it.isNotEmpty() },
            mood?.label?.lowercase(),
        ).joinToString(" ")
        if (combinedQuery.isBlank()) return@withContext PagedResult(emptyList(), hasNextPage = false)

        val rememberedFilter = if (page > 0) getActiveFilter(combinedQuery) else null
        if (rememberedFilter != null) {
            return@withContext executeTrackSearchPaged(
                query = combinedQuery,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        val musicSongs = executeTrackSearchPaged(
            query = combinedQuery,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
            page = page,
            pageSize = pageSize,
        )

        // When the user explicitly searches for a specific cover/live artist (e.g. "all i ask bruno mars",
        // "terlalu cinta afgan") or regional indie song that has < 3 full-intent matches in studio
        // MUSIC_SONGS, automatically blend VIDEOS so those non-official/live versions are discoverable!
        val fullIntentInSongs = TrackVisibilityPolicy.countFullIntentMatches(
            query = trimmed.ifBlank { combinedQuery },
            candidates = musicSongs.items,
        )
        if (musicSongs.items.isNotEmpty() && fullIntentInSongs >= MIN_FULL_INTENT_SONGS_BEFORE_VIDEO_BLEND) {
            putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
            return@withContext musicSongs
        }

        val videoSongs = runCatching {
            executeTrackSearchPaged(
                query = combinedQuery,
                filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
                page = page,
                pageSize = pageSize,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(PagedResult(emptyList(), hasNextPage = false))

        if (musicSongs.items.isEmpty()) {
            if (videoSongs.items.isNotEmpty()) {
                putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.VIDEOS)
            }
            return@withContext videoSongs
        }

        // Blend official MUSIC_SONGS + VIDEOS (deduped by videoId), preferring MUSIC_SONGS filter if more pages exist
        val merged = LinkedHashMap<String, Track>(musicSongs.items.size + videoSongs.items.size)
        musicSongs.items.forEach { merged.putIfAbsent(it.id, it) }
        videoSongs.items.forEach { merged.putIfAbsent(it.id, it) }
        val nextFilter = when {
            videoSongs.hasNextPage -> YoutubeSearchQueryHandlerFactory.VIDEOS
            musicSongs.hasNextPage -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            else -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
        }
        putActiveFilter(combinedQuery, nextFilter)
        PagedResult(
            items = merged.values.toList(),
            hasNextPage = musicSongs.hasNextPage || videoSongs.hasNextPage,
        )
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
                        .mapNotNull { YouTubeMapper.toTrack(it, catalogSource = TrackCatalogSource.YOUTUBE_RELATED) }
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

        // Source 2: Contextual Vibe + Era + Language official MUSIC_SONGS discovery query.
        // Always augment whenever official tracks in pool < safeLimit so official Art Tracks
        // dominate recommendations instead of unofficial YouTube Web fan videos.
        val seedContext = TrackContextExtractor.extract(track)
        val officialCountInPool = combined.values.count { it.isOfficialMusic }
        val distinctOfficialArtistsInPool = combined.values
            .filter { it.isOfficialMusic }
            .map { it.artistName.lowercase().trim() }
            .filter { it.isNotBlank() && it != seedArtistLower }
            .toSet()
        if (officialCountInPool < safeLimit || distinctOfficialArtistsInPool.size < MIN_DISTINCT_ARTISTS_IN_POOL) {
            val contextualQuery = TrackContextExtractor.buildContextualDiscoveryQuery(track, seedContext)
            val contextualResults = runCatching {
                executeTrackSearchPaged(
                    query = contextualQuery,
                    filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                    page = 0,
                    pageSize = (safeLimit / 2).coerceAtLeast(12),
                    filterQualityMusic = true,
                ).items
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(emptyList())

            contextualResults.forEach { candidate ->
                if (candidate.id != track.id && YouTubeMapper.isQualityMusicTrack(candidate)) {
                    combined.putIfAbsent(candidate.id, candidate)
                }
            }
        }

        // Source 3: 2-Hop Graph Expansion from a distinct-artist official top related candidate so
        // long sessions keep branching organically across official releases.
        val hopSeed = relatedFromStream.firstOrNull { candidate ->
            candidate.id != track.id &&
                !candidate.isLocalDeviceTrack &&
                candidate.isOfficialMusic &&
                candidate.artistName.lowercase().trim() != seedArtistLower &&
                YouTubeMapper.isQualityMusicTrack(candidate)
        } ?: relatedFromStream.firstOrNull { candidate ->
            candidate.id != track.id &&
                !candidate.isLocalDeviceTrack &&
                candidate.artistName.lowercase().trim() != seedArtistLower &&
                YouTubeMapper.isQualityMusicTrack(candidate)
        }
        if (hopSeed != null && combined.values.count { it.isOfficialMusic } < safeLimit) {
            val hopCandidates = audioStreamResolver.getCachedRelatedTracks(hopSeed.id)
                ?: runCatching {
                    val hopUrl = YouTubeMapper.extractYouTubeVideoId(hopSeed.streamUrl)
                        ?.let(YouTubeMapper::canonicalWatchUrl)
                        ?: YouTubeMapper.canonicalWatchUrl(hopSeed.id)
                    StreamInfo.getInfo(ServiceList.YouTube, hopUrl)
                        .relatedItems
                        .filterIsInstance<StreamInfoItem>()
                        .mapNotNull { YouTubeMapper.toTrack(it, catalogSource = TrackCatalogSource.YOUTUBE_RELATED) }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(emptyList())

            hopCandidates.take(10).forEach { candidate ->
                if (candidate.id != track.id && YouTubeMapper.isQualityMusicTrack(candidate)) {
                    combined.putIfAbsent(candidate.id, candidate)
                }
            }
        }

        // Return official candidates ahead of any non-official ones so caller limits never starve official pool
        combined.values
            .sortedByDescending { it.channelTrustTier.priorityRank }
            .take(safeLimit)
    }

    override suspend fun getTrackById(trackId: String): Track? = withContext(Dispatchers.IO) {
        val cleaned = trackId.trim()
        if (cleaned.isBlank() || cleaned.startsWith(Track.LOCAL_TRACK_ID_PREFIX)) return@withContext null
        initializer.ensureInitialized()
        val watchUrl = YouTubeMapper.canonicalWatchUrl(cleaned)
        val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
        YouTubeMapper.toTrackFromStreamInfo(videoId = cleaned, info = info)
    }

    private fun executeTrackSearchPaged(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
        filterQualityMusic: Boolean = false,
    ): PagedResult<Track> {
        val catalogSource = mapFilterToCatalogSource(filter)
        val (items, hasNextPage) = fetchSearchPageItems(query = query, filter = filter, page = page)
        val mapped = items.asSequence()
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { item -> YouTubeMapper.toTrack(item, catalogSource = catalogSource) }
            .filter { track -> !filterQualityMusic || YouTubeMapper.isQualityMusicTrack(track) }
            .distinctBy { it.id }
            .take(pageSize.coerceAtLeast(1))
            .toList()
        return PagedResult(items = mapped, hasNextPage = hasNextPage)
    }

    private fun executePlaylistSearch(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
    ): List<Playlist> {
        val (items, _) = fetchSearchPageItems(query = query, filter = filter, page = page)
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
        val (items, _) = fetchSearchPageItems(query = query, filter = filter, page = page)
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
    ): Pair<List<InfoItem>, Boolean> {
        initializer.ensureInitialized()
        val normalizedPage = page.coerceAtLeast(0)
        val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query, listOf(filter), "")
        return if (normalizedPage == 0) {
            val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
            val next = info.nextPage
            putNextPage(PaginationKey(query, filter, 0), next)
            info.relatedItems to (next != null && Page.isValid(next))
        } else {
            val previousPage = getNextPage(PaginationKey(query, filter, normalizedPage - 1))
                ?: return emptyList<InfoItem>() to false
            if (!Page.isValid(previousPage)) return emptyList<InfoItem>() to false
            val more = SearchInfo.getMoreItems(ServiceList.YouTube, qh, previousPage)
            val next = more.nextPage
            putNextPage(PaginationKey(query, filter, normalizedPage), next)
            more.items to (next != null && Page.isValid(next))
        }
    }

    private fun mapFilterToCatalogSource(filter: String): TrackCatalogSource = when (filter) {
        YoutubeSearchQueryHandlerFactory.MUSIC_SONGS -> TrackCatalogSource.YOUTUBE_MUSIC_SONGS
        YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS -> TrackCatalogSource.YOUTUBE_MUSIC_VIDEOS
        YoutubeSearchQueryHandlerFactory.VIDEOS -> TrackCatalogSource.YOUTUBE_WEB_VIDEOS
        else -> TrackCatalogSource.UNKNOWN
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
        const val MIN_FULL_INTENT_SONGS_BEFORE_VIDEO_BLEND = 3
        const val MAX_PAGINATION_CACHE_ENTRIES = 64
    }
}
