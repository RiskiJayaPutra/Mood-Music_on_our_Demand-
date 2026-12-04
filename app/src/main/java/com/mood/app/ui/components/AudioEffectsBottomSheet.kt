package com.mood.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.UserSettings
import com.mood.app.ui.theme.MoodColors
import java.util.Locale
import kotlin.math.abs

/**
 * Reusable modal bottom sheet exposing the 5-band Equalizer, Bass Boost, presets, and playback speed/pitch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioEffectsBottomSheet(
    equalizer: EqualizerSettings,
    playbackSpeed: Float,
    playbackPitch: Float,
    accentColor: Color,
    onToggleEqualizer: (Boolean) -> Unit,
    onSelectPreset: (EqualizerPreset) -> Unit,
    onBandGainChange: (Int, Float) -> Unit,
    onBassBoostChange: (Float) -> Unit,
    onResetEqualizer: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onPitchChange: (Float) -> Unit,
    onResetSpeedAndPitch: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showConfirmReset by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MoodColors.ElevatedSurface,
        contentColor = MoodColors.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Equalizer & Tempo",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MoodColors.TextPrimary,
                    )
                    Text(
                        text = if (equalizer.enabled) {
                            "${equalizer.preset.displayTitle} · Bass +${formatDb(equalizer.bassBoostDb)}"
                        } else {
                            "Equalizer nonaktif · ${formatSpeed(playbackSpeed)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MoodColors.TextSecondary,
                    )
                }
                TextButton(
                    onClick = { showConfirmReset = true },
                ) {
                    Text("Reset", color = accentColor)
                }
                Spacer(modifier = Modifier.width(4.dp))
                Switch(
                    checked = equalizer.enabled,
                    onCheckedChange = onToggleEqualizer,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(EqualizerPreset.entries) { preset ->
                    val selected = equalizer.preset == preset && equalizer.enabled
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectPreset(preset) },
                        label = { Text(preset.displayTitle) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accentColor.copy(alpha = 0.24f),
                            selectedLabelColor = MoodColors.TextPrimary,
                        ),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MoodColors.SurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Bass Boost (85 Hz)",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (equalizer.enabled) MoodColors.TextPrimary else MoodColors.TextSecondary,
                        )
                        Text(
                            text = "+${formatDb(equalizer.bassBoostDb)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (equalizer.enabled) accentColor else MoodColors.TextSecondary,
                        )
                    }
                    Slider(
                        value = equalizer.bassBoostDb,
                        onValueChange = onBassBoostChange,
                        enabled = equalizer.enabled,
                        valueRange = 0f..EqualizerSettings.MAX_BASS_BOOST_DB,
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor,
                        ),
                    )

                    EqualizerSettings.BAND_LABELS.forEachIndexed { index, label ->
                        val gain = equalizer.bandGainsDb.getOrElse(index) { 0f }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MoodColors.TextSecondary,
                                modifier = Modifier.width(56.dp),
                            )
                            Slider(
                                value = gain,
                                onValueChange = { newVal -> onBandGainChange(index, newVal) },
                                enabled = equalizer.enabled,
                                valueRange = EqualizerSettings.MIN_GAIN_DB..EqualizerSettings.MAX_GAIN_DB,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(
                                    thumbColor = accentColor,
                                    activeTrackColor = accentColor,
                                ),
                            )
                            Text(
                                text = formatSignedDb(gain),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (equalizer.enabled) MoodColors.TextPrimary else MoodColors.TextSecondary,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(56.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = MoodColors.SurfaceVariant.copy(alpha = 0.7f))
            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Kecepatan Putar (Speed)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MoodColors.TextPrimary,
                )
                Text(
                    text = formatSpeed(playbackSpeed),
                    style = MaterialTheme.typography.labelLarge,
                    color = accentColor,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(UserSettings.SPEED_PRESETS) { presetSpeed ->
                    val selected = abs(playbackSpeed - presetSpeed) < 0.02f
                    FilterChip(
                        selected = selected,
                        onClick = { onSpeedChange(presetSpeed) },
                        label = { Text(formatSpeed(presetSpeed)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accentColor.copy(alpha = 0.24f),
                            selectedLabelColor = MoodColors.TextPrimary,
                        ),
                    )
                }
            }
            Slider(
                value = playbackSpeed,
                onValueChange = onSpeedChange,
                valueRange = UserSettings.MIN_SPEED..UserSettings.MAX_SPEED,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor,
                ),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Pitch Audio",
                    style = MaterialTheme.typography.titleSmall,
                    color = MoodColors.TextPrimary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatSpeed(playbackPitch),
                        style = MaterialTheme.typography.labelLarge,
                        color = accentColor,
                    )
                    if (abs(playbackPitch - 1.0f) >= 0.02f) {
                        TextButton(onClick = { onPitchChange(1.0f) }) {
                            Text("1.0x", color = MoodColors.TextSecondary)
                        }
                    }
                }
            }
            Slider(
                value = playbackPitch,
                onValueChange = onPitchChange,
                valueRange = UserSettings.MIN_PITCH..UserSettings.MAX_PITCH,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor,
                ),
            )
        }
    }

    if (showConfirmReset) {
        MoodConfirmDialog(
            title = "Reset Efek Audio?",
            message = "Equalizer, Bass Boost, kecepatan, dan pitch akan dikembalikan ke pengaturan standar (Flat · 1.00x).",
            confirmLabel = "Reset",
            isDestructive = true,
            onConfirm = {
                showConfirmReset = false
                onResetEqualizer()
                onResetSpeedAndPitch()
            },
            onDismiss = { showConfirmReset = false },
        )
    }
}

private fun formatDb(db: Float): String = String.format(Locale.US, "%.1f dB", db)

private fun formatSignedDb(db: Float): String = when {
    db > 0.05f -> String.format(Locale.US, "+%.1fdB", db)
    db < -0.05f -> String.format(Locale.US, "%.1fdB", db)
    else -> "0.0dB"
}

private fun formatSpeed(value: Float): String = String.format(Locale.US, "%.2fx", value)
