package com.mood.app.media.service

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.media.controller.toMediaItem

/**
 * Pure browse-tree builder for [MoodPlaybackService]'s Media3 [androidx.media3.session.MediaLibraryService].
 * Exposes Android Auto and external MediaBrowser clients to MOOD's root categories, playlists,
 * and playable tracks with stable node IDs and safe pagination.
 */
@OptIn(UnstableApi::class)
object MoodMediaBrowseTree {

    const val ROOT_ID = "mood_root"
    const val NODE_FAVORITES = "mood_favorites"
    const val NODE_PLAYLISTS = "mood_playlists"
    const val NODE_DOWNLOADS = "mood_downloads"
    const val NODE_RECENT = "mood_recent"
    const val NODE_LOCAL = "mood_local"
    const val NODE_SIGN_IN_REQUIRED = "mood_sign_in_required"
    const val PLAYLIST_PREFIX = "mood_playlist:"

    private const val EXTRA_CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
    private const val EXTRA_CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
    private const val CONTENT_STYLE_LIST = 1
    private const val CONTENT_STYLE_GRID = 2

    fun playlistNodeId(playlistId: String): String = "$PLAYLIST_PREFIX$playlistId"

    fun parsePlaylistId(nodeId: String): String? =
        nodeId.takeIf { it.startsWith(PLAYLIST_PREFIX) }
            ?.removePrefix(PLAYLIST_PREFIX)
            ?.takeIf { it.isNotBlank() }

    fun buildRootItem(): MediaItem = buildFolderItem(
        mediaId = ROOT_ID,
        title = "MOOD",
        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    )

    fun buildTopLevelCategories(packageName: String? = null): List<MediaItem> = listOf(
        buildFolderItem(
            mediaId = NODE_FAVORITES,
            title = "Lagu Disukai",
            subtitle = "Koleksi favoritmu",
            artworkUrl = resourceDrawableUri(packageName, "ic_auto_favorites"),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        ),
        buildFolderItem(
            mediaId = NODE_PLAYLISTS,
            title = "Playlist",
            subtitle = "Playlist MOOD-mu",
            artworkUrl = resourceDrawableUri(packageName, "ic_auto_playlists"),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
        ),
        buildFolderItem(
            mediaId = NODE_DOWNLOADS,
            title = "Unduhan Offline",
            subtitle = "Siap diputar tanpa internet",
            artworkUrl = resourceDrawableUri(packageName, "ic_auto_downloads"),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        ),
        buildFolderItem(
            mediaId = NODE_RECENT,
            title = "Baru Diputar",
            subtitle = "Riwayat pemutaran terakhir",
            artworkUrl = resourceDrawableUri(packageName, "ic_auto_recent"),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        ),
        buildFolderItem(
            mediaId = NODE_LOCAL,
            title = "Musik Lokal",
            subtitle = "Audio tersimpan di perangkat",
            artworkUrl = resourceDrawableUri(packageName, "ic_auto_local"),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        ),
    )

    private fun resourceDrawableUri(packageName: String?, drawableName: String): String? =
        packageName?.takeIf { it.isNotBlank() }?.let { pkg ->
            "android.resource://$pkg/drawable/$drawableName"
        }

    fun buildSignInRequiredItem(): MediaItem = buildFolderItem(
        mediaId = NODE_SIGN_IN_REQUIRED,
        title = "Masuk ke MOOD di ponsel",
        subtitle = "Buka aplikasi MOOD untuk mengakses koleksimu",
        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    )

    fun buildPlaylistFolderItem(playlist: Playlist): MediaItem {
        val count = playlist.tracks.size.coerceAtLeast(playlist.trackCount)
        return buildFolderItem(
            mediaId = playlistNodeId(playlist.id),
            title = playlist.name,
            subtitle = "$count lagu",
            artworkUrl = playlist.artworkUrl,
            mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
        )
    }

    fun buildPlayableTrackItem(track: Track): MediaItem {
        val base = track.toMediaItem()
        val metadata = base.mediaMetadata.buildUpon()
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return base.buildUpon()
            .setMediaMetadata(metadata)
            .build()
    }

    fun paginate(
        items: List<MediaItem>,
        page: Int,
        pageSize: Int,
    ): ImmutableList<MediaItem> {
        if (items.isEmpty() || page < 0 || pageSize <= 0) {
            return ImmutableList.of()
        }
        val fromIndex = (page.toLong() * pageSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
        if (fromIndex >= items.size) {
            return ImmutableList.of()
        }
        val toIndex = (fromIndex.toLong() + pageSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
        return ImmutableList.copyOf(items.subList(fromIndex, toIndex))
    }

    private fun buildFolderItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUrl: String? = null,
        mediaType: Int,
    ): MediaItem {
        val styleExtras = Bundle().apply {
            putInt(
                EXTRA_CONTENT_STYLE_BROWSABLE,
                if (mediaType == MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS) CONTENT_STYLE_GRID else CONTENT_STYLE_LIST,
            )
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE, CONTENT_STYLE_LIST)
        }
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(mediaType)
            .setExtras(styleExtras)

        if (!subtitle.isNullOrBlank()) {
            metadataBuilder.setSubtitle(subtitle)
        }
        if (!artworkUrl.isNullOrBlank()) {
            metadataBuilder.setArtworkUri(Uri.parse(artworkUrl))
        }

        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }
}
