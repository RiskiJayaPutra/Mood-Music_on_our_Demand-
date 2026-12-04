package com.mood.app.domain.recommendation

import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.StartTrackRadioUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoodRadioAndMixerTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        streamUrl: String = "https://music.youtube.com/watch?v=$id",
    ) = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb_$id",
        durationSec = 200,
        artworkUrl = "",
        streamUrl = streamUrl,
        downloadUrl = null,
        isDownloadAllowed = !id.startsWith("local:"),
    )

    @Test
    fun moodMixerEngine_weightsByEnergyDeduplicatesAndSpacesArtists() {
        val chillTracks = listOf(
            track("c1", "Rainy Coffee", "LoFi Studio"),
            track("c2", "Night Desk", "LoFi Studio - Topic"),
            track("c3", "Soft Horizon", "Calm Waves"),
        )
        val energeticTracks = listOf(
            track("e1", "Neon Sprint", "Turbo DJ"),
            track("e2", "Electric Pulse", "Turbo DJ"),
            track("e3", "Rainy Coffee", "LoFi Studio"), // duplicate upload of c1
            track("e4", "Hyper Run", "Voltage"),
        )

        val highEnergySpec = MoodMixSpec(
            primaryMood = MoodCategory.CHILL,
            secondaryMood = MoodCategory.ENERGETIC,
            energyLevel = 0.95f,
        )
        val highEnergyMix = MoodMixerEngine.blendTracks(
            primaryCandidates = chillTracks,
            secondaryCandidates = energeticTracks,
            spec = highEnergySpec,
            affinities = listOf(
                TrackAffinity(track = energeticTracks[3], positivePlayCount = 4, earlySkipCount = 0, totalListenMs = 600_000L, lastPlayedAt = 100L),
            ),
            limit = 10,
        )

        // Duplicate signature ("Rainy Coffee" by LoFi Studio) removed
        assertEquals(6, highEnergyMix.size)
        // High energy favors ENERGETIC tracks at top
        assertTrue(highEnergyMix.first().id.startsWith("e"))
        // No two consecutive tracks share the same normalized artist
        for (i in 0 until highEnergyMix.lastIndex) {
            val prev = highEnergyMix[i].artistName.replace(" - Topic", "").lowercase()
            val next = highEnergyMix[i + 1].artistName.replace(" - Topic", "").lowercase()
            assertNotEquals("Consecutive duplicate artist at index $i: $prev", prev, next)
        }
    }

    @Test
    fun startTrackRadioUseCase_buildsArtistSpacedQueueForStreamingAndLocalSeeds() = runTest {
        val seed = track("seed1", "Midnight City", "M83")
        val related = listOf(
            track("r1", "Wait", "M83 - Topic"),
            track("r2", "Intro", "M83"),
            track("r3", "Nightcall", "Kavinsky"),
            track("r4", "Resonance", "HOME"),
            track("r5", "A Real Hero", "College"),
        )

        val musicRepo = mockk<MusicRepository>()
        coEvery { musicRepo.getRelatedTracks(seed, any()) } returns Result.success(related)
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(null)
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        val queueSlot = slot<List<Track>>()
        coEvery { playerRepo.playQueue(capture(queueSlot), 0) } returns Unit

        val useCase = StartTrackRadioUseCase(
            musicRepository = musicRepo,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            playerRepository = playerRepo,
        )
        val result = useCase(seed, radioSize = 5)
        assertTrue(result.isSuccess)
        val played = queueSlot.captured
        assertEquals(seed.id, played.first().id)
        assertTrue(played.size >= 4)
        // Track right after seed should not repeat seed's artist ("M83") when other artists exist
        assertNotEquals("m83", played[1].artistName.replace(" - Topic", "").lowercase())

        // Local device track seed searches streaming catalog instead of getRelatedTracks
        val localSeed = track("local:77", "Acoustic Breeze", "Nadia", streamUrl = "content://media/external/audio/media/77")
        coEvery {
            musicRepo.searchTracks(query = "Acoustic Breeze Nadia", mood = null, page = 0, pageSize = any())
        } returns Result.success(listOf(track("s1", "Morning Folk", "Indie Folk")))

        val localResult = useCase(localSeed, radioSize = 5)
        assertTrue(localResult.isSuccess)
        coVerify(exactly = 1) {
            musicRepo.searchTracks(query = "Acoustic Breeze Nadia", mood = null, page = 0, pageSize = any())
        }
    }
}
