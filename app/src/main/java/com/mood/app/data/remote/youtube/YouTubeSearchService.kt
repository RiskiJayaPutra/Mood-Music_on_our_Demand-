package com.mood.app.data.remote.youtube

import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.LyricRomanizer
import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.policy.DomainTextNormalizer
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.recommendation.PeerHitTrack
import com.mood.app.data.remote.youtube.NewPipeYouTubeMusicClient.PaginationKey
import com.mood.app.data.remote.youtube.NewPipeYouTubeMusicClient.SearchCacheKey
import com.mood.app.data.remote.youtube.YouTubeCatalogService.cleanArtistLookupName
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
    private const val MIN_OFFICIAL_FULL_INTENT_BEFORE_VIDEO_BLEND = 1
    private const val POPULARITY_ENRICH_TIMEOUT_MS = 850L
    private const val DEEZER_ARTIST_SEARCH_TIMEOUT_MS = 1_200L
    private const val MAX_SUGGESTIONS = 8
    private val SUGGESTION_JUNK_REGEX = Regex(
        pattern = "\\b(karaoke|reaction|tutorial|chord(\\s+gitar)?|guitar\\s+lesson|piano\\s+tutorial|" +
            "breakbeat|jedag\\s*jedug|koplo\\s+remix|dj\\s+remix|dj\\s+slow|dj\\s+viral|" +
            "sped\\s*up|speed\\s*up|slowed|nightcore|8d\\s*audio|bass\\s+boosted|" +
            "full\\s+album|1\\s*hour|2\\s*hour|3\\s*hour|\\d+\\s*jam|concert|konser|fancam|ringtone|" +
            "minus\\s*one|instrumen(tal)?|instrumental\\s+cover|rock\\s+cover|piano\\s+cover|" +
            "x\\s+arabic|x\\s+shayad|arabic\\s+version|tiktok(\\s+version)?|" +
            "lirik\\s+dan\\s+terjemahan|terjemahan|" +
            "bakery|recipe|resep|pudding|vinyl|merch|unboxing|review)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val SUGGESTION_LYRIC_TAIL_REGEX = Regex(
        pattern = "\\s+\\b(lyrics?|lirik(\\s+lagu)?|cover|piano|live|playlist|songs)\\b$",
        option = RegexOption.IGNORE_CASE,
    )
    private val NON_LATIN_FOREIGN_SUGGESTION_REGEX = Regex(
        "[\\u0600-\\u06FF\\u0900-\\u097F\\u0400-\\u04FF]",
    )
    private const val CACHE_FILTER_TRACKS = "TRACKS"
    private const val CACHE_FILTER_LYRICS = "LYRICS"
    private const val CACHE_FILTER_PLAYLISTS = "PLAYLISTS"
    private const val CACHE_FILTER_ARTISTS = "ARTISTS"
    private const val LYRIC_VIDEO_FALLBACK_TIMEOUT_MS = 2_500L
    private const val FAN_TO_OFFICIAL_UPGRADE_TIMEOUT_MS = 2_200L
    private const val MAX_FAN_UPGRADE_LOOKUPS = 4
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
    private val ARTIST_COUNT_REGEX = Regex(
        pattern = "(\\d+(?:[.,]\\d+)?)\\s*([KMB])?(?:\\s*(?:subscribers?|penggemar|fans?|listeners?))?",
        option = RegexOption.IGNORE_CASE,
    )
    private val INDONESIAN_LYRIC_MARKERS = setOf(
        "aku", "kamu", "kita", "yang", "tidak", "bisa", "hati", "cinta", "jalan", "tak",
        "ku", "kau", "sudah", "harus", "selalu", "pernah", "sendiri", "rasa", "rindu",
        "sampai", "kembali", "kenapa", "jangan", "bukan", "hanya", "bila", "saat",
        "dalam", "kini", "masih", "tetap", "luka", "air", "mata", "mimpi", "takut",
        "dirimu", "hatiku", "kukira", "bersama",
    )
    private val JAPANESE_ROMAJI_MARKERS = setOf(
        "wa", "wo", "ni", "ga", "tte", "nda", "kimi", "boku", "watashi", "kokoro",
        "itsumo", "dareka", "anata", "sekai", "hikari", "namida", "yume", "sora",
        "mirai", "arigatou", "sayonara", "sayounara", "daisuki", "aisuru",
        "kitto", "zutto", "motto", "dakedo", "dakara", "nani", "doko", "doushite",
        "onegai", "gomen", "kono", "sono", "ano", "kara", "made",
    )
    private val KOREAN_ROMAJI_MARKERS = setOf(
        "sarang", "saranghae", "saranghaeyo", "neomu", "geudae", "naega", "bogo", "sipeo",
        "mianhae", "gajima", "annyeong", "oneul", "neoreul",
    )
    private val STRONG_ROMAJI_MARKERS = JAPANESE_ROMAJI_MARKERS + KOREAN_ROMAJI_MARKERS
    private val WEAK_ROMAJI_PARTICLES = setOf(
        "no", "de", "mo", "yo", "ne", "te", "ta",
    )

    suspend fun NewPipeYouTubeMusicClient.performGetSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.length < 2) return@withContext emptyList()
        val raw = runCatching {
            initializer.ensureInitialized()
            ServiceList.YouTube.suggestionExtractor
                .suggestionList(cleanQuery)
                .orEmpty()
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyList())
        filterCleanMusicSuggestions(query = cleanQuery, rawSuggestions = raw)
    }

    /**
     * Filters out raw YouTube web junk from autocomplete (karaoke, reactions, Arabic/Hindi mashups
     * when user typed Latin, breakbeat/nightcore/sped-up/full-album noise, and redundant lyric/cover tails).
     */
    internal fun filterCleanMusicSuggestions(
        query: String,
        rawSuggestions: List<String>,
        limit: Int = MAX_SUGGESTIONS,
    ): List<String> {
        val queryHasForeignScript = NON_LATIN_FOREIGN_SUGGESTION_REGEX.containsMatchIn(query)
        val queryExplicitlyWantsJunk = SUGGESTION_JUNK_REGEX.containsMatchIn(query)
        val seen = HashSet<String>()
        val cleaned = ArrayList<String>(limit)

        for (raw in rawSuggestions) {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) continue
            if (!queryHasForeignScript && NON_LATIN_FOREIGN_SUGGESTION_REGEX.containsMatchIn(trimmed)) {
                continue
            }
            if (!queryExplicitlyWantsJunk && SUGGESTION_JUNK_REGEX.containsMatchIn(trimmed)) {
                continue
            }
            val stripped = if (!queryExplicitlyWantsJunk && !hasParallelVideoBlendIntent(query)) {
                trimmed.replace(SUGGESTION_LYRIC_TAIL_REGEX, "").trim()
            } else {
                trimmed
            }
            if (stripped.length < 2) continue
            val key = stripped.lowercase(Locale.ROOT)
            if (seen.add(key)) {
                cleaned += stripped
                if (cleaned.size >= limit) break
            }
        }
        return cleaned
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
        val queryWordCount = sanitized.split(Regex("\\s+")).count { it.isNotBlank() }
        val shouldEnrichPopularity = page == 0 && mood == null && queryWordCount in 1..6

        val (musicSongs, videoSongs, popularityHits) = if (parallelVideoBlend) {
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
                val hitsDeferred = async {
                    if (shouldEnrichPopularity) {
                        fetchPopularityHints(sanitizedQuery = sanitized, queryWordCount = queryWordCount)
                    } else {
                        emptyList()
                    }
                }
                Triple(songsDeferred.await(), videosDeferred.await(), hitsDeferred.await())
            }
        } else {
            val (songs, hits) = coroutineScope {
                val songsDeferred = async {
                    executeTrackSearchPaged(
                        query = combinedQuery,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                        page = page,
                        pageSize = maxOf(pageSize, if (page == 0) 20 else pageSize),
                    )
                }
                val hitsDeferred = async {
                    if (shouldEnrichPopularity) {
                        fetchPopularityHints(sanitizedQuery = sanitized, queryWordCount = queryWordCount)
                    } else {
                        emptyList()
                    }
                }
                songsDeferred.await() to hitsDeferred.await()
            }

            // Skip unnecessary VIDEOS blending whenever MUSIC_SONGS already has >= 1 Official
            // full-intent match (cuts latency by ~2-4s and stops fan covers/lyric videos/ads
            // from flooding single-song queries like "hati hati dijalan" or "night chan").
            // Cross-artist cover queries like "all i ask bruno mars" have 0 Official full-intent
            // matches in MUSIC_SONGS, so they STILL blend VIDEOS cleanly!
            val officialFullIntentInSongs = TrackVisibilityPolicy.countOfficialFullIntentMatches(
                query = sanitized.ifBlank { combinedQuery },
                candidates = songs.items,
            )
            if (songs.items.isNotEmpty() && officialFullIntentInSongs >= MIN_OFFICIAL_FULL_INTENT_BEFORE_VIDEO_BLEND) {
                val enrichedSongs = songs.copy(items = applyPopularityHints(songs.items, hits))
                putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
                if (page == 0) {
                    putCachedPage0Search(cacheKey, enrichedSongs)
                }
                return@withContext enrichedSongs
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
            Triple(songs, videos, hits)
        }

        if (musicSongs.items.isEmpty()) {
            val enrichedVideos = videoSongs.copy(items = applyPopularityHints(videoSongs.items, popularityHits))
            if (enrichedVideos.items.isNotEmpty()) {
                putActiveFilter(combinedQuery, YoutubeSearchQueryHandlerFactory.VIDEOS)
            }
            if (page == 0 && enrichedVideos.items.isNotEmpty()) {
                putCachedPage0Search(cacheKey, enrichedVideos)
            }
            return@withContext enrichedVideos
        }

        // Blend official MUSIC_SONGS + VIDEOS (deduped by videoId), keeping MUSIC_SONGS nextPage
        // token whenever available so pagination never loses licensed songs continuation.
        val merged = LinkedHashMap<String, Track>(musicSongs.items.size + videoSongs.items.size)
        applyPopularityHints(musicSongs.items, popularityHits).forEach { merged.putIfAbsent(it.id, it) }
        applyPopularityHints(videoSongs.items, popularityHits).forEach { merged.putIfAbsent(it.id, it) }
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

    private suspend fun NewPipeYouTubeMusicClient.fetchPopularityHints(
        sanitizedQuery: String,
        queryWordCount: Int,
    ): List<PeerHitTrack> = coroutineScope {
        val trackHintsDeferred = async {
            withTimeoutOrNull(POPULARITY_ENRICH_TIMEOUT_MS) {
                runCatching { musicGraphEnricher.searchTrackPopularityHints(sanitizedQuery, limit = 15) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
            }.orEmpty()
        }
        val artistHintsDeferred = if (queryWordCount <= 3) {
            async {
                withTimeoutOrNull(POPULARITY_ENRICH_TIMEOUT_MS) {
                    runCatching { musicGraphEnricher.getArtistTopHits(sanitizedQuery, limit = 15) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                }.orEmpty()
            }
        } else {
            null
        }
        val trackHints = trackHintsDeferred.await()
        val artistHints = artistHintsDeferred?.await().orEmpty()
        if (artistHints.isEmpty()) trackHints else trackHints + artistHints
    }

    private data class IndexedPopularityHint(
        val artistNorm: String,
        val artistCompact: String,
        val popularityRank: Int,
    )

    internal fun applyPopularityHints(
        tracks: List<Track>,
        topHits: List<PeerHitTrack>,
    ): List<Track> {
        if (tracks.isEmpty() || topHits.isEmpty()) return tracks
        val rankByTitleAndArtist = HashMap<String, Int>(topHits.size * 2)
        val rankByCompactTitleAndArtist = HashMap<String, Int>(topHits.size * 2)
        val hintsByTitle = HashMap<String, MutableList<IndexedPopularityHint>>(topHits.size * 2)
        val hintsByCompactTitle = HashMap<String, MutableList<IndexedPopularityHint>>(topHits.size * 2)

        for (hit in topHits) {
            if (hit.popularityRank <= 0) continue
            val coreTitle = CoreSongTitleDeduplicator.extractCoreSongTitle(hit.title, hit.artistName)
            if (coreTitle.isBlank()) continue
            val compactTitle = coreTitle.replace(" ", "")
            val normArtist = CoreSongTitleDeduplicator.normalizeArtist(hit.artistName)
            val compactArtist = normArtist.replace(" ", "")

            if (normArtist.isNotBlank()) {
                val exactKey = "$coreTitle|$normArtist"
                rankByTitleAndArtist[exactKey] = maxOf(rankByTitleAndArtist[exactKey] ?: 0, hit.popularityRank)
                val compactKey = "$compactTitle|$compactArtist"
                rankByCompactTitleAndArtist[compactKey] = maxOf(rankByCompactTitleAndArtist[compactKey] ?: 0, hit.popularityRank)
            }
            val indexed = IndexedPopularityHint(
                artistNorm = normArtist,
                artistCompact = compactArtist,
                popularityRank = hit.popularityRank,
            )
            hintsByTitle.getOrPut(coreTitle) { ArrayList() }.add(indexed)
            if (compactTitle.length >= 4) {
                hintsByCompactTitle.getOrPut(compactTitle) { ArrayList() }.add(indexed)
            }
        }
        if (hintsByTitle.isEmpty()) return tracks

        return tracks.map { track ->
            val core = CoreSongTitleDeduplicator.extractCoreSongTitle(track)
            if (core.isBlank()) return@map track
            val compactCore = core.replace(" ", "")
            val artist = CoreSongTitleDeduplicator.normalizeArtist(track.artistName)
            val compactArtist = artist.replace(" ", "")
            val channelNorm = CoreSongTitleDeduplicator.normalizeArtist(track.channelName)

            val directRank = rankByTitleAndArtist["$core|$artist"]
                ?: rankByCompactTitleAndArtist["$compactCore|$compactArtist"]

            val matchedRank = directRank ?: run {
                val candidates = hintsByTitle[core].orEmpty() +
                    if (compactCore.length >= 4) hintsByCompactTitle[compactCore].orEmpty() else emptyList()
                candidates
                    .filter { hint ->
                        isCompatiblePopularityArtist(
                            trackArtistNorm = artist,
                            trackArtistCompact = compactArtist,
                            trackChannelNorm = channelNorm,
                            trackIsOfficial = track.isOfficialMusic,
                            hitArtistNorm = hint.artistNorm,
                            hitArtistCompact = hint.artistCompact,
                        )
                    }
                    .maxOfOrNull { it.popularityRank }
            }

            if (matchedRank != null && matchedRank > track.externalPopularityRank) {
                track.copy(externalPopularityRank = matchedRank)
            } else {
                track
            }
        }
    }

    private fun isCompatiblePopularityArtist(
        trackArtistNorm: String,
        trackArtistCompact: String,
        trackChannelNorm: String,
        trackIsOfficial: Boolean,
        hitArtistNorm: String,
        hitArtistCompact: String,
    ): Boolean {
        if (hitArtistNorm.isBlank()) return trackIsOfficial
        if (trackArtistNorm.isBlank() && trackChannelNorm.isBlank()) return false
        if (trackArtistNorm == hitArtistNorm || trackArtistCompact == hitArtistCompact) return true
        val trackTokens = trackArtistNorm.split(" ").filter { it.isNotBlank() }.toSet()
        val hitTokens = hitArtistNorm.split(" ").filter { it.isNotBlank() }.toSet()
        if (hitTokens.isNotEmpty() && trackTokens.containsAll(hitTokens)) return true
        if (trackTokens.isNotEmpty() && hitTokens.containsAll(trackTokens)) return true
        if (minOf(trackArtistNorm.length, hitArtistNorm.length) >= 3 &&
            (trackArtistNorm.contains(hitArtistNorm) || hitArtistNorm.contains(trackArtistNorm))
        ) {
            return true
        }
        if (minOf(trackArtistCompact.length, hitArtistCompact.length) >= 4 &&
            (trackArtistCompact.contains(hitArtistCompact) || hitArtistCompact.contains(trackArtistCompact))
        ) {
            return true
        }
        if (trackChannelNorm.isNotBlank() &&
            minOf(trackChannelNorm.length, hitArtistNorm.length) >= 3 &&
            (trackChannelNorm == hitArtistNorm ||
                trackChannelNorm.contains(hitArtistNorm) ||
                hitArtistNorm.contains(trackChannelNorm))
        ) {
            return true
        }
        return false
    }

    private data class LyricSearchParallelResult(
        val resultA: Result<List<Track>>,
        val resultB: Result<List<Track>>,
        val resultC: Result<List<Track>>,
        val resultD: Result<List<Track>>,
    )

    internal fun isLikelyJapaneseRomaji(cleaned: String): Boolean {
        val trimmed = cleaned.trim()
        if (trimmed.length < 4 || LyricRomanizer.containsNonLatinScript(trimmed)) return false
        val tokens = DomainTextNormalizer.normalizeBasic(trimmed)
            .split(" ")
            .filter { it.isNotBlank() }
        if (tokens.size < 2) return false
        if (tokens.any { it in INDONESIAN_LYRIC_MARKERS || it in KOREAN_ROMAJI_MARKERS }) {
            return false
        }
        val strongJpCount = tokens.count { it in JAPANESE_ROMAJI_MARKERS }
        val weakJpCount = tokens.count { it in WEAK_ROMAJI_PARTICLES }
        if (strongJpCount < 1 && weakJpCount < 2) return false
        val hiragana = LyricRomanizer.romajiToHiragana(trimmed)
        return hiragana.length >= 4 && LyricRomanizer.isPureHiragana(hiragana)
    }

    internal fun buildAdaptiveLyricVideoQuery(cleaned: String): String {
        val trimmed = cleaned.trim()
        if (trimmed.isBlank()) return ""
        val tokens = DomainTextNormalizer.normalizeBasic(trimmed)
            .split(" ")
            .filter { it.isNotBlank() }
        if (tokens.any { it in INDONESIAN_LYRIC_MARKERS }) {
            return "$trimmed lirik"
        }
        val strongRomajiCount = tokens.count { it in STRONG_ROMAJI_MARKERS }
        val weakRomajiCount = tokens.count { it in WEAK_ROMAJI_PARTICLES }
        if (strongRomajiCount >= 1 || weakRomajiCount >= 2) {
            return "$trimmed lyrics romaji"
        }
        return "$trimmed lyrics"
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

        val adaptiveVideoQuery = buildAdaptiveLyricVideoQuery(cleaned)
        val hiraganaQuery = if (isLikelyJapaneseRomaji(cleaned)) {
            LyricRomanizer.romajiToHiragana(cleaned).takeIf { it.length >= 4 }
        } else {
            null
        }

        // Run Query A ("<snippet> lyrics" on MUSIC_SONGS), Query B ("<snippet>" on MUSIC_SONGS),
        // Query C (adaptive "<snippet> lirik/lyrics romaji/lyrics" on VIDEOS), and optional
        // Query D (Japanese Hiragana converted from Romaji on MUSIC_SONGS) in parallel.
        val (resultA, resultB, resultC, resultD) = coroutineScope {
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
            val deferredC = async {
                withTimeoutOrNull(LYRIC_VIDEO_FALLBACK_TIMEOUT_MS) {
                    runCatching {
                        executeTrackSearchPaged(
                            query = adaptiveVideoQuery,
                            filter = YoutubeSearchQueryHandlerFactory.VIDEOS,
                            page = 0,
                            pageSize = safeLimit,
                            filterQualityMusic = true,
                        ).items
                    }.onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }
                } ?: Result.success(emptyList())
            }
            val deferredD = async {
                if (hiraganaQuery != null) {
                    withTimeoutOrNull(LYRIC_VIDEO_FALLBACK_TIMEOUT_MS) {
                        runCatching {
                            executeTrackSearchPaged(
                                query = hiraganaQuery,
                                filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                                page = 0,
                                pageSize = safeLimit,
                            ).items
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }
                    } ?: Result.success(emptyList())
                } else {
                    Result.success(emptyList())
                }
            }
            LyricSearchParallelResult(
                resultA = deferredA.await(),
                resultB = deferredB.await(),
                resultC = deferredC.await(),
                resultD = deferredD.await(),
            )
        }

        val songsA = resultA.getOrDefault(emptyList())
        val songsB = resultB.getOrDefault(emptyList())
        val videosC = resultC.getOrDefault(emptyList())
        val songsD = resultD.getOrDefault(emptyList())

        if (resultA.isFailure && resultB.isFailure && videosC.isEmpty() && songsD.isEmpty()) {
            throw resultA.exceptionOrNull() ?: resultB.exceptionOrNull()!!
        }

        // Smart Fan-to-Official Upgrade: replace up to 4 top non-official lyric videos with their Official Art Track.
        val upgradedVideosC = upgradeFanLyricVideosToOfficial(
            existingTracks = songsA + songsB + songsD,
            videoCandidates = videosC,
        )

        // Round-robin interleave A, B, Hiragana D, and upgraded C so native Japanese listings
        // and upgraded official tracks immediately reach the top candidates for Stage 3 confirmation.
        val combined = buildList(songsA.size + songsB.size + songsD.size + upgradedVideosC.size) {
            val maxSize = maxOf(songsA.size, songsB.size, songsD.size, upgradedVideosC.size)
            for (index in 0 until maxSize) {
                if (index < songsA.size) add(songsA[index])
                if (index < songsB.size) add(songsB[index])
                if (index < songsD.size) add(songsD[index])
                if (index < upgradedVideosC.size) add(upgradedVideosC[index])
            }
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

        if (page > 0) {
            return@withContext executeArtistSearchPaged(
                query = trimmed,
                filter = YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS,
                page = page,
                pageSize = pageSize,
            )
        }

        // Page 0: run YouTube MUSIC_ARTISTS (with CHANNELS fallback if empty) and Deezer artist
        // search in parallel, then merge, deduplicate, rank, and prune irrelevant noise.
        val (ytOutcome, deezerArtists) = coroutineScope {
            val ytDeferred = async {
                var ytError: Throwable? = null
                val musicArtists = runCatching {
                    executeArtistSearchPaged(
                        query = trimmed,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS,
                        page = 0,
                        pageSize = pageSize,
                    )
                }.onFailure {
                    if (it is CancellationException) throw it
                    ytError = it
                }.getOrDefault(PagedResult(emptyList(), hasNextPage = false))

                if (musicArtists.items.isNotEmpty()) {
                    Triple(musicArtists, YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS, null)
                } else {
                    val fallbackChannels = runCatching {
                        executeArtistSearchPaged(
                            query = trimmed,
                            filter = YoutubeSearchQueryHandlerFactory.CHANNELS,
                            page = 0,
                            pageSize = pageSize,
                        )
                    }.onFailure {
                        if (it is CancellationException) throw it
                        if (ytError == null) ytError = it
                    }.getOrDefault(PagedResult(emptyList(), hasNextPage = false))
                    Triple(fallbackChannels, YoutubeSearchQueryHandlerFactory.CHANNELS, ytError)
                }
            }
            val deezerDeferred = async {
                withTimeoutOrNull(DEEZER_ARTIST_SEARCH_TIMEOUT_MS) {
                    runCatching { musicGraphEnricher.searchArtists(trimmed, limit = 10) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                }.orEmpty()
            }
            ytDeferred.await() to deezerDeferred.await()
        }

        val (ytResult, usedFilter, ytFailure) = ytOutcome
        if (ytResult.items.isEmpty() && deezerArtists.isEmpty() && ytFailure != null) {
            throw ytFailure
        }
        val mergedItems = mergeAndRankArtists(
            query = trimmed,
            ytArtists = ytResult.items,
            deezerArtists = deezerArtists,
            limit = pageSize.coerceAtLeast(1),
        )
        val mergedResult = PagedResult(
            items = mergedItems,
            hasNextPage = ytResult.hasNextPage,
        )
        if (ytResult.items.isNotEmpty()) {
            putActiveFilter(filterCacheKey, usedFilter)
        }
        if (mergedResult.items.isNotEmpty()) {
            putCachedPage0Search(searchCacheKey, mergedResult)
        }
        mergedResult
    }

    private data class MergedArtistEntry(
        val summary: ArtistSummary,
        val popularity: Long,
        val originalIndex: Int,
        val matchTier: Int,
        val isTopYoutubeResult: Boolean = false,
    ) {
        val effectiveSortTier: Int
            get() = if (matchTier == 1 && isTopYoutubeResult && popularity >= 100_000L) 2 else matchTier
    }

    internal fun mergeAndRankArtists(
        query: String,
        ytArtists: List<ArtistSummary>,
        deezerArtists: List<ArtistSummary>,
        limit: Int = 20,
    ): List<ArtistSummary> {
        if (ytArtists.isEmpty() && deezerArtists.isEmpty()) return emptyList()
        val normQuery = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(query))
        val compactQuery = normQuery.replace(" ", "")
        val queryTokens = normQuery.split(" ").filter { it.isNotBlank() }

        val mergedByKey = LinkedHashMap<String, MergedArtistEntry>(ytArtists.size + deezerArtists.size)
        var orderCounter = 0

        ytArtists.forEachIndexed { ytIndex, artist ->
            val key = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(artist.name))
            if (key.isBlank() || key in mergedByKey) return@forEachIndexed
            mergedByKey[key] = MergedArtistEntry(
                summary = artist,
                popularity = parseArtistPopularityCount(artist.subtitle),
                originalIndex = orderCounter++,
                matchTier = computeArtistMatchTier(
                    normQuery = normQuery,
                    compactQuery = compactQuery,
                    queryTokens = queryTokens,
                    normArtist = key,
                ),
                isTopYoutubeResult = ytIndex == 0,
            )
        }

        for (artist in deezerArtists) {
            val key = DomainTextNormalizer.normalizeArtist(cleanArtistLookupName(artist.name))
            if (key.isBlank()) continue
            val deezerPop = parseArtistPopularityCount(artist.subtitle)
            val existing = mergedByKey[key]
            if (existing != null) {
                val mergedArtwork = existing.summary.artworkUrl?.takeIf { it.isNotBlank() }
                    ?: artist.artworkUrl?.takeIf { it.isNotBlank() }
                val mergedSubtitle = if (existing.popularity > 0L) {
                    existing.summary.subtitle
                } else {
                    artist.subtitle?.takeIf { deezerPop > 0L } ?: existing.summary.subtitle
                }
                mergedByKey[key] = existing.copy(
                    summary = existing.summary.copy(
                        artworkUrl = mergedArtwork,
                        subtitle = mergedSubtitle,
                    ),
                    popularity = maxOf(existing.popularity, deezerPop),
                )
            } else {
                mergedByKey[key] = MergedArtistEntry(
                    summary = artist,
                    popularity = deezerPop,
                    originalIndex = orderCounter++,
                    matchTier = computeArtistMatchTier(
                        normQuery = normQuery,
                        compactQuery = compactQuery,
                        queryTokens = queryTokens,
                        normArtist = key,
                    ),
                )
            }
        }

        val allEntries = mergedByKey.values.toList()
        val hasStrongMatches = allEntries.any { it.matchTier >= 1 }
        val filtered = if (hasStrongMatches) {
            allEntries.filter { it.matchTier >= 1 }
        } else {
            allEntries
        }

        return filtered
            .sortedWith(
                compareByDescending<MergedArtistEntry> { it.effectiveSortTier }
                    .thenByDescending { it.popularity }
                    .thenBy { it.originalIndex },
            )
            .map { it.summary }
            .take(limit.coerceAtLeast(1))
    }

    internal fun parseArtistPopularityCount(subtitle: String?): Long {
        val text = subtitle?.trim().orEmpty()
        if (text.isBlank()) return 0L
        val match = ARTIST_COUNT_REGEX.find(text) ?: return 0L
        val numberStr = match.groupValues[1].replace(',', '.')
        val base = numberStr.toDoubleOrNull() ?: return 0L
        val multiplier = when (match.groupValues[2].uppercase(Locale.ROOT)) {
            "B" -> 1_000_000_000.0
            "M" -> 1_000_000.0
            "K" -> 1_000.0
            else -> 1.0
        }
        return (base * multiplier).toLong().coerceAtLeast(0L)
    }

    private fun computeArtistMatchTier(
        normQuery: String,
        compactQuery: String,
        queryTokens: List<String>,
        normArtist: String,
    ): Int {
        if (normQuery.isBlank() || normArtist.isBlank()) return 0
        val compactArtist = normArtist.replace(" ", "")
        if (normArtist == normQuery || compactArtist == compactQuery) return 3

        val artistTokens = normArtist.split(" ").filter { it.isNotBlank() }
        if (normArtist.startsWith(normQuery) ||
            compactArtist.startsWith(compactQuery) ||
            (queryTokens.size >= 2 &&
                artistTokens.isNotEmpty() &&
                artistTokens.first().startsWith(queryTokens.first()) &&
                queryTokens.all { qt -> artistTokens.any { at -> at.startsWith(qt) } })
        ) {
            return 2
        }

        if (normArtist.contains(normQuery) ||
            normQuery.contains(normArtist) ||
            (minOf(compactArtist.length, compactQuery.length) >= 4 &&
                (compactArtist.contains(compactQuery) || compactQuery.contains(compactArtist))) ||
            (compactQuery.length >= 4 && compactArtist.length >= 4 &&
                DomainTextNormalizer.isWithinEditDistanceOne(compactQuery, compactArtist)) ||
            (queryTokens.isNotEmpty() && queryTokens.all { qt ->
                artistTokens.any { at ->
                    at == qt ||
                        (qt.length >= 3 && at.startsWith(qt)) ||
                        (qt.length >= 4 && at.length >= 4 && DomainTextNormalizer.isWithinEditDistanceOne(qt, at))
                }
            })
        ) {
            return 1
        }
        return 0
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