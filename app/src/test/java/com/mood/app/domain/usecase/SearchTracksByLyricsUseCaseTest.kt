package com.mood.app.domain.usecase

import com.mood.app.domain.model.CachedLyricText
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.MusicRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTracksByLyricsUseCaseTest {

    private fun officialTrack(id: String, title: String, artist: String = "Artist $id"): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 210,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w544-h544",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    )

    @Test
    fun confirmsCandidateAtRank6OutOf8AndPromotesItToTop() = runTest {
        val candidates = (1..9).map { idx ->
            officialTrack(id = "t$idx", title = "Song $idx", artist = "Artist $idx")
        }
        val targetRank6 = candidates[5] // 0-based index 5 = rank #6
        val targetRank9 = candidates[8] // 0-based index 8 = rank #9 (beyond top 8 limit)

        val musicRepo = mockk<MusicRepository>()
        coEvery { musicRepo.searchTracksByLyrics(any(), any()) } returns Result.success(candidates)

        val lyricsRepo = mockk<LyricsRepository>()
        coEvery { lyricsRepo.searchCachedLyricsBySnippet(any(), any()) } returns emptyList()
        coEvery { lyricsRepo.getOrFetchRawLyrics(any()) } answers {
            val candidate = firstArg<Track>()
            when (candidate.id) {
                targetRank6.id -> CachedLyricText(
                    trackId = candidate.id,
                    plainLyrics = "いつものように笑ってたんだ\nまた明日ね",
                    syncedLrc = null,
                    isInstrumental = false,
                )
                else -> CachedLyricText(
                    trackId = candidate.id,
                    plainLyrics = "Unrelated verse line",
                    syncedLrc = null,
                    isInstrumental = false,
                )
            }
        }

        val useCase = SearchTracksByLyricsUseCase(
            musicRepository = musicRepo,
            lyricsRepository = lyricsRepo,
        )

        val result = useCase(rawQuery = "itsumo no you ni waratteta", limit = 10)
        assertTrue(result.isSuccess)
        val matches = result.getOrThrow()

        assertEquals(targetRank6.id, matches.first().track.id)
        assertTrue(matches.first().isConfirmedByLyrics)
        assertEquals("いつものように笑ってたんだ", matches.first().matchedSnippet)

        // Confirmations run on top 8 candidates (including rank #6) and do NOT fetch rank #9
        coVerify(exactly = 1) { lyricsRepo.getOrFetchRawLyrics(targetRank6) }
        coVerify(exactly = 0) { lyricsRepo.getOrFetchRawLyrics(targetRank9) }
    }
}
