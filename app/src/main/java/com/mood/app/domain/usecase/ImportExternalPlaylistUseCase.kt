package com.mood.app.domain.usecase

import com.mood.app.data.remote.playlist.ExternalPlaylistImportClient
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.domain.model.ExternalPlaylistSource
import com.mood.app.domain.model.ExternalTrackSeed
import com.mood.app.domain.model.PlaylistImportProgress
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Orchestrates importing a public Spotify or YouTube / YouTube Music playlist URL into the user's
 * library with real-time progress reporting, Official-First track matching, bounded concurrency,
 * and track-ID deduplication.
 */
class ImportExternalPlaylistUseCase @Inject constructor(
    private val importClient: ExternalPlaylistImportClient,
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
) {

    fun import(
        userId: String,
        rawUrl: String,
        customPlaylistName: String? = null,
    ): Flow<PlaylistImportProgress> = flow {
        emit(PlaylistImportProgress.FetchingMetadata)

        if (userId.isBlank()) {
            emit(PlaylistImportProgress.Failed("Sesi pengguna tidak valid."))
            return@flow
        }
        if (rawUrl.isBlank()) {
            emit(PlaylistImportProgress.Failed("Masukkan tautan playlist terlebih dahulu."))
            return@flow
        }

        val fetchedSeed = importClient.fetchPlaylist(rawUrl).getOrElse { error ->
            if (error is CancellationException) throw error
            emit(
                PlaylistImportProgress.Failed(
                    error.message?.takeIf { it.isNotBlank() } ?: "Gagal membaca tautan playlist.",
                ),
            )
            return@flow
        }

        val playlistTitle = customPlaylistName?.trim()?.takeIf { it.isNotBlank() }
            ?: fetchedSeed.title.trim().ifBlank { DEFAULT_PLAYLIST_TITLE }

        val cappedResolvedTracks = fetchedSeed.resolvedTracks
            .take(ExternalPlaylistImportClient.MAX_IMPORT_TRACKS)
        val cappedTrackSeeds = fetchedSeed.tracks
            .take(ExternalPlaylistImportClient.MAX_IMPORT_TRACKS)

        val useDirectYouTubeTracks =
            fetchedSeed.source == ExternalPlaylistSource.YOUTUBE && cappedResolvedTracks.isNotEmpty()
        val totalCount = if (useDirectYouTubeTracks) cappedResolvedTracks.size else cappedTrackSeeds.size

        if (totalCount == 0) {
            emit(PlaylistImportProgress.Failed("Playlist kosong atau tidak memiliki lagu yang dapat diimpor."))
            return@flow
        }

        val matchedTracks: List<Track> = if (useDirectYouTubeTracks) {
            val filtered = cappedResolvedTracks
                .filter { YouTubeMapper.isQualityMusicTrack(it) }
                .distinctBy { it.id }
            emit(
                PlaylistImportProgress.MatchingTracks(
                    playlistTitle = playlistTitle,
                    matchedCount = filtered.size,
                    processedCount = totalCount,
                    totalCount = totalCount,
                ),
            )
            filtered
        } else {
            emit(
                PlaylistImportProgress.MatchingTracks(
                    playlistTitle = playlistTitle,
                    matchedCount = 0,
                    processedCount = 0,
                    totalCount = totalCount,
                ),
            )

            val matchedByIndex = arrayOfNulls<Track>(cappedTrackSeeds.size)
            val seenTrackIds = HashSet<String>()
            var processedCount = 0
            var matchedCount = 0
            val resultChannel = Channel<Pair<Int, Track?>>(Channel.UNLIMITED)
            val semaphore = Semaphore(MAX_CONCURRENT_MATCHES)

            coroutineScope {
                val producerJob = launch {
                    try {
                        coroutineScope {
                            cappedTrackSeeds.forEachIndexed { index, trackSeed ->
                                launch {
                                    semaphore.withPermit {
                                        val match = matchTrackSeed(trackSeed)
                                        resultChannel.send(index to match)
                                    }
                                }
                            }
                        }
                    } finally {
                        resultChannel.close()
                    }
                }

                for ((index, candidate) in resultChannel) {
                    processedCount++
                    if (candidate != null && seenTrackIds.add(candidate.id)) {
                        matchedByIndex[index] = candidate
                        matchedCount++
                    }
                    emit(
                        PlaylistImportProgress.MatchingTracks(
                            playlistTitle = playlistTitle,
                            matchedCount = matchedCount,
                            processedCount = processedCount,
                            totalCount = totalCount,
                        ),
                    )
                }
                producerJob.join()
            }

            matchedByIndex.filterNotNull()
        }

        if (matchedTracks.isEmpty()) {
            emit(PlaylistImportProgress.Failed("Tidak ditemukan lagu yang cocok untuk diimpor."))
            return@flow
        }

        emit(
            PlaylistImportProgress.SavingPlaylist(
                playlistTitle = playlistTitle,
                matchedCount = matchedTracks.size,
            ),
        )

        val description = when (fetchedSeed.source) {
            ExternalPlaylistSource.SPOTIFY -> "Diimpor dari Spotify"
            ExternalPlaylistSource.YOUTUBE -> "Diimpor dari YouTube"
        }

        val createdPlaylist = libraryRepository.createPlaylist(
            userId = userId,
            name = playlistTitle,
            description = description,
        ).getOrElse { error ->
            if (error is CancellationException) throw error
            emit(
                PlaylistImportProgress.Failed(
                    error.message?.takeIf { it.isNotBlank() } ?: "Gagal membuat playlist baru.",
                ),
            )
            return@flow
        }

        var savedCount = 0
        for (track in matchedTracks) {
            val added = libraryRepository.addTrackToPlaylist(
                userId = userId,
                playlistId = createdPlaylist.id,
                track = track,
            )
            if (added.isSuccess) {
                savedCount++
            } else if (added.exceptionOrNull() is CancellationException) {
                throw added.exceptionOrNull() as CancellationException
            }
        }

        if (savedCount == 0) {
            emit(PlaylistImportProgress.Failed("Gagal menyimpan lagu ke playlist baru."))
            return@flow
        }

        emit(
            PlaylistImportProgress.Completed(
                playlistId = createdPlaylist.id,
                playlistTitle = createdPlaylist.name,
                matchedCount = savedCount,
                totalCount = totalCount,
                skippedCount = (totalCount - savedCount).coerceAtLeast(0),
            ),
        )
    }

    private suspend fun matchTrackSeed(seed: ExternalTrackSeed): Track? {
        val query = listOf(seed.title.trim(), seed.artistName.trim())
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (query.isBlank()) return null

        val candidates = musicRepository.searchTracks(
            query = query,
            page = 0,
            pageSize = MATCH_SEARCH_PAGE_SIZE,
        ).getOrElse { error ->
            if (error is CancellationException) throw error
            return null
        }
        if (candidates.isEmpty()) return null

        val ranked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = query,
            tracks = candidates,
        )
        return ranked.firstOrNull { YouTubeMapper.isQualityMusicTrack(it) }
            ?: ranked.firstOrNull()
    }

    private companion object {
        const val MAX_CONCURRENT_MATCHES = 4
        const val MATCH_SEARCH_PAGE_SIZE = 5
        const val DEFAULT_PLAYLIST_TITLE = "Playlist Impor"
    }
}
