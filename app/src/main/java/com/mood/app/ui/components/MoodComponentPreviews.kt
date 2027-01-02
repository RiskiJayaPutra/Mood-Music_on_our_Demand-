package com.mood.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.theme.MoodTheme

private val PreviewTrack = Track(
    id = "preview-1",
    title = "Bunga Tidur (Acoustic Session)",
    artistName = "Hindia",
    albumId = "preview-album-1",
    albumName = "Lagipula Hidup Akan Berakhir",
    artworkUrl = "",
    streamUrl = "",
    downloadUrl = "",
    durationSec = 238,
    isDownloadAllowed = true,
)

@Preview(name = "TrackRow - Dark", showBackground = true, backgroundColor = 0xFF0D0F14)
@Composable
private fun TrackRowDarkPreview() {
    MoodTheme(themeMode = AppThemeMode.DARK) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
            MoodSectionHeader(
                title = "Lagu Pilihan",
                subtitle = "Rekomendasi untuk menemani waktumu",
            )
            TrackRow(
                track = PreviewTrack,
                isLiked = true,
                downloadState = DownloadState.Completed,
                isCurrentTrack = true,
                isPlaying = true,
                onClick = {},
                onToggleLike = {},
                onDownloadClick = {},
                onAddToQueueClick = {},
            )
        }
    }
}

@Preview(name = "TrackRow - AMOLED", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun TrackRowAmoledPreview() {
    MoodTheme(themeMode = AppThemeMode.AMOLED) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
            TrackRow(
                track = PreviewTrack,
                isLiked = false,
                downloadState = DownloadState.NotDownloaded,
                isOfflineMode = true,
                onClick = {},
                onToggleLike = {},
                onDownloadClick = {},
            )
        }
    }
}

@Preview(name = "TrackRow - Light 1.5x Font", showBackground = true, backgroundColor = 0xFFF6F7FA, fontScale = 1.5f)
@Composable
private fun TrackRowLightLargeFontPreview() {
    MoodTheme(themeMode = AppThemeMode.LIGHT) {
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
            TrackRow(
                track = PreviewTrack,
                isLiked = true,
                downloadState = DownloadState.Downloading(progress = 0.65f),
                onClick = {},
                onToggleLike = {},
                onDownloadClick = {},
            )
        }
    }
}

@Preview(name = "Empty & Error States - Dark", showBackground = true, backgroundColor = 0xFF0D0F14)
@Composable
private fun EmptyAndErrorStatesDarkPreview() {
    MoodTheme(themeMode = AppThemeMode.DARK) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = 8.dp),
        ) {
            MoodEmptyState(
                title = "Belum ada lagu",
                subtitle = "Jelajahi Beranda untuk mulai memutar musik.",
                icon = Icons.Rounded.MusicNote,
                actionLabel = "Jelajahi",
                onAction = {},
            )
        }
    }
}
