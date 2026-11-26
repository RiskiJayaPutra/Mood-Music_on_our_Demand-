package com.mood.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.remote.firebase.AuthDataSource
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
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

        var writeError: Throwable? = null
        private val collectorCount = AtomicInteger(0)
        val activeCollectors: Int
            get() = collectorCount.get()

        fun setLikedTracks(userId: String, items: List<Pair<Track, Long>>) {
            likedByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }.value = items
        }

        fun setPlaylists(userId: String, items: List<Playlist>) {
            playlistsByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }.value = items
        }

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
            writeError?.let { throw it }
            val flow = playlistsByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
            flow.value = flow.value.filterNot { it.id == playlist.id } + playlist
        }

        override suspend fun deletePlaylist(userId: String, playlistId: String) {
            writeError?.let { throw it }
            val flow = playlistsByUser.getOrPut(userId) { MutableStateFlow(emptyList()) }
            flow.value = flow.value.filterNot { it.id == playlistId }
        }
    }
}
