package com.mood.app.data.remote.youtube

import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.data.remote.youtube.NewPipeYouTubeMusicClient.PaginationKey
import com.mood.app.data.remote.youtube.NewPipeYouTubeMusicClient.SearchCacheKey
import com.mood.app.data.remote.youtube.YouTubeCatalogService.mapFilterToCatalogSource
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Search & lyric-lookup extraction service extracted from [NewPipeYouTubeMusicClient].
 */
internal object YouTubeSearchService {
    private const val MIN_FULL_INTENT_SONGS_BEFORE_VIDEO_BLEND = 3
    private const val MAX_SUGGESTIONS = 8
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
    private val PARALLEL_VIDEO_INTENT_REGEX = Regex(
        pattern = "\\b(cover|indie|daerah|koplo|fancam|karaoke|mashup|live|akustik|acoustic|" +
            "remix|sped\\s*up|slowed|nightcore|unplugged|session|concert|konser)\\b",
        option = RegexOption.IGNORE_CASE,
    )

    suspend fun NewPipeYouTubeMusicClient.performGetSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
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

    suspend fun NewPipeYouTubeMusicClient.performSearchTracksPaged(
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

    suspend fun NewPipeYouTubeMusicClient.performSearchTracksByLyrics(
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

    private suspend fun NewPipeYouTubeMusicClient.upgradeFanLyricVideosToOfficial(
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

    suspend fun NewPipeYouTubeMusicClient.performSearchPlaylists(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): List<Playlist> = searchPlaylistsPaged(query, mood, page, pageSize).items

    suspend fun NewPipeYouTubeMusicClient.performSearchPlaylistsPaged(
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

    suspend fun NewPipeYouTubeMusicClient.performSearchArtists(
        query: String,
        page: Int,
        pageSize: Int,
    ): List<ArtistSummary> = searchArtistsPaged(query, page, pageSize).items

    suspend fun NewPipeYouTubeMusicClient.performSearchArtistsPaged(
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


    internal fun NewPipeYouTubeMusicClient.executeTrackSearchPaged(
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

    internal fun NewPipeYouTubeMusicClient.executePlaylistSearch(
        query: String,
        filter: String,
        page: Int,
        pageSize: Int,
    ): List<Playlist> = executePlaylistSearchPaged(query, filter, page, pageSize).items

    internal fun NewPipeYouTubeMusicClient.executePlaylistSearchPaged(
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

    internal fun NewPipeYouTubeMusicClient.executeArtistSearchPaged(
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

    internal fun NewPipeYouTubeMusicClient.fetchSearchPageItems(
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

}