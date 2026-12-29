package com.mood.backend.service

import com.mood.backend.model.ApiException
import com.mood.backend.model.ApiValidation
import com.mood.backend.model.AppReleaseResponse
import com.mood.backend.model.CanonicalTrackDto
import com.mood.backend.model.ChannelTrustEntryDto
import com.mood.backend.model.ClientConfigResponse
import com.mood.backend.model.CloudArtistStatDto
import com.mood.backend.model.CloudInsightsSummaryResponse
import com.mood.backend.model.CloudLyricsResponse
import com.mood.backend.model.CloudTrackStatDto
import com.mood.backend.model.CreateSharedPlaylistRequest
import com.mood.backend.model.HybridRecommendRequest
import com.mood.backend.model.HybridRecommendResponse
import com.mood.backend.model.PlaybackEventBatchRequest
import com.mood.backend.model.PlaybackEventBatchResponse
import com.mood.backend.model.PlaybackEventDto
import com.mood.backend.model.RecommendedTrackDto
import com.mood.backend.model.RecommenderWeightsDto
import com.mood.backend.model.SharedLyricTranslationDto
import com.mood.backend.model.SharedLyricTranslationUpsertRequest
import com.mood.backend.model.SharedPlaylistResponse
import com.mood.backend.model.StreamFallbackResponse
import com.mood.backend.model.TrustRegistryDeltaResponse
import com.mood.backend.repository.InMemoryMoodPersistenceStore
import com.mood.backend.repository.MoodPersistenceStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Normalizes song titles to a core canonical form so duplicate uploads of the same song
 * (e.g., "(Official Music Video)", "[Lyrics]", "(Remastered 2023)", "feat. X") are deduplicated.
 */
object TitleNormalizer {
    private val BRACKETED_SUFFIX = Regex("""[\(\[\{][^)\]\}]*[\)\]\}]""")
    private val FEAT_SUFFIX = Regex("""\b(feat\.?|ft\.?|featuring)\b.*$""", RegexOption.IGNORE_CASE)
    private val NOISE_WORDS = Regex(
        """\b(official\s+music\s+video|official\s+video|official\s+audio|lyric\s+video|lyrics|audio|hd|4k|hq|remastered(\s+\d{4})?|topic)\b""",
        RegexOption.IGNORE_CASE
    )
    private val NON_ALNUM = Regex("""[^a-z0-9\s]""")
    private val MULTI_SPACE = Regex("""\s+""")

    fun coreTitle(rawTitle: String): String {
        var cleaned = rawTitle.lowercase(Locale.ROOT)
        cleaned = BRACKETED_SUFFIX.replace(cleaned, " ")
        cleaned = FEAT_SUFFIX.replace(cleaned, " ")
        cleaned = NOISE_WORDS.replace(cleaned, " ")
        cleaned = NON_ALNUM.replace(cleaned, " ")
        cleaned = MULTI_SPACE.replace(cleaned, " ").trim()
        return cleaned.ifEmpty { rawTitle.lowercase(Locale.ROOT).trim() }
    }
}

object Hashing {
    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun normalizeEtag(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw.trim().removePrefix("W/").removePrefix("w/").trim('"')
    }

    fun etagMatches(ifNoneMatchHeader: String?, currentEtag: String): Boolean {
        if (ifNoneMatchHeader.isNullOrBlank()) return false
        val target = normalizeEtag(currentEtag) ?: return false
        return ifNoneMatchHeader.split(",").any { candidate ->
            val cleaned = normalizeEtag(candidate)
            cleaned == "*" || cleaned == target
        }
    }
}

/**
 * Vector math helpers for multi-centroid taste embeddings & geometric skip-pivot.
 */
object VectorMath {
    fun normalize(v: DoubleArray): DoubleArray {
        var sumSq = 0.0
        for (x in v) sumSq += x * x
        val norm = sqrt(sumSq)
        if (norm <= 1e-12) return DoubleArray(v.size)
        return DoubleArray(v.size) { i -> v[i] / norm }
    }

    fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        require(a.size == b.size) { "Embedding dimensions must match" }
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom <= 1e-12) 0.0 else (dot / denom).coerceIn(-1.0, 1.0)
    }

    fun mean(vectors: List<DoubleArray>, dim: Int): DoubleArray {
        if (vectors.isEmpty()) return DoubleArray(dim)
        val acc = DoubleArray(dim)
        for (v in vectors) {
            for (i in 0 until dim) acc[i] += v[i]
        }
        val inv = 1.0 / vectors.size
        for (i in 0 until dim) acc[i] *= inv
        return normalize(acc)
    }

    /**
     * Geometric skip-pivot: s_pivoted = normalize(s_t - alpha * e_skip)
     * Default alpha = 0.6 pushes the taste vector away from skipped track direction.
     */
    fun skipPivot(sessionVector: DoubleArray, skippedCentroid: DoubleArray, alpha: Double = 0.6): DoubleArray {
        require(sessionVector.size == skippedCentroid.size)
        val pivoted = DoubleArray(sessionVector.size) { i ->
            sessionVector[i] - alpha * skippedCentroid[i]
        }
        return normalize(pivoted)
    }
}

data class IndexedCatalogTrack(
    val track: CanonicalTrackDto,
    val channelName: String,
    val embedding: DoubleArray
)

/**
 * Upstream fallback stream resolver contract (injectable for Cloud Run / testing).
 */
interface StreamFallbackResolver {
    fun resolve(videoId: String, quality: String, nowMs: Long): StreamFallbackResponse
}

class DefaultStreamFallbackResolver : StreamFallbackResolver {
    override fun resolve(videoId: String, quality: String, nowMs: Long): StreamFallbackResponse {
        val (bitrate, mime) = when (quality) {
            "HIGH" -> 256 to "audio/webm; codecs=\"opus\""
            "DATA_SAVER" -> 64 to "audio/mp4; codecs=\"mp4a.40.5\""
            else -> 160 to "audio/webm; codecs=\"opus\""
        }
        return StreamFallbackResponse(
            videoId = videoId,
            streamUrl = "https://cdn-fallback.mood-music.example.com/audio/$videoId?q=${quality.lowercase(Locale.ROOT)}",
            mimeType = mime,
            bitrateKbps = bitrate,
            loudnessDb = -14.0,
            expiresAtMs = nowMs + 6 * 60 * 60 * 1000L
        )
    }
}

/**
 * Thread-safe circuit breaker guarding the stream fallback resolver.
 */
class StreamCircuitBreaker(
    private val failureThreshold: Int = 3,
    private val openDurationMs: Long = 30_000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private enum class State { CLOSED, OPEN, HALF_OPEN }

    private var state: State = State.CLOSED
    private var consecutiveFailures: Int = 0
    private var openedAtMs: Long = 0L

    fun <T> execute(block: () -> T): T {
        synchronized(this) {
            if (state == State.OPEN) {
                if (clock() - openedAtMs >= openDurationMs) {
                    state = State.HALF_OPEN
                } else {
                    throw ApiException(
                        statusCode = 503,
                        code = "FALLBACK_CIRCUIT_OPEN",
                        message = "Stream fallback resolver temporarily paused due to upstream errors"
                    )
                }
            }
        }

        return try {
            val result = block()
            synchronized(this) {
                consecutiveFailures = 0
                state = State.CLOSED
            }
            result
        } catch (ex: ApiException) {
            if (ex.statusCode == 502) {
                synchronized(this) {
                    consecutiveFailures += 1
                    if (consecutiveFailures >= failureThreshold || state == State.HALF_OPEN) {
                        state = State.OPEN
                        openedAtMs = clock()
                    }
                }
            }
            throw ex
        } catch (_: Exception) {
            synchronized(this) {
                consecutiveFailures += 1
                if (consecutiveFailures >= failureThreshold || state == State.HALF_OPEN) {
                    state = State.OPEN
                    openedAtMs = clock()
                }
            }
            throw ApiException(
                statusCode = 502,
                code = "STREAM_FALLBACK_FAILED",
                message = "Unable to resolve fallback audio stream"
            )
        }
    }
}

sealed interface IdempotencyRecord {
    val payloadHash: String

    data class InFlight(
        override val payloadHash: String,
        val startedAtMs: Long
    ) : IdempotencyRecord

    data class Completed(
        override val payloadHash: String,
        val response: PlaybackEventBatchResponse,
        val completedAtMs: Long
    ) : IdempotencyRecord
}

/**
 * Aggregates all MOOD Cloud Backend v4.0 domain services.
 * In production, repositories plug into Supabase PostgreSQL; default seeded state enables
 * standalone Cloud Run startup and deterministic full-stack Ktor integration tests.
 */
class MoodBackendServices(
    val clientConfig: ClientConfigResponse = defaultClientConfig(),
    private val streamFallbackResolver: StreamFallbackResolver = DefaultStreamFallbackResolver(),
    private val circuitBreaker: StreamCircuitBreaker = StreamCircuitBreaker(),
    private val allowedStreamHostSuffixes: Set<String> = DEFAULT_ALLOWED_STREAM_HOST_SUFFIXES,
    internal val idempotencyStore: ConcurrentHashMap<String, IdempotencyRecord> = ConcurrentHashMap(),
    private val persistenceStore: MoodPersistenceStore = InMemoryMoodPersistenceStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val seedDefaults: Boolean = (persistenceStore.backendKind == "in-memory")
) : AutoCloseable {
    val persistenceBackendKind: String
        get() = persistenceStore.backendKind
    private val canonicalJson = Json {
        encodeDefaults = true
    }

    private val trustEntries = ConcurrentHashMap<String, ChannelTrustEntryDto>()
    private val catalogByVideoId = ConcurrentHashMap<String, IndexedCatalogTrack>()
    private val videoAliasToPrimary = ConcurrentHashMap<String, String>()
    private val lyricsStore = ConcurrentHashMap<String, CloudLyricsResponse>()
    private val lyricsVotes = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()

    // Per-user playback events & deduplication set
    private val userEvents = ConcurrentHashMap<String, CopyOnWriteArrayList<PlaybackEventDto>>()
    private val seenUserEventIds = ConcurrentHashMap.newKeySet<String>()
    private val sharedPlaylists = ConcurrentHashMap<String, SharedPlaylistResponse>()
    private val shareIdRandom = SecureRandom()

    init {
        if (seedDefaults) {
            seedDefaultCatalog()
        }
        // Hydrate any persisted trust entries from Postgres on startup
        runCatching {
            persistenceStore.loadTrustEntries().forEach { entry ->
                trustEntries[entry.channelId] = entry
            }
        }
    }

    override fun close() {
        (persistenceStore as? AutoCloseable)?.close()
    }

    // --- 2. Client Config ---
    fun clientConfigEtag(): String {
        val hash = Hashing.sha256Hex(canonicalJson.encodeToString(clientConfig)).take(16)
        return "\"cfg-$hash\""
    }

    // --- 3. Trust Registry Delta ---
    fun getTrustRegistryDelta(sinceMs: Long, limit: Int): TrustRegistryDeltaResponse {
        val filtered = trustEntries.values
            .filter { it.updatedAtMs > sinceMs }
            .sortedWith(compareBy<ChannelTrustEntryDto> { it.updatedAtMs }.thenBy { it.channelId })
            .take(limit)

        val fingerprintSource = if (filtered.isEmpty()) {
            "empty"
        } else {
            buildString {
                append(sinceMs).append(':').append(limit).append(':')
                for (e in filtered) {
                    append(e.channelId).append('|')
                        .append(e.trustTier).append('|')
                        .append(e.isVerified).append('|')
                        .append(e.deleted).append('|')
                        .append(e.updatedAtMs).append(';')
                }
            }
        }
        val etag = "\"reg-${Hashing.sha256Hex(fingerprintSource).take(16)}\""
        val serverTimeMs = filtered.maxOfOrNull { it.updatedAtMs } ?: sinceMs
        return TrustRegistryDeltaResponse(
            etag = etag,
            serverTimeMs = serverTimeMs,
            entries = filtered
        )
    }

    fun upsertTrustEntry(entry: ChannelTrustEntryDto) {
        trustEntries[entry.channelId] = entry
        runCatching { persistenceStore.upsertTrustEntry(entry) }
    }

    // --- 4. Catalog Canonical Track Resolve ---
    fun resolveCanonicalTrack(videoId: String): CanonicalTrackDto? {
        val primaryId = videoAliasToPrimary[videoId] ?: videoId
        return catalogByVideoId[primaryId]?.track
    }

    fun registerCatalogTrack(indexedTrack: IndexedCatalogTrack) {
        val normalized = IndexedCatalogTrack(
            track = indexedTrack.track,
            channelName = indexedTrack.channelName,
            embedding = VectorMath.normalize(indexedTrack.embedding)
        )
        catalogByVideoId[indexedTrack.track.primaryVideoId] = normalized
        runCatching { persistenceStore.upsertCanonicalTrack(normalized) }
    }

    // --- 7b. Shared Lyric Translation Cache ---
    fun getSharedLyricTranslation(trackId: String, targetLang: String): SharedLyricTranslationDto? {
        return persistenceStore.getSharedLyricTranslation(trackId, targetLang.lowercase(Locale.ROOT))
    }

    fun upsertSharedLyricTranslation(
        trackId: String,
        request: SharedLyricTranslationUpsertRequest,
        updatedBy: String? = null,
    ): SharedLyricTranslationDto {
        val normalizedLang = request.targetLang.trim().lowercase(Locale.ROOT).ifBlank { "id" }
        val dto = SharedLyricTranslationDto(
            trackId = trackId,
            targetLang = normalizedLang,
            sourceLang = request.sourceLang.trim().lowercase(Locale.ROOT).ifBlank { "auto" },
            translatedLines = request.translatedLines,
            romanizedLines = request.romanizedLines,
        )
        persistenceStore.upsertSharedLyricTranslation(dto, updatedBy = updatedBy)
        return dto
    }

    // --- 10. Dynamic App Release Manifest ---
    fun getActiveAppRelease(): AppReleaseResponse {
        return persistenceStore.getActiveRelease() ?: defaultActiveRelease()
    }

    fun upsertAppRelease(release: AppReleaseResponse) {
        persistenceStore.upsertRelease(release)
    }

    fun activeReleaseEtag(release: AppReleaseResponse): String {
        val hash = Hashing.sha256Hex(canonicalJson.encodeToString(release)).take(16)
        return "\"rel-$hash\""
    }

    private fun defaultActiveRelease(): AppReleaseResponse = AppReleaseResponse(
        versionCode = 27,
        versionName = "6.0.0",
        minRequiredVersionCode = 13,
        mandatory = false,
        title = "Pembaruan MOOD v6.0.0",
        message = "MOOD Jam (dengar musik bareng real-time via WebSocket), Universal Shared Playlist Link dengan pratinjau OpenGraph, serta peningkatan stabilitas streaming & sinkronisasi cloud.",
        downloadUrl = "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest",
        apkUrl = "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/download/v6.0.0/MOOD-v6.0.0.apk",
    )

    // --- 12. Universal Shared Playlist Links (v6.0) ---
    fun createSharedPlaylist(
        request: CreateSharedPlaylistRequest,
        @Suppress("UNUSED_PARAMETER") creatorUserId: String
    ): SharedPlaylistResponse {
        if (sharedPlaylists.size >= MAX_SHARED_PLAYLISTS) {
            val oldestKey = sharedPlaylists.values.minByOrNull { it.createdAtMs }?.shareId
            if (oldestKey != null) {
                sharedPlaylists.remove(oldestKey)
            }
        }

        val nowMs = clock()
        val cleanTitle = request.title.trim()
        val cleanCreator = request.creatorName.trim().ifBlank { "MOOD Listener" }
        val cleanDescription = request.description.trim()

        repeat(16) {
            val shareId = generateShareId()
            val response = SharedPlaylistResponse(
                shareId = shareId,
                title = cleanTitle,
                creatorName = cleanCreator,
                description = cleanDescription,
                trackCount = request.tracks.size,
                tracks = request.tracks,
                createdAtMs = nowMs,
                shareUrl = "/share/playlist/$shareId",
                deepLink = "mood://playlist/shared/$shareId"
            )
            if (sharedPlaylists.putIfAbsent(shareId, response) == null) {
                return response
            }
        }

        throw ApiException(
            statusCode = 503,
            code = "SHARE_ID_GENERATION_FAILED",
            message = "Unable to allocate a unique shared playlist identifier"
        )
    }

    fun getSharedPlaylist(shareId: String): SharedPlaylistResponse? {
        return sharedPlaylists[shareId]
    }

    private fun generateShareId(): String {
        val chars = CharArray(SHARE_ID_LENGTH)
        for (i in chars.indices) {
            chars[i] = SHARE_ID_ALPHABET[shareIdRandom.nextInt(SHARE_ID_ALPHABET.length)]
        }
        return String(chars)
    }

    // --- 5. Hybrid Recommender ---
    fun recommendNext(request: HybridRecommendRequest): HybridRecommendResponse {
        val weights = clientConfig.recommenderWeights
        val seedIndexed = catalogByVideoId[videoAliasToPrimary[request.seedVideoId] ?: request.seedVideoId]
        val dim = catalogByVideoId.values.firstOrNull()?.embedding?.size ?: EMBEDDING_DIM

        val seedVector = seedIndexed?.embedding ?: fallbackEmbeddingForSeed(request.seedVideoId, dim)
        val recentVectors = request.recentVideoIds.mapNotNull { catalogByVideoId[it]?.embedding }
        val likedVectors = request.likedVideoIds.mapNotNull { catalogByVideoId[it]?.embedding }
        val skippedVectors = request.skippedVideoIds.mapNotNull { catalogByVideoId[it]?.embedding }
        val timeVector = timeOfDayEmbedding(request.localHour, dim)

        // Multi-centroid + session trajectory vector s_t
        val combined = DoubleArray(dim)
        var totalWeight = 0.0
        fun addWeighted(vec: DoubleArray, w: Double) {
            for (i in 0 until dim) combined[i] += vec[i] * w
            totalWeight += w
        }
        addWeighted(seedVector, 0.45)
        if (recentVectors.isNotEmpty()) {
            addWeighted(VectorMath.mean(recentVectors, dim), 0.25)
        }
        if (likedVectors.isNotEmpty()) {
            addWeighted(VectorMath.mean(likedVectors, dim), 0.20)
        }
        addWeighted(timeVector, 0.10)
        if (totalWeight > 0.0) {
            for (i in 0 until dim) combined[i] /= totalWeight
        }
        var targetVector = VectorMath.normalize(combined)

        // Geometric skip-pivot: s_t - 0.6 * e_skip
        val skipPivotApplied = skippedVectors.isNotEmpty()
        if (skipPivotApplied) {
            val skipCentroid = VectorMath.mean(skippedVectors, dim)
            targetVector = VectorMath.skipPivot(targetVector, skipCentroid, alpha = 0.6)
        }

        val likedSet = request.likedVideoIds.toSet()
        val skippedSet = request.skippedVideoIds.toSet()
        val recentSet = request.recentVideoIds.toSet()
        val seedCoreTitle = TitleNormalizer.coreTitle(request.seedTitle)
        val seedArtistLower = request.seedArtist.lowercase(Locale.ROOT).trim()
        val seedYear = seedIndexed?.track?.releaseYear

        // Strict Official-First OR Liked-Only gate + seed/skip exclusion + seed core-title exclusion
        val eligible = catalogByVideoId.values.filter { item ->
            val track = item.track
            val isOfficial = track.trustTier in ApiValidation.OFFICIAL_TRUST_TIERS
            val isExplicitlyLiked = track.primaryVideoId in likedSet
            val notSeedOrSkipped = track.primaryVideoId != request.seedVideoId &&
                track.primaryVideoId !in skippedSet
            val notSameCoreSong = TitleNormalizer.coreTitle(track.title) != seedCoreTitle
            (isOfficial || isExplicitlyLiked) && notSeedOrSkipped && notSameCoreSong
        }

        // Score candidates
        val scored = eligible.map { item ->
            val track = item.track
            val acousticSim = (VectorMath.cosineSimilarity(targetVector, item.embedding) + 1.0) / 2.0
            val coListening = when {
                track.primaryVideoId in likedSet -> 0.95
                track.artistName.lowercase(Locale.ROOT).trim() == seedArtistLower -> 0.80
                else -> 0.55
            }
            val eraAffinity = if (seedYear != null && track.releaseYear != null) {
                (1.0 - min(abs(seedYear - track.releaseYear), 30) / 30.0)
            } else {
                0.60
            }
            val diversityScore = if (track.primaryVideoId in recentSet) 0.25 else 0.90
            val officialBonus = when (track.trustTier) {
                "OFFICIAL_ART_TRACK" -> 0.04
                "OFFICIAL_CHANNEL" -> 0.02
                else -> 0.0
            }

            val rawScore = (weights.acoustic * acousticSim) +
                (weights.coListening * coListening) +
                (weights.era * eraAffinity) +
                (weights.diversity * diversityScore) +
                officialBonus

            val reason = when {
                track.primaryVideoId in likedSet && track.trustTier !in ApiValidation.OFFICIAL_TRUST_TIERS ->
                    "In your liked library"
                skipPivotApplied ->
                    "Adapted away from recent skips"
                track.artistName.lowercase(Locale.ROOT).trim() == seedArtistLower ->
                    "Same artist official catalog"
                else ->
                    "Matches session mood & acoustic profile"
            }

            item to Pair(rawScore.coerceIn(0.0, 1.0), reason)
        }.sortedByDescending { it.second.first }

        // Core song title deduplication across returned candidates + mild artist diversity cap
        val seenCoreTitles = HashSet<String>()
        val candidates = ArrayList<RecommendedTrackDto>(min(request.limit, scored.size))
        for ((item, scoreAndReason) in scored) {
            if (candidates.size >= request.limit) break
            val coreTitle = TitleNormalizer.coreTitle(item.track.title)
            if (!seenCoreTitles.add(coreTitle)) continue

            candidates.add(
                RecommendedTrackDto(
                    videoId = item.track.primaryVideoId,
                    title = item.track.title,
                    artistName = item.track.artistName,
                    channelId = item.track.channelId,
                    channelName = item.channelName,
                    trustTier = item.track.trustTier,
                    releaseYear = item.track.releaseYear,
                    score = (scoreAndReason.first * 10_000.0).roundToInt() / 10_000.0,
                    reason = scoreAndReason.second
                )
            )
        }

        val strategy = if (skipPivotApplied) {
            "HYBRID_SKIP_PIVOT_V4"
        } else {
            "HYBRID_MULTI_CENTROID_V4"
        }

        return HybridRecommendResponse(
            strategy = strategy,
            candidates = candidates
        )
    }

    // --- 6. Stream Fallback (Circuit-Breaker + SSRF-Safe URL Check) ---
    fun resolveFallbackStream(videoId: String, quality: String): StreamFallbackResponse {
        if (!clientConfig.streamFallbackEnabled) {
            throw ApiException(
                statusCode = 503,
                code = "STREAM_FALLBACK_DISABLED",
                message = "Stream fallback is currently disabled"
            )
        }
        return circuitBreaker.execute {
            val resolved = streamFallbackResolver.resolve(videoId, quality, clock())
            validateSafeStreamUrl(resolved.streamUrl)
            resolved
        }
    }

    private fun validateSafeStreamUrl(rawUrl: String) {
        val violation = PipedHttpStreamFallbackResolver.validateStreamUrlReason(
            rawUrl = rawUrl,
            allowedHostSuffixes = allowedStreamHostSuffixes,
        )
        if (violation != null) {
            throw ApiException(502, "UNSAFE_STREAM_URL", violation)
        }
    }

    // --- 7. Cloud Lyrics & Community Offset ---
    fun getLyrics(trackId: String): CloudLyricsResponse? = lyricsStore[trackId]

    fun upsertLyricsOffsetVote(trackId: String, userId: String, offsetMs: Int): CloudLyricsResponse {
        val baseLyrics = lyricsStore.computeIfAbsent(trackId) {
            CloudLyricsResponse(
                trackId = trackId,
                syncedLrc = null,
                plainLyrics = null,
                isInstrumental = false,
                communityOffsetMs = 0,
                offsetVoteCount = 0
            )
        }
        val trackVotes = lyricsVotes.computeIfAbsent(trackId) { ConcurrentHashMap() }
        trackVotes[userId] = offsetMs

        val median = computeRobustMedian(trackVotes.values)
        val updated = baseLyrics.copy(
            communityOffsetMs = median,
            offsetVoteCount = trackVotes.size
        )
        lyricsStore[trackId] = updated
        return updated
    }

    fun computeRobustMedian(values: Collection<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        val n = sorted.size
        val mid = n / 2
        return if (n % 2 == 1) {
            sorted[mid]
        } else {
            ((sorted[mid - 1].toDouble() + sorted[mid].toDouble()) / 2.0).roundToInt()
        }
    }

    // --- 8. Playback Telemetry Batch (Strict Idempotency Contract) ---
    fun ingestPlaybackBatch(
        userId: String,
        idempotencyKey: String,
        request: PlaybackEventBatchRequest
    ): Pair<Int, PlaybackEventBatchResponse> {
        val payloadHash = Hashing.sha256Hex(canonicalJson.encodeToString(request))
        val compositeKey = "$userId:$idempotencyKey"
        val nowMs = clock()

        val existing = idempotencyStore.putIfAbsent(
            compositeKey,
            IdempotencyRecord.InFlight(payloadHash = payloadHash, startedAtMs = nowMs)
        )

        if (existing != null) {
            if (existing.payloadHash != payloadHash) {
                throw ApiException(
                    statusCode = 422,
                    code = "IDEMPOTENCY_KEY_REUSED",
                    message = "Idempotency-Key was already used with a different request payload"
                )
            }
            return when (existing) {
                is IdempotencyRecord.InFlight -> throw ApiException(
                    statusCode = 409,
                    code = "IDEMPOTENCY_IN_FLIGHT",
                    message = "A request with this Idempotency-Key is currently in progress"
                )
                is IdempotencyRecord.Completed -> {
                    200 to existing.response.copy(replayed = true)
                }
            }
        }

        return try {
            val bucket = userEvents.computeIfAbsent(userId) { CopyOnWriteArrayList() }
            var accepted = 0
            var duplicateSkipped = 0
            val useExternalStore = persistenceStore.backendKind != "in-memory"
            for (event in request.events) {
                val eventComposite = "$userId:${event.eventId}"
                val inserted = if (useExternalStore) {
                    // Propagate persistence errors so the idempotency claim is released for safe client retry
                    persistenceStore.appendPlaybackEvent(userId, event)
                } else {
                    if (seenUserEventIds.add(eventComposite)) {
                        persistenceStore.appendPlaybackEvent(userId, event)
                        true
                    } else {
                        false
                    }
                }
                if (inserted) {
                    bucket.add(event)
                    seenUserEventIds.add(eventComposite)
                    lazyIngestTrackFromEvent(event)
                    accepted += 1
                } else {
                    duplicateSkipped += 1
                }
            }
            val response = PlaybackEventBatchResponse(
                acceptedCount = accepted,
                duplicateSkippedCount = duplicateSkipped,
                replayed = false
            )
            idempotencyStore[compositeKey] = IdempotencyRecord.Completed(
                payloadHash = payloadHash,
                response = response,
                completedAtMs = clock()
            )
            202 to response
        } catch (ex: Exception) {
            // Release in-flight claim on unexpected failure so client can safely retry
            idempotencyStore.remove(compositeKey)
            throw ex
        }
    }

    // --- 9. Cloud Insights Summary ---
    private fun lazyIngestTrackFromEvent(event: PlaybackEventDto) {
        if (event.videoId.isBlank() || catalogByVideoId.containsKey(event.videoId)) return
        val resolvedChannelId = event.channelId.trim().ifBlank { "ch_ingested_${event.artistName.lowercase(Locale.ROOT).hashCode()}" }
        val knownTrust = trustEntries[resolvedChannelId]?.trustTier ?: "OFFICIAL_CHANNEL"
        val durationSec = ((event.durationMs / 1000L).toInt()).takeIf { it > 0 } ?: 180
        val dim = catalogByVideoId.values.firstOrNull()?.embedding?.size ?: EMBEDDING_DIM
        val track = CanonicalTrackDto(
            canonicalId = "ingested-${event.videoId}",
            primaryVideoId = event.videoId,
            title = event.title.trim(),
            artistName = event.artistName.trim(),
            channelId = resolvedChannelId,
            trustTier = knownTrust,
            durationSec = durationSec,
        )
        registerCatalogTrack(
            IndexedCatalogTrack(
                track = track,
                channelName = event.artistName.trim(),
                embedding = fallbackEmbeddingForSeed(event.videoId, dim),
            ),
        )
    }

    fun getInsightsSummary(userId: String, window: String): CloudInsightsSummaryResponse {
        val nowMs = clock()
        val cutoffMs = when (window) {
            "30d" -> nowMs - 30L * 24 * 60 * 60 * 1000L
            "365d" -> nowMs - 365L * 24 * 60 * 60 * 1000L
            else -> Long.MIN_VALUE
        }

        val events = if (persistenceStore.backendKind != "in-memory") {
            persistenceStore.loadPlaybackEvents(userId, cutoffMs.coerceAtLeast(0L))
        } else {
            userEvents[userId].orEmpty().filter { it.playedAtMs >= cutoffMs }
        }
        val totalPlayedMs = events.sumOf { it.playedMs }
        val totalListeningMinutes = totalPlayedMs / 60_000L
        val totalPlays = events.size

        val bucketCounts = linkedMapOf(
            "NIGHT" to 0L,
            "MORNING" to 0L,
            "AFTERNOON" to 0L,
            "EVENING" to 0L
        )
        for (e in events) {
            val bucket = when (e.localHour) {
                in 0..5 -> "NIGHT"
                in 6..11 -> "MORNING"
                in 12..17 -> "AFTERNOON"
                else -> "EVENING"
            }
            bucketCounts[bucket] = (bucketCounts[bucket] ?: 0L) + 1L
        }
        val peakTimeBucket = if (events.isEmpty()) {
            "EVENING"
        } else {
            bucketCounts.maxByOrNull { it.value }?.key ?: "EVENING"
        }

        val topArtists = events.groupBy { it.artistName }
            .map { (artist, list) ->
                CloudArtistStatDto(
                    artistName = artist,
                    playCount = list.size,
                    listeningMinutes = list.sumOf { it.playedMs } / 60_000L
                )
            }
            .sortedWith(compareByDescending<CloudArtistStatDto> { it.playCount }.thenByDescending { it.listeningMinutes })
            .take(10)

        val topTracks = events.groupBy { it.videoId }
            .map { (videoId, list) ->
                val latest = list.maxBy { it.playedAtMs }
                CloudTrackStatDto(
                    videoId = videoId,
                    title = latest.title,
                    artistName = latest.artistName,
                    playCount = list.size,
                    listeningMinutes = list.sumOf { it.playedMs } / 60_000L
                )
            }
            .sortedWith(compareByDescending<CloudTrackStatDto> { it.playCount }.thenByDescending { it.listeningMinutes })
            .take(10)

        return CloudInsightsSummaryResponse(
            window = window,
            totalListeningMinutes = totalListeningMinutes,
            totalPlays = totalPlays,
            peakTimeBucket = peakTimeBucket,
            topArtists = topArtists,
            topTracks = topTracks,
            timeDistribution = bucketCounts
        )
    }

    private fun timeOfDayEmbedding(localHour: Int, dim: Int): DoubleArray {
        val base = when (localHour) {
            in 0..5 -> doubleArrayOf(0.25, 0.35, 0.30, 0.65, 0.70, 0.40, 0.95, 0.45)
            in 6..11 -> doubleArrayOf(0.65, 0.85, 0.65, 0.55, 0.75, 0.60, 0.15, 0.50)
            in 12..17 -> doubleArrayOf(0.85, 0.75, 0.80, 0.30, 0.85, 0.65, 0.20, 0.75)
            else -> doubleArrayOf(0.55, 0.55, 0.55, 0.45, 0.80, 0.55, 0.75, 0.65)
        }
        return VectorMath.normalize(DoubleArray(dim) { i -> base[i % base.size] })
    }

    private fun fallbackEmbeddingForSeed(videoId: String, dim: Int): DoubleArray {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(videoId.toByteArray(StandardCharsets.UTF_8))
        val vec = DoubleArray(dim) { i ->
            ((digest[i % digest.size].toInt() and 0xFF) / 255.0)
        }
        return VectorMath.normalize(vec)
    }

    private fun seedDefaultCatalog() {
        val baseTime = 1_735_689_600_000L // 2025-01-01T00:00:00Z
        val channels = listOf(
            ChannelTrustEntryDto("UC_WEEKND_TOPIC", "The Weeknd - Topic", "OFFICIAL_ART_TRACK", true, false, baseTime + 1_000),
            ChannelTrustEntryDto("UC_DAFT_TOPIC", "Daft Punk - Topic", "OFFICIAL_ART_TRACK", true, false, baseTime + 2_000),
            ChannelTrustEntryDto("UC_DUA_OFFICIAL", "Dua Lipa", "OFFICIAL_CHANNEL", true, false, baseTime + 3_000),
            ChannelTrustEntryDto("UC_TAME_TOPIC", "Tame Impala - Topic", "OFFICIAL_ART_TRACK", true, false, baseTime + 4_000),
            ChannelTrustEntryDto("UC_BON_TOPIC", "Bon Iver - Topic", "OFFICIAL_ART_TRACK", true, false, baseTime + 5_000),
            ChannelTrustEntryDto("UC_REUPLOAD_UNO", "Lyrics Mania Unofficial", "NON_OFFICIAL", false, false, baseTime + 6_000)
        )
        channels.forEach { trustEntries[it.channelId] = it }

        // 8-dim acoustic embeddings: [energy, valence, tempo, acousticness, eraModern, vocalDensity, nocturnal, bass]
        val tracks = listOf(
            IndexedCatalogTrack(
                track = CanonicalTrackDto(
                    canonicalId = "11111111-1111-4111-8111-111111111101",
                    primaryVideoId = "fHI8X4OXluQ",
                    isrc = "USUG11904206",
                    title = "Blinding Lights",
                    artistName = "The Weeknd",
                    channelId = "UC_WEEKND_TOPIC",
                    trustTier = "OFFICIAL_ART_TRACK",
                    releaseYear = 2020,
                    durationSec = 200,
                    loudnessLufs = -5.9,
                    bpm = 171.0,
                    energy = 0.80,
                    valence = 0.38
                ),
                channelName = "The Weeknd - Topic",
                embedding = doubleArrayOf(0.85, 0.45, 0.90, 0.10, 0.95, 0.70, 0.85, 0.80)
            ),
            // Alternate official upload of the SAME song title (must be deduplicated against seed!)
            IndexedCatalogTrack(
                track = CanonicalTrackDto(
                    canonicalId = "11111111-1111-4111-8111-111111111102",
                    primaryVideoId = "4NRXx6U8ABQ",
                    isrc = null,
                    title = "Blinding Lights (Official Music Video)",
                    artistName = "The Weeknd",
                    channelId = "UC_WEEKND_TOPIC",
                    trustTier = "OFFICIAL_CHANNEL",
                    releaseYear = 2020,
                    durationSec = 262,
                    loudnessLufs = -6.1,
                    bpm = 171.0,
                    energy = 0.80,
                    valence = 0.38
                ),
                channelName = "The Weeknd",
                embedding = doubleArrayOf(0.85, 0.45, 0.90, 0.10, 0.95, 0.70, 0.85, 0.80)
            ),
            // High-energy synthpop official track (similar to Blinding Lights)
            IndexedCatalogTrack(
                track = CanonicalTrackDto(
                    canonicalId = "11111111-1111-4111-8111-111111111103",
                    primaryVideoId = "TUVcZfQe-Kw",
                    isrc = "GBAHT1901299",
                    title = "Levitating",
                    artistName = "Dua Lipa",
                    channelId = "UC_DUA_OFFICIAL",
                    trustTier = "OFFICIAL_CHANNEL",
                    releaseYear = 2020,
                    durationSec = 203,
                    loudnessLufs = -5.2,
                    bpm = 103.0,
                    energy = 0.82,
                    valence = 0.91
                ),
                channelName = "Dua Lipa",
                embedding = doubleArrayOf(0.84, 0.88, 0.75, 0.12, 0.95, 0.78, 0.55, 0.82)
            ),
            // Electronic nocturnal official art track
            IndexedCatalogTrack(
                track = CanonicalTrackDto(
                    canonicalId = "11111111-1111-4111-8111-111111111104",
                    primaryVideoId = "5NV6Rdv1a3I",
                    isrc = "USQX91300108",
                    title = "Get Lucky",
                    artistName = "Daft Punk",
                    channelId = "UC_DAFT_TOPIC",
                    trustTier = "OFFICIAL_ART_TRACK",
                    releaseYear = 2013,
                    durationSec = 248,
                    loudnessLufs = -7.8,
                    bpm = 116.0,
                    energy = 0.79,
                    valence = 0.86
                ),
                channelName = "Daft Punk - Topic",
                embedding = doubleArrayOf(0.80, 0.82, 0.78, 0.15, 0.80, 0.65, 0.75, 0.85)
            ),
            // Psychedelic indie official art track
            IndexedCatalogTrack(
                track = CanonicalTrackDto(
                    canonicalId = "11111111-1111-4111-8111-111111111105",
                    primaryVideoId = "sBzrzS1Ag_g",
                    isrc = "AUUM71500303",
                    title = "The Less I Know The Better",
                    artistName = "Tame Impala",
                    channelId = "UC_TAME_TOPIC",
                    trustTier = "OFFICIAL_ART_TRACK",
                    releaseYear = 2015,
                    durationSec = 216,
                    loudnessLufs = -6.9,
                    bpm = 117.0,
                    energy = 0.74,
                    valence = 0.78
                ),
                channelName = "Tame Impala - Topic",
                embedding = doubleArrayOf(0.72, 0.70, 0.72, 0.25, 0.85, 0.55, 0.65, 0.88)
            ),
            // Acoustic / chill folk official art track (orthogonal direction for skip-pivot testing)
            IndexedCatalogTrack(
                track = CanonicalTrackDto(
                    canonicalId = "11111111-1111-4111-8111-111111111106",
                    primaryVideoId = "TWcyIpul8OE",
                    isrc = "USJ5G1100203",
                    title = "Holocene",
                    artistName = "Bon Iver",
                    channelId = "UC_BON_TOPIC",
                    trustTier = "OFFICIAL_ART_TRACK",
                    releaseYear = 2011,
                    durationSec = 337,
                    loudnessLufs = -12.4,
                    bpm = 74.0,
                    energy = 0.28,
                    valence = 0.22
                ),
                channelName = "Bon Iver - Topic",
                embedding = doubleArrayOf(0.10, 0.12, 0.12, 0.98, 0.40, 0.25, 0.90, 0.08)
            ),
            // Non-official reupload (MUST be filtered out unless explicitly in likedVideoIds!)
            IndexedCatalogTrack(
                track = CanonicalTrackDto(
                    canonicalId = "11111111-1111-4111-8111-111111111107",
                    primaryVideoId = "UnoffReup99",
                    isrc = null,
                    title = "Midnight Synth Remix Slowed Reverb",
                    artistName = "Fan Uploader",
                    channelId = "UC_REUPLOAD_UNO",
                    trustTier = "NON_OFFICIAL",
                    releaseYear = 2024,
                    durationSec = 240,
                    loudnessLufs = -8.5,
                    bpm = 160.0,
                    energy = 0.84,
                    valence = 0.42
                ),
                channelName = "Lyrics Mania Unofficial",
                embedding = doubleArrayOf(0.86, 0.44, 0.89, 0.10, 0.96, 0.68, 0.86, 0.81)
            )
        )
        tracks.forEach { indexedTrack ->
            catalogByVideoId[indexedTrack.track.primaryVideoId] = IndexedCatalogTrack(
                track = indexedTrack.track,
                channelName = indexedTrack.channelName,
                embedding = VectorMath.normalize(indexedTrack.embedding)
            )
        }

        lyricsStore["fHI8X4OXluQ"] = CloudLyricsResponse(
            trackId = "fHI8X4OXluQ",
            syncedLrc = "[00:27.40]I've been tryna call\n[00:30.20]I've been on my own for long enough",
            plainLyrics = "I've been tryna call\nI've been on my own for long enough",
            isInstrumental = false,
            communityOffsetMs = 0,
            offsetVoteCount = 0
        )
    }

    companion object {
        const val EMBEDDING_DIM = 8
        const val SHARE_ID_LENGTH = 10
        const val MAX_SHARED_PLAYLISTS = 10_000
        private const val SHARE_ID_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"

        val DEFAULT_ALLOWED_STREAM_HOST_SUFFIXES: Set<String> = setOf("googlevideo.com")

        fun defaultClientConfig(): ClientConfigResponse = ClientConfigResponse(
            minClientVersionCode = 12,
            streamFallbackEnabled = true,
            hybridRecommenderTimeoutMs = 1200L,
            telemetryBatchMaxSize = 100,
            recommenderWeights = RecommenderWeightsDto(
                acoustic = 0.35,
                coListening = 0.40,
                era = 0.15,
                diversity = 0.10
            )
        )
    }
}
