package com.mood.app.feature.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.ui.components.EndOfModalBottomSheet
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.theme.MoodColors

/**
 * Unified dark-mode Sleep Timer modal sheet for [NowPlayingScreen].
 */
@Composable
internal fun SleepTimerBottomSheet(
    sleepTimerState: SleepTimerState,
    accentColor: Color,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfTrack: () -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    MoodModalBottomSheet(onDismiss = onDismiss) { hideThen ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Sleep Timer",
                style = MaterialTheme.typography.titleLarge,
                color = MoodColors.TextPrimary,
            )
            when (sleepTimerState) {
                is SleepTimerState.Countdown -> {
                    Text(
                        text = "Aktif — berhenti dalam ${formatPlaybackMillis(sleepTimerState.remainingMs)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = accentColor,
                    )
                }
                is SleepTimerState.EndOfTrack -> {
                    Text(
                        text = "Aktif — berhenti setelah \"${sleepTimerState.trackTitle}\" selesai",
                        style = MaterialTheme.typography.bodyMedium,
                        color = accentColor,
                    )
                }
                SleepTimerState.Off -> {
                    Text(
                        text = "Hentikan pemutaran secara otomatis dengan fade-out halus",
                        style = MaterialTheme.typography.bodySmall,
                        color = MoodColors.TextSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            listOf(15, 30, 60).forEach { minutes ->
                SheetOptionRow(
                    label = "$minutes menit",
                    onClick = { hideThen { onSelectMinutes(minutes) } },
                )
            }

            SheetOptionRow(
                label = "Akhir lagu ini",
                onClick = { hideThen(onSelectEndOfTrack) },
            )

            if (sleepTimerState !is SleepTimerState.Off) {
                HorizontalDivider(
                    color = MoodColors.SurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                OutlinedButton(
                    onClick = { hideThen(onCancelTimer) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor),
                ) {
                    Text("Batalkan Sleep Timer")
                }
            }

            EndOfModalBottomSheet()
        }
    }
}

/**
 * Unified dark-mode Share Track modal sheet for [NowPlayingScreen].
 */
@Composable
internal fun ShareTrackBottomSheet(
    trackTitle: String,
    isLocalDeviceTrack: Boolean,
    activeLyricQuote: String?,
    accentColor: Color,
    onShareVisualCard: () -> Unit,
    onShareTextLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    MoodModalBottomSheet(onDismiss = onDismiss) { hideThen ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Bagikan \"$trackTitle\"",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MoodColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SheetOptionRow(
                label = if (!activeLyricQuote.isNullOrBlank()) {
                    "Bagikan Kartu Visual + Kutipan Lirik (PNG)"
                } else {
                    "Bagikan Kartu Visual Sedang Diputar (PNG)"
                },
                onClick = { hideThen(onShareVisualCard) },
            )
            if (!isLocalDeviceTrack) {
                SheetOptionRow(
                    label = "Bagikan Tautan Lagu (mood://track)",
                    onClick = { hideThen(onShareTextLink) },
                )
            } else {
                SheetOptionRow(
                    label = "Bagikan Teks Judul & Artis",
                    onClick = { hideThen(onShareTextLink) },
                )
            }
            TextButton(
                onClick = { hideThen {} },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text("Tutup", color = accentColor)
            }
            EndOfModalBottomSheet()
        }
    }
}

@Composable
private fun SheetOptionRow(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = MoodColors.SurfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MoodColors.TextPrimary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}
