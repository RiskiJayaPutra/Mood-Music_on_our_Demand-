package com.mood.app.data.remote.youtube

import com.mood.app.data.remote.youtube.YouTubeSearchService.executeTrackSearchPaged
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.recommendation.CandidateProvenance
import com.mood.app.domain.recommendation.EnrichedTrackMetadata
import com.mood.app.domain.recommendation.PeerHitTrack
import com.mood.app.domain.recommendation.TrackContext
import com.mood.app.domain.recommendation.TrackContextExtractor
import com.mood.app.domain.repository.RelatedTrackBundle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * YouTube Radio AutoMix (RDAMVM), collaborative Taste-Intersection Peer Hit fusion,
 * and stratified official-first candidate bundling extracted from [NewPipeYouTubeMusicClient].
 */
internal object YouTubeRadioService {
    private const val RADIO_MIX_TIMEOUT_MS = 4_000L
    private const val STANDARD_MIX_TIMEOUT_MS = 3_500L
    private const val SECONDARY_ENRICHMENT_TIMEOUT_MS = 3_500L
    private const val PEER_HIT_RESOLVE_TIMEOUT_MS = 3_000L
    private const val MAX_PEER_HIT_QUERIES = 5
    private const val MIN_NON_SEED_OFFICIAL_TO_SKIP_WATCH_FETCH = 8
    private const val MIN_NON_SEED_OFFICIAL_FOR_ENRICHMENT = 10
    private const val MIN_NON_SEED_OFFICIAL_BEFORE_HOP2 = 10
    private const val ROTATION_WINDOW_MS = 2L * 60L * 1000L
    internal const val MAX_SAME_ARTIST_IN_RADIO_BUNDLE = 4
    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val TITLE_DASH_SPLIT_REGEX = Regex("\\s+[-–—|]\\s+")
    private val NOISE_PAREN_REGEX = Regex("[\\(\\[\\{].*?[\\)\\]\\}]")
    private val GENERIC_UPLOADER_HINTS = setOf(
        "lyrics", "lirik", "music", "musik", "audio", "channel", "records", "official",
        "tv", "vibes", "chill", "sound", "sounds", "playlist", "mix", "radio", "cover",
        "fan", "upload", "uploader", "archive", "vault", "unreleased", "slowed", "reverb",
    )

    suspend fun NewPipeYouTubeMusicClient.performGetRelatedTracks(
        track: Track,
        limit: Int,
    ): List<Track> = getRelatedTrackBundle(
        track = track,
        tasteSeedTracks = emptyList(),
        limit = limit,
    ).tracks

    suspend fun NewPipeYouTubeMusicClient.performGetRelatedTrackBundle(
        track: Track,
        tasteSeedTracks: List<Track>,
        limit: Int,
    ): RelatedTrackBundle = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceAtLeast(1)
        initializer.ensureInitialized()

        val seedContext = TrackContextExtractor.extract(track)
        val tasteKey = tasteSeedTracks.take(3).joinToString(",") { it.id }
        val relatedCacheKey = "${track.id}|$seedContext|$tasteKey"
        getCachedRelated(relatedCacheKey)?.let { cached ->
            if (cached.tracks.isNotEmpty()) {
                return@withContext sliceRelatedBundle(cached, safeLimit)
            }
        }

        val combined = LinkedHashMap<String, Track>()
        val provenance = LinkedHashMap<String, CandidateProvenance>()
        val sourceRank = LinkedHashMap<String, Int>()
        val seedArtistClean = extractCandidateArtistForQuery(track)
        val seedArtistKey = normalizeArtistKey(seedArtistClean.ifBlank { track.artistName })
        var sameArtistRecorded = 0

        fun isSameAsSeedArtist(candidate: Track): Boolean {
            if (seedArtistKey.isEmpty()) return false
            val candKey = normalizeArtistKey(candidate.artistName)
            return candKey.isNotEmpty() && candKey == seedArtistKey
        }

        fun countNonSeedOfficial(): Int =
            combined.values.count { it.isOfficialMusic && !isSameAsSeedArtist(it) }

        fun recordCandidates(items: List<Track>, source: CandidateProvenance) {
            var rank = 0
            for (candidate in items) {
                if (candidate.id == track.id || !YouTubeMapper.isQualityMusicTrack(candidate)) continue
                val sameArtist = isSameAsSeedArtist(candidate)
                if (sameArtist && sameArtistRecorded >= MAX_SAME_ARTIST_IN_RADIO_BUNDLE) {
                    rank++
                    continue
                }
                val existing = combined[candidate.id]
                if (existing == null) {
                    combined[candidate.id] = candidate
                    provenance[candidate.id] = source
                    sourceRank[candidate.id] = rank
                    if (sameArtist) sameArtistRecorded++
                } else {
                    // Preserve external popularity/genre enrichment or higher-trust provenance if discovered later
                    val upgradedTrack = existing.copy(
                        externalPopularityRank = maxOf(existing.externalPopularityRank, candidate.externalPopularityRank),
                        primaryGenre = existing.primaryGenre ?: candidate.primaryGenre,
                        releaseYear = existing.releaseYear ?: candidate.releaseYear,
                    )
                    combined[candidate.id] = upgradedTrack
                    val existingProv = provenance[candidate.id]
                    if (existingProv == null || source.coOccurrenceWeight > existingProv.coOccurrenceWeight) {
                        provenance[candidate.id] = source
                        sourceRank[candidate.id] = minOf(sourceRank[candidate.id] ?: rank, rank)
                    }
                }
                rank++
            }
        }

        // Source 1 (Primary): YouTube Music Song Radio (RDAMVM{videoId}) + parallel External Music Graph
        // Enrichment (iTunes genre/releaseYear + Deezer multi-artist Taste-Intersection signature hits).
        val tasteArtistNames = tasteSeedTracks
            .mapNotNull { extractCandidateArtistForQuery(it).takeIf { a -> a.isNotBlank() } }
            .distinctBy(::normalizeArtistKey)
        val rotationSalt = (System.currentTimeMillis() / ROTATION_WINDOW_MS) + seedArtistKey.hashCode().toLong()

        val (radioTracks, seedMetadata, peerHitTracks) = coroutineScope {
            val metadataDeferred = async {
                runCatching { musicGraphEnricher.enrichTrack(track) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }
                    .getOrDefault(EnrichedTrackMetadata())
            }
            val peerHitsDeferred = async {
                if (seedArtistClean.isBlank() && tasteArtistNames.isEmpty()) {
                    emptyList()
                } else {
                    runCatching {
                        musicGraphEnricher.discoverTasteIntersectionHits(
                            seedArtist = seedArtistClean,
                            tasteArtists = tasteArtistNames,
                            rotationSalt = rotationSalt,
                            maxHits = MAX_PEER_HIT_QUERIES,
                        )
                    }.onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }.getOrDefault(emptyList())
                }
            }
            val radioDeferred = async {
                if (track.isLocalDeviceTrack) {
                    emptyList()
                } else {
                    val videoId = YouTubeMapper.extractYouTubeVideoId(track.streamUrl) ?: track.id
                    if (videoId.isBlank()) {
                        emptyList()
                    } else {
                        val rdamvmTracks = withTimeoutOrNull(RADIO_MIX_TIMEOUT_MS) {
                            runCatching {
                                val radioUrl = YouTubeMapper.canonicalRadioPlaylistUrl(videoId)
                                PlaylistInfo.getInfo(ServiceList.YouTube, radioUrl)
                                    .relatedItems
                                    .filterIsInstance<StreamInfoItem>()
                                    .mapNotNull { item ->
                                        YouTubeMapper.toTrack(
                                            item = item,
                                            // RDAMVM is YouTube Music's curated radio AutoMix;
                                            // YOUTUBE_RADIO_MIX lets OfficialChannelClassifier trust
                                            // clean artist channels despite omitted Verified badges
                                            // while still blocking fan lyric/cover/remix uploads!
                                            catalogSource = TrackCatalogSource.YOUTUBE_RADIO_MIX,
                                        )
                                    }
                            }.onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrDefault(emptyList())
                        }.orEmpty()

                        if (rdamvmTracks.isNotEmpty()) {
                            rdamvmTracks
                        } else {
                            withTimeoutOrNull(STANDARD_MIX_TIMEOUT_MS) {
                                runCatching {
                                    val mixUrl = YouTubeMapper.canonicalMixPlaylistUrl(videoId)
                                    PlaylistInfo.getInfo(ServiceList.YouTube, mixUrl)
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
                }
            }
            Triple(
                radioDeferred.await(),
                metadataDeferred.await().takeUnless { it.isEmpty },
                peerHitsDeferred.await(),
            )
        }
        val enrichedSeedContext = if (seedMetadata != null) {
            TrackContextExtractor.extract(
                track = track,
                primaryGenreOverride = seedMetadata.primaryGenre,
                releaseYearOverride = seedMetadata.releaseYear,
            )
        } else {
            seedContext
        }
        recordCandidates(radioTracks, CandidateProvenance.RADIO_MIX)

        // Source 2: Zero-cost cached StreamInfo relatedItems. Only fetch full watch HTML when
        // RDAMVM did not supply enough Official tracks from OTHER artists.
        val relatedFromStream = if (track.isLocalDeviceTrack) {
            emptyList()
        } else {
            val cachedRelated = audioStreamResolver.getCachedRelatedTracks(track.id).orEmpty()
            if (cachedRelated.isNotEmpty()) {
                cachedRelated
            } else if (countNonSeedOfficial() < MIN_NON_SEED_OFFICIAL_TO_SKIP_WATCH_FETCH) {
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

        // Source 2.5 (Spotify-Style Taste Intersection & Collaborative Peer Signature Hits):
        // Resolve the top popularity-ranked signature songs from rotated collaborative peer artists
        // directly on YouTube Music MUSIC_SONGS so Next surfaces iconic unplayed hits (with real
        // Deezer popularity rank!) instead of random album filler or same-artist loops.
        val hitsToResolve = peerHitTracks
            .filter { hit -> normalizeArtistKey(hit.artistName) != seedArtistKey }
            .take(MAX_PEER_HIT_QUERIES)
        if (hitsToResolve.isNotEmpty()) {
            val resolvedPairs = withTimeoutOrNull(PEER_HIT_RESOLVE_TIMEOUT_MS) {
                coroutineScope {
                    hitsToResolve.map { hit ->
                        async {
                            resolvePeerHitToOfficialTrack(
                                hit = hit,
                                seedGenre = seedMetadata?.primaryGenre,
                                isSameAsSeedArtist = ::isSameAsSeedArtist,
                            )
                        }
                    }.awaitAll().filterNotNull()
                }
            }.orEmpty()
            val intersectionTracks = resolvedPairs
                .filter { it.first.isTasteIntersection }
                .map { it.second }
            val graphTracks = resolvedPairs
                .filterNot { it.first.isTasteIntersection }
                .map { it.second }
            if (intersectionTracks.isNotEmpty()) {
                recordCandidates(intersectionTracks, CandidateProvenance.TASTE_INTERSECTION_HIT)
            }
            if (graphTracks.isNotEmpty()) {
                recordCandidates(graphTracks, CandidateProvenance.RELATED_ARTIST_GRAPH)
            }
        }

        // Source 3: Diverse multi-artist MUSIC_SONGS enrichment — runs whenever non-seed Official
        // artists are still below threshold.
        if (combined.size < safeLimit || countNonSeedOfficial() < MIN_NON_SEED_OFFICIAL_FOR_ENRICHMENT) {
            val enrichmentQuery = buildDiverseEnrichmentQuery(
                seedTrack = track,
                seedContext = enrichedSeedContext,
                tasteSeedTracks = tasteSeedTracks,
                preferNonSeedArtistQuery = sameArtistRecorded >= 2,
            )
            val contextualResults = withTimeoutOrNull(SECONDARY_ENRICHMENT_TIMEOUT_MS) {
                runCatching {
                    executeTrackSearchPaged(
                        query = enrichmentQuery,
                        filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                        page = 0,
                        pageSize = (safeLimit - countNonSeedOfficial()).coerceAtLeast(12),
                        filterQualityMusic = true,
                    ).items
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrDefault(emptyList())
            }.orEmpty()
            recordCandidates(contextualResults, CandidateProvenance.CONTEXTUAL_SEARCH)
        }

        // Source 4: 2-Hop Graph Expansion from a DIFFERENT artist — gated on non-seed Official count.
        val hopPool = relatedFromStream.ifEmpty { radioTracks }
        val hopSeed = hopPool.firstOrNull { candidate ->
            candidate.id != track.id &&
                !candidate.isLocalDeviceTrack &&
                candidate.isOfficialMusic &&
                !isSameAsSeedArtist(candidate) &&
                YouTubeMapper.isQualityMusicTrack(candidate)
        } ?: hopPool.firstOrNull { candidate ->
            candidate.id != track.id &&
                !candidate.isLocalDeviceTrack &&
                !isSameAsSeedArtist(candidate) &&
                YouTubeMapper.isQualityMusicTrack(candidate)
        }
        if (hopSeed != null && countNonSeedOfficial() < MIN_NON_SEED_OFFICIAL_BEFORE_HOP2) {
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
            seedMetadata = seedMetadata,
        )
        if (fullBundle.tracks.isNotEmpty()) {
            putCachedRelated(relatedCacheKey, fullBundle)
        }
        sliceRelatedBundle(fullBundle, safeLimit)
    }

    private suspend fun NewPipeYouTubeMusicClient.resolvePeerHitToOfficialTrack(
        hit: PeerHitTrack,
        seedGenre: String?,
        isSameAsSeedArtist: (Track) -> Boolean,
    ): Pair<PeerHitTrack, Track>? {
        val query = "${hit.title} ${hit.artistName}".trim()
        if (query.isBlank()) return null
        val results = runCatching {
            executeTrackSearchPaged(
                query = query,
                filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                page = 0,
                pageSize = 4,
                filterQualityMusic = true,
            ).items
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyList())

        val normTargetArtist = normalizeArtistKey(hit.artistName)
        val normTargetTitle = CoreSongTitleDeduplicator.extractCoreSongTitle(hit.title, hit.artistName)
        val match = results.firstOrNull { candidate ->
            candidate.isOfficialMusic &&
                !isSameAsSeedArtist(candidate) &&
                (normalizeArtistKey(candidate.artistName).let { ck ->
                    ck == normTargetArtist || ck.contains(normTargetArtist) || normTargetArtist.contains(ck)
                }) &&
                (normTargetTitle.isBlank() ||
                    CoreSongTitleDeduplicator.extractCoreSongTitle(candidate).contains(normTargetTitle) ||
                    normTargetTitle.contains(CoreSongTitleDeduplicator.extractCoreSongTitle(candidate)))
        } ?: results.firstOrNull { candidate ->
            candidate.isOfficialMusic && !isSameAsSeedArtist(candidate)
        } ?: return null

        val enriched = match.copy(
            externalPopularityRank = maxOf(match.externalPopularityRank, hit.popularityRank),
            primaryGenre = match.primaryGenre ?: seedGenre,
            releaseYear = match.releaseYear ?: hit.releaseYear,
        )
        return hit to enriched
    }

    internal fun normalizeArtistKey(rawArtist: String): String =
        cleanArtistForQuery(rawArtist)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    internal fun buildDiverseEnrichmentQuery(
        seedTrack: Track,
        seedContext: TrackContext,
        tasteSeedTracks: List<Track>,
        preferNonSeedArtistQuery: Boolean,
    ): String {
        if (preferNonSeedArtistQuery) {
            val contextualQuery = TrackContextExtractor.buildContextualDiscoveryQuery(seedTrack, seedContext).trim()
            val cleanSeedArtist = extractCandidateArtistForQuery(seedTrack)
            val containsSeedArtist = cleanSeedArtist.isNotBlank() &&
                contextualQuery.contains(cleanSeedArtist, ignoreCase = true)
            if (contextualQuery.isNotBlank() && !containsSeedArtist) {
                return contextualQuery
            }
        }
        return buildTasteBridgeEnrichmentQuery(seedTrack, seedContext, tasteSeedTracks)
    }

    /**
     * Stratified Official-First bundle selector: prevents Source 1 (`RDAMVM`) from filling all
     * [limit] slots and accidentally slicing off official tracks from `TASTE_INTERSECTION_HIT`,
     * `RELATED_ARTIST_GRAPH`, `DIRECT_RELATED`, and `CONTEXTUAL_SEARCH`.
     */
    internal fun sliceRelatedBundle(bundle: RelatedTrackBundle, limit: Int): RelatedTrackBundle {
        val safeLimit = limit.coerceAtLeast(1)
        if (bundle.tracks.size <= safeLimit) {
            return bundle
        }

        val officialTracks = bundle.tracks.filter { it.isOfficialMusic }
        val nonOfficialTracks = bundle.tracks.filterNot { it.isOfficialMusic }

        val selected = ArrayList<Track>(safeLimit)
        val seenIds = HashSet<String>(safeLimit)

        if (officialTracks.isNotEmpty()) {
            // Round-robin interleave official buckets across provenances so every collaborative
            // signal gets fair representation inside the returned candidate pool.
            val bucketOrder = listOf(
                CandidateProvenance.TASTE_INTERSECTION_HIT,
                CandidateProvenance.RELATED_ARTIST_GRAPH,
                CandidateProvenance.RADIO_MIX,
                CandidateProvenance.DIRECT_RELATED,
                CandidateProvenance.CONTEXTUAL_SEARCH,
                CandidateProvenance.HOP2_RELATED,
                CandidateProvenance.CATALOG,
            )
            val buckets = LinkedHashMap<CandidateProvenance?, ArrayDeque<Track>>()
            bucketOrder.forEach { buckets[it] = ArrayDeque() }
            buckets[null] = ArrayDeque()
            officialTracks.forEach { track ->
                val prov = bundle.provenance[track.id]
                (buckets[prov] ?: buckets[null]!!).addLast(track)
            }

            // Give RADIO_MIX a 2:1 cadence alongside peer graph & taste-intersection hits
            var madeProgress = true
            while (selected.size < safeLimit && madeProgress) {
                madeProgress = false
                for ((prov, deque) in buckets) {
                    val pulls = if (prov == CandidateProvenance.RADIO_MIX) 2 else 1
                    repeat(pulls) {
                        if (selected.size < safeLimit && deque.isNotEmpty()) {
                            val next = deque.removeFirst()
                            if (seenIds.add(next.id)) {
                                selected += next
                                madeProgress = true
                            }
                        }
                    }
                }
            }
        }

        // Fill any leftover capacity with non-official tracks (e.g. if user liked one)
        for (track in nonOfficialTracks) {
            if (selected.size >= safeLimit) break
            if (seenIds.add(track.id)) {
                selected += track
            }
        }

        val allowedIds = selected.mapTo(HashSet(selected.size)) { it.id }
        return RelatedTrackBundle(
            tracks = selected,
            provenance = bundle.provenance.filterKeys { it in allowedIds },
            sourceRank = bundle.sourceRank.filterKeys { it in allowedIds },
            seedMetadata = bundle.seedMetadata,
        )
    }

    internal fun extractCandidateArtistForQuery(track: Track): String {
        val cleanChannelArtist = cleanArtistForQuery(track.artistName)
        if (track.isOfficialMusic && cleanChannelArtist.isNotBlank()) {
            return cleanChannelArtist
        }
        val titleArtist = extractArtistFromDelimitedTitle(track.title)
        if (titleArtist.isNotBlank()) {
            return titleArtist
        }
        if (cleanChannelArtist.isNotBlank() && !looksLikeGenericFanUploader(cleanChannelArtist)) {
            return cleanChannelArtist
        }
        return cleanChannelArtist
    }

    private fun extractArtistFromDelimitedTitle(rawTitle: String): String {
        val cleaned = rawTitle.replace(NOISE_PAREN_REGEX, " ").trim()
        val parts = cleaned.split(TITLE_DASH_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.length >= 2 }
        if (parts.size < 2) return ""
        val first = parts.first()
        val second = parts[1]
        val firstScore = artistSegmentLikelihood(first)
        val secondScore = artistSegmentLikelihood(second)
        return when {
            secondScore > firstScore -> second
            firstScore > secondScore -> first
            else -> second
        }
    }

    private fun artistSegmentLikelihood(segment: String): Int {
        val lower = segment.lowercase(Locale.ROOT)
        if (looksLikeGenericFanUploader(lower)) return -2
        var score = 0
        if (lower.startsWith("the ")) score += 2
        val tokens = lower.split(' ').filter { it.isNotBlank() }
        if (tokens.size in 1..3) score += 1
        val probeTrack = Track(
            id = "",
            title = "",
            artistName = segment,
            albumName = "",
            albumId = "",
            durationSec = 0,
            artworkUrl = "",
            streamUrl = "",
            downloadUrl = null,
            isDownloadAllowed = false,
        )
        if (TrackContextExtractor.extract(probeTrack).language != com.mood.app.domain.recommendation.LanguageCluster.UNKNOWN) {
            score += 3
        }
        return score
    }

    private fun looksLikeGenericFanUploader(name: String): Boolean {
        val tokens = name.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotBlank() }
        return tokens.isNotEmpty() && tokens.any { it in GENERIC_UPLOADER_HINTS }
    }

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
        val cleanSeedArtist = extractCandidateArtistForQuery(seedTrack)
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