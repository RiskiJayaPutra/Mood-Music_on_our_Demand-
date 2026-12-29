package com.mood.app.data.remote.youtube

import com.mood.app.data.remote.youtube.YouTubeCatalogService.moodQuery
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetAlbumDetail
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetArtistAvatarUrl
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetArtistDetail
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetCuratedPlaylistDetail
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetCuratedPlaylists
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetTrackById
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetTracksByMoodPaged
import com.mood.app.data.remote.youtube.YouTubeCatalogService.performGetTrendingTracks
import com.mood.app.data.remote.youtube.YouTubeRadioService.performGetRelatedTrackBundle
import com.mood.app.data.remote.youtube.YouTubeRadioService.performGetRelatedTracks
import com.mood.app.data.remote.youtube.YouTubeSearchService.performGetSearchSuggestions
import com.mood.app.data.remote.youtube.YouTubeSearchService.performSearchArtists
import com.mood.app.data.remote.youtube.YouTubeSearchService.performSearchArtistsPaged
import com.mood.app.data.remote.youtube.YouTubeSearchService.performSearchPlaylists
import com.mood.app.data.remote.youtube.YouTubeSearchService.performSearchPlaylistsPaged
import com.mood.app.data.remote.youtube.YouTubeSearchService.performSearchTracksByLyrics
import com.mood.app.data.remote.youtube.YouTubeSearchService.performSearchTracksPaged
import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.recommendation.MusicGraphEnricher
import com.mood.app.domain.recommendation.NoOpMusicGraphEnricher
import com.mood.app.domain.recommendation.TrackContext
import com.mood.app.domain.repository.RelatedTrackBundle
import java.util.LinkedHashMap
import javax.inject.Inject
import javax.inject.Singleton
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory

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
    suspend fun searchTracksByLyrics(lyricSnippet: String, limit: Int = 20): List<Track> = emptyList()
    fun hasMoreSearchTracks(query: String, mood: MoodCategory?, page: Int): Boolean? = null
    fun hasMoreSearchPlaylists(query: String, mood: MoodCategory?, page: Int): Boolean? = null
    fun hasMoreSearchArtists(query: String, page: Int): Boolean? = null
    suspend fun searchPlaylists(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Playlist> = emptyList()
    suspend fun searchPlaylistsPaged(query: String, mood: MoodCategory?, page: Int, pageSize: Int): PagedResult<Playlist> {
        val items = searchPlaylists(query, mood, page, pageSize)
        return PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }
    suspend fun searchArtists(query: String, page: Int, pageSize: Int): List<ArtistSummary> = emptyList()
    suspend fun searchArtistsPaged(query: String, page: Int, pageSize: Int): PagedResult<ArtistSummary> {
        val items = searchArtists(query, page, pageSize)
        return PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }
    suspend fun getSearchSuggestions(query: String): List<String> = emptyList()
    suspend fun getCuratedPlaylists(page: Int, pageSize: Int): List<Playlist>
    suspend fun getCuratedPlaylistDetail(playlistId: String): Playlist
    suspend fun getRelatedTracks(track: Track, limit: Int = 20): List<Track> = emptyList()
    suspend fun getRelatedTrackBundle(
        track: Track,
        tasteSeedTracks: List<Track> = emptyList(),
        limit: Int = 24,
    ): RelatedTrackBundle = RelatedTrackBundle(tracks = getRelatedTracks(track, limit))
    suspend fun getTrackById(trackId: String): Track? = null
    suspend fun getArtistDetail(artistName: String, channelId: String? = null): ArtistDetail? = null
    suspend fun getArtistAvatarUrl(artistName: String, channelId: String? = null): String? = null
    suspend fun getAlbumDetail(albumId: String, albumTitle: String, artistName: String): AlbumDetail? = null
}

/**
 * [YouTubeMusicClient] facade coordinating pagination/LRU caches and delegating extraction to
 * [YouTubeSearchService], [YouTubeRadioService], and [YouTubeCatalogService].
 */
@Singleton
class NewPipeYouTubeMusicClient @Inject constructor(
    internal val initializer: NewPipeInitializer,
    internal val audioStreamResolver: YouTubeAudioStreamResolver,
    internal val musicGraphEnricher: MusicGraphEnricher,
) : YouTubeMusicClient {

    constructor(
        initializer: NewPipeInitializer,
        audioStreamResolver: YouTubeAudioStreamResolver,
    ) : this(
        initializer = initializer,
        audioStreamResolver = audioStreamResolver,
        musicGraphEnricher = NoOpMusicGraphEnricher,
    )

    internal data class PaginationKey(
        val query: String,
        val filter: String,
        val page: Int,
    )

    internal data class SearchCacheKey(
        val normalizedQuery: String,
        val mood: MoodCategory?,
        val filter: String,
    )

    private data class TimedCacheEntry<T>(
        val value: T,
        val cachedAtMs: Long,
    )

    private val paginationLock = Any()
    private val cacheLock = Any()
    private val nextPages = object : LinkedHashMap<PaginationKey, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PaginationKey, Page>?): Boolean =
            size > MAX_PAGINATION_CACHE_ENTRIES
    }
    private val activeSearchFilter = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_PAGINATION_CACHE_ENTRIES
    }
    private val page0SearchCache = object : LinkedHashMap<SearchCacheKey, TimedCacheEntry<Any>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SearchCacheKey, TimedCacheEntry<Any>>?): Boolean =
            size > MAX_SEARCH_CACHE_ENTRIES
    }
    private val relatedTracksCache = object : LinkedHashMap<String, TimedCacheEntry<RelatedTrackBundle>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedCacheEntry<RelatedTrackBundle>>?): Boolean =
            size > MAX_RELATED_CACHE_ENTRIES
    }
    private val artistAvatarCache = object : LinkedHashMap<String, TimedCacheEntry<String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedCacheEntry<String>>?): Boolean =
            size > MAX_ARTIST_AVATAR_CACHE
    }

    internal fun getActiveFilter(key: String): String? = synchronized(paginationLock) { activeSearchFilter[key] }
    internal fun putActiveFilter(key: String, filter: String) = synchronized(paginationLock) {
        activeSearchFilter[key] = filter
    }
    internal fun getNextPage(key: PaginationKey): Page? = synchronized(paginationLock) { nextPages[key] }
    internal fun putNextPage(key: PaginationKey, page: Page?) = synchronized(paginationLock) {
        if (page != null && Page.isValid(page)) {
            nextPages[key] = page
        } else {
            nextPages.remove(key)
        }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun <T> getCachedPage0Search(key: SearchCacheKey): T? = synchronized(cacheLock) {
        val entry = page0SearchCache[key] ?: return@synchronized null
        val ageMs = System.currentTimeMillis() - entry.cachedAtMs
        if (ageMs in 0L..SEARCH_CACHE_TTL_MS) {
            entry.value as? T
        } else {
            page0SearchCache.remove(key)
            null
        }
    }

    internal fun putCachedPage0Search(key: SearchCacheKey, value: Any) = synchronized(cacheLock) {
        page0SearchCache[key] = TimedCacheEntry(value = value, cachedAtMs = System.currentTimeMillis())
    }

    internal fun getCachedRelated(key: String): RelatedTrackBundle? = synchronized(cacheLock) {
        val entry = relatedTracksCache[key] ?: return@synchronized null
        val ageMs = System.currentTimeMillis() - entry.cachedAtMs
        if (ageMs in 0L..RELATED_CACHE_TTL_MS) {
            entry.value
        } else {
            relatedTracksCache.remove(key)
            null
        }
    }

    internal fun putCachedRelated(key: String, bundle: RelatedTrackBundle) = synchronized(cacheLock) {
        relatedTracksCache[key] = TimedCacheEntry(value = bundle, cachedAtMs = System.currentTimeMillis())
    }

    internal fun getCachedArtistAvatar(key: String): String? = synchronized(cacheLock) {
        val entry = artistAvatarCache[key] ?: return@synchronized null
        val ageMs = System.currentTimeMillis() - entry.cachedAtMs
        if (ageMs in 0L..ARTIST_AVATAR_CACHE_TTL_MS) {
            entry.value
        } else {
            artistAvatarCache.remove(key)
            null
        }
    }

    internal fun putCachedArtistAvatar(key: String, url: String) = synchronized(cacheLock) {
        artistAvatarCache[key] = TimedCacheEntry(value = url, cachedAtMs = System.currentTimeMillis())
    }

    override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int): List<Track> =
        getTracksByMoodPaged(mood, page, pageSize).items

    override fun hasMoreTracksForMood(mood: MoodCategory, page: Int): Boolean? {
        val filterKey = "mood:${mood.name}"
        val filter = getActiveFilter(filterKey) ?: YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
        val next = getNextPage(PaginationKey(moodQuery(mood), filter, page.coerceAtLeast(0)))
        return next != null && Page.isValid(next)
    }

    override suspend fun getTracksByMoodPaged(mood: MoodCategory, page: Int, pageSize: Int): PagedResult<Track> =
        performGetTracksByMoodPaged(mood, page, pageSize)

    override suspend fun getTrendingTracks(page: Int, pageSize: Int): List<Track> =
        performGetTrendingTracks(page, pageSize)

    override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Track> =
        searchTracksPaged(query, mood, page, pageSize).items

    override fun hasMoreSearchTracks(query: String, mood: MoodCategory?, page: Int): Boolean? {
        val sanitized = TrackVisibilityPolicy.sanitizeSearchQueryForRemote(query)
        val combinedQuery = listOfNotNull(
            sanitized.takeIf { it.isNotEmpty() },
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

    override fun hasMoreSearchPlaylists(query: String, mood: MoodCategory?, page: Int): Boolean? {
        val combinedQuery = listOfNotNull(
            query.trim().takeIf { it.isNotEmpty() },
            mood?.label?.lowercase(),
        ).joinToString(" ")
        if (combinedQuery.isBlank()) return false
        val safePage = page.coerceAtLeast(0)
        val filter = getActiveFilter("pl:$combinedQuery") ?: YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS
        val next = getNextPage(PaginationKey(combinedQuery, filter, safePage))
        return next != null && Page.isValid(next)
    }

    override fun hasMoreSearchArtists(query: String, page: Int): Boolean? {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return false
        val safePage = page.coerceAtLeast(0)
        val filter = getActiveFilter("ar:$trimmed") ?: YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS
        val next = getNextPage(PaginationKey(trimmed, filter, safePage))
        return next != null && Page.isValid(next)
    }


    override suspend fun getSearchSuggestions(query: String): List<String> =
        performGetSearchSuggestions(query)

    override suspend fun searchTracksPaged(query: String, mood: MoodCategory?, page: Int, pageSize: Int): PagedResult<Track> =
        performSearchTracksPaged(query, mood, page, pageSize)

    override suspend fun searchTracksByLyrics(lyricSnippet: String, limit: Int): List<Track> =
        performSearchTracksByLyrics(lyricSnippet, limit)

    override suspend fun searchPlaylists(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Playlist> =
        performSearchPlaylists(query, mood, page, pageSize)

    override suspend fun searchPlaylistsPaged(query: String, mood: MoodCategory?, page: Int, pageSize: Int): PagedResult<Playlist> =
        performSearchPlaylistsPaged(query, mood, page, pageSize)

    override suspend fun searchArtists(query: String, page: Int, pageSize: Int): List<ArtistSummary> =
        performSearchArtists(query, page, pageSize)

    override suspend fun searchArtistsPaged(query: String, page: Int, pageSize: Int): PagedResult<ArtistSummary> =
        performSearchArtistsPaged(query, page, pageSize)

    override suspend fun getCuratedPlaylists(page: Int, pageSize: Int): List<Playlist> =
        performGetCuratedPlaylists(page, pageSize)

    override suspend fun getCuratedPlaylistDetail(playlistId: String): Playlist =
        performGetCuratedPlaylistDetail(playlistId)

    override suspend fun getRelatedTracks(track: Track, limit: Int): List<Track> =
        performGetRelatedTracks(track, limit)

    override suspend fun getRelatedTrackBundle(
        track: Track,
        tasteSeedTracks: List<Track>,
        limit: Int,
    ): RelatedTrackBundle = performGetRelatedTrackBundle(track, tasteSeedTracks, limit)

    override suspend fun getTrackById(trackId: String): Track? =
        performGetTrackById(trackId)

    override suspend fun getArtistDetail(artistName: String, channelId: String?): ArtistDetail? =
        performGetArtistDetail(artistName, channelId)

    override suspend fun getArtistAvatarUrl(artistName: String, channelId: String?): String? =
        performGetArtistAvatarUrl(artistName, channelId)

    override suspend fun getAlbumDetail(albumId: String, albumTitle: String, artistName: String): AlbumDetail? =
        performGetAlbumDetail(albumId, albumTitle, artistName)

    internal companion object {
        private const val MAX_PAGINATION_CACHE_ENTRIES = 64
        private const val MAX_SEARCH_CACHE_ENTRIES = 64
        private const val MAX_RELATED_CACHE_ENTRIES = 64
        private const val MAX_ARTIST_AVATAR_CACHE = 200
        private const val SEARCH_CACHE_TTL_MS = 5L * 60L * 1000L
        private const val RELATED_CACHE_TTL_MS = 20L * 60L * 1000L
        private const val ARTIST_AVATAR_CACHE_TTL_MS = 6L * 60L * 60L * 1000L

        internal fun buildTasteBridgeEnrichmentQuery(
            seedTrack: Track,
            seedContext: TrackContext,
            tasteSeedTracks: List<Track>,
        ): String = YouTubeRadioService.buildTasteBridgeEnrichmentQuery(seedTrack, seedContext, tasteSeedTracks)
    }
}