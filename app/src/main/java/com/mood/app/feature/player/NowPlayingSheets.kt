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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.ui.components.MoodModalBottomSheet

/**
 * Sleep Timer modal sheet for [NowPlayingScreen].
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
                text = stringResource(R.string.np_sleep_timer_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            when (sleepTimerState) {
                is SleepTimerState.Countdown -> {
                    Text(
                        text = stringResource(
                            R.string.np_sleep_timer_active_countdown,
                            formatPlaybackMillis(sleepTimerState.remainingMs),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = accentColor,
                    )
                }
                is SleepTimerState.EndOfTrack -> {
                    Text(
                        text = stringResource(
                            R.string.np_sleep_timer_active_end_of_track,
                            sleepTimerState.trackTitle,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = accentColor,
                    )
                }
                SleepTimerState.Off -> {
                    Text(
                        text = stringResource(R.string.np_sleep_timer_off_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            listOf(15, 30, 60).forEach { minutes ->
                SheetOptionRow(
                    label = stringResource(R.string.np_sleep_timer_option_minutes, minutes),
                    onClick = { hideThen { onSelectMinutes(minutes) } },
                )
            }

            SheetOptionRow(
                label = stringResource(R.string.np_sleep_timer_option_end_of_track),
                onClick = { hideThen(onSelectEndOfTrack) },
            )

            if (sleepTimerState !is SleepTimerState.Off) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                OutlinedButton(
                    onClick = { hideThen(onCancelTimer) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor),
                ) {
                    Text(stringResource(R.string.np_sleep_timer_cancel_button))
                }
            }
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
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}
