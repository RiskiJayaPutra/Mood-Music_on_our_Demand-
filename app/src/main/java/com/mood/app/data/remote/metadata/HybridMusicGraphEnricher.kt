package com.mood.app.data.remote.metadata

import com.mood.app.data.remote.awaitCancellableResponse
import com.mood.app.data.remote.youtube.YouTubeRadioService
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.recommendation.EnrichedTrackMetadata
import com.mood.app.domain.recommendation.MusicGraphEnricher
import com.mood.app.domain.recommendation.PeerHitTrack
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Zero-API-key, bounded-latency music graph enricher combining:
 * 1. iTunes Search API (`primaryGenreName` + exact `releaseYear`),
 * 2. Deezer Public Artist Graph (`/search/artist` + `/artist/{id}/related`) for real
 *    collaborative-filtering peer artists & multi-artist taste intersections, and
 * 3. Deezer Artist Top Tracks (`/artist/{id}/top`) for genuine global streaming popularity
 *    (`rank` 0..1,000,000) so Search and Next prioritize iconic signature hits over album filler.
 */
@Singleton
class HybridMusicGraphEnricher internal constructor(
    okHttpClient: OkHttpClient,
    private val json: Json,
    private val itunesBaseUrl: String,
    private val deezerBaseUrl: String,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : MusicGraphEnricher {

    @Inject
    constructor(
        okHttpClient: OkHttpClient,
        json: Json,
    ) : this(
        okHttpClient = okHttpClient,
        json = json,
        itunesBaseUrl = DEFAULT_ITUNES_BASE_URL,
        deezerBaseUrl = DEFAULT_DEEZER_BASE_URL,
    )

    private val fastClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private data class CachedEntry<T>(
        val value: T,
        val expiresAtMs: Long,
    )

    private data class DeezerArtistRef(
        val id: Long,
        val name: String,
        val avatarUrl: String? = null,
        val nbFan: Long? = null,
    )

    private data class CachedArtistGraph(
        val artistId: Long,
        val related: List<DeezerArtistRef>,
    )

    private val cacheLock = Any()
    private val trackMetadataCache = object : LinkedHashMap<String, CachedEntry<TrackInfoMatch>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedEntry<TrackInfoMatch>>?,
        ): Boolean = size > MAX_TRACK_CACHE_ENTRIES
    }
    private val artistIdCache = object : LinkedHashMap<String, CachedEntry<DeezerArtistRef>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedEntry<DeezerArtistRef>>?,
        ): Boolean = size > MAX_ARTIST_CACHE_ENTRIES
    }
    private val relatedGraphCache = object : LinkedHashMap<String, CachedEntry<CachedArtistGraph>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedEntry<CachedArtistGraph>>?,
        ): Boolean = size > MAX_ARTIST_CACHE_ENTRIES
    }
    private val artistTopHitsCache = object : LinkedHashMap<Long, CachedEntry<List<PeerHitTrack>>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Long, CachedEntry<List<PeerHitTrack>>>?,
        ): Boolean = size > MAX_TOP_HITS_CACHE_ENTRIES
    }
    private val trackSearchHintsCache = object : LinkedHashMap<String, CachedEntry<List<PeerHitTrack>>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedEntry<List<PeerHitTrack>>>?,
        ): Boolean = size > MAX_TRACK_SEARCH_CACHE_ENTRIES
    }
    private val artistSearchCache = object : LinkedHashMap<String, CachedEntry<List<ArtistSummary>>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedEntry<List<ArtistSummary>>>?,
        ): Boolean = size > MAX_ARTIST_SEARCH_CACHE_ENTRIES
    }

    override suspend fun enrichTrack(track: Track): EnrichedTrackMetadata = withContext(Dispatchers.IO) {
        val cleanArtist = YouTubeRadioService.extractCandidateArtistForQuery(track).trim()
        val cleanTitle = CoreSongTitleDeduplicator.extractCoreSongTitle(track).ifBlank { track.title }.trim()
        if (cleanArtist.isBlank() && cleanTitle.isBlank()) {
            return@withContext EnrichedTrackMetadata()
        }

        val trackCacheKey = "${cleanTitle.lowercase(Locale.ROOT)}|${cleanArtist.lowercase(Locale.ROOT)}"
        val artistCacheKey = normalizeForMatch(cleanArtist)

        val cachedTrackInfo = getCachedTrackInfo(trackCacheKey)
        val cachedGraph = if (artistCacheKey.isNotBlank()) getCachedArtistGraph(artistCacheKey) else null

        if (cachedTrackInfo != null && (artistCacheKey.isBlank() || cachedGraph != null)) {
            return@withContext EnrichedTrackMetadata(
                primaryGenre = cachedTrackInfo.primaryGenre ?: track.primaryGenre,
                releaseYear = cachedTrackInfo.releaseYear ?: track.releaseYear,
                relatedArtists = cachedGraph?.related?.map { it.name }.orEmpty(),
            )
        }

        val (trackInfo, relatedGraph) = coroutineScope {
            val itunesDeferred = async {
                if (cachedTrackInfo != null) {
                    cachedTrackInfo
                } else {
                    withTimeoutOrNull(OVERALL_ENRICH_TIMEOUT_MS) {
                        fetchItunesTrackInfo(cleanTitle = cleanTitle, cleanArtist = cleanArtist)
                    }?.also { fetched ->
                        putCachedTrackInfo(trackCacheKey, fetched)
                    } ?: TrackInfoMatch()
                }
            }
            val deezerDeferred = async {
                if (cachedGraph != null) {
                    cachedGraph
                } else if (artistCacheKey.isBlank()) {
                    null
                } else {
                    withTimeoutOrNull(OVERALL_ENRICH_TIMEOUT_MS) {
                        fetchDeezerArtistGraph(cleanArtist = cleanArtist)
                    }
                }
            }
            itunesDeferred.await() to deezerDeferred.await()
        }

        EnrichedTrackMetadata(
            primaryGenre = trackInfo.primaryGenre ?: track.primaryGenre,
            releaseYear = trackInfo.releaseYear ?: track.releaseYear,
            relatedArtists = relatedGraph?.related?.map { it.name }.orEmpty(),
        )
    }

    override suspend fun getArtistTopHits(
        artistName: String,
        limit: Int,
    ): List<PeerHitTrack> = withContext(Dispatchers.IO) {
        val cleanArtist = artistName.trim()
        if (cleanArtist.length < 2 || limit <= 0) return@withContext emptyList()
        val ref = withTimeoutOrNull(TOP_HITS_TIMEOUT_MS) {
            resolveDeezerArtistRef(cleanArtist)
        } ?: return@withContext emptyList()

        val hits = withTimeoutOrNull(TOP_HITS_TIMEOUT_MS) {
            fetchDeezerArtistTopHits(artistId = ref.id, fallbackArtistName = ref.name)
        }.orEmpty()
        hits.take(limit)
    }

    override suspend fun searchTrackPopularityHints(
        query: String,
        limit: Int,
    ): List<PeerHitTrack> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.length < 2 || limit <= 0) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, DEEZER_MAX_TRACK_SEARCH_LIMIT)
        val normQuery = normalizeForMatch(cleanQuery)
        if (normQuery.isBlank()) return@withContext emptyList()

        val cacheKey = "$normQuery|$safeLimit"
        getCachedTrackSearchHints(cacheKey)?.let { return@withContext it }

        val hints = withTimeoutOrNull(SEARCH_TRACK_HINTS_TIMEOUT_MS) {
            val encodedQuery = encodeQuery(cleanQuery)
            val url = "${deezerBaseUrl.trimEnd('/')}/search/track?q=$encodedQuery&limit=$safeLimit"
            val body = executeGet(url) ?: return@withTimeoutOrNull null
            val parsed = runCatching { json.decodeFromString<DeezerTopTracksResponse>(body) }
                .getOrNull()
                ?: return@withTimeoutOrNull null

            val seen = HashSet<String>()
            parsed.data
                .filter { item ->
                    val title = item.title?.trim().orEmpty()
                    val duration = item.duration ?: 0
                    title.isNotBlank() && (duration == 0 || duration in 45..900)
                }
                .sortedByDescending { it.rank ?: 0 }
                .mapNotNull { item ->
                    val cleanTitle = item.title?.trim().orEmpty()
                    val artist = item.artist?.name?.trim().orEmpty()
                    val dedupKey = "${normalizeForMatch(cleanTitle)}|${normalizeForMatch(artist)}"
                    if (cleanTitle.isBlank() || !seen.add(dedupKey)) return@mapNotNull null
                    PeerHitTrack(
                        title = cleanTitle,
                        artistName = artist,
                        popularityRank = (item.rank ?: 0).coerceAtLeast(0),
                    )
                }
                .take(safeLimit)
        } ?: return@withContext emptyList()

        if (hints.isNotEmpty()) {
            putCachedTrackSearchHints(cacheKey, hints)
        }
        hints
    }

    override suspend fun searchArtists(
        query: String,
        limit: Int,
    ): List<ArtistSummary> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.length < 2 || limit <= 0) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, DEEZER_MAX_ARTIST_SEARCH_LIMIT)
        val normQuery = normalizeForMatch(cleanQuery)
        if (normQuery.isBlank()) return@withContext emptyList()

        val cacheKey = "$normQuery|$safeLimit"
        getCachedArtistSearch(cacheKey)?.let { return@withContext it }

        val artists = withTimeoutOrNull(ARTIST_SEARCH_TIMEOUT_MS) {
            val encodedQuery = encodeQuery(cleanQuery)
            val url = "${deezerBaseUrl.trimEnd('/')}/search/artist?q=$encodedQuery&limit=$safeLimit"
            val body = executeGet(url) ?: return@withTimeoutOrNull null
            val parsed = runCatching { json.decodeFromString<DeezerArtistSearchResponse>(body) }
                .getOrNull()
                ?: return@withTimeoutOrNull null

            val seen = HashSet<String>()
            parsed.data
                .mapNotNull { item ->
                    val cleanName = item.name?.trim().orEmpty()
                    if (item.id <= 0L || cleanName.isBlank()) return@mapNotNull null
                    val normName = normalizeForMatch(cleanName)
                    if (normName.isBlank() || !seen.add(normName)) return@mapNotNull null
                    val bestPictureUrl = selectBestDeezerPictureUrl(item)
                    if (getCachedArtistId(normName) == null) {
                        putCachedArtistId(
                            normName,
                            DeezerArtistRef(
                                id = item.id,
                                name = cleanName,
                                avatarUrl = bestPictureUrl,
                                nbFan = item.nbFan,
                            ),
                        )
                    }
                    ArtistSummary(
                        id = "$DEEZER_ARTIST_ID_PREFIX${item.id}",
                        name = cleanName,
                        subtitle = formatDeezerFanCount(item.nbFan),
                        artworkUrl = bestPictureUrl,
                    )
                }
                .take(safeLimit)
        } ?: return@withContext emptyList()

        if (artists.isNotEmpty()) {
            putCachedArtistSearch(cacheKey, artists)
        }
        artists
    }

    override suspend fun resolveArtistAvatarUrl(
        artistName: String,
    ): String? = withContext(Dispatchers.IO) {
        val cleanArtist = artistName.trim()
        if (cleanArtist.length < 2) return@withContext null
        val ref = withTimeoutOrNull(ARTIST_SEARCH_TIMEOUT_MS) {
            resolveDeezerArtistRef(cleanArtist)
        } ?: return@withContext null
        ref.avatarUrl?.takeIf { it.isNotBlank() }
    }

    override suspend fun getRelatedArtistSummaries(
        artistName: String,
        limit: Int,
    ): List<ArtistSummary> = withContext(Dispatchers.IO) {
        val cleanArtist = artistName.trim()
        if (cleanArtist.length < 2 || limit <= 0) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, MAX_RELATED_ARTISTS)
        val graph = withTimeoutOrNull(RELATED_ARTISTS_TIMEOUT_MS) {
            fetchDeezerArtistGraph(cleanArtist)
        } ?: return@withContext emptyList()

        graph.related
            .take(safeLimit)
            .map { ref ->
                ArtistSummary(
                    id = "$DEEZER_ARTIST_ID_PREFIX${ref.id}",
                    name = ref.name,
                    subtitle = formatDeezerFanCount(ref.nbFan),
                    artworkUrl = ref.avatarUrl,
                )
            }
    }

    override suspend fun discoverTasteIntersectionHits(
        seedArtist: String,
        tasteArtists: List<String>,
        rotationSalt: Long,
        maxHits: Int,
    ): List<PeerHitTrack> = withContext(Dispatchers.IO) {
        if (maxHits <= 0) return@withContext emptyList()
        val cleanSeed = seedArtist.trim()
        val normSeed = normalizeForMatch(cleanSeed)
        val distinctTasteArtists = tasteArtists
            .map { it.trim() }
            .filter { it.length >= 2 && normalizeForMatch(it) != normSeed }
            .distinctBy(::normalizeForMatch)
            .take(MAX_TASTE_INTERSECTION_SEEDS)

        if (cleanSeed.isBlank() && distinctTasteArtists.isEmpty()) {
            return@withContext emptyList()
        }

        // 1. Fetch collaborative related-artist graphs for active seed + up to 3 compatible taste artists in parallel
        val (seedGraph, tasteGraphs) = withTimeoutOrNull(INTERSECTION_GRAPH_TIMEOUT_MS) {
            coroutineScope {
                val seedDeferred = async {
                    if (cleanSeed.isNotBlank()) fetchDeezerArtistGraph(cleanSeed) else null
                }
                val tasteDeferreds = distinctTasteArtists.map { artist ->
                    async { fetchDeezerArtistGraph(artist) }
                }
                seedDeferred.await() to tasteDeferreds.awaitAll().filterNotNull()
            }
        } ?: return@withContext emptyList()

        // 2. Score peer artists: peers appearing in BOTH active seed's graph AND one or more of the
        //    user's favorite taste artists get a massive taste-intersection boost!
        val tasteArtistKeys = distinctTasteArtists.mapTo(HashSet()) { normalizeForMatch(it) }
        val peerRefsByKey = LinkedHashMap<String, DeezerArtistRef>()
        val peerScores = HashMap<String, Double>()
        val peerIntersectionFlags = HashMap<String, Boolean>()

        seedGraph?.related?.forEachIndexed { idx, ref ->
            val key = normalizeForMatch(ref.name)
            if (key.isBlank() || key == normSeed) return@forEachIndexed
            peerRefsByKey.putIfAbsent(key, ref)
            val rankDecay = (1.0 - idx * 0.04).coerceAtLeast(0.4)
            peerScores[key] = (peerScores[key] ?: 0.0) + (2.0 * rankDecay)
        }

        tasteGraphs.forEach { graph ->
            graph.related.forEachIndexed { idx, ref ->
                val key = normalizeForMatch(ref.name)
                if (key.isBlank() || key == normSeed) return@forEachIndexed
                peerRefsByKey.putIfAbsent(key, ref)
                val alreadyInSeedOrTaste = key in peerScores
                val rankDecay = (1.0 - idx * 0.04).coerceAtLeast(0.4)
                val bonus = if (alreadyInSeedOrTaste) 3.2 * rankDecay else 1.4 * rankDecay
                peerScores[key] = (peerScores[key] ?: 0.0) + bonus
                if (alreadyInSeedOrTaste || key !in tasteArtistKeys) {
                    peerIntersectionFlags[key] = true
                }
            }
        }

        if (peerRefsByKey.isEmpty()) return@withContext emptyList()

        // 3. Rotate through the top-ranked peer pool using rotationSalt so every listening wave
        //    discovers fresh adjacent artists rather than always repeating the exact same top 3!
        val rankedPeers = peerScores.entries
            .sortedByDescending { it.value }
            .mapNotNull { (key, _) -> peerRefsByKey[key]?.let { key to it } }
            .take(MAX_ROTATION_POOL_PEERS)

        val chosenPeers = selectRotatedPeers(
            rankedPeers = rankedPeers,
            count = MAX_INTERSECTION_PEER_FETCHES,
            rotationSalt = rotationSalt,
        )

        // 4. Fetch real popularity-ranked signature top hits for each chosen peer artist in parallel
        val peerHitLists = withTimeoutOrNull(INTERSECTION_HITS_TIMEOUT_MS) {
            coroutineScope {
                chosenPeers.map { (key, ref) ->
                    val isIntersection = peerIntersectionFlags[key] == true
                    async {
                        fetchDeezerArtistTopHits(artistId = ref.id, fallbackArtistName = ref.name)
                            .take(MAX_HITS_PER_PEER)
                            .map { hit -> hit.copy(isTasteIntersection = isIntersection) }
                    }
                }.awaitAll()
            }
        }.orEmpty()

        // Interleave across peers so each peer artist contributes its signature hit cleanly
        val interleaved = ArrayList<PeerHitTrack>(maxHits)
        val maxDepth = peerHitLists.maxOfOrNull { it.size } ?: 0
        for (depth in 0 until maxDepth) {
            for (list in peerHitLists) {
                if (depth < list.size) {
                    interleaved += list[depth]
                    if (interleaved.size >= maxHits) return@withContext interleaved
                }
            }
        }
        interleaved
    }

    private fun selectRotatedPeers(
        rankedPeers: List<Pair<String, DeezerArtistRef>>,
        count: Int,
        rotationSalt: Long,
    ): List<Pair<String, DeezerArtistRef>> {
        if (rankedPeers.size <= count) return rankedPeers
        val selected = ArrayList<Pair<String, DeezerArtistRef>>(count)
        // Always anchor #1 highest-affinity peer, then rotate through the remaining strong peers
        selected += rankedPeers.first()
        val tail = rankedPeers.drop(1)
        val offset = ((rotationSalt % tail.size) + tail.size).toInt() % tail.size
        for (i in 0 until (count - 1).coerceAtMost(tail.size)) {
            selected += tail[(offset + i) % tail.size]
        }
        return selected
    }

    private suspend fun fetchDeezerArtistGraph(cleanArtist: String): CachedArtistGraph? {
        val normSeedArtist = normalizeForMatch(cleanArtist)
        if (normSeedArtist.isBlank()) return null

        getCachedArtistGraph(normSeedArtist)?.let { return it }

        val matchedRef = resolveDeezerArtistRef(cleanArtist) ?: return null
        val relatedUrl = "${deezerBaseUrl.trimEnd('/')}/artist/${matchedRef.id}/related?limit=$MAX_RELATED_ARTISTS"
        val relatedBody = executeGet(relatedUrl) ?: return null
        val relatedParsed = runCatching { json.decodeFromString<DeezerArtistSearchResponse>(relatedBody) }
            .getOrNull()
            ?: return null

        val seen = HashSet<String>().apply { add(normSeedArtist) }
        val relatedRefs = relatedParsed.data
            .mapNotNull { item ->
                val name = item.name?.trim()?.takeIf { it.length >= 2 } ?: return@mapNotNull null
                if (item.id <= 0L) return@mapNotNull null
                val key = normalizeForMatch(name)
                if (key.isBlank() || !seen.add(key)) return@mapNotNull null
                val ref = DeezerArtistRef(
                    id = item.id,
                    name = name,
                    avatarUrl = selectBestDeezerPictureUrl(item),
                    nbFan = item.nbFan,
                )
                putCachedArtistId(key, ref)
                ref
            }
            .take(MAX_RELATED_ARTISTS)

        val graph = CachedArtistGraph(artistId = matchedRef.id, related = relatedRefs)
        if (relatedRefs.isNotEmpty()) {
            putCachedArtistGraph(normSeedArtist, graph)
        }
        return graph
    }

    private suspend fun resolveDeezerArtistRef(cleanArtist: String): DeezerArtistRef? {
        val normArtist = normalizeForMatch(cleanArtist)
        if (normArtist.isBlank()) return null

        getCachedArtistId(normArtist)?.let { return it }

        val encodedArtist = encodeQuery(cleanArtist)
        val searchUrl = "${deezerBaseUrl.trimEnd('/')}/search/artist?q=$encodedArtist&limit=5"
        val searchBody = executeGet(searchUrl) ?: return null
        val searchParsed = runCatching { json.decodeFromString<DeezerArtistSearchResponse>(searchBody) }
            .getOrNull()
            ?: return null

        val matchedArtist = searchParsed.data
            .filter { it.id > 0L && !it.name.isNullOrBlank() }
            .sortedWith(
                compareByDescending<DeezerArtistItem> { artist ->
                    val normCand = normalizeForMatch(artist.name.orEmpty())
                    when {
                        normCand == normArtist -> 100
                        normCand.startsWith(normArtist) || normArtist.startsWith(normCand) -> 60
                        normCand.contains(normArtist) || normArtist.contains(normCand) -> 40
                        else -> 0
                    }
                }
                    .thenByDescending { it.nbFan ?: 0L }
                    .thenByDescending { selectBestDeezerPictureUrl(it) != null },
            )
            .firstOrNull() ?: return null

        val matchedName = matchedArtist.name.orEmpty().trim()
        val matchedNorm = normalizeForMatch(matchedName)
        if (matchedNorm != normArtist &&
            !matchedNorm.contains(normArtist) &&
            !normArtist.contains(matchedNorm)
        ) {
            return null
        }

        val ref = DeezerArtistRef(
            id = matchedArtist.id,
            name = matchedName,
            avatarUrl = selectBestDeezerPictureUrl(matchedArtist),
            nbFan = matchedArtist.nbFan,
        )
        putCachedArtistId(normArtist, ref)
        return ref
    }

    private suspend fun fetchDeezerArtistTopHits(
        artistId: Long,
        fallbackArtistName: String,
    ): List<PeerHitTrack> {
        getCachedArtistTopHits(artistId)?.let { return it }

        val url = "${deezerBaseUrl.trimEnd('/')}/artist/$artistId/top?limit=$DEEZER_TOP_FETCH_LIMIT"
        val body = executeGet(url) ?: return emptyList()
        val parsed = runCatching { json.decodeFromString<DeezerTopTracksResponse>(body) }
            .getOrNull()
            ?: return emptyList()

        val seenTitles = HashSet<String>()
        val hits = parsed.data
            .filter { item ->
                val title = item.title?.trim().orEmpty()
                val duration = item.duration ?: 0
                title.isNotBlank() && (duration == 0 || duration in 60..600)
            }
            .sortedByDescending { it.rank ?: 0 }
            .mapNotNull { item ->
                val cleanTitle = item.title?.trim().orEmpty()
                val titleKey = normalizeForMatch(cleanTitle)
                if (titleKey.isBlank() || !seenTitles.add(titleKey)) return@mapNotNull null
                val artist = item.artist?.name?.trim()?.takeIf { it.isNotBlank() } ?: fallbackArtistName
                PeerHitTrack(
                    title = cleanTitle,
                    artistName = artist,
                    popularityRank = (item.rank ?: 0).coerceAtLeast(0),
                )
            }

        if (hits.isNotEmpty()) {
            putCachedArtistTopHits(artistId, hits)
        }
        return hits
    }

    private suspend fun fetchItunesTrackInfo(cleanTitle: String, cleanArtist: String): TrackInfoMatch? {
        val term = listOf(cleanTitle, cleanArtist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()
        if (term.isBlank()) return null

        val encodedTerm = encodeQuery(term)
        val url = "${itunesBaseUrl.trimEnd('/')}/search?term=$encodedTerm&media=music&entity=song&limit=5"
        val body = executeGet(url) ?: return null
        val parsed = runCatching { json.decodeFromString<ItunesSearchResponse>(body) }.getOrNull()
            ?: return null
        if (parsed.results.isEmpty()) return TrackInfoMatch()

        val normTitle = normalizeForMatch(cleanTitle)
        val normArtist = normalizeForMatch(cleanArtist)
        val best = parsed.results.maxByOrNull { item ->
            var score = 0
            val itemTitle = normalizeForMatch(item.trackName.orEmpty())
            val itemArtist = normalizeForMatch(item.artistName.orEmpty())
            if (normTitle.isNotBlank() && itemTitle.isNotBlank()) {
                when {
                    itemTitle == normTitle -> score += 6
                    itemTitle.contains(normTitle) || normTitle.contains(itemTitle) -> score += 4
                }
            }
            if (normArtist.isNotBlank() && itemArtist.isNotBlank()) {
                when {
                    itemArtist == normArtist -> score += 6
                    itemArtist.contains(normArtist) || normArtist.contains(itemArtist) -> score += 4
                }
            }
            if (!item.primaryGenreName.isNullOrBlank()) score += 1
            if (parseReleaseYear(item.releaseDate) != null) score += 1
            score
        } ?: return TrackInfoMatch()

        val bestTitle = normalizeForMatch(best.trackName.orEmpty())
        val bestArtist = normalizeForMatch(best.artistName.orEmpty())
        val artistMatches = normArtist.isBlank() ||
            bestArtist.contains(normArtist) ||
            normArtist.contains(bestArtist)
        val titleMatches = normTitle.isBlank() ||
            bestTitle.contains(normTitle) ||
            normTitle.contains(bestTitle)
        if (!artistMatches && !titleMatches) {
            return TrackInfoMatch()
        }

        return TrackInfoMatch(
            primaryGenre = best.primaryGenreName?.trim()?.takeIf { it.isNotEmpty() },
            releaseYear = parseReleaseYear(best.releaseDate),
        )
    }

    private suspend fun executeGet(url: String): String? = try {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        fastClient.newCall(request).awaitCancellableResponse().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()?.takeIf { it.isNotBlank() }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    }

    private fun getCachedTrackInfo(key: String): TrackInfoMatch? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = trackMetadataCache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            trackMetadataCache.remove(key)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedTrackInfo(key: String, value: TrackInfoMatch) {
        synchronized(cacheLock) {
            trackMetadataCache[key] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + TRACK_CACHE_TTL_MS,
            )
        }
    }

    private fun getCachedArtistId(key: String): DeezerArtistRef? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = artistIdCache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            artistIdCache.remove(key)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedArtistId(key: String, value: DeezerArtistRef) {
        synchronized(cacheLock) {
            artistIdCache[key] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + ARTIST_CACHE_TTL_MS,
            )
        }
    }

    private fun getCachedArtistGraph(key: String): CachedArtistGraph? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = relatedGraphCache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            relatedGraphCache.remove(key)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedArtistGraph(key: String, value: CachedArtistGraph) {
        synchronized(cacheLock) {
            relatedGraphCache[key] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + ARTIST_CACHE_TTL_MS,
            )
        }
    }

    private fun getCachedArtistTopHits(artistId: Long): List<PeerHitTrack>? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = artistTopHitsCache[artistId] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            artistTopHitsCache.remove(artistId)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedArtistTopHits(artistId: Long, value: List<PeerHitTrack>) {
        synchronized(cacheLock) {
            artistTopHitsCache[artistId] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + ARTIST_CACHE_TTL_MS,
            )
        }
    }

    private fun getCachedTrackSearchHints(key: String): List<PeerHitTrack>? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = trackSearchHintsCache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            trackSearchHintsCache.remove(key)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedTrackSearchHints(key: String, value: List<PeerHitTrack>) {
        synchronized(cacheLock) {
            trackSearchHintsCache[key] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + TRACK_CACHE_TTL_MS,
            )
        }
    }

    private fun getCachedArtistSearch(key: String): List<ArtistSummary>? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = artistSearchCache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            artistSearchCache.remove(key)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedArtistSearch(key: String, value: List<ArtistSummary>) {
        synchronized(cacheLock) {
            artistSearchCache[key] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + TRACK_CACHE_TTL_MS,
            )
        }
    }

    private fun selectBestDeezerPictureUrl(item: DeezerArtistItem): String? =
        listOf(item.pictureXl, item.pictureBig, item.pictureMedium)
            .firstOrNull(::isUsableDeezerPictureUrl)
            ?.trim()

    private fun isUsableDeezerPictureUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isBlank()) return false
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.contains("/images/artist//") ||
            lower.contains("/artist//") ||
            lower.contains(DEEZER_EMPTY_HASH)
        ) {
            return false
        }
        return true
    }

    private fun formatDeezerFanCount(nbFan: Long?): String {
        val fans = nbFan ?: 0L
        return when {
            fans >= 1_000_000L -> "${String.format(Locale.US, "%.1fM", fans / 1_000_000.0)} penggemar"
            fans >= 1_000L -> "${String.format(Locale.US, "%.1fK", fans / 1_000.0)} penggemar"
            fans > 0L -> "$fans penggemar"
            else -> "Artis"
        }
    }

    private fun parseReleaseYear(releaseDate: String?): Int? {
        if (releaseDate.isNullOrBlank()) return null
        val match = YEAR_PREFIX_REGEX.find(releaseDate.trim()) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 1950..2030 }
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun normalizeForMatch(value: String): String =
        value.lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    private data class TrackInfoMatch(
        val primaryGenre: String? = null,
        val releaseYear: Int? = null,
    )

    @Serializable
    private data class ItunesSearchResponse(
        val results: List<ItunesTrackItem> = emptyList(),
    )

    @Serializable
    private data class ItunesTrackItem(
        val trackName: String? = null,
        val artistName: String? = null,
        val primaryGenreName: String? = null,
        val releaseDate: String? = null,
    )

    @Serializable
    private data class DeezerArtistSearchResponse(
        val data: List<DeezerArtistItem> = emptyList(),
    )

    @Serializable
    private data class DeezerArtistItem(
        val id: Long = 0L,
        val name: String? = null,
        @SerialName("nb_fan")
        val nbFan: Long? = null,
        @SerialName("picture_xl")
        val pictureXl: String? = null,
        @SerialName("picture_big")
        val pictureBig: String? = null,
        @SerialName("picture_medium")
        val pictureMedium: String? = null,
    )

    @Serializable
    private data class DeezerTopTracksResponse(
        val data: List<DeezerTrackItem> = emptyList(),
    )

    @Serializable
    private data class DeezerTrackItem(
        val id: Long = 0L,
        val title: String? = null,
        val rank: Int? = null,
        val duration: Int? = null,
        val artist: DeezerTrackArtist? = null,
    )

    @Serializable
    private data class DeezerTrackArtist(
        val id: Long = 0L,
        val name: String? = null,
    )

    private companion object {
        const val DEFAULT_ITUNES_BASE_URL = "https://itunes.apple.com"
        const val DEFAULT_DEEZER_BASE_URL = "https://api.deezer.com"
        const val USER_AGENT = "MOOD-Android/5.4.0"
        const val HTTP_TIMEOUT_MS = 2_000L
        const val CALL_TIMEOUT_MS = 2_300L
        const val OVERALL_ENRICH_TIMEOUT_MS = 2_500L
        const val TOP_HITS_TIMEOUT_MS = 1_500L
        const val SEARCH_TRACK_HINTS_TIMEOUT_MS = 850L
        const val ARTIST_SEARCH_TIMEOUT_MS = 1_200L
        const val RELATED_ARTISTS_TIMEOUT_MS = 2_000L
        const val INTERSECTION_GRAPH_TIMEOUT_MS = 2_300L
        const val INTERSECTION_HITS_TIMEOUT_MS = 2_200L
        const val MAX_RELATED_ARTISTS = 12
        const val MAX_TASTE_INTERSECTION_SEEDS = 3
        const val MAX_ROTATION_POOL_PEERS = 8
        const val MAX_INTERSECTION_PEER_FETCHES = 4
        const val MAX_HITS_PER_PEER = 3
        const val DEEZER_TOP_FETCH_LIMIT = 15
        const val DEEZER_MAX_TRACK_SEARCH_LIMIT = 25
        const val DEEZER_MAX_ARTIST_SEARCH_LIMIT = 20
        const val DEEZER_ARTIST_ID_PREFIX = "deezer_artist:"
        const val DEEZER_EMPTY_HASH = "d41d8cd98f00b204e9800998ecf8427e"
        const val MAX_TRACK_CACHE_ENTRIES = 300
        const val MAX_ARTIST_CACHE_ENTRIES = 200
        const val MAX_TOP_HITS_CACHE_ENTRIES = 250
        const val MAX_TRACK_SEARCH_CACHE_ENTRIES = 200
        const val MAX_ARTIST_SEARCH_CACHE_ENTRIES = 200
        const val TRACK_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
        const val ARTIST_CACHE_TTL_MS = 12L * 60L * 60L * 1000L

        val YEAR_PREFIX_REGEX = Regex("^(\\d{4})\\b")
        val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
        val WHITESPACE_REGEX = Regex("\\s+")
    }
}
