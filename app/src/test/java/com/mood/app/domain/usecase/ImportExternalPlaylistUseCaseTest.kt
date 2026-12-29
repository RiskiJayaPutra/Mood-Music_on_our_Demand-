package com.mood.app.domain.usecase

import com.mood.app.data.remote.playlist.ExternalPlaylistImportClient
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.ExternalPlaylistSeed
import com.mood.app.domain.model.ExternalPlaylistSource
import com.mood.app.domain.model.ExternalTrackSeed
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistImportProgress
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportExternalPlaylistUseCaseTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        durationSec: Int = 220,
        tier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        channelName: String = if (tier == ChannelTrustTier.OFFICIAL_ART_TRACK) "$artist - Topic" else "Fan Lyrics",
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "",
        durationSec = durationSec,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w544-h544",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        channelName = channelName,
        catalogSource = if (tier == ChannelTrustTier.OFFICIAL_ART_TRACK) {
            TrackCatalogSource.YOUTUBE_MUSIC_SONGS
        } else {
            TrackCatalogSource.YOUTUBE_WEB_VIDEOS
        },
        channelTrustTier = tier,
    )

    @Test
    fun import_spotifyPlaylist_emitsProgressPicksOfficialFirstDeduplicatesAndPersists() = runTest {
        val importClient = mockk<ExternalPlaylistImportClient>()
        val musicRepository = mockk<MusicRepository>()
        val libraryRepository = mockk<LibraryRepository>()

        val rawUrl = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"
        coEvery { importClient.fetchPlaylist(rawUrl) } returns Result.success(
            ExternalPlaylistSeed(
                source = ExternalPlaylistSource.SPOTIFY,
                title = "Indo Favorites",
                tracks = listOf(
                    ExternalTrackSeed("Hati-Hati di Jalan", "Tulus", 242),
                    ExternalTrackSeed("Hati Hati Di Jalan", "Tulus", 242), // duplicate match
                    ExternalTrackSeed("Monokrom", "Tulus", 214),
                    ExternalTrackSeed("Unmatched Rare Song", "Nobody", 180),
                ),
            ),
        )

        val fanLyricTulus = track(
            id = "fan_hhdj",
            title = "Hati-Hati di Jalan - Tulus (Lirik)",
            artist = "Lirik Lagu Channel",
            tier = ChannelTrustTier.NON_OFFICIAL,
        )
        val officialTulus = track(
            id = "off_hhdj",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            tier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )
        val officialMonokrom = track(
            id = "off_mono",
            title = "Monokrom",
            artist = "Tulus",
            tier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )

        coEvery {
            musicRepository.searchTracks("Hati-Hati di Jalan Tulus", null, 0, 5)
        } returns Result.success(listOf(fanLyricTulus, officialTulus))
        coEvery {
            musicRepository.searchTracks("Hati Hati Di Jalan Tulus", null, 0, 5)
        } returns Result.success(listOf(officialTulus))
        coEvery {
            musicRepository.searchTracks("Monokrom Tulus", null, 0, 5)
        } returns Result.success(listOf(officialMonokrom))
        coEvery {
            musicRepository.searchTracks("Unmatched Rare Song Nobody", null, 0, 5)
        } returns Result.success(emptyList())

        val createdPlaylist = Playlist(
            id = "pl_101",
            name = "Indo Favorites",
            description = "Diimpor dari Spotify",
            artworkUrl = null,
            source = PlaylistSource.USER_LIBRARY,
            tracks = emptyList(),
            trackCount = 0,
        )
        coEvery {
            libraryRepository.createPlaylist("user_1", "Indo Favorites", "Diimpor dari Spotify")
        } returns Result.success(createdPlaylist)

        val persistedTracks = mutableListOf<Track>()
        coEvery {
            libraryRepository.addTrackToPlaylist("user_1", "pl_101", any())
        } answers {
            persistedTracks += thirdArg<Track>()
            Result.success(Unit)
        }

        val useCase = ImportExternalPlaylistUseCase(importClient, musicRepository, libraryRepository)
        val emissions = useCase.import(userId = "user_1", rawUrl = rawUrl).toList()

        assertTrue(emissions.first() is PlaylistImportProgress.FetchingMetadata)
        val matchingEvents = emissions.filterIsInstance<PlaylistImportProgress.MatchingTracks>()
        assertTrue(matchingEvents.isNotEmpty())
        assertEquals(4, matchingEvents.last().processedCount)
        assertEquals(4, matchingEvents.last().totalCount)
        assertEquals(2, matchingEvents.last().matchedCount)

        val savingEvent = emissions.filterIsInstance<PlaylistImportProgress.SavingPlaylist>().single()
        assertEquals("Indo Favorites", savingEvent.playlistTitle)
        assertEquals(2, savingEvent.matchedCount)

        val completed = emissions.last() as PlaylistImportProgress.Completed
        assertEquals("pl_101", completed.playlistId)
        assertEquals("Indo Favorites", completed.playlistTitle)
        assertEquals(2, completed.matchedCount)
        assertEquals(4, completed.totalCount)
        assertEquals(2, completed.skippedCount)

        // Official-First chosen, deduplicated, and original order preserved
        assertEquals(listOf("off_hhdj", "off_mono"), persistedTracks.map { it.id })
    }

    @Test
    fun import_youtubePlaylist_filtersQualityTracksDeduplicatesAndSavesDirectly() = runTest {
        val importClient = mockk<ExternalPlaylistImportClient>()
        val musicRepository = mockk<MusicRepository>(relaxed = true)
        val libraryRepository = mockk<LibraryRepository>()

        val rawUrl = "https://music.youtube.com/playlist?list=PL1234567890abcdef"
        val valid1 = track("yt_1", "Sial", "Mahalini", durationSec = 240)
        val validDup = track("yt_1", "Sial", "Mahalini", durationSec = 240)
        val shortClip = track("yt_short", "Teaser", "Artist", durationSec = 25)
        val ambientMix = track("yt_rain", "Rain Sounds 2 Hours Sleep Music", "Relax", durationSec = 300)
        val valid2 = track("yt_2", "Komang", "Raim Laode", durationSec = 225)

        coEvery { importClient.fetchPlaylist(rawUrl) } returns Result.success(
            ExternalPlaylistSeed(
                source = ExternalPlaylistSource.YOUTUBE,
                title = "Original YT Name",
                tracks = listOf(valid1, validDup, shortClip, ambientMix, valid2).map {
                    ExternalTrackSeed(it.title, it.artistName, it.durationSec)
                },
                resolvedTracks = listOf(valid1, validDup, shortClip, ambientMix, valid2),
            ),
        )

        coEvery {
            libraryRepository.createPlaylist("user_1", "Custom Indo Mix", "Diimpor dari YouTube")
        } returns Result.success(
            Playlist(
                id = "pl_202",
                name = "Custom Indo Mix",
                description = "Diimpor dari YouTube",
                artworkUrl = null,
                source = PlaylistSource.USER_LIBRARY,
                tracks = emptyList(),
                trackCount = 0,
            ),
        )

        val savedIds = mutableListOf<String>()
        coEvery {
            libraryRepository.addTrackToPlaylist("user_1", "pl_202", any())
        } answers {
            savedIds += thirdArg<Track>().id
            Result.success(Unit)
        }

        val useCase = ImportExternalPlaylistUseCase(importClient, musicRepository, libraryRepository)
        val emissions = useCase.import(
            userId = "user_1",
            rawUrl = rawUrl,
            customPlaylistName = "Custom Indo Mix",
        ).toList()

        // YouTube resolved tracks saved directly without searching MusicRepository
        coVerify(exactly = 0) { musicRepository.searchTracks(any(), any(), any(), any()) }
        assertEquals(listOf("yt_1", "yt_2"), savedIds)

        val completed = emissions.last() as PlaylistImportProgress.Completed
        assertEquals("pl_202", completed.playlistId)
        assertEquals("Custom Indo Mix", completed.playlistTitle)
        assertEquals(2, completed.matchedCount)
        assertEquals(5, completed.totalCount)
        assertEquals(3, completed.skippedCount)
    }

    @Test
    fun import_emitsFailedWhenClientRejectsUrl() = runTest {
        val importClient = mockk<ExternalPlaylistImportClient>()
        val musicRepository = mockk<MusicRepository>(relaxed = true)
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)

        coEvery {
            importClient.fetchPlaylist("https://evil.example/playlist/123")
        } returns Result.failure(IllegalArgumentException("Tautan tidak didukung"))

        val useCase = ImportExternalPlaylistUseCase(importClient, musicRepository, libraryRepository)
        val emissions = useCase.import("user_1", "https://evil.example/playlist/123").toList()

        assertEquals(2, emissions.size)
        assertTrue(emissions[0] is PlaylistImportProgress.FetchingMetadata)
        assertTrue(emissions[1] is PlaylistImportProgress.Failed)
        assertEquals("Tautan tidak didukung", (emissions[1] as PlaylistImportProgress.Failed).message)
    }
}
