package com.mood.app.data.local.media

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.mood.app.domain.model.SearchFilterType
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.library.LibraryTab
import com.mood.app.feature.library.LibraryViewModel
import com.mood.app.feature.search.SearchViewModel
import com.mood.app.media.cache.LocalBypassDataSourceFactory
import com.mood.app.media.cache.LocalUriClassifier
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalAudioAndBypassTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun permissionHelper_selectsLeastPrivilegeByApiLevel() {
        assertEquals(
            Manifest.permission.READ_MEDIA_AUDIO,
            LocalAudioPermissionHelper.requiredPermission(Build.VERSION_CODES.TIRAMISU),
        )
        assertEquals(
            Manifest.permission.READ_MEDIA_AUDIO,
            LocalAudioPermissionHelper.requiredPermission(35),
        )
        assertEquals(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            LocalAudioPermissionHelper.requiredPermission(Build.VERSION_CODES.S_V2),
        )
    }

    @Test
    fun mediaStoreMapper_mapsSanitizesAndFiltersLocalTracks() {
        val mapped = MediaStoreTrackMapper.fromMediaStoreRow(
            mediaId = 42L,
            rawTitle = "  Midnight Drive (FLAC) ",
            rawArtist = "<unknown>",
            rawAlbum = "",
            albumId = 7L,
            durationMs = 215_400L,
            contentUri = "content://media/external/audio/media/42",
        )
        assertEquals("local:42", mapped.id)
        assertEquals("Midnight Drive (FLAC)", mapped.title)
        assertEquals("Unknown Artist", mapped.artistName)
        assertEquals("Device Storage", mapped.albumName)
        assertEquals(215, mapped.durationSec)
        assertEquals("content://media/external/audio/albumart/7", mapped.artworkUrl)
        assertTrue(mapped.isLocalDeviceTrack)
        assertFalse(mapped.isDownloadAllowed)

        val second = MediaStoreTrackMapper.fromMediaStoreRow(
            mediaId = 43L,
            rawTitle = "Acoustic Morning",
            rawArtist = "Nadia",
            rawAlbum = "Coffee Sessions",
            albumId = 0L,
            durationMs = 180_000L,
            contentUri = "content://media/external/audio/media/43",
        )
        assertEquals("", second.artworkUrl)
        assertEquals(1, MediaStoreTrackMapper.filterTracks(listOf(mapped, second), "nadia").size)
        assertEquals(1, MediaStoreTrackMapper.filterTracks(listOf(mapped, second), "coffee").size)
        assertEquals(2, MediaStoreTrackMapper.filterTracks(listOf(mapped, second), "   ").size)
    }

    @Test
    fun localBypassDataSource_routesContentAndFileDirectlyAndHttpToRemoteCache() {
        assertTrue(LocalUriClassifier.isLocalMediaUri(Uri.parse("content://media/external/audio/media/1")))
        assertTrue(LocalUriClassifier.isLocalMediaUri(Uri.parse("file:///storage/emulated/0/Music/a.mp3")))
        assertFalse(LocalUriClassifier.isLocalMediaUri(Uri.parse("https://www.youtube.com/watch?v=abc")))

        val localSource = mockk<DataSource>(relaxed = true)
        val remoteSource = mockk<DataSource>(relaxed = true)
        every { localSource.open(any()) } returns 1024L
        every { remoteSource.open(any()) } returns 2048L

        val factory = LocalBypassDataSourceFactory(
            localFactory = DataSource.Factory { localSource },
            remoteCacheFactory = DataSource.Factory { remoteSource },
        )
        val dataSource = factory.createDataSource()

        val localSpec = DataSpec(Uri.parse("content://media/external/audio/media/99"))
        assertEquals(1024L, dataSource.open(localSpec))
        verify(exactly = 1) { localSource.open(localSpec) }
        verify(exactly = 0) { remoteSource.open(any()) }
        dataSource.close()

        val remoteSpec = DataSpec(Uri.parse("https://www.youtube.com/watch?v=test123"))
        assertEquals(2048L, dataSource.open(remoteSpec))
        verify(exactly = 1) { remoteSource.open(remoteSpec) }
        dataSource.close()
    }

    @Test
    fun libraryAndSearchViewModels_scanAndSearchLocalAudioTracks() = runTest {
        val sampleLocal = MediaStoreTrackMapper.fromMediaStoreRow(
            mediaId = 101L,
            rawTitle = "Sunset Lo-Fi",
            rawArtist = "Local Producer",
            rawAlbum = "Downloads",
            albumId = 5L,
            durationMs = 190_000L,
            contentUri = "content://media/external/audio/media/101",
        )
        val localFlow = MutableStateFlow<List<Track>>(emptyList())
        val localRepo = mockk<LocalAudioRepository>()
        every { localRepo.localTracks } returns localFlow
        every { localRepo.hasReadAudioPermission() } returns true
        coEvery { localRepo.refreshLocalTracks() } coAnswers {
            localFlow.value = listOf(sampleLocal)
            Result.success(listOf(sampleLocal))
        }
        coEvery { localRepo.searchLocalTracks(any()) } coAnswers {
            MediaStoreTrackMapper.filterTracks(listOf(sampleLocal), firstArg())
        }

        val authRepo = mockk<AuthRepository>(relaxed = true)
        every { authRepo.currentUser } returns MutableStateFlow(UserProfile("u1", "a@b.c", "Tester"))
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTracks(any()) } returns flowOf(emptyList())
        every { libraryRepo.observeLikedTrackIds(any()) } returns flowOf(emptySet())
        every { libraryRepo.observePlaylists(any()) } returns flowOf(emptyList())
        every { libraryRepo.observeRecentSearches(any()) } returns flowOf(emptyList())
        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadedTracks(any()) } returns flowOf(emptyList())
        every { downloadRepo.observeDownloadStates(any()) } returns flowOf(emptyMap())
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        val toggleLike = mockk<ToggleLikeTrackUseCase>(relaxed = true)
        val downloadTrack = mockk<DownloadTrackUseCase>(relaxed = true)

        val libraryVm = LibraryViewModel(
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = toggleLike,
            downloadTrackUseCase = downloadTrack,
            downloadTrackBatchUseCase = DownloadTrackBatchUseCase(authRepo, downloadTrack),
            localAudioRepository = localRepo,
        )
        libraryVm.selectTab(LibraryTab.LOCAL)
        advanceUntilIdle()

        assertEquals(listOf(sampleLocal), libraryVm.uiState.value.localTracks)
        assertTrue(libraryVm.uiState.value.hasLocalAudioPermission)

        val searchVm = SearchViewModel(
            searchTracksUseCase = mockk<SearchTracksUseCase>(relaxed = true),
            musicRepository = null,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = toggleLike,
            downloadTrackUseCase = downloadTrack,
            searchNavigationCoordinator = null,
            localAudioRepository = localRepo,
        )
        runCurrent()
        searchVm.onFilterSelected(SearchFilterType.LOCAL)
        advanceUntilIdle()

        assertEquals(listOf(sampleLocal), searchVm.uiState.value.localResults)
        searchVm.playLocalTrack(sampleLocal)
        advanceUntilIdle()
        coVerify(exactly = 1) { playerRepo.playQueue(listOf(sampleLocal), 0) }
    }
}
