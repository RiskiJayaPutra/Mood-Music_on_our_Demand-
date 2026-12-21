package com.mood.app.data.remote.youtube

import com.mood.app.data.remote.youtube.YouTubeSearchService.executeTrackSearchPaged
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.recommendation.CandidateProvenance
import com.mood.app.domain.recommendation.EnrichedTrackMetadata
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
 * YouTube Radio AutoMix (RDAMVM) & related-track provenance service extracted from
 * [NewPipeYouTubeMusicClient].
 */
internal object YouTubeRadioService {
    private const val RADIO_MIX_TIMEOUT_MS = 4_000L
    private const val STANDARD_MIX_TIMEOUT_MS = 3_500L
    private const val SECONDARY_ENRICHMENT_TIMEOUT_MS = 4_000L
    private const val RELATED_ARTIST_GRAPH_TIMEOUT_MS = 3_200L
    private const val MAX_RELATED_ARTIST_QUERIES = 3
    private const val MAX_TRACKS_PER_RELATED_ARTIST = 3
    private const val MIN_NON_SEED_OFFICIAL_TO_SKIP_WATCH_FETCH = 8
    private const val MIN_NON_SEED_OFFICIAL_FOR_RELATED_GRAPH = 12
    private const val MIN_NON_SEED_OFFICIAL_FOR_ENRICHMENT = 10
    private const val MIN_NON_SEED_OFFICIAL_BEFORE_HOP2 = 10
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
        val seedArtistKey = normalizeArtistKey(track.artistName)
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
                if (combined.putIfAbsent(candidate.id, candidate) == null) {
                    provenance[candidate.id] = source
                    sourceRank[candidate.id] = rank
                    if (sameArtist) sameArtistRecorded++
                }
                rank++
            }
        }

        // Source 1 (Primary): YouTube Music Song Radio (RDAMVM{videoId}) — lean AutoMix playlist
        // preserving honest channel trust classification via YOUTUBE_PLAYLIST.
        // Run external MusicGraphEnricher (iTunes genre/releaseYear + Deezer related artists) in
        // parallel so enrichment adds near-zero latency while RDAMVM is in flight.
        val (radioTracks, seedMetadata) = coroutineScope {
            val metadataDeferred = async {
                runCatching { musicGraphEnricher.enrichTrack(track) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }
                    .getOrDefault(EnrichedTrackMetadata())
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
                                            catalogSource = TrackCatalogSource.YOUTUBE_PLAYLIST,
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
            radioDeferred.await() to metadataDeferred.await().takeUnless { it.isEmpty }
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

        // Source 2: Zero-cost cached StreamInfo relatedItems. Fetch watch page HTML whenever
        // RDAMVM did not supply enough Official tracks from OTHER artists (prevents artist monopoly).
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

        // Source 2.5 (Hybrid Artist-Graph Fusion): When collaborative related artists are available
        // (Deezer artist graph) and non-seed diversity is still building, pull top official songs
        // from up to 3 real related artists in parallel (e.g. One Direction -> 5SOS, Zayn, Shawn Mendes).
        val relatedArtistsToFetch = seedMetadata?.relatedArtists
            .orEmpty()
            .filter { normalizeArtistKey(it).let { key -> key.isNotEmpty() && key != seedArtistKey } }
            .take(MAX_RELATED_ARTIST_QUERIES)
        if (relatedArtistsToFetch.isNotEmpty() &&
            (countNonSeedOfficial() < MIN_NON_SEED_OFFICIAL_FOR_RELATED_GRAPH || sameArtistRecorded >= 2)
        ) {
            val graphCandidates = withTimeoutOrNull(RELATED_ARTIST_GRAPH_TIMEOUT_MS) {
                coroutineScope {
                    relatedArtistsToFetch.map { relatedArtist ->
                        async {
                            runCatching {
                                executeTrackSearchPaged(
                                    query = relatedArtist,
                                    filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS,
                                    page = 0,
                                    pageSize = 6,
                                    filterQualityMusic = true,
                                ).items
                                    .filter { it.isOfficialMusic && !isSameAsSeedArtist(it) }
                                    .take(MAX_TRACKS_PER_RELATED_ARTIST)
                                    .map { candidate ->
                                        val seedGenre = seedMetadata?.primaryGenre
                                        if (candidate.primaryGenre == null && !seedGenre.isNullOrBlank()) {
                                            candidate.copy(primaryGenre = seedGenre)
                                        } else {
                                            candidate
                                        }
                                    }
                            }.onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrDefault(emptyList())
                        }
                    }.awaitAll().flatten()
                }
            }.orEmpty()
            recordCandidates(graphCandidates, CandidateProvenance.RELATED_ARTIST_GRAPH)
        }

        // Source 3: Diverse multi-artist MUSIC_SONGS enrichment — runs whenever non-seed Official
        // artists are scarce (even if RDAMVM returned 20+ tracks of the seed artist!).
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

    internal fun sliceRelatedBundle(bundle: RelatedTrackBundle, limit: Int): RelatedTrackBundle {
        val tracks = bundle.tracks.take(limit)
        val allowedIds = tracks.mapTo(HashSet(tracks.size)) { it.id }
        return RelatedTrackBundle(
            tracks = tracks,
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
        // Prefer the segment that resembles a known artist or shorter clean artist name
        // (handles both "Hongkong - The Weeknd" and "The Weeknd - Hongkong").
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
        // Check if TrackContextExtractor recognizes a known artist/language marker in this segment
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