package com.mood.app.data.repository

import app.cash.turbine.test
import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.remote.lyrics.LrcLibResponse
import com.mood.app.domain.model.CachedLyricText
import com.mood.app.domain.model.LyricLine
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LyricsRepositoryImplTest {

    private lateinit var lyricsDao: LyricsDao
    private lateinit var lrcLibClient: LrcLibClient
    private lateinit var repository: LyricsRepositoryImpl

    private val track = Track(
        id = "yt_abc",
        title = "Night Drive",
        artistName = "MOOD Band",
        albumName = "V2",
        albumId = "alb_1",
        durationSec = 210,
        artworkUrl = "https://example.com/art.jpg",
        streamUrl = "https://example.com/audio.m4a",
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    @Before
    fun setUp() {
        lyricsDao = mockk(relaxed = true)
        lrcLibClient = mockk()
        repository = LyricsRepositoryImpl(lyricsDao, lrcLibClient)
    }

    @Test
    fun observeLyrics_emitsCachedRoomEntryWithoutCallingRemote() = runTest {
        coEvery { lyricsDao.getLyrics("yt_abc") } returns CachedLyricsEntity(
            trackId = "yt_abc",
            syncedLrc = "[00:05.00] Cached line",
            plainLyrics = "Cached line",
            isInstrumental = false,
            fetchedAt = System.currentTimeMillis(),
        )

        repository.observeLyrics(track).test {
            val state = awaitItem()
            assertTrue(state is LyricsState.Available)
            val available = state as LyricsState.Available
            assertEquals(listOf(LyricLine(5_000L, "Cached line")), available.lyrics.syncedLines)
            awaitComplete()
        }

        coVerify(exactly = 0) { lrcLibClient.fetchLyrics(any()) }
    }

    @Test
    fun observeLyrics_fetchesRemoteAndPersistsToRoomOnCacheMiss() = runTest {
        coEvery { lyricsDao.getLyrics("yt_abc") } returns null
        coEvery { lrcLibClient.fetchLyrics(track) } returns LrcLibResponse(
            syncedLrc = "[00:10.00] Remote line",
            plainLyrics = "Remote line",
            isInstrumental = false,
        )

        repository.observeLyrics(track).test {
            assertEquals(LyricsState.Loading, awaitItem())
            val state = awaitItem()
            assertTrue(state is LyricsState.Available)
            assertEquals(
                listOf(LyricLine(10_000L, "Remote line")),
                (state as LyricsState.Available).lyrics.syncedLines,
            )
            awaitComplete()
        }

        coVerify(exactly = 1) {
            lyricsDao.upsertLyrics(
                match {
                    it.trackId == "yt_abc" &&
                        it.syncedLrc == "[00:10.00] Remote line" &&
                        !it.isInstrumental
                },
            )
        }
    }

    @Test
    fun observeLyrics_emitsUnavailableWithoutCachingWhenRemoteHasNoMatch() = runTest {
        coEvery { lyricsDao.getLyrics("yt_abc") } returns null
        coEvery { lrcLibClient.fetchLyrics(track) } returns null

        repository.observeLyrics(track).test {
            assertEquals(LyricsState.Loading, awaitItem())
            assertEquals(LyricsState.Unavailable, awaitItem())
            awaitComplete()
        }

        coVerify(exactly = 0) { lyricsDao.upsertLyrics(any()) }
    }

    @Test
    fun observeLyrics_emitsErrorWhenRemoteThrowsIOException() = runTest {
        coEvery { lyricsDao.getLyrics("yt_abc") } returns null
        coEvery { lrcLibClient.fetchLyrics(track) } throws IOException("timeout")

        repository.observeLyrics(track).test {
            assertEquals(LyricsState.Loading, awaitItem())
            assertTrue(awaitItem() is LyricsState.Error)
            awaitComplete()
        }
    }

    @Test
    fun searchCachedLyricsBySnippet_mapsRoomEntitiesToDomainModel() = runTest {
        coEvery { lyricsDao.searchByLyricSnippet("night drive", 8) } returns listOf(
            CachedLyricsEntity(
                trackId = "yt_abc",
                syncedLrc = "[00:05.00] Night drive",
                plainLyrics = "Night drive",
                isInstrumental = false,
                fetchedAt = 1_000L,
            ),
        )

        val result = repository.searchCachedLyricsBySnippet("night drive", 8)
        assertEquals(
            listOf(
                CachedLyricText(
                    trackId = "yt_abc",
                    plainLyrics = "Night drive",
                    syncedLrc = "[00:05.00] Night drive",
                    isInstrumental = false,
                ),
            ),
            result,
        )
    }

    @Test
    fun getOrFetchRawLyrics_fetchesRemoteAndWritesThroughToRoomOnCacheMiss() = runTest {
        coEvery { lyricsDao.getLyrics("yt_abc") } returns null
        coEvery { lrcLibClient.fetchLyrics(track) } returns LrcLibResponse(
            syncedLrc = "[00:10.00] Remote line",
            plainLyrics = "Remote line",
            isInstrumental = false,
        )

        val fetched = repository.getOrFetchRawLyrics(track)
        assertEquals(
            CachedLyricText(
                trackId = "yt_abc",
                plainLyrics = "Remote line",
                syncedLrc = "[00:10.00] Remote line",
                isInstrumental = false,
            ),
            fetched,
        )
        coVerify(exactly = 1) { lyricsDao.upsertLyrics(match { it.trackId == "yt_abc" }) }
    }
}
