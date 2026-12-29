package com.mood.app.media.controller

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.mood.app.domain.model.Track
import com.mood.app.feature.player.QueueTrackZone
import com.mood.app.feature.player.classifyQueueZones
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QueueMutationCoordinatorTest {

    private class FakeTimelinePlayer(
        initialTracks: List<Track>,
        var currentIndex: Int = 0,
    ) {
        val items = initialTracks.map { it.toMediaItem() }.toMutableList()
        val operations = mutableListOf<String>()

        val player: Player = mockk(relaxed = true)

        init {
            every { player.currentMediaItemIndex } answers { currentIndex }
            every { player.mediaItemCount } answers { items.size }
            every { player.getMediaItemAt(any()) } answers { items[firstArg()] }
            every { player.addMediaItem(any<Int>(), any<MediaItem>()) } answers {
                val index = firstArg<Int>()
                val item = secondArg<MediaItem>()
                items.add(index, item)
                operations += "add($index,${item.mediaId})"
            }
            every { player.addMediaItem(any<MediaItem>()) } answers {
                val item = firstArg<MediaItem>()
                items.add(item)
                operations += "append(${item.mediaId})"
            }
            every { player.removeMediaItem(any<Int>()) } answers {
                val index = firstArg<Int>()
                val removed = items.removeAt(index)
                operations += "remove($index,${removed.mediaId})"
            }
            every { player.moveMediaItem(any<Int>(), any<Int>()) } answers {
                val from = firstArg<Int>()
                val to = secondArg<Int>()
                val moved = items.removeAt(from)
                items.add(to, moved)
                operations += "move($from->$to,${moved.mediaId})"
            }
        }

        fun mediaIds(): List<String> = items.map { it.mediaId }
    }

    @Test
    fun appendTrack_spotifyThreeZoneFifoOrdering_beforeAutoplayAndPromotesDuplicate() {
        val initial = listOf("1", "4", "5", "6", "7", "8").map(::track)
        val fake = FakeTimelinePlayer(initial, currentIndex = 0)
        val auto = mutableSetOf("4", "5", "6", "7", "8")
        val smart = mutableSetOf<String>()
        val user = mutableSetOf<String>()
        var guardCalls = 0

        val q1 = QueueMutationCoordinator.appendTrack(
            player = fake.player,
            activeQueue = initial,
            track = track("2"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            currentIndexFallback = 0,
            userQueuedTrackIds = user,
        ) { block ->
            guardCalls++
            block()
        }
        assertEquals(listOf("1", "2", "4", "5", "6", "7", "8"), q1.map { it.id })
        assertEquals(q1.map { it.id }, fake.mediaIds())
        assertEquals(setOf("2"), user)
        assertEquals(setOf("4", "5", "6", "7", "8"), auto)

        val q2 = QueueMutationCoordinator.appendTrack(
            player = fake.player,
            activeQueue = q1,
            track = track("3"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            currentIndexFallback = 0,
            userQueuedTrackIds = user,
        ) { block ->
            guardCalls++
            block()
        }
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8"), q2.map { it.id })
        assertEquals(q2.map { it.id }, fake.mediaIds())
        assertEquals(setOf("2", "3"), user)

        // Promote autoplay track "5" into manual user queue -> removes old "5" without duplicates.
        val q3 = QueueMutationCoordinator.appendTrack(
            player = fake.player,
            activeQueue = q2,
            track = track("5"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            currentIndexFallback = 0,
            userQueuedTrackIds = user,
        ) { block ->
            guardCalls++
            block()
        }
        assertEquals(listOf("1", "2", "3", "5", "4", "6", "7", "8"), q3.map { it.id })
        assertEquals(q3.map { it.id }, fake.mediaIds())
        assertEquals(setOf("2", "3", "5"), user)
        assertEquals(setOf("4", "6", "7", "8"), auto)
        assertEquals(3, guardCalls)
    }

    @Test
    fun appendTrack_inPlaylist_insertsFifoBeforeExplicitPlaylistTail() {
        val initial = listOf("1", "P2", "P3").map(::track)
        val fake = FakeTimelinePlayer(initial, currentIndex = 0)
        val auto = mutableSetOf<String>()
        val smart = mutableSetOf<String>()
        val user = mutableSetOf<String>()

        val q1 = QueueMutationCoordinator.appendTrack(
            player = fake.player,
            activeQueue = initial,
            track = track("2"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            currentIndexFallback = 0,
            userQueuedTrackIds = user,
        ) { it() }
        val q2 = QueueMutationCoordinator.appendTrack(
            player = fake.player,
            activeQueue = q1,
            track = track("3"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            currentIndexFallback = 0,
            userQueuedTrackIds = user,
        ) { it() }

        assertEquals(listOf("1", "2", "3", "P2", "P3"), q2.map { it.id })
        assertEquals(q2.map { it.id }, fake.mediaIds())
        assertEquals(setOf("2", "3"), user)
    }

    @Test
    fun insertPlayNext_marksUserQueuedRemovesAutoOrSmartDuplicateAndFollowingAppendGoesAfterIt() {
        val initial = listOf("1", "2", "P2", "S1", "A1").map(::track)
        val fake = FakeTimelinePlayer(initial, currentIndex = 0)
        val auto = mutableSetOf("S1", "A1")
        val smart = mutableSetOf("S1")
        val user = mutableSetOf("2")

        // Play Next on smart-injected track "S1" removes upcoming duplicate and inserts at idx 1.
        val q1 = QueueMutationCoordinator.insertPlayNext(
            player = fake.player,
            activeQueue = initial,
            currentIndexFallback = 0,
            track = track("S1"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            userQueuedTrackIds = user,
        ) { it() }

        assertEquals(listOf("1", "S1", "2", "P2", "A1"), q1.map { it.id })
        assertEquals(q1.map { it.id }, fake.mediaIds())
        assertEquals(setOf("2", "S1"), user)
        assertFalse("S1" in auto)
        assertFalse("S1" in smart)

        // Following appendTrack("3") goes AFTER both "S1" and "2" (end of Zone 1), BEFORE "P2".
        val q2 = QueueMutationCoordinator.appendTrack(
            player = fake.player,
            activeQueue = q1,
            track = track("3"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            currentIndexFallback = 0,
            userQueuedTrackIds = user,
        ) { it() }

        assertEquals(listOf("1", "S1", "2", "3", "P2", "A1"), q2.map { it.id })
        assertEquals(q2.map { it.id }, fake.mediaIds())
        assertEquals(setOf("2", "S1", "3"), user)
    }

    @Test
    fun appendTrack_atEndOfQueue_appendsCleanlyAfterCurrentIndex() {
        val initial = listOf("1", "2").map(::track)
        val fake = FakeTimelinePlayer(initial, currentIndex = 1)
        val auto = mutableSetOf<String>()
        val smart = mutableSetOf<String>()
        val user = mutableSetOf<String>()

        val q1 = QueueMutationCoordinator.appendTrack(
            player = fake.player,
            activeQueue = initial,
            track = track("3"),
            autoAppendedTrackIds = auto,
            smartInjectedTrackIds = smart,
            currentIndexFallback = 1,
            userQueuedTrackIds = user,
        ) { it() }

        assertEquals(listOf("1", "2", "3"), q1.map { it.id })
        assertEquals(q1.map { it.id }, fake.mediaIds())
        assertEquals(setOf("3"), user)
    }

    @Test
    fun moveItem_updatesZone1MembershipCleanlyAcrossPromotionsReordersAndDemotions() {
        // 1. Promote autoplay track onto newCurrentIndex + 1 when Zone 1 is empty
        val initial1 = listOf("1", "P1", "P2", "A1").map(::track)
        val fake1 = FakeTimelinePlayer(initial1, currentIndex = 0)
        val auto1 = mutableSetOf("A1")
        val smart1 = mutableSetOf<String>()
        val user1 = mutableSetOf<String>()

        val out1 = QueueMutationCoordinator.moveItem(
            player = fake1.player,
            activeQueue = initial1,
            fromIndex = 3,
            toIndex = 1,
            oldCurrentIndex = 0,
            autoAppendedTrackIds = auto1,
            smartInjectedTrackIds = smart1,
            userQueuedTrackIds = user1,
        ) { it() }

        assertEquals(listOf("1", "A1", "P1", "P2"), out1.updatedQueue.map { it.id })
        assertEquals(0, out1.newCurrentIndex)
        assertTrue("A1" in user1)
        assertFalse("A1" in auto1)

        // 2. Reordering Zone 2 right after Zone 1 ("P2" moved above "P1") does NOT absorb "P2" into Zone 1
        val out2 = QueueMutationCoordinator.moveItem(
            player = fake1.player,
            activeQueue = out1.updatedQueue,
            fromIndex = 3,
            toIndex = 2,
            oldCurrentIndex = 0,
            autoAppendedTrackIds = auto1,
            smartInjectedTrackIds = smart1,
            userQueuedTrackIds = user1,
        ) { it() }

        assertEquals(listOf("1", "A1", "P2", "P1"), out2.updatedQueue.map { it.id })
        assertEquals(setOf("A1"), user1)

        // 3. Dragging Zone 1 track ("A1") before current removes it from userQueuedTrackIds
        val out3 = QueueMutationCoordinator.moveItem(
            player = fake1.player,
            activeQueue = out2.updatedQueue,
            fromIndex = 1,
            toIndex = 0,
            oldCurrentIndex = 0,
            autoAppendedTrackIds = auto1,
            smartInjectedTrackIds = smart1,
            userQueuedTrackIds = user1,
        ) { it() }

        assertEquals(listOf("A1", "1", "P2", "P1"), out3.updatedQueue.map { it.id })
        assertEquals(1, out3.newCurrentIndex)
        assertTrue(user1.isEmpty())

        // 4. Dragging non-user track into the middle of Zone 1 keeps Zone 1 contiguous;
        //    swapping inside Zone 1 keeps both; dragging out past Zone 2 removes from Zone 1.
        val initial4 = listOf("1", "U1", "U2", "P1", "A1").map(::track)
        val fake4 = FakeTimelinePlayer(initial4, currentIndex = 0)
        val auto4 = mutableSetOf("A1")
        val smart4 = mutableSetOf<String>()
        val user4 = mutableSetOf("U1", "U2")

        val midDrop = QueueMutationCoordinator.moveItem(
            player = fake4.player,
            activeQueue = initial4,
            fromIndex = 4,
            toIndex = 2,
            oldCurrentIndex = 0,
            autoAppendedTrackIds = auto4,
            smartInjectedTrackIds = smart4,
            userQueuedTrackIds = user4,
        ) { it() }
        assertEquals(listOf("1", "U1", "A1", "U2", "P1"), midDrop.updatedQueue.map { it.id })
        assertEquals(setOf("U1", "A1", "U2"), user4)

        val zone1Reorder = QueueMutationCoordinator.moveItem(
            player = fake4.player,
            activeQueue = midDrop.updatedQueue,
            fromIndex = 1,
            toIndex = 3,
            oldCurrentIndex = 0,
            autoAppendedTrackIds = auto4,
            smartInjectedTrackIds = smart4,
            userQueuedTrackIds = user4,
        ) { it() }
        assertEquals(listOf("1", "A1", "U2", "U1", "P1"), zone1Reorder.updatedQueue.map { it.id })
        assertEquals(setOf("U1", "A1", "U2"), user4)

        val demoteOut = QueueMutationCoordinator.moveItem(
            player = fake4.player,
            activeQueue = zone1Reorder.updatedQueue,
            fromIndex = 1,
            toIndex = 4,
            oldCurrentIndex = 0,
            autoAppendedTrackIds = auto4,
            smartInjectedTrackIds = smart4,
            userQueuedTrackIds = user4,
        ) { it() }
        assertEquals(listOf("1", "U2", "U1", "P1", "A1"), demoteOut.updatedQueue.map { it.id })
        assertEquals(setOf("U1", "U2"), user4)
    }

    @Test
    fun pruneConsumedUserQueuedIds_retainsOnlyUpcomingIds() {
        val queue = listOf("1", "2", "3", "4", "5").map(::track)
        val user = mutableSetOf("2", "3", "ghost")

        QueueMutationCoordinator.pruneConsumedUserQueuedIds(queue, currentIndex = 0, userQueuedTrackIds = user)
        assertEquals(setOf("2", "3"), user)

        QueueMutationCoordinator.pruneConsumedUserQueuedIds(queue, currentIndex = 1, userQueuedTrackIds = user)
        assertEquals(setOf("3"), user)

        QueueMutationCoordinator.pruneConsumedUserQueuedIds(queue, currentIndex = 2, userQueuedTrackIds = user)
        assertTrue(user.isEmpty())
    }

    @Test
    fun classifyQueueZones_separatesThreeZonesAndKeepsSmartShuffleInlineInUpNext() {
        val queue = listOf("H0", "1", "U1", "U2", "P1", "S1", "P2", "A1", "A2").map(::track)
        val zones = classifyQueueZones(
            tracks = queue,
            currentIndex = 1,
            userQueuedTrackIds = setOf("U1", "U2"),
            autoAppendedTrackIds = setOf("S1", "A1", "A2"),
            smartInjectedTrackIds = setOf("S1"),
        )

        assertEquals(
            listOf(
                QueueTrackZone.PAST_OR_CURRENT,
                QueueTrackZone.PAST_OR_CURRENT,
                QueueTrackZone.USER_QUEUE,
                QueueTrackZone.USER_QUEUE,
                QueueTrackZone.UP_NEXT,
                QueueTrackZone.UP_NEXT, // Smart Shuffle track stays inline in BERIKUTNYA
                QueueTrackZone.UP_NEXT,
                QueueTrackZone.AUTOPLAY,
                QueueTrackZone.AUTOPLAY,
            ),
            zones,
        )
    }

    private fun track(id: String): Track = Track(
        id = id,
        title = "Track $id",
        artistName = "Artist $id",
        albumName = "Album $id",
        albumId = "album-$id",
        durationSec = 180,
        artworkUrl = "https://cdn.mood.test/art/$id.jpg",
        streamUrl = "https://cdn.mood.test/stream/$id.mp3",
        downloadUrl = null,
        isDownloadAllowed = false,
    )
}
