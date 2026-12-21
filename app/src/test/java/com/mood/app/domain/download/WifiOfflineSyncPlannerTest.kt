package com.mood.app.domain.download

import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.TrackCatalogSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiOfflineSyncPlannerTest {

    private fun track(id: String, local: Boolean = false) = Track(
        id = if (local) "${Track.LOCAL_TRACK_ID_PREFIX}$id" else id,
        title = "Title $id",
        artistName = "Artist $id",
        albumName = "Album",
        albumId = "alb-1",
        durationSec = 200,
        artworkUrl = "https://example.com/$id.jpg",
        streamUrl = if (local) "content://media/external/audio/$id" else "https://youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        catalogSource = if (local) TrackCatalogSource.LOCAL_DEVICE else TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
    )

    private fun affinity(id: String, plays: Int, listenMs: Long = 180_000L) = TrackAffinity(
        track = track(id),
        positivePlayCount = plays,
        earlySkipCount = 0,
        totalListenMs = listenMs,
        lastPlayedAt = 1_000L * plays,
    )

    @Test
    fun plan_prioritizesLikedThenFrequentThenHistory_andSkipsLocalAndAlreadyDownloaded() {
        val liked = listOf(track("liked-1"), track("local-1", local = true), track("done-1"))
        val affinities = listOf(affinity("freq-low", plays = 2), affinity("freq-high", plays = 9))
        val history = listOf(track("liked-1"), track("hist-1"))
        val existing: Map<String, DownloadState> = mapOf(
            "done-1" to DownloadState.Completed,
            "queued-1" to DownloadState.Queued(),
        )

        val plan = WifiOfflineSyncPlanner.plan(
            likedTracks = liked,
            affinities = affinities,
            recentHistory = history,
            existingDownloadStates = existing,
            maxTracks = 25,
            availableStorageBytes = 2L * 1024 * 1024 * 1024,
        )

        assertFalse(plan.blockedByLowStorage)
        assertEquals(2, plan.existingOfflineCount)
        assertEquals(23, plan.remainingBudget)
        assertEquals(
            listOf("liked-1", "freq-high", "freq-low", "hist-1"),
            plan.tracksToEnqueue.map { it.id },
        )
    }

    @Test
    fun plan_respectsMaxTracksBudgetAndPerRunCap() {
        val liked = (1..20).map { track("t-$it") }
        val existing: Map<String, DownloadState> = (1..22).associate { "existing-$it" to DownloadState.Completed }

        val plan = WifiOfflineSyncPlanner.plan(
            likedTracks = liked,
            affinities = emptyList(),
            recentHistory = emptyList(),
            existingDownloadStates = existing,
            maxTracks = 25,
            availableStorageBytes = 2L * 1024 * 1024 * 1024,
        )

        assertEquals(3, plan.remainingBudget)
        assertEquals(3, plan.tracksToEnqueue.size)
        assertEquals(listOf("t-1", "t-2", "t-3"), plan.tracksToEnqueue.map { it.id })

        val perRunPlan = WifiOfflineSyncPlanner.plan(
            likedTracks = liked,
            affinities = emptyList(),
            recentHistory = emptyList(),
            existingDownloadStates = emptyMap(),
            maxTracks = 50,
            availableStorageBytes = 2L * 1024 * 1024 * 1024,
            maxEnqueuePerRun = 5,
        )
        assertEquals(5, perRunPlan.tracksToEnqueue.size)
    }

    @Test
    fun plan_blocksWhenAvailableStorageBelowThreshold() {
        val plan = WifiOfflineSyncPlanner.plan(
            likedTracks = listOf(track("t-1")),
            affinities = emptyList(),
            recentHistory = emptyList(),
            existingDownloadStates = emptyMap(),
            maxTracks = 25,
            availableStorageBytes = 100L * 1024 * 1024,
        )

        assertTrue(plan.blockedByLowStorage)
        assertTrue(plan.tracksToEnqueue.isEmpty())
    }
}
