package com.mood.app.domain.usecase

import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.CachedLyricText
import com.mood.app.domain.model.LyricSearchMatch
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.MusicRepository
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 3-stage lyric-to-song search orchestrator:
 * 1. Instant local cached lyrics lookup via [LyricsRepository] (SQLite LIKE with backslash escaping).
 * 2. Remote YouTube Music / YouTube lyric search with Official-First resolution.
 * 3. Parallel write-through lyrics confirmation on the top 8 unconfirmed Official candidates.
 */
class SearchTracksByLyricsUseCase @Inject constructor(
    private val musicRepository: MusicRepository,
    private val lyricsRepository: LyricsRepository,
) {

    suspend operator fun invoke(
        rawQuery: String,
        cachedTracksById: Map<String, Track> = emptyMap(),
        limit: Int = DEFAULT_LIMIT,
    ): Result<List<LyricSearchMatch>> {
        val cleaned = LyricSnippetMatcher.cleanLyricQuery(rawQuery)
        if (cleaned.isBlank()) return Result.success(emptyList())
        val safeLimit = limit.coerceAtLeast(1)

        // Stage 1: Instant local cached lyrics lookup via domain repository
        val escapedLower = LyricSnippetMatcher.escapeSqlLike(cleaned.lowercase(Locale.ROOT))
        val localCachedLyrics = runCatching {
            lyricsRepository.searchCachedLyricsBySnippet(
                escapedLowerQuery = escapedLower,
                limit = LOCAL_CACHE_LIMIT,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyList())

        val cachedLyricsByTrackId = HashMap<String, CachedLyricText>(localCachedLyrics.size)
        val stage1ConfirmedTracks = ArrayList<Track>()
        val confirmedSnippetsByTrackId = ConcurrentHashMap<String, String>()

        for (entry in localCachedLyrics) {
            cachedLyricsByTrackId[entry.trackId] = entry
            val track = cachedTracksById[entry.trackId] ?: continue
            val snippet = LyricSnippetMatcher.findMatchingSnippet(
                query = cleaned,
                plainLyrics = entry.plainLyrics,
                syncedLrc = entry.syncedLrc,
            )
            if (snippet != null) {
                stage1ConfirmedTracks.add(track)
                confirmedSnippetsByTrackId[track.id] = snippet
            }
        }

        // Stage 2: Remote lyric search (expand Indonesian colloquialisms for higher YouTube recall)
        val remoteQuery = LyricSnippetMatcher.expandIndonesianLyricSearchQuery(cleaned)
            .ifBlank { cleaned }
        val remoteResult = musicRepository.searchTracksByLyrics(
            lyricSnippet = remoteQuery,
            limit = safeLimit,
        )
        if (remoteResult.isFailure && stage1ConfirmedTracks.isEmpty()) {
            return Result.failure(
                remoteResult.exceptionOrNull() ?: IllegalStateException("Lyric search failed"),
            )
        }
        val remoteTracks = remoteResult.getOrDefault(emptyList())

        // Merge Stage 1 + Stage 2 deduplicating by artist-aware key while collapsing fan uploads
        // into matching Official versions and carrying over any confirmed snippet.
        val mergedCandidates = deduplicateCandidates(
            tracks = stage1ConfirmedTracks + remoteTracks,
            confirmedSnippetsByTrackId = confirmedSnippetsByTrackId,
        )
        if (mergedCandidates.isEmpty()) {
            return Result.success(emptyList())
        }

        // Stage 3: Parallel repository snippet confirmation on top 8 unconfirmed Official candidates.
        val candidatesToConfirm = mergedCandidates
            .filter { it.isOfficialMusic && !confirmedSnippetsByTrackId.containsKey(it.id) }
            .take(MAX_LRCLIB_CONFIRMATION_CANDIDATES)

        if (candidatesToConfirm.isNotEmpty()) {
            withTimeoutOrNull(LRCLIB_CONFIRMATION_TIMEOUT_MS) {
                coroutineScope {
                    candidatesToConfirm.map { candidate ->
                        async {
                            val cached = cachedLyricsByTrackId[candidate.id]
                                ?.takeIf { !it.plainLyrics.isNullOrBlank() || !it.syncedLrc.isNullOrBlank() }
                                ?: runCatching { lyricsRepository.getOrFetchRawLyrics(candidate) }
                                    .onFailure { if (it is CancellationException) throw it }
                                    .getOrNull()

                            val (plain, synced) = if (cached != null && !cached.isInstrumental) {
                                cached.plainLyrics to cached.syncedLrc
                            } else {
                                null to null
                            }

                            val snippet = LyricSnippetMatcher.findMatchingSnippet(
                                query = cleaned,
                                plainLyrics = plain,
                                syncedLrc = synced,
                            )
                            if (snippet != null) {
                                confirmedSnippetsByTrackId[candidate.id] = snippet
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        val matches = mergedCandidates.map { track ->
            val snippet = confirmedSnippetsByTrackId[track.id]
            LyricSearchMatch(
                track = track,
                matchedSnippet = snippet,
                isConfirmedByLyrics = snippet != null,
            )
        }

        val ranked = matches.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<LyricSearchMatch>> { it.value.isConfirmedByLyrics }
                    .thenByDescending { it.value.track.isOfficialMusic }
                    .thenByDescending { it.value.track.channelTrustTier.priorityRank }
                    .thenBy { it.index },
            )
            .map { it.value }
            .take(safeLimit)

        return Result.success(ranked)
    }

    private fun deduplicateCandidates(
        tracks: List<Track>,
        confirmedSnippetsByTrackId: MutableMap<String, String>,
    ): List<Track> {
        val chosen = ArrayList<Track>(tracks.size)
        val indexBySearchKey = HashMap<String, Int>(tracks.size)
        val seenIds = HashSet<String>(tracks.size)

        for (track in tracks) {
            if (!seenIds.add(track.id)) continue
            val searchKey = coreDedupKey(track)
            val existingIndex = indexBySearchKey[searchKey]
            if (existingIndex == null) {
                indexBySearchKey[searchKey] = chosen.size
                chosen.add(track)
            } else {
                val existing = chosen[existingIndex]
                val incomingBetter = isPreferredCandidate(
                    incoming = track,
                    existing = existing,
                    confirmedTrackIds = confirmedSnippetsByTrackId.keys,
                )
                if (incomingBetter) {
                    carryOverConfirmedSnippet(
                        fromTrackId = existing.id,
                        toTrackId = track.id,
                        confirmedSnippetsByTrackId = confirmedSnippetsByTrackId,
                    )
                    chosen[existingIndex] = track
                } else {
                    carryOverConfirmedSnippet(
                        fromTrackId = track.id,
                        toTrackId = existing.id,
                        confirmedSnippetsByTrackId = confirmedSnippetsByTrackId,
                    )
                }
            }
        }

        // Collapse non-official fan/lyric uploads whenever an Official version of the same core
        // song title is present, while keeping distinct Official artists' homonymous songs intact.
        val officialByCompactTitle = HashMap<String, Track>()
        for (track in chosen) {
            if (!track.isOfficialMusic) continue
            val compactTitle = compactTitleKey(track)
            if (compactTitle.isNotBlank()) {
                officialByCompactTitle.putIfAbsent(compactTitle, track)
            }
        }
        if (officialByCompactTitle.isEmpty()) return chosen

        val collapsed = ArrayList<Track>(chosen.size)
        for (track in chosen) {
            if (!track.isOfficialMusic) {
                val official = officialByCompactTitle[compactTitleKey(track)]
                if (official != null) {
                    carryOverConfirmedSnippet(
                        fromTrackId = track.id,
                        toTrackId = official.id,
                        confirmedSnippetsByTrackId = confirmedSnippetsByTrackId,
                    )
                    continue
                }
            }
            collapsed.add(track)
        }
        return collapsed
    }

    private fun carryOverConfirmedSnippet(
        fromTrackId: String,
        toTrackId: String,
        confirmedSnippetsByTrackId: MutableMap<String, String>,
    ) {
        if (fromTrackId == toTrackId) return
        val existingSnippet = confirmedSnippetsByTrackId[fromTrackId] ?: return
        confirmedSnippetsByTrackId.putIfAbsent(toTrackId, existingSnippet)
    }

    private fun isPreferredCandidate(
        incoming: Track,
        existing: Track,
        confirmedTrackIds: Set<String>,
    ): Boolean {
        if (incoming.isOfficialMusic != existing.isOfficialMusic) {
            return incoming.isOfficialMusic
        }
        if (incoming.channelTrustTier.priorityRank != existing.channelTrustTier.priorityRank) {
            return incoming.channelTrustTier.priorityRank > existing.channelTrustTier.priorityRank
        }
        val incomingConfirmed = incoming.id in confirmedTrackIds
        val existingConfirmed = existing.id in confirmedTrackIds
        return incomingConfirmed && !existingConfirmed
    }

    private fun coreDedupKey(track: Track): String =
        CoreSongTitleDeduplicator.searchDedupKey(track).ifBlank { track.id }

    private fun compactTitleKey(track: Track): String {
        val core = CoreSongTitleDeduplicator.extractCoreSongTitle(track)
        return CoreSongTitleDeduplicator.compactCoreKey(core)
    }

    private companion object {
        const val DEFAULT_LIMIT = 20
        const val LOCAL_CACHE_LIMIT = 8
        const val MAX_LRCLIB_CONFIRMATION_CANDIDATES = 8
        const val LRCLIB_CONFIRMATION_TIMEOUT_MS = 2_600L
    }
}
