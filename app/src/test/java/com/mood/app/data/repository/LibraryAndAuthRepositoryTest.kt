package com.mood.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.remote.firebase.AuthDataSource
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.data.remote.firebase.RemoteTrackAffinity
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryAndAuthRepositoryTest {

    private lateinit var database: MoodDatabase
    private lateinit var libraryDao: LibraryDao
    private lateinit var repoScope: CoroutineScope
    private lateinit var fakeAuthDataSource: FakeAuthDataSource
    private lateinit var fakeRemoteDataSource: FakeLibraryRemoteDataSource
    private lateinit var libraryRepository: LibraryRepositoryImpl
    private lateinit var authRepository: AuthRepositoryImpl

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        libraryDao = database.libraryDao()
        repoScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())

        fakeAuthDataSource = FakeAuthDataSource()
        fakeRemoteDataSource = FakeLibraryRemoteDataSource()
        libraryRepository = LibraryRepositoryImpl(
            libraryDao = libraryDao,
            remoteDataSource = fakeRemoteDataSource,
            json = json,
            applicationScope = repoScope,
        )
        authRepository = AuthRepositoryImpl(
            authDataSource = fakeAuthDataSource,
            applicationScope = repoScope,
            remoteSyncSession = libraryRepository,
        )
    }

    @After
    fun tearDown() {
        repoScope.cancel()
        database.close()
    }

    @Test
    fun toggleLike_offline_writesOptimisticSnapshotToRoomAndSurvivesRemoteOfflineError() = runTest {
        val track = sampleTrack(id = "track-offline-1", title = "Offline Echo")
        fakeRemoteDataSource.writeError = IOException("Device is offline")

        val likeResult = libraryRepository.toggleLike("user-a", track)

        assertTrue(likeResult.isSuccess)
        assertEquals(true, likeResult.getOrNull())
        assertEquals(listOf(track), libraryRepository.observeLikedTracks("user-a").first())
        assertEquals(setOf(track.id), libraryRepository.observeLikedTrackIds("user-a").first())

        val unlikeResult = libraryRepository.toggleLike("user-a", track)

        assertTrue(unlikeResult.isSuccess)
        assertEquals(false, unlikeResult.getOrNull())
        assertTrue(libraryRepository.observeLikedTracks("user-a").first().isEmpty())
        assertTrue(libraryRepository.observeLikedTrackIds("user-a").first().isEmpty())
    }

    @Test
    fun syncFromRemote_projectsDenormalizedSnapshotsIntoRoomForActiveUidOnly() = runTest {
        val trackB = sampleTrack(id = "track-b-1", title = "User B Song")
        libraryRepository.toggleLike("user-b", trackB)
        libraryRepository.createPlaylist("user-b", "User B Playlist", "Keep safe")

        val trackA1 = sampleTrack(id = "track-a-1", title = "Morning Mist")
        val trackA2 = sampleTrack(id = "track-a-2", title = "Focus Pulse")
        val playlistA = Playlist(
            id = "pl-remote-a",
            name = "Remote Chill",
            description = "Synced from Firestore",
            artworkUrl = trackA1.artworkUrl,
            source = PlaylistSource.USER_LIBRARY,
            tracks = listOf(trackA1, trackA2),
            trackCount = 2,
        )
        fakeRemoteDataSource.setLikedTracks(
            "user-a",
            listOf(trackA1 to 1_000L, trackA2 to 2_000L),
        )
        fakeRemoteDataSource.setPlaylists("user-a", listOf(playlistA))

        val syncResult = libraryRepository.syncFromRemote("user-a")

        assertTrue(syncResult.isSuccess)
        val userALiked = libraryRepository.observeLikedTracks("user-a").first()
        assertEquals(listOf("track-a-2", "track-a-1"), userALiked.map { it.id })
        val userAPlaylists = libraryRepository.observePlaylists("user-a").first()
        assertEquals(1, userAPlaylists.size)
        assertEquals("Remote Chill", userAPlaylists.single().name)
        assertEquals(listOf(trackA1, trackA2), userAPlaylists.single().tracks)

        // User B's local data remains completely isolated and untouched.
        assertEquals(listOf(trackB), libraryRepository.observeLikedTracks("user-b").first())
        val userBPlaylists = libraryRepository.observePlaylists("user-b").first()
        assertEquals(1, userBPlaylists.size)
        assertEquals("User B Playlist", userBPlaylists.single().name)
    }

    @Test
    fun addAndRemoveTrackInPlaylist_updatesRoomOrderAndDeduplicatesTrackId() = runTest {
        val created = libraryRepository.createPlaylist(
            userId = "user-a",
            name = "Night Coding",
            description = "Deep focus",
        ).getOrThrow()

        val track1 = sampleTrack(id = "t-1", title = "First")
        val track2 = sampleTrack(id = "t-2", title = "Second")

        assertTrue(libraryRepository.addTrackToPlaylist("user-a", created.id, track1).isSuccess)
        assertTrue(libraryRepository.addTrackToPlaylist("user-a", created.id, track2).isSuccess)
        // Duplicate track1 should not be appended again.
        assertTrue(libraryRepository.addTrackToPlaylist("user-a", created.id, track1).isSuccess)

        val afterAdds = libraryRepository.observePlaylistDetail("user-a", created.id).first()!!
        assertEquals(listOf(track1, track2), afterAdds.tracks)
        assertEquals(2, afterAdds.trackCount)

        assertTrue(libraryRepository.removeTrackFromPlaylist("user-a", created.id, track1.id).isSuccess)

        val afterRemove = libraryRepository.observePlaylistDetail("user-a", created.id).first()!!
        assertEquals(listOf(track2), afterRemove.tracks)
        assertEquals(1, afterRemove.trackCount)
    }

    @Test
    fun signOut_clearsCurrentUserWithoutDeletingUidPartitionedRoomData() = runTest {
        val signInResult = authRepository.signInWithEmail("usera@mood.app", "password123")
        assertTrue(signInResult.isSuccess)
        assertEquals("user-a", authRepository.currentUser.value?.uid)

        val likedTrack = sampleTrack(id = "liked-1", title = "Saved Offline")
        val historyTrack = sampleTrack(id = "hist-1", title = "Played Recently")
        libraryRepository.toggleLike("user-a", likedTrack)
        val playlist = libraryRepository.createPlaylist("user-a", "Offline Mix", "").getOrThrow()
        libraryRepository.addTrackToPlaylist("user-a", playlist.id, likedTrack)
        libraryRepository.recordHistory("user-a", historyTrack)

        fakeRemoteDataSource.setLikedTracks("user-a", listOf(likedTrack to 1_000L))
        assertTrue(libraryRepository.syncFromRemote("user-a").isSuccess)
        assertTrue(fakeRemoteDataSource.activeCollectors > 0)

        authRepository.signOut()

        assertNull(authRepository.currentUser.value)
        // Remote Firestore listeners should be detached on signOut.
        assertFalse(fakeRemoteDataSource.activeCollectors > 0)

        // Room data partitioned under user-a MUST remain intact.
        assertEquals(listOf(likedTrack), libraryRepository.observeLikedTracks("user-a").first())
        assertEquals(1, libraryRepository.observePlaylists("user-a").first().size)
        assertEquals(listOf(historyTrack), libraryRepository.observeHistory("user-a").first())

        // Signing back in immediately sees preserved local data.
        assertTrue(authRepository.signInWithEmail("usera@mood.app", "password123").isSuccess)
        assertEquals("user-a", authRepository.currentUser.value?.uid)
        assertEquals(listOf(likedTrack), libraryRepository.observeLikedTracks("user-a").first())
    }

    @Test
    fun syncFromRemote_usesSingleCollectorPerStreamAndIgnoresStaleProjectionAfterDetach() = runTest {
        val track1 = sampleTrack(id = "s-1", title = "Initial")
        val track2 = sampleTrack(id = "s-2", title = "FollowUp")
        fakeRemoteDataSource.setLikedTracks("user-a", listOf(track1 to 1_000L))

        assertTrue(libraryRepository.syncFromRemote("user-a").isSuccess)
        // Exactly 1 collector for liked tracks + 1 for playlists (no double listener gap).
        assertEquals(2, fakeRemoteDataSource.activeCollectors)
        assertEquals(listOf(track1), libraryRepository.observeLikedTracks("user-a").first())

        // Continuous emission on the same collector must not be skipped.
        fakeRemoteDataSource.setLikedTracks("user-a", listOf(track1 to 1_000L, track2 to 2_000L))
        assertEquals(
            listOf("s-2", "s-1"),
            libraryRepository.observeLikedTracks("user-a").first().map { it.id },
        )

        libraryRepository.detachRemoteListeners()
        assertEquals(0, fakeRemoteDataSource.activeCollectors)

        // Verify stale emissions arriving as detach runs do not overwrite Room.
        val deferredLikedStream = MutableSharedFlow<List<Pair<Track, Long>>>()
        val deferredPlaylistStream = MutableSharedFlow<List<Playlist>>()
        val delayedRepo = LibraryRepositoryImpl(
            libraryDao = libraryDao,
            remoteDataSource = object : LibraryRemoteDataSource by fakeRemoteDataSource {
                override fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>> =
                    deferredLikedStream
                override fun observePlaylists(userId: String): Flow<List<Playlist>> =
                    deferredPlaylistStream
            },
            json = json,
            applicationScope = repoScope,
        )
        val syncCall = launch(start = CoroutineStart.UNDISPATCHED) {
            delayedRepo.syncFromRemote("user-a")
        }
        delayedRepo.detachRemoteListeners()
        val staleTrack = sampleTrack(id = "stale-1", title = "Stale")
        deferredLikedStream.emit(listOf(staleTrack to 9_999L))
        deferredPlaylistStream.emit(emptyList())
        syncCall.join()

        assertEquals(
            listOf("s-2", "s-1"),
            libraryRepository.observeLikedTracks("user-a").first().map { it.id },
        )
    }

    @Test
    fun concurrentPlaylistMutations_areSerializedWithoutClobberingTracks() = runTest {
        val playlist = libraryRepository.createPlaylist("user-a", "Concurrent Mix", "").getOrThrow()
        fakeRemoteDataSource.writeDelayMs = 15L
        val tracks = (1..5).map { idx -> sampleTrack(id = "c-$idx", title = "Track $idx") }

        coroutineScope {
            tracks.map { track ->
                async(Dispatchers.Default) {
                    libraryRepository.addTrackToPlaylist("user-a", playlist.id, track)
                }
            }.awaitAll()
        }

        val updated = libraryRepository.observePlaylistDetail("user-a", playlist.id).first()!!
        assertEquals(5, updated.trackCount)
        assertEquals(tracks.map { it.id }.toSet(), updated.tracks.map { it.id }.toSet())
    }

    @Test
    fun nonTransientRemoteError_rollsBackOptimisticRoomState() = runTest {
        val track1 = sampleTrack(id = "rb-1", title = "Existing Liked")
        val track2 = sampleTrack(id = "rb-2", title = "Rejected Track")
        assertTrue(libraryRepository.toggleLike("user-a", track1).isSuccess)
        val playlist = libraryRepository.createPlaylist("user-a", "Original Name", "Desc").getOrThrow()
        assertTrue(libraryRepository.addTrackToPlaylist("user-a", playlist.id, track1).isSuccess)

        fakeRemoteDataSource.writeError = FirebaseFirestoreException(
            "Permission denied",
            FirebaseFirestoreException.Code.PERMISSION_DENIED,
        )

        // Like new track fails -> rolled back (track2 not in Room)
        assertTrue(libraryRepository.toggleLike("user-a", track2).isFailure)
        assertEquals(listOf(track1), libraryRepository.observeLikedTracks("user-a").first())

        // Unlike existing track fails -> rolled back (track1 remains liked)
        assertTrue(libraryRepository.toggleLike("user-a", track1).isFailure)
        assertEquals(listOf(track1), libraryRepository.observeLikedTracks("user-a").first())

        // Create playlist fails -> rolled back (still only 1 playlist)
        assertTrue(libraryRepository.createPlaylist("user-a", "Should Rollback", "").isFailure)
        assertEquals(1, libraryRepository.observePlaylists("user-a").first().size)

        // Rename fails -> rolled back
        assertTrue(libraryRepository.renamePlaylist("user-a", playlist.id, "New Name").isFailure)
        assertEquals(
            "Original Name",
            libraryRepository.observePlaylistDetail("user-a", playlist.id).first()?.name,
        )

        // Add track fails -> rolled back
        assertTrue(libraryRepository.addTrackToPlaylist("user-a", playlist.id, track2).isFailure)
        assertEquals(
            listOf(track1),
            libraryRepository.observePlaylistDetail("user-a", playlist.id).first()?.tracks,
        )

        // Remove track fails -> rolled back
        assertTrue(libraryRepository.removeTrackFromPlaylist("user-a", playlist.id, track1.id).isFailure)
        assertEquals(
            listOf(track1),
            libraryRepository.observePlaylistDetail("user-a", playlist.id).first()?.tracks,
        )

        // Delete playlist fails -> rolled back
        assertTrue(libraryRepository.deletePlaylist("user-a", playlist.id).isFailure)
        assertEquals(1, libraryRepository.observePlaylists("user-a").first().size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun authRepository_seedsCurrentUserSynchronouslyAndSurvivesObserveError() = runTest {
        val initialProfile = UserProfile(
            uid = "cached-uid",
            email = "cached@mood.app",
            displayName = "Cached User",
        )
        val throwingAuthSource = object : AuthDataSource {
            override fun currentUserSnapshot(): UserProfile? = initialProfile
            override fun observeCurrentUser(): Flow<UserProfile?> = flow {
                throw IllegalStateException("Auth listener failed")
            }
            override suspend fun signInWithEmail(email: String, password: String) = initialProfile
            override suspend fun registerWithEmail(email: String, password: String, displayName: String) = initialProfile
            override suspend fun signInWithGoogleIdToken(idToken: String) = initialProfile
            override suspend fun signOut() = Unit
        }
        val scopedJob = SupervisorJob()
        val scope = CoroutineScope(scopedJob + UnconfinedTestDispatcher())
        try {
            val repo = AuthRepositoryImpl(
                authDataSource = throwingAuthSource,
                applicationScope = scope,
                remoteSyncSession = null,
            )
            assertEquals(initialProfile, repo.currentUser.value)
            assertTrue(scope.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun libraryRepository_treatsFirebaseNetworkExceptionAsOfflineTransient_andSurvivesPostReadyStreamError() = runTest {
        val track = sampleTrack(id = "net-1", title = "Network Track")
        fakeRemoteDataSource.writeError = FirebaseNetworkException("Network unreachable")

        val likeResult = libraryRepository.toggleLike("user-a", track)
        assertTrue(likeResult.isSuccess)
        assertEquals(listOf(track), libraryRepository.observeLikedTracks("user-a").first())

        val postReadyErrorRepo = LibraryRepositoryImpl(
            libraryDao = libraryDao,
            remoteDataSource = object : LibraryRemoteDataSource by fakeRemoteDataSource {
                override fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>> = flow {
                    emit(listOf(track to 1_000L))
                    throw IllegalStateException("Post-ready listener error")
                }
                override fun observePlaylists(userId: String): Flow<List<Playlist>> = flow {
                    emit(emptyList())
                }
            },
            json = json,
            applicationScope = repoScope,
        )
        val syncResult = postReadyErrorRepo.syncFromRemote("user-a")
        assertTrue(syncResult.isSuccess)
        assertTrue(repoScope.isActive)
    }

    @Test
    fun libraryRepository_syncsAndMergesCloudAffinitiesIdempotentlyWithoutOverwritingLocalProgress() = runTest {
        val localTrack = sampleTrack(id = "loc-1", title = "Local Hit")
        val sharedTrack = sampleTrack(id = "shared-1", title = "Shared Hit")
        val remoteOnlyTrack = sampleTrack(id = "rem-1", title = "Remote Hit")

        // Local user played localTrack twice and sharedTrack once locally
        libraryRepository.recordTrackOutcome("user-a", localTrack, 90_000L, isPositivePlay = true, isEarlySkip = false)
        libraryRepository.recordTrackOutcome("user-a", localTrack, 90_000L, isPositivePlay = true, isEarlySkip = false)
        libraryRepository.recordTrackOutcome("user-a", sharedTrack, 50_000L, isPositivePlay = true, isEarlySkip = false)

        // Remote cloud has higher counts for sharedTrack + a track from another device
        fakeRemoteDataSource.setAffinities(
            "user-a",
            listOf(
                RemoteTrackAffinity(
                    track = sharedTrack,
                    positivePlayCount = 5,
                    earlySkipCount = 1,
                    totalListenMs = 240_000L,
                    lastPlayedAt = 9_999L,
                ),
                RemoteTrackAffinity(
                    track = remoteOnlyTrack,
                    positivePlayCount = 3,
                    earlySkipCount = 0,
                    totalListenMs = 180_000L,
                    lastPlayedAt = 8_888L,
                ),
            ),
        )

        val result = libraryRepository.syncFromRemote("user-a")
        assertTrue(result.isSuccess)

        val merged = libraryRepository.observeTrackAffinities("user-a").first()
        val byId = merged.associateBy { it.track.id }

        // Local track survived and was backfilled cleanly to remote
        assertEquals(2, byId["loc-1"]?.positivePlayCount)
        assertTrue(fakeRemoteDataSource.latestAffinities("user-a").any { it.track.id == "loc-1" })

        // Shared track merged monotonically with maxOf(...)
        assertEquals(5, byId["shared-1"]?.positivePlayCount)
        assertEquals(240_000L, byId["shared-1"]?.totalListenMs)

        // Remote-only track materialized locally
        assertEquals(3, byId["rem-1"]?.positivePlayCount)
    }

    private fun sampleTrack(id: String, title: String) = Track(
        id = id,
        title = title,
        artistName = "Artist $id",
        albumName = "Album $id",
        albumId = "alb-$id",
        durationSec = 180,
        artworkUrl = "https://cdn.jamendo.com/art/$id.jpg",
        streamUrl = "https://cdn.jamendo.com/stream/$id.mp3",
        downloadUrl = "https://cdn.jamendo.com/dl/$id.mp3",
        isDownloadAllowed = true,
    )

    private class FakeAuthDataSource : AuthDataSource {
        private val userState = MutableStateFlow<UserProfile?>(null)

        override fun currentUserSnapshot(): UserProfile? = userState.value

        override fun observeCurrentUser(): Flow<UserProfile?> = userState

        override suspend fun signInWithEmail(email: String, password: String): UserProfile {
            val profile = UserProfile(
                uid = "user-a",
                email = email,
                displayName = "User A",
            )
            userState.value = profile
            return profile
        }

        override suspend fun registerWithEmail(
            email: String,
            password: String,
            displayName: String,
        ): UserProfile {
            val profile = UserProfile(
                uid = "user-a",
                email = email,
                displayName = displayName,
            )
            userState.value = profile
            return profile
        }

        override suspend fun signInWithGoogleIdToken(idToken: String): UserProfile {
            val profile = UserProfile(
                uid = "google-user",
                email = "google@mood.app",
                displayName = "Google User",
            )
            userState.value = profile
            return profile
        }

        override suspend fun signOut() {
            userState.value = null
        }
    }

    private class FakeLibraryRemoteDataSource : LibraryRemoteDataSource {
        private val likedByUser = mutableMapOf<String, MutableStateFlow<List<Pair<Track, Long>>>>()
        private val playlistsByUser = mutableMapOf<String, MutableStateFlow<List<Playlist>>>()
        private val affinitiesByUser = mutableMapOf<String, MutableStateFlow<List<RemoteTrackAffinity>>>()

        var writeError: Throwable? = null
        var writeDelayMs: Long = 0L
        private val collectorCount = AtomicInteger(0)
        val activeCollectors: Int
            get() = collectorCount.get()

        fun setLikedTracks(userId: String, items: List<Pair<Track, Long>>) {
            likedByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }.value = items
        }

        fun setPlaylists(userId: String, items: List<Playlist>) {
            playlistsByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }.value = items
        }

        fun setAffinities(userId: String, items: List<RemoteTrackAffinity>) {
            affinitiesByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }.value = items
        }

        fun latestAffinities(userId: String): List<RemoteTrackAffinity> =
            affinitiesByUser[userId]?.value.orEmpty()

        override fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>> =
            likedByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
                .onStart { collectorCount.incrementAndGet() }
                .onCompletion { collectorCount.updateAndGet { count -> (count - 1).coerceAtLeast(0) } }

        override fun observePlaylists(userId: String): Flow<List<Playlist>> =
            playlistsByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
                .onStart { collectorCount.incrementAndGet() }
                .onCompletion { collectorCount.updateAndGet { count -> (count - 1).coerceAtLeast(0) } }

        override suspend fun setTrackLiked(
            userId: String,
            track: Track,
            liked: Boolean,
            likedAt: Long,
        ) {
            if (writeDelayMs > 0L) delay(writeDelayMs)
            writeError?.let { throw it }
            val flow = likedByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
            val current = flow.value.filterNot { it.first.id == track.id }
            flow.value = if (liked) current + (track to likedAt) else current
        }

        override suspend fun upsertPlaylist(
            userId: String,
            playlist: Playlist,
            updatedAt: Long,
        ) {
            if (writeDelayMs > 0L) delay(writeDelayMs)
            writeError?.let { throw it }
            val flow = playlistsByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
            flow.value = flow.value.filterNot { it.id == playlist.id } + playlist
        }

        override suspend fun deletePlaylist(userId: String, playlistId: String) {
            if (writeDelayMs > 0L) delay(writeDelayMs)
            writeError?.let { throw it }
            val flow = playlistsByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
            flow.value = flow.value.filterNot { it.id == playlistId }
        }

        override fun observeAffinities(userId: String): Flow<List<RemoteTrackAffinity>> =
            affinitiesByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }

        override suspend fun upsertAffinity(userId: String, affinity: RemoteTrackAffinity) {
            if (writeDelayMs > 0L) delay(writeDelayMs)
            writeError?.let { throw it }
            val flow = affinitiesByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
            flow.value = flow.value.filterNot { it.track.id == affinity.track.id } + affinity
        }
    }
}
