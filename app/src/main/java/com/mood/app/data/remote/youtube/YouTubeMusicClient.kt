package com.mood.app.data.remote.youtube

import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.recommendation.CandidateProvenance
import com.mood.app.domain.recommendation.TrackContext
import com.mood.app.domain.recommendation.TrackContextExtractor
import com.mood.app.domain.repository.RelatedTrackBundle
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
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
    suspend fun getAlbumDetail(albumId: String, albumTitle: String, artistName: String): AlbumDetail? = null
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

    private data class SearchCacheKey(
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

    @Suppress("UNCHECKED_CAST")
    private fun <T> getCachedPage0Search(key: SearchCacheKey): T? = synchronized(cacheLock) {
        val entry = page0SearchCache[key] ?: return@synchronized null
        val ageMs = System.currentTimeMillis() - entry.cachedAtMs
        if (ageMs in 0L..SEARCH_CACHE_TTL_MS) {
            entry.value as? T
        } else {
            page0SearchCache.remove(key)
            null
        }
    }

    private fun putCachedPage0Search(key: SearchCacheKey, value: Any) = synchronized(cacheLock) {
        page0SearchCache[key] = TimedCacheEntry(value = value, cachedAtMs = System.currentTimeMillis())
    }

    private fun getCachedRelated(key: String): RelatedTrackBundle? = synchronized(cacheLock) {
        val entry = relatedTracksCache[key] ?: return@synchronized null
        val ageMs = System.currentTimeMillis() - entry.cachedAtMs
        if (ageMs in 0L..RELATED_CACHE_TTL_MS) {
            entry.value
        } else {
            relatedTracksCache.remove(key)
            null
        }
    }

    private fun putCachedRelated(key: String, bundle: RelatedTrackBundle) = synchronized(cacheLock) {
        relatedTracksCache[key] = TimedCacheEntry(value = bundle, cachedAtMs = System.currentTimeMillis())
    }

    private fun sliceRelatedBundle(bundle: RelatedTrackBundle, limit: Int): RelatedTrackBundle {
        val tracks = bundle.tracks.take(limit)
        val allowedIds = tracks.mapTo(HashSet(tracks.size)) { it.id }
        return RelatedTrackBundle(
            tracks = tracks,
            provenance = bundle.provenance.filterKeys { it in allowedIds },
            sourceRank = bundle.sourceRank.filterKeys { it in allowedIds },
        )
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

    override suspend fun getSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.length < 2) return@withContext emptyList()
        runCatching {
            initializer.ensureInitialized()
            ServiceList.YouTube.suggestionExtractor
                .suggestionList(cleanQuery)
                .orEmpty()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(MAX_SUGGESTIONS)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyList())
    }

    override suspend fun searchTracksPaged(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): PagedResult<Track> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        val sanitized = TrackVisibilityPolicy.sanitizeSearchQueryForRemote(trimmed)
        val combinedQuery = listOfNotNull(
            sanitized.takeIf { it.isNotEmpty() },
            mood?.label?.lowercase(),
        ).joinToString(" ")
        if (combinedQuery.isBlank()) return@withContext PagedResult(emptyList(), hasNextPage = false)

        val cacheKey = SearchCacheKey(
            normalizedQuery = combinedQuery.lowercase(Locale.ROOT),
            mood = mood,
            filter = CACHE_FILTER_TRACKS,
        )
        if (page == 0) {
            getCachedPage0Search<PagedResult<Track>>(cacheKey)?.let { cached ->
                return@withContext cached
            }
        }

        val rememberedFilter = if (page > 0) getActiveFilter(combinedQuery) else null
        if (rememberedFilter != null) {
            return@withContext executeTrackSearchPaged(
                query = combinedQuery,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        // When query expresses cover/live/acoustic/indie intent, run MUSIC_SONGS and VIDEOS in parallel.
        val parallelVideoBlend = page == 0 && hasParallelVideoBlendIntent(trimmed)
        val (musicSongs, videoSongs) = if (parallelVideoBlend) {
            coroutineScope {
                val songsDeferred = async {
                    executeTrackSearchPaged(
                        query = combinedQuery,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                        page = page,
                        pageSize = pageSize,
                    )
                }
                val videosDeferred = async {
                    runCatching {
                        executeTrackSearchPaged(
                            query = combinedQuery,
                            filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
                            page = page,
                            pageSize = pageSize,
                        )
                    }.onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }.getOrDefault(PagedResult(emptyList(), hasNextPage = false))
                }
                songsDeferred.await() to videosDeferred.await()
            }
        } else {
            val songs = executeTrackSearchPaged(
                query = combinedQuery,
                filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                page = page,
                pageSize = pageSize,
            )

            // When the user explicitly searches for a specific cover/live artist (e.g. "all i ask bruno mars",
            // "terlalu cinta afgan") or regional indie song that has < 3 full-intent matches in studio
            // MUSIC_SONGS, automatically blend VIDEOS so those non-official/live versions are discoverable!
            val fullIntentInSongs = TrackVisibilityPolicy.countFullIntentMatches(
                query = sanitized.ifBlank { combinedQuery },
                candidates = songs.items,
            )
            if (songs.items.isNotEmpty() && fullIntentInSongs >= MIN_FULL_INTENT_SONGS_BEFORE_VIDEO_BLEND) {
                putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
                if (page == 0) {
                    putCachedPage0Search(cacheKey, songs)
                }
                return@withContext songs
            }

            val videos = runCatching {
                executeTrackSearchPaged(
                    query = combinedQuery,
                    filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
                    page = page,
                    pageSize = pageSize,
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(PagedResult(emptyList(), hasNextPage = false))
            songs to videos
        }

        if (musicSongs.items.isEmpty()) {
            if (videoSongs.items.isNotEmpty()) {
                putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.VIDEOS)
            }
            if (page == 0 && videoSongs.items.isNotEmpty()) {
                putCachedPage0Search(cacheKey, videoSongs)
            }
            return@withContext videoSongs
        }

        // Blend official MUSIC_SONGS + VIDEOS (deduped by videoId), keeping MUSIC_SONGS nextPage
        // token whenever available so pagination never loses licensed songs continuation.
        val merged = LinkedHashMap<String, Track>(musicSongs.items.size + videoSongs.items.size)
        musicSongs.items.forEach { merged.putIfAbsent(it.id, it) }
        videoSongs.items.forEach { merged.putIfAbsent(it.id, it) }
        val nextFilter = when {
            musicSongs.hasNextPage -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            videoSongs.hasNextPage -> YoutubeSearchQueryHandlerFactory.VIDEOS
            else -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
        }
        putActiveFilter(combinedQuery, nextFilter)
        val result = PagedResult(
            items = merged.values.toList(),
            hasNextPage = musicSongs.hasNextPage || videoSongs.hasNextPage,
        )
        if (page == 0 && result.items.isNotEmpty()) {
            putCachedPage0Search(cacheKey, result)
        }
        result
    }

    override suspend fun searchTracksByLyrics(
        lyricSnippet: String,
        limit: Int,
    ): List<Track> = withContext(Dispatchers.IO) {
        val cleaned = LyricSnippetMatcher.cleanLyricQuery(lyricSnippet)
        if (cleaned.isBlank()) return@withContext emptyList()
        val safeLimit = limit.coerceAtLeast(1)

        val cacheKey = SearchCacheKey(
            normalizedQuery = cleaned.lowercase(Locale.ROOT),
            mood = null,
            filter = CACHE_FILTER_LYRICS,
        )
        getCachedPage0Search<List<Track>>(cacheKey)?.let { cached ->
            return@withContext cached.take(safeLimit)
        }

        // Run Query A ("<snippet> lyrics") and Query B ("<snippet>") in parallel on MUSIC_SONGS.
        val (resultA, resultB) = coroutineScope {
            val deferredA = async {
                runCatching {
                    executeTrackSearchPaged(
                        query = "$cleaned lyrics",
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                        page = 0,
                        pageSize = safeLimit,
                    ).items
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
            }
            val deferredB = async {
                runCatching {
                    executeTrackSearchPaged(
                        query = cleaned,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                        page = 0,
                        pageSize = safeLimit,
                    ).items
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
            }
            deferredA.await() to deferredB.await()
        }

        if (resultA.isFailure && resultB.isFailure) {
            throw resultA.exceptionOrNull() ?: resultB.exceptionOrNull()!!
        }

        val songsA = resultA.getOrDefault(emptyList())
        val songsB = resultB.getOrDefault(emptyList())

        // If MUSIC_SONGS yielded fewer than 6 official tracks, supplement with Query C on VIDEOS.
        val initialOfficialCount = (songsA + songsB).distinctBy { it.id }.count { it.isOfficialMusic }
        val videosC = if (initialOfficialCount < MIN_OFFICIAL_LYRIC_TRACKS_BEFORE_VIDEO_FALLBACK) {
            withTimeoutOrNull(LYRIC_VIDEO_FALLBACK_TIMEOUT_MS) {
                runCatching {
                    executeTrackSearchPaged(
                        query = "$cleaned lirik",
                        filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
                        page = 0,
                        pageSize = safeLimit,
                        filterQualityMusic = true,
                    ).items
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(emptyList())
            }.orEmpty()
        } else {
            emptyList()
        }

        // Smart Fan-to-Official Upgrade: replace up to 2 top non-official lyric videos with their Official Art Track.
        val upgradedVideosC = upgradeFanLyricVideosToOfficial(
            existingTracks = songsA + songsB,
            videoCandidates = videosC,
        )

        // Interleave Query A and Query B to keep top semantic lyric hits from both queries near the top,
        // then append upgraded Query C candidates.
        val combined = buildList(songsA.size + songsB.size + upgradedVideosC.size) {
            val maxPairSize = maxOf(songsA.size, songsB.size)
            for (index in 0 until maxPairSize) {
                if (index < songsA.size) add(songsA[index])
                if (index < songsB.size) add(songsB[index])
            }
            addAll(upgradedVideosC)
        }

        val deduped = deduplicateLyricCandidatesPreferringOfficial(combined)

        // Preserve semantic lyric rank order while prioritizing Official channels;
        // intentionally bypass title-based computeQueryIntentTier.
        val ranked = deduped.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Track>> { it.value.isOfficialMusic }
                    .thenByDescending { it.value.channelTrustTier.priorityRank }
                    .thenBy { it.index },
            )
            .map { it.value }

        if (ranked.isNotEmpty()) {
            putCachedPage0Search(cacheKey, ranked)
        }
        ranked.take(safeLimit)
    }

    private suspend fun upgradeFanLyricVideosToOfficial(
        existingTracks: List<Track>,
        videoCandidates: List<Track>,
    ): List<Track> {
        if (videoCandidates.isEmpty()) return emptyList()

        val officialCoreKeys = (existingTracks + videoCandidates)
            .filter { it.isOfficialMusic }
            .mapTo(HashSet()) { lyricCoreDedupKey(it) }

        val seenUpgradeCores = HashSet<String>()
        val upgradeTargets = buildList {
            for (candidate in videoCandidates) {
                if (size >= MAX_FAN_UPGRADE_LOOKUPS) break
                if (candidate.isOfficialMusic) continue
                val coreKey = lyricCoreDedupKey(candidate)
                if (coreKey in officialCoreKeys || !seenUpgradeCores.add(coreKey)) continue
                val parsed = extractOfficialUpgradeQuery(candidate) ?: continue
                add(Triple(candidate, parsed.first, parsed.second))
            }
        }
        if (upgradeTargets.isEmpty()) return videoCandidates

        val replacements = ConcurrentHashMap<String, Track>()
        withTimeoutOrNull(FAN_TO_OFFICIAL_UPGRADE_TIMEOUT_MS) {
            coroutineScope {
                upgradeTargets.map { (fanTrack, cleanTitle, cleanArtist) ->
                    async {
                        val lookupTracks = runCatching {
                            executeTrackSearchPaged(
                                query = "$cleanTitle $cleanArtist",
                                filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                                page = 0,
                                pageSize = FAN_UPGRADE_LOOKUP_PAGE_SIZE,
                            ).items
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }.getOrDefault(emptyList())

                        val expectedCore = CoreSongTitleDeduplicator.compactCoreKey(
                            CoreSongTitleDeduplicator.extractCoreSongTitle(cleanTitle, cleanArtist),
                        )
                        val fanCore = lyricCoreDedupKey(fanTrack)
                        val officialMatch = lookupTracks
                            .filter { candidate ->
                                candidate.isOfficialMusic &&
                                    isCompatibleUpgradeCore(
                                        candidateCore = lyricCoreDedupKey(candidate),
                                        expectedCore = expectedCore,
                                        fallbackFanCore = fanCore,
                                    )
                            }
                            .maxByOrNull { it.channelTrustTier.priorityRank }

                        if (officialMatch != null) {
                            replacements[fanTrack.id] = officialMatch
                        }
                    }
                }.awaitAll()
            }
        }

        if (replacements.isEmpty()) return videoCandidates
        return videoCandidates.map { candidate -> replacements[candidate.id] ?: candidate }
    }

    private fun extractOfficialUpgradeQuery(track: Track): Pair<String, String>? {
        val (dashTitle, dashArtist) = LrcParser.cleanTrackQuery(track.title, "")
        if (dashTitle.isNotBlank() && dashArtist.isNotBlank() &&
            !dashTitle.equals(dashArtist, ignoreCase = true)
        ) {
            return dashTitle to dashArtist
        }

        val (cleanTitle, cleanArtist) = LrcParser.cleanTrackQuery(track.title, track.artistName)
        if (cleanTitle.isNotBlank() &&
            cleanArtist.isNotBlank() &&
            !cleanTitle.equals(cleanArtist, ignoreCase = true) &&
            !FAN_LYRIC_CHANNEL_REGEX.containsMatchIn(cleanArtist)
        ) {
            return cleanTitle to cleanArtist
        }
        return null
    }

    private fun isCompatibleUpgradeCore(
        candidateCore: String,
        expectedCore: String,
        fallbackFanCore: String,
    ): Boolean {
        if (candidateCore.isBlank()) return false
        val targets = listOf(expectedCore, fallbackFanCore).filter { it.isNotBlank() }
        return targets.any { target ->
            candidateCore == target ||
                (minOf(candidateCore.length, target.length) >= 4 &&
                    (candidateCore.contains(target) || target.contains(candidateCore)))
        }
    }

    private fun deduplicateLyricCandidatesPreferringOfficial(tracks: List<Track>): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val chosen = ArrayList<Track>(tracks.size)
        val indexByCoreKey = HashMap<String, Int>(tracks.size)
        val seenIds = HashSet<String>(tracks.size)

        for (track in tracks) {
            if (!seenIds.add(track.id)) continue
            val coreKey = lyricCoreDedupKey(track)
            val existingIndex = indexByCoreKey[coreKey]
            if (existingIndex == null) {
                indexByCoreKey[coreKey] = chosen.size
                chosen.add(track)
            } else {
                val existing = chosen[existingIndex]
                val incomingIsBetter =
                    (track.isOfficialMusic && !existing.isOfficialMusic) ||
                        (track.channelTrustTier.priorityRank > existing.channelTrustTier.priorityRank)
                if (incomingIsBetter) {
                    chosen[existingIndex] = track
                }
            }
        }
        return chosen
    }

    private fun lyricCoreDedupKey(track: Track): String {
        val core = CoreSongTitleDeduplicator.extractCoreSongTitle(track)
        return CoreSongTitleDeduplicator.compactCoreKey(core).ifBlank { track.id }
    }

    override suspend fun searchPlaylists(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): List<Playlist> = searchPlaylistsPaged(query, mood, page, pageSize).items

    override suspend fun searchPlaylistsPaged(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): PagedResult<Playlist> = withContext(Dispatchers.IO) {
        val combinedQuery = listOfNotNull(
            query.trim().takeIf { it.isNotEmpty() },
            mood?.label?.lowercase(),
        ).joinToString(" ")
        if (combinedQuery.isBlank()) return@withContext PagedResult(emptyList(), hasNextPage = false)

        val searchCacheKey = SearchCacheKey(
            normalizedQuery = combinedQuery.lowercase(Locale.ROOT),
            mood = mood,
            filter = CACHE_FILTER_PLAYLISTS,
        )
        if (page == 0) {
            getCachedPage0Search<PagedResult<Playlist>>(searchCacheKey)?.let { cached ->
                return@withContext cached
            }
        }

        val filterCacheKey = "pl:$combinedQuery"
        val rememberedFilter = if (page > 0) getActiveFilter(filterCacheKey) else null
        if (rememberedFilter != null) {
            return@withContext executePlaylistSearchPaged(
                query = combinedQuery,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        val musicPlaylists = executePlaylistSearchPaged(
            query = combinedQuery,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS,
            page = page,
            pageSize = pageSize,
        )
        if (musicPlaylists.items.isNotEmpty()) {
            putActiveFilter(filterCacheKey, YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS)
            if (page == 0) {
                putCachedPage0Search(searchCacheKey, musicPlaylists)
            }
            return@withContext musicPlaylists
        }

        val fallback = executePlaylistSearchPaged(
            query = combinedQuery,
            filter = YoutubeSearchQueryHandlerFactory.PLAYLISTS,
            page = page,
            pageSize = pageSize,
        )
        if (fallback.items.isNotEmpty()) {
            putActiveFilter(filterCacheKey, YoutubeSearchQueryHandlerFactory.PLAYLISTS)
            if (page == 0) {
                putCachedPage0Search(searchCacheKey, fallback)
            }
        }
        fallback
    }

    override suspend fun searchArtists(
        query: String,
        page: Int,
        pageSize: Int,
    ): List<ArtistSummary> = searchArtistsPaged(query, page, pageSize).items

    override suspend fun searchArtistsPaged(
        query: String,
        page: Int,
        pageSize: Int,
    ): PagedResult<ArtistSummary> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext PagedResult(emptyList(), hasNextPage = false)

        val searchCacheKey = SearchCacheKey(
            normalizedQuery = trimmed.lowercase(Locale.ROOT),
            mood = null,
            filter = CACHE_FILTER_ARTISTS,
        )
        if (page == 0) {
            getCachedPage0Search<PagedResult<ArtistSummary>>(searchCacheKey)?.let { cached ->
                return@withContext cached
            }
        }

        val filterCacheKey = "ar:$trimmed"
        val rememberedFilter = if (page > 0) getActiveFilter(filterCacheKey) else null
        if (rememberedFilter != null) {
            return@withContext executeArtistSearchPaged(
                query = trimmed,
                filter = rememberedFilter,
                page = page,
                pageSize = pageSize,
            )
        }

        val musicArtists = executeArtistSearchPaged(
            query = trimmed,
            filter = YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS,
            page = page,
            pageSize = pageSize,
        )
        if (musicArtists.items.isNotEmpty()) {
            putActiveFilter(filterCacheKey, YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS)
            if (page == 0) {
                putCachedPage0Search(searchCacheKey, musicArtists)
            }
            return@withContext musicArtists
        }

        val fallbackChannels = executeArtistSearchPaged(
            query = trimmed,
            filter = YoutubeSearchQueryHandlerFactory.CHANNELS,
            page = page,
            pageSize = pageSize,
        )
        if (fallbackChannels.items.isNotEmpty()) {
            putActiveFilter(filterCacheKey, YoutubeSearchQueryHandlerFactory.CHANNELS)
            if (page == 0) {
                putCachedPage0Search(searchCacheKey, fallbackChannels)
            }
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
    ): List<Track> = getRelatedTrackBundle(
        track = track,
        tasteSeedTracks = emptyList(),
        limit = limit,
    ).tracks

    override suspend fun getRelatedTrackBundle(
        track: Track,
        tasteSeedTracks: List<Track>,
        limit: Int,
    ): RelatedTrackBundle = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceAtLeast(1)
        initializer.ensureInitialized()

        val seedContext = TrackContextExtractor.extract(track)
        val tasteKey = tasteSeedTracks.take(2).joinToString(",") { it.id }
        val relatedCacheKey = "${track.id}|$seedContext|$tasteKey"
        getCachedRelated(relatedCacheKey)?.let { cached ->
            if (cached.tracks.isNotEmpty()) {
                return@withContext sliceRelatedBundle(cached, safeLimit)
            }
        }

        val combined = LinkedHashMap<String, Track>()
        val provenance = LinkedHashMap<String, CandidateProvenance>()
        val sourceRank = LinkedHashMap<String, Int>()

        fun recordCandidates(items: List<Track>, source: CandidateProvenance) {
            var rank = 0
            for (candidate in items) {
                if (candidate.id == track.id || !YouTubeMapper.isQualityMusicTrack(candidate)) continue
                if (combined.putIfAbsent(candidate.id, candidate) == null) {
                    provenance[candidate.id] = source
                    sourceRank[candidate.id] = rank
                }
                rank++
            }
        }

        // Source 1 (Primary): YouTube Music Song Radio (RDAMVM{videoId}) — lean AutoMix playlist
        // preserving honest channel trust classification via YOUTUBE_PLAYLIST.
        val radioTracks = if (track.isLocalDeviceTrack) {
            emptyList()
        } else {
            val videoId = YouTubeMapper.extractYouTubeVideoId(track.streamUrl) ?: track.id
            if (videoId.isBlank()) {
                emptyList()
            } else {
                withTimeoutOrNull(RADIO_MIX_TIMEOUT_MS) {
                    runCatching {
                        val radioUrl = YouTubeMapper.canonicalRadioPlaylistUrl(videoId)
                        PlaylistInfo.getInfo(ServiceList.YouTube, radioUrl)
                            .relatedItems
                            .filterIsInstance<StreamInfoItem>()
                            .mapNotNull { item ->
                                YouTubeMapper.toTrack(
                                    item = item,
                                    catalogSource = TrackCatalogSource.YOUTUBE_PLAYLIST,
                                )
                            }
                    }.onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }
        recordCandidates(radioTracks, CandidateProvenance.RADIO_MIX)
        val validRadioCount = combined.size

        // Source 2: Zero-cost cached StreamInfo relatedItems. Only fetch the watch page HTML
        // if RDAMVM produced fewer than 8 quality tracks AND cache is empty.
        val relatedFromStream = if (track.isLocalDeviceTrack) {
            emptyList()
        } else {
            val cachedRelated = audioStreamResolver.getCachedRelatedTracks(track.id).orEmpty()
            if (cachedRelated.isNotEmpty()) {
                cachedRelated
            } else if (validRadioCount < MIN_RADIO_TRACKS_TO_SKIP_WATCH_FETCH) {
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
            } else {
                emptyList()
            }
        }
        recordCandidates(relatedFromStream, CandidateProvenance.DIRECT_RELATED)

        // Source 3: Taste Bridge (A+B+C -> D) or contextual official MUSIC_SONGS query — ONLY
        // when Radio + Direct Related have not filled the requested candidate pool.
        if (combined.size < safeLimit) {
            val enrichmentQuery = buildTasteBridgeEnrichmentQuery(
                seedTrack = track,
                seedContext = seedContext,
                tasteSeedTracks = tasteSeedTracks,
            )
            val contextualResults = withTimeoutOrNull(SECONDARY_ENRICHMENT_TIMEOUT_MS) {
                runCatching {
                    executeTrackSearchPaged(
                        query = enrichmentQuery,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                        page = 0,
                        pageSize = (safeLimit - combined.size).coerceAtLeast(10),
                        filterQualityMusic = true,
                    ).items
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(emptyList())
            }.orEmpty()
            recordCandidates(contextualResults, CandidateProvenance.CONTEXTUAL_SEARCH)
        }

        // Source 4: 2-Hop Graph Expansion — strictly gated to < 10 official tracks to eliminate
        // wasteful background watch-page HTML fetches during normal sessions.
        val seedArtistLower = track.artistName.lowercase(Locale.ROOT).trim()
        val hopPool = relatedFromStream.ifEmpty { radioTracks }
        val hopSeed = hopPool.firstOrNull { candidate ->
            candidate.id != track.id &&
                !candidate.isLocalDeviceTrack &&
                candidate.isOfficialMusic &&
                candidate.artistName.lowercase(Locale.ROOT).trim() != seedArtistLower &&
                YouTubeMapper.isQualityMusicTrack(candidate)
        } ?: hopPool.firstOrNull { candidate ->
            candidate.id != track.id &&
                !candidate.isLocalDeviceTrack &&
                candidate.artistName.lowercase(Locale.ROOT).trim() != seedArtistLower &&
                YouTubeMapper.isQualityMusicTrack(candidate)
        }
        if (hopSeed != null && combined.values.count { it.isOfficialMusic } < MIN_OFFICIAL_TRACKS_BEFORE_HOP2) {
            val hopCandidates = audioStreamResolver.getCachedRelatedTracks(hopSeed.id)
                ?: withTimeoutOrNull(SECONDARY_ENRICHMENT_TIMEOUT_MS) {
                    runCatching {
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
                }.orEmpty()
            recordCandidates(hopCandidates.take(10), CandidateProvenance.HOP2_RELATED)
        }

        val fullBundle = RelatedTrackBundle(
            tracks = combined.values.toList(),
            provenance = provenance.toMap(),
            sourceRank = sourceRank.toMap(),
        )
        if (fullBundle.tracks.isNotEmpty()) {
            putCachedRelated(relatedCacheKey, fullBundle)
        }
        sliceRelatedBundle(fullBundle, safeLimit)
    }

    override suspend fun getTrackById(trackId: String): Track? = withContext(Dispatchers.IO) {
        val cleaned = trackId.trim()
        if (cleaned.isBlank() || cleaned.startsWith(Track.LOCAL_TRACK_ID_PREFIX)) return@withContext null
        initializer.ensureInitialized()
        val watchUrl = YouTubeMapper.canonicalWatchUrl(cleaned)
        val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
        YouTubeMapper.toTrackFromStreamInfo(videoId = cleaned, info = info)
    }

    override suspend fun getArtistDetail(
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

    override suspend fun getAlbumDetail(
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
    ): List<Playlist> = executePlaylistSearchPaged(query, filter, page, pageSize).items

    private fun executePlaylistSearchPaged(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
    ): PagedResult<Playlist> {
        val (items, hasNextPage) = fetchSearchPageItems(query = query, filter = filter, page = page)
        val mapped = items.asSequence()
            .filterIsInstance<PlaylistInfoItem>()
            .mapNotNull { item -> YouTubeMapper.toPlaylist(item) }
            .distinctBy { it.id }
            .take(pageSize.coerceAtLeast(1))
            .toList()
        return PagedResult(items = mapped, hasNextPage = hasNextPage)
    }

    private fun executeArtistSearchPaged(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
    ): PagedResult<ArtistSummary> {
        val (items, hasNextPage) = fetchSearchPageItems(query = query, filter = filter, page = page)
        val mapped = items.asSequence()
            .filterIsInstance<ChannelInfoItem>()
            .mapNotNull { item -> YouTubeMapper.toArtistSummary(item) }
            .distinctBy { it.id }
            .take(pageSize.coerceAtLeast(1))
            .toList()
        return PagedResult(items = mapped, hasNextPage = hasNextPage)
    }

    private fun hasParallelVideoBlendIntent(query: String): Boolean {
        if (query.isBlank()) return false
        if (CoreSongTitleDeduplicator.detectVersionBucket(query) != CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO) {
            return true
        }
        return PARALLEL_VIDEO_INTENT_REGEX.containsMatchIn(query)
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

    internal companion object {
        private const val TRENDING_MUSIC_QUERY = "lagu hits pop indonesia barat terpopuler 2025 2026"
        private const val CURATED_PLAYLIST_QUERY = "playlist lagu pop hits indonesia akustik santai"
        private const val MIN_FULL_INTENT_SONGS_BEFORE_VIDEO_BLEND = 3
        private const val MAX_PAGINATION_CACHE_ENTRIES = 64
        private const val MAX_SEARCH_CACHE_ENTRIES = 64
        private const val MAX_RELATED_CACHE_ENTRIES = 64
        private const val MAX_SUGGESTIONS = 8
        private const val SEARCH_CACHE_TTL_MS = 5L * 60L * 1000L
        private const val RELATED_CACHE_TTL_MS = 20L * 60L * 1000L
        private const val RADIO_MIX_TIMEOUT_MS = 3_000L
        private const val SECONDARY_ENRICHMENT_TIMEOUT_MS = 2_500L
        private const val MIN_RADIO_TRACKS_TO_SKIP_WATCH_FETCH = 8
        private const val MIN_OFFICIAL_TRACKS_BEFORE_HOP2 = 10
        private const val CACHE_FILTER_TRACKS = "TRACKS"
        private const val CACHE_FILTER_LYRICS = "LYRICS"
        private const val CACHE_FILTER_PLAYLISTS = "PLAYLISTS"
        private const val CACHE_FILTER_ARTISTS = "ARTISTS"
        private const val MIN_OFFICIAL_LYRIC_TRACKS_BEFORE_VIDEO_FALLBACK = 6
        private const val LYRIC_VIDEO_FALLBACK_TIMEOUT_MS = 2_500L
        private const val FAN_TO_OFFICIAL_UPGRADE_TIMEOUT_MS = 1_800L
        private const val MAX_FAN_UPGRADE_LOOKUPS = 2
        private const val FAN_UPGRADE_LOOKUP_PAGE_SIZE = 5
        private val FAN_LYRIC_CHANNEL_REGEX = Regex(
            pattern = "\\b(lirik|lyrics?|karaoke|musik\\s+lirik|lagu\\s+lirik|channel|tv|audio)\\b",
            option = RegexOption.IGNORE_CASE,
        )
        private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
        private val YEAR_REGEX = Regex("\\b(19\\d{2}|20\\d{2})\\b")
        private val PARALLEL_VIDEO_INTENT_REGEX = Regex(
            pattern = "\\b(cover|indie|daerah|koplo|fancam|karaoke|mashup|live|akustik|acoustic|" +
                "remix|sped\\s*up|slowed|nightcore|unplugged|session|concert|konser)\\b",
            option = RegexOption.IGNORE_CASE,
        )

        private fun cleanArtistForQuery(rawArtist: String): String {
            val cleaned = rawArtist.replace(TOPIC_SUFFIX_REGEX, "").trim()
            if (cleaned.isBlank()) return ""
            val lower = cleaned.lowercase(Locale.ROOT)
            if (lower == "unknown artist" || lower == "various artists" || lower == "unknown") {
                return ""
            }
            return cleaned
        }

        internal fun buildTasteBridgeEnrichmentQuery(
            seedTrack: Track,
            seedContext: TrackContext,
            tasteSeedTracks: List<Track>,
        ): String {
            val cleanSeedArtist = cleanArtistForQuery(seedTrack.artistName)
            val compatibleTasteArtist = tasteSeedTracks.asSequence()
                .filter { it.id != seedTrack.id }
                .mapNotNull { tasteSeed ->
                    val artist = cleanArtistForQuery(tasteSeed.artistName)
                    if (artist.isBlank() || artist.equals(cleanSeedArtist, ignoreCase = true)) {
                        return@mapNotNull null
                    }
                    val tasteContext = TrackContextExtractor.extract(tasteSeed)
                    val languageCompatible = TrackContextExtractor.languageAffinityScore(
                        seedContext.language,
                        tasteContext.language,
                    ) >= 0.0
                    val vibeCompatible =
                        seedContext.primaryVibe == null ||
                            tasteContext.primaryVibe == null ||
                            TrackContextExtractor.vibeAffinityScore(seedContext, tasteContext) >= 0.0
                    if (languageCompatible && vibeCompatible) artist else null
                }
                .firstOrNull()

            if (!compatibleTasteArtist.isNullOrBlank() && cleanSeedArtist.isNotBlank()) {
                return "$compatibleTasteArtist $cleanSeedArtist"
            }

            val contextualQuery = TrackContextExtractor.buildContextualDiscoveryQuery(seedTrack, seedContext).trim()
            val isBareGenericQuery = contextualQuery.equals("popular songs hits", ignoreCase = true) ||
                contextualQuery.equals("popular songs pop hits", ignoreCase = true)
            if (!isBareGenericQuery && contextualQuery.isNotBlank()) {
                return contextualQuery
            }
            return when {
                cleanSeedArtist.isNotBlank() -> "$cleanSeedArtist similar songs"
                seedTrack.title.isNotBlank() -> "${seedTrack.title.trim()} similar songs"
                else -> "indie pop acoustic hits"
            }
        }
    }
}
