package com.mood.app.media.service

import androidx.media3.common.MediaMetadata
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoodMediaBrowseTreeTest {

    @Test
    fun `root and top-level categories are browsable folders with stable IDs`() {
        val root = MoodMediaBrowseTree.buildRootItem()
        assertEquals(MoodMediaBrowseTree.ROOT_ID, root.mediaId)
        assertTrue(root.mediaMetadata.isBrowsable == true)
        assertFalse(root.mediaMetadata.isPlayable == true)

        val categories = MoodMediaBrowseTree.buildTopLevelCategories(packageName = "com.mood.app")
        assertEquals(
            listOf(
                MoodMediaBrowseTree.NODE_FAVORITES,
                MoodMediaBrowseTree.NODE_PLAYLISTS,
                MoodMediaBrowseTree.NODE_DOWNLOADS,
                MoodMediaBrowseTree.NODE_RECENT,
                MoodMediaBrowseTree.NODE_LOCAL,
            ),
            categories.map { it.mediaId },
        )
        assertTrue(categories.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        assertTrue(
            categories.all {
                it.mediaMetadata.artworkUri?.toString()?.startsWith("android.resource://com.mood.app/drawable/ic_auto_") == true
            },
        )
    }

    @Test
    fun `playlist node IDs round-trip and playable tracks expose music metadata`() {
        val nodeId = MoodMediaBrowseTree.playlistNodeId("pl-roadtrip")
        assertEquals("pl-roadtrip", MoodMediaBrowseTree.parsePlaylistId(nodeId))
        assertNull(MoodMediaBrowseTree.parsePlaylistId(MoodMediaBrowseTree.NODE_FAVORITES))
        assertNull(MoodMediaBrowseTree.parsePlaylistId(MoodMediaBrowseTree.PLAYLIST_PREFIX))

        val track = Track(
            id = "yt-auto-1",
            title = "Blinding Lights",
            artistName = "The Weeknd",
            albumName = "After Hours",
            albumId = "alb-9",
            durationSec = 200,
            artworkUrl = "https://img.example.com/weeknd.jpg",
            streamUrl = "https://stream.example.com/weeknd",
            downloadUrl = null,
            isDownloadAllowed = true,
        )
        val playlist = Playlist(
            id = "pl-roadtrip",
            name = "Roadtrip",
            description = "Highway",
            artworkUrl = track.artworkUrl,
            source = PlaylistSource.USER_LIBRARY,
            tracks = listOf(track),
            trackCount = 1,
        )

        val folder = MoodMediaBrowseTree.buildPlaylistFolderItem(playlist)
        assertEquals(nodeId, folder.mediaId)
        assertEquals("Roadtrip", folder.mediaMetadata.title?.toString())
        assertTrue(folder.mediaMetadata.isBrowsable == true)
        assertEquals(MediaMetadata.MEDIA_TYPE_PLAYLIST, folder.mediaMetadata.mediaType)

        val playable = MoodMediaBrowseTree.buildPlayableTrackItem(track)
        assertEquals("yt-auto-1", playable.mediaId)
        assertTrue(playable.mediaMetadata.isPlayable == true)
        assertFalse(playable.mediaMetadata.isBrowsable == true)
        assertEquals(MediaMetadata.MEDIA_TYPE_MUSIC, playable.mediaMetadata.mediaType)
    }

    @Test
    fun `paginate handles valid slices and out-of-range bounds safely`() {
        val categories = MoodMediaBrowseTree.buildTopLevelCategories()
        assertEquals(2, MoodMediaBrowseTree.paginate(categories, page = 0, pageSize = 2).size)
        assertEquals(
            listOf(MoodMediaBrowseTree.NODE_DOWNLOADS, MoodMediaBrowseTree.NODE_RECENT),
            MoodMediaBrowseTree.paginate(categories, page = 1, pageSize = 2).map { it.mediaId },
        )
        assertTrue(MoodMediaBrowseTree.paginate(categories, page = 5, pageSize = 2).isEmpty())
        assertTrue(MoodMediaBrowseTree.paginate(categories, page = -1, pageSize = 2).isEmpty())
        assertTrue(MoodMediaBrowseTree.paginate(categories, page = 0, pageSize = 0).isEmpty())
    }

    @Test
    fun `sign-in required node exposes clear browsable prompt and playlist category hints grid style`() {
        val signInItem = MoodMediaBrowseTree.buildSignInRequiredItem()
        assertEquals(MoodMediaBrowseTree.NODE_SIGN_IN_REQUIRED, signInItem.mediaId)
        assertEquals("Masuk ke MOOD di ponsel", signInItem.mediaMetadata.title?.toString())
        assertTrue(signInItem.mediaMetadata.isBrowsable == true)
        assertFalse(signInItem.mediaMetadata.isPlayable == true)

        val playlistsCategory = MoodMediaBrowseTree.buildTopLevelCategories()
            .first { it.mediaId == MoodMediaBrowseTree.NODE_PLAYLISTS }
        assertEquals(
            2,
            playlistsCategory.mediaMetadata.extras?.getInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"),
        )
    }
}
