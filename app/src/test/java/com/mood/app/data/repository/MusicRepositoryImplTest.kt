package com.mood.app.data.repository

import com.mood.app.data.remote.youtube.YouTubeMusicClient
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

class MusicRepositoryImplTest {

    private fun sampleTrack(id: String = "ZaI2IlHwmgQ") = Track(
        id = id,
        title = "Pump It",
        artistName = "Black Eyed Peas",
        albumName = "YouTube Music",
        albumId = "",
        durationSec = 213,
        artworkUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
    )

    @Test
    fun getTracksByMood_clampsNegativePageAndPageSize() = runTest {
        var capturedPage = -1
        var capturedSize = -1
        val fakeClient = object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int): List<Track> {
                capturedPage = page
                capturedSize = pageSize
                return listOf(sampleTrack())
            }
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = error("unused")
        }
        val repository = MusicRepositoryImpl(fakeClient)

        val result = repository.getTracksByMood(MoodCategory.ENERGETIC, page = -3, pageSize = 0)

        assertTrue(result.isSuccess)
        assertEquals(0, capturedPage)
        assertEquals(1, capturedSize)
        assertEquals("ZaI2IlHwmgQ", result.getOrThrow().single().id)
    }

    @Test
    fun searchTracks_mapsIoAndReCaptchaExceptionsToNetworkError() = runTest {
        val ioRepo = MusicRepositoryImpl(object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Track> {
                throw IOException("Network down")
            }
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = error("unused")
        })

        val ioResult = ioRepo.searchTracks("pump it")
        assertTrue(ioResult.isFailure)
        assertTrue(ioResult.exceptionOrNull() is AppError.NetworkError)

        val captchaRepo = MusicRepositoryImpl(object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Track> {
                throw ReCaptchaException("Rate limited", "https://youtube.com")
            }
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = error("unused")
        })

        val captchaResult = captchaRepo.searchTracks("pump it")
        assertTrue(captchaResult.isFailure)
        assertTrue(captchaResult.exceptionOrNull() is AppError.NetworkError)
    }

    @Test
    fun getCuratedPlaylistDetail_mapsExtractionExceptionToUnknownError() = runTest {
        val repo = MusicRepositoryImpl(object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String): Playlist {
                throw ExtractionException("Playlist unavailable")
            }
        })

        val result = repo.getCuratedPlaylistDetail("PL123")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AppError.UnknownError)
    }

    @Test
    fun searchTracks_propagatesCancellationException() = runTest {
        val gate = CompletableDeferred<Unit>()
        val repo = MusicRepositoryImpl(object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int): List<Track> {
                gate.complete(Unit)
                throw CancellationException("Cancelled")
            }
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = error("unused")
        })

        var caught: CancellationException? = null
        val job = launch {
            try {
                repo.searchTracks("pump it")
            } catch (ce: CancellationException) {
                caught = ce
                throw ce
            }
        }
        gate.await()
        job.join()

        assertTrue(caught != null)
    }

    @Test
    fun getCuratedPlaylists_returnsRemotePlaylistsFromClient() = runTest {
        val expected = Playlist(
            id = "PL_MOOD_1",
            name = "Energetic Hits",
            description = "YouTube Music",
            artworkUrl = "https://i.ytimg.com/vi/ZaI2IlHwmgQ/hqdefault.jpg",
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = emptyList(),
            trackCount = 25,
        )
        val repo = MusicRepositoryImpl(object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = listOf(expected)
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = expected
        })

        val playlists = repo.getCuratedPlaylists(0, 10).getOrThrow()
        assertEquals(listOf(expected), playlists)
    }

    @Test
    fun getRelatedTracks_delegatesAndClampsLimit() = runTest {
        val seed = sampleTrack("seed-1")
        val related = listOf(sampleTrack("rel-1"), sampleTrack("rel-2"))
        var capturedLimit = -1
        val repo = MusicRepositoryImpl(object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = throw UnsupportedOperationException()
            override suspend fun getRelatedTracks(track: Track, limit: Int): List<Track> {
                capturedLimit = limit
                return related
            }
        })

        val result = repo.getRelatedTracks(seed, limit = 0).getOrThrow()
        assertEquals(1, capturedLimit)
        assertEquals(related, result)
    }

    @Test
    fun getArtistAvatarUrl_delegatesToClientAndWrapsSuccess() = runTest {
        var capturedArtist: String? = null
        var capturedChannel: String? = null
        val repo = MusicRepositoryImpl(object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = throw UnsupportedOperationException()
            override suspend fun getArtistAvatarUrl(artistName: String, channelId: String?): String? {
                capturedArtist = artistName
                capturedChannel = channelId
                return "https://dz.example/tulus_xl.jpg"
            }
        })

        val result = repo.getArtistAvatarUrl("Tulus", "UC123").getOrThrow()
        assertEquals("Tulus", capturedArtist)
        assertEquals("UC123", capturedChannel)
        assertEquals("https://dz.example/tulus_xl.jpg", result)
    }
}
