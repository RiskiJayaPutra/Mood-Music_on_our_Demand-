package com.mood.app.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.HistoryEntity
import com.mood.app.data.local.db.LikedTrackEntity
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.local.prefs.PlaybackSnapshot
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.data.remote.firebase.RemoteTrackAffinity
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.remote.lyrics.LrcLibResponse
import com.mood.app.data.remote.youtube.NewPipeInitializer
import com.mood.app.data.remote.youtube.NewPipeYouTubeAudioStreamResolver
import com.mood.app.data.repository.LibraryRepositoryImpl
import com.mood.app.data.repository.LyricsRepositoryImpl
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.feature.widget.MoodWidgetUpdater
import com.mood.app.media.audio.CrossfadePolicy
import com.mood.app.media.audio.PlaybackAudioCoordinator
import com.mood.app.media.controller.PlayerControllerManager
import com.mood.app.media.controller.toDomainTrackOrNull
import com.mood.app.media.controller.toMediaItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V33SyncAndPlaybackTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun sampleTrack(
        id: String = "yt_abc123",
        title: String = "Midnight Echo",
        streamUrl: String = "https://www.youtube.com/watch?v=abc12345678",
    ) = Track(
        id = id,
        title = title,
        artistName = "MOOD Band",
        albumName = "V3",
        albumId = "alb_1",
        durationSec = 210,
        artworkUrl = "https://example.com/art.jpg",
        streamUrl = streamUrl,
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    private fun sampleLocalTrack(id: String = "local:42") = Track(
        id = id,
        title = "Offline Demo",
        artistName = "Local Artist",
        albumName = "Phone",
        albumId = "local_alb",
        durationSec = 180,
        artworkUrl = "content://media/external/audio/albumart/42",
        streamUrl = "content://media/external/audio/media/42",
        downloadUrl = null,
        isDownloadAllowed = false,
    )

    @Test
    fun `PB-09 CrossfadePolicy disables crossfade when shuffleEnabled is true`() {
        assertTrue(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 6,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 180_000L,
                suppressCrossfade = false,
                shuffleEnabled = false,
            ),
        )
        assertFalse(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 6,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 180_000L,
                suppressCrossfade = false,
                shuffleEnabled = true,
            ),
        )
    }

    @Test
    fun `PB-09 PlaybackAudioCoordinator single-consumes pending crossfade media id`() {
        val coordinator = PlaybackAudioCoordinator(
            loudnessNormalizationEnabled = MutableStateFlow(true),
            crossfadeDurationSec = MutableStateFlow(5),
        )
        coordinator.markCrossfadeTransition("yt_next_1")
        assertFalse(coordinator.consumeCrossfadeTransition("yt_other"))
        assertTrue(coordinator.consumeCrossfadeTransition("yt_next_1"))
        assertFalse(coordinator.consumeCrossfadeTransition("yt_next_1"))
    }

    @Test
    fun `PB-08 MediaItem toDomainTrackOrNull round-trips Track metadata`() {
        val original = sampleTrack(id = "yt_auto_1", title = "Auto Cruise")
        val item = original.toMediaItem()
        val reconstructed = item.toDomainTrackOrNull()

        assertNotNull(reconstructed)
        assertEquals(original.id, reconstructed!!.id)
        assertEquals(original.title, reconstructed.title)
        assertEquals(original.artistName, reconstructed.artistName)
        assertEquals(original.albumName, reconstructed.albumName)
        assertEquals(original.durationSec, reconstructed.durationSec)
        assertEquals(original.streamUrl, reconstructed.streamUrl)
        assertEquals(original.artworkUrl, reconstructed.artworkUrl)
    }

    @Test
    fun `DT-08 YouTubeAudioStreamResolver enforces LRU bound and single-flight deduplication`() {
        val initializer = mockk<NewPipeInitializer>(relaxed = true)
        val fetchCount = AtomicInteger(0)
        val startedLatch = CountDownLatch(1)
        val releaseLatch = CountDownLatch(1)

        val resolver = NewPipeYouTubeAudioStreamResolver(
            initializer = initializer,
            fetcher = { url ->
                val count = fetchCount.incrementAndGet()
                if (url.contains("dedupVideo1")) {
                    startedLatch.countDown()
                    releaseLatch.await(3, TimeUnit.SECONDS)
                }
                "https://cdn.example.com/audio/$count"
            },
            nowMs = { 10_000L },
            maxCacheEntries = 3,
        )

        val executor = Executors.newFixedThreadPool(2)
        try {
            val f1 = executor.submit<String> {
                resolver.resolveAudioUrlBlocking("https://www.youtube.com/watch?v=dedupVideo1")
            }
            assertTrue(startedLatch.await(2, TimeUnit.SECONDS))
            val f2 = executor.submit<String> {
                resolver.resolveAudioUrlBlocking("https://www.youtube.com/watch?v=dedupVideo1")
            }
            Thread.sleep(60)
            releaseLatch.countDown()

            assertEquals(f1.get(3, TimeUnit.SECONDS), f2.get(3, TimeUnit.SECONDS))
            assertEquals(1, fetchCount.get())
        } finally {
            executor.shutdownNow()
        }

        // Insert 4 more distinct videos; LRU cap of 3 must prevent unbounded growth.
        for (idx in 1..4) {
            resolver.resolveAudioUrlBlocking("https://www.youtube.com/watch?v=videoId0000$idx")
        }
        assertTrue(resolver.cachedStreamCount() <= 3)
    }

    @Test
    fun `DT-03 DT-05 DT-09 LibraryRepositoryImpl blocks local cloud sync, keeps local likes, and skips corrupt JSON`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val remoteLikedCalls = mutableListOf<String>()
            val remoteAffinityCalls = mutableListOf<String>()
            val remotePlaylistsSynced = mutableListOf<Playlist>()
            val remoteLikedFlow = MutableStateFlow<List<Pair<Track, Long>>>(emptyList())
            val remotePlaylistsFlow = MutableStateFlow<List<Pair<Playlist, Long>>>(emptyList())

            val fakeRemote = object : LibraryRemoteDataSource {
                override fun observeLikedTracks(userId: String) = remoteLikedFlow
                override fun observePlaylists(userId: String) = flowOf(emptyList<Playlist>())
                override fun observePlaylistsWithTimestamps(userId: String) = remotePlaylistsFlow
                override suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long) {
                    remoteLikedCalls += track.id
                }
                override suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long) {
                    remotePlaylistsSynced += playlist
                }
                override suspend fun deletePlaylist(userId: String, playlistId: String) = Unit
                override suspend fun upsertAffinity(userId: String, affinity: RemoteTrackAffinity) {
                    remoteAffinityCalls += affinity.track.id
                }
            }

            val repo = LibraryRepositoryImpl(db.libraryDao(), fakeRemote, json, appScope)
            val localTrack = sampleLocalTrack()
            val cloudTrack = sampleTrack(id = "yt_cloud_1")

            // Local track like & affinity stay strictly local (never sent to Firestore).
            assertTrue(repo.toggleLike("u1", localTrack).isSuccess)
            repo.recordTrackOutcome("u1", localTrack, 60_000L, isPositivePlay = true, isEarlySkip = false)
            assertTrue(remoteLikedCalls.isEmpty())
            assertTrue(remoteAffinityCalls.isEmpty())

            // Playlist containing local + cloud tracks strips local track from cloud payload.
            val created = repo.createPlaylist("u1", "Mix", "").getOrThrow()
            repo.addTrackToPlaylist("u1", created.id, cloudTrack)
            repo.addTrackToPlaylist("u1", created.id, localTrack)
            val lastCloudPlaylist = remotePlaylistsSynced.last()
            assertEquals(listOf(cloudTrack.id), lastCloudPlaylist.tracks.map { it.id })

            // Syncing remote liked tracks preserves local liked tracks instead of wiping them.
            remoteLikedFlow.value = listOf(cloudTrack to 5_000L)
            repo.syncFromRemote("u1")
            val likedIds = repo.observeLikedTracks("u1").first().map { it.id }.toSet()
            assertTrue(localTrack.id in likedIds)
            assertTrue(cloudTrack.id in likedIds)
            repo.detachRemoteListeners()

            // Corrupted Room JSON row is skipped gracefully instead of throwing in Flow.
            db.libraryDao().upsertLikedTrack(
                LikedTrackEntity(
                    userId = "u1",
                    trackId = "corrupt_1",
                    trackSnapshotJson = "{not valid json",
                    likedAt = 9_999L,
                ),
            )
            db.libraryDao().upsertHistory(
                HistoryEntity(
                    userId = "u1",
                    trackId = "corrupt_h",
                    trackSnapshotJson = "{broken",
                    playedAt = 9_999L,
                ),
            )
            val safeLiked = repo.observeLikedTracks("u1").first()
            assertEquals(2, safeLiked.size)
            val safeHistory = repo.observeHistory("u1").first()
            assertTrue(safeHistory.isEmpty())
        } finally {
            appScope.cancel()
            db.close()
        }
    }

    @Test
    fun `DT-11 LyricsRepositoryImpl refreshes expired cache and trims stale rows`() = runTest {
        val lyricsDao = mockk<LyricsDao>(relaxed = true)
        val lrcLibClient = mockk<LrcLibClient>()
        val now = 40L * 24L * 60L * 60L * 1000L // day 40
        val staleFetchedAt = 1_000L // > 30 days old
        val track = sampleTrack(id = "yt_lyrics_ttl")

        coEvery { lyricsDao.getLyrics(track.id) } returns CachedLyricsEntity(
            trackId = track.id,
            syncedLrc = "[00:01.00] Stale line",
            plainLyrics = "Stale line",
            isInstrumental = false,
            fetchedAt = staleFetchedAt,
        )
        coEvery { lrcLibClient.fetchLyrics(track) } returns LrcLibResponse(
            syncedLrc = "[00:02.00] Fresh line",
            plainLyrics = "Fresh line",
            isInstrumental = false,
        )

        val repo = LyricsRepositoryImpl(lyricsDao, lrcLibClient, nowMs = { now })
        repo.observeLyrics(track).test {
            val staleEmission = awaitItem() as LyricsState.Available
            assertEquals("Stale line", staleEmission.lyrics.plainLyrics)
            val freshEmission = awaitItem() as LyricsState.Available
            assertEquals("Fresh line", freshEmission.lyrics.plainLyrics)
            awaitComplete()
        }

        coVerify(exactly = 1) { lyricsDao.deleteExpiredLyrics(now - LyricsRepositoryImpl.LYRICS_CACHE_TTL_MS) }
        coVerify(exactly = 1) { lyricsDao.trimLyrics(LyricsRepositoryImpl.MAX_CACHED_LYRICS_ROWS) }
    }

    @Test
    fun `PB-13 MoodWidgetUpdater spawns single collector and reacts to buffering changes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val stateFlow = MutableStateFlow(PlaybackState(currentTrack = sampleTrack(), isPlaying = false, isBuffering = false))
        val playerRepo = mockk<PlayerRepository>()
        every { playerRepo.playbackState } returns stateFlow
        val updates = AtomicInteger(0)

        val updater = MoodWidgetUpdater(
            playerRepository = playerRepo,
            applicationScope = CoroutineScope(SupervisorJob() + dispatcher),
            updateWidgets = { updates.incrementAndGet() },
        )

        updater.ensureObserving()
        updater.ensureObserving()
        updater.ensureObserving()
        advanceUntilIdle()
        assertEquals(1, updates.get())

        stateFlow.value = stateFlow.value.copy(isBuffering = true)
        advanceUntilIdle()
        assertEquals(2, updates.get())

        // Duplicate identical key does not trigger extra update.
        stateFlow.value = stateFlow.value.copy(positionMs = 12_000L)
        advanceUntilIdle()
        assertEquals(2, updates.get())
    }

    @Test
    fun `PB-12 PlayerControllerManager respects cold-flow crossDeviceResumeEnabled false and rejects future clock skew`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = mockk<PlaybackPreferencesDataSource>()
        every { prefs.readPlaybackSnapshot("u1") } returns flowOf(
            PlaybackSnapshot(
                trackId = null,
                positionMs = 0L,
                shuffleEnabled = false,
                repeatMode = RepeatMode.OFF,
            ),
        )

        val libraryDao = mockk<com.mood.app.data.local.db.LibraryDao>(relaxed = true)
        val downloadDao = mockk<com.mood.app.data.local.db.DownloadOwnershipDao>(relaxed = true)
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(null)

        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepo.fetchRemotePlaybackSession("u1") } returns RemotePlaybackSession(
            track = sampleTrack(id = "yt_remote_1"),
            positionMs = 5_000L,
            updatedAtMs = System.currentTimeMillis() + 60L * 60L * 1000L, // +1h clock skew
            deviceName = "OtherPhone",
        )

        // Cold Flow (NOT a StateFlow!) just like SettingsRepositoryImpl.settings.
        val coldSettingsRepo = mockk<SettingsRepository>()
        every { coldSettingsRepo.settings } returns flow {
            emit(UserSettings(crossDeviceResumeEnabled = false))
        }

        val manager = PlayerControllerManager(
            preferencesDataSource = prefs,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadDao,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            json = json,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            mainDispatcher = dispatcher,
            settingsRepository = coldSettingsRepo,
            playerConnector = { error("Should not connect when nothing to restore") },
        )

        manager.restoreForUser("u1")
        coVerify(exactly = 0) { libraryRepo.fetchRemotePlaybackSession("u1") }

        // Now enable crossDeviceResume via cold Flow; future +1h remote timestamp must still be rejected.
        every { coldSettingsRepo.settings } returns flow {
            emit(UserSettings(crossDeviceResumeEnabled = true))
        }
        manager.restoreForUser("u1")
        coVerify(exactly = 1) { libraryRepo.fetchRemotePlaybackSession("u1") }
        assertEquals(null, manager.playbackState.value.currentTrack)
    }
}
