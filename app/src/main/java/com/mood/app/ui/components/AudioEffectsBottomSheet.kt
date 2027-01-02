package com.mood.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.UserSettings
import com.mood.app.media.audio.ConnectedAudioOutput
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.motion.rememberMoodHaptics
import java.util.Locale
import kotlin.math.abs

/**
 * Reusable modal bottom sheet exposing the 5-band Equalizer, Bass Boost, presets, and playback speed/pitch.
 */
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
    activeBluetoothDevice: ConnectedAudioOutput? = null,
    bluetoothEqAutoSwitchEnabled: Boolean = true,
    bluetoothEqPresets: Map<String, EqualizerPreset> = emptyMap(),
    onToggleBluetoothAutoSwitch: ((Boolean) -> Unit)? = null,
    onSelectBluetoothDevicePreset: ((deviceKey: String, preset: EqualizerPreset?) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var showConfirmReset by remember { mutableStateOf(false) }
    val haptics = rememberMoodHaptics()
    val highContrastSliderColors = SliderDefaults.colors(
        thumbColor = accentColor,
        activeTrackColor = accentColor,
        inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
        disabledThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
        disabledActiveTrackColor = accentColor.copy(alpha = 0.36f),
        disabledInactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
    )
    MoodModalBottomSheet(onDismiss = onDismiss) { _ ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 12.dp),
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
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (equalizer.enabled) {
                            "${equalizer.preset.displayTitle} · Bass +${formatDb(equalizer.bassBoostDb)}"
                        } else {
                            "Equalizer nonaktif · ${formatSpeed(playbackSpeed)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = { showConfirmReset = true },
                ) {
                    Text("Reset", color = accentColor)
                }
                Spacer(modifier = Modifier.width(4.dp))
                MoodSwitch(
                    checked = equalizer.enabled,
                    onCheckedChange = { enabled ->
                        haptics.toggle()
                        onToggleEqualizer(enabled)
                    },
                    accentColor = accentColor,
                )
            }

            val reducedMotion = LocalReducedMotion.current
            val eqMotionMs = if (reducedMotion) 0 else 220
            // MOT-006: smooth expand/collapse of 5-band Equalizer controls when EQ toggle flips
            AnimatedVisibility(
                visible = equalizer.enabled,
                enter = expandVertically(tween(eqMotionMs)) + fadeIn(tween(eqMotionMs)),
                exit = shrinkVertically(tween(eqMotionMs)) + fadeOut(tween(if (reducedMotion) 0 else 150)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(10.dp))

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        items(
                            items = EqualizerPreset.entries,
                            key = { preset -> preset.name },
                            contentType = { "eq_preset" },
                        ) { preset ->
                            val selected = equalizer.preset == preset && equalizer.enabled
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    haptics.tick()
                                    onSelectPreset(preset)
                                },
                                label = { Text(preset.displayTitle) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = accentColor.copy(alpha = 0.24f),
                                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                ),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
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
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "+${formatDb(equalizer.bassBoostDb)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = accentColor,
                                )
                            }
                            Slider(
                                value = equalizer.bassBoostDb,
                                onValueChange = onBassBoostChange,
                                enabled = equalizer.enabled,
                                valueRange = 0f..EqualizerSettings.MAX_BASS_BOOST_DB,
                                modifier = Modifier.semantics {
                                    contentDescription = "Bass Boost 85 Hertz"
                                    stateDescription = "+${formatDb(equalizer.bassBoostDb)}"
                                },
                                colors = highContrastSliderColors,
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
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(56.dp),
                                    )
                                    Slider(
                                        value = gain,
                                        onValueChange = { newVal ->
                                            val snapped = if (abs(newVal) < 0.35f) 0f else newVal
                                            if (snapped == 0f && abs(gain) >= 0.35f) {
                                                haptics.detent()
                                            }
                                            onBandGainChange(index, snapped)
                                        },
                                        enabled = equalizer.enabled,
                                        valueRange = EqualizerSettings.MIN_GAIN_DB..EqualizerSettings.MAX_GAIN_DB,
                                        modifier = Modifier
                                            .weight(1f)
                                            .semantics {
                                                contentDescription = "Equalizer $label"
                                                stateDescription = formatSignedDb(gain)
                                            },
                                        colors = highContrastSliderColors,
                                    )
                                    Text(
                                        text = formatSignedDb(gain),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.width(56.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Kecepatan Putar (Speed)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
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
                items(
                    items = UserSettings.SPEED_PRESETS,
                    key = { presetSpeed -> presetSpeed },
                    contentType = { "speed_preset" },
                ) { presetSpeed ->
                    val selected = abs(playbackSpeed - presetSpeed) < 0.02f
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics.tick()
                            onSpeedChange(presetSpeed)
                        },
                        label = { Text(formatSpeed(presetSpeed)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accentColor.copy(alpha = 0.24f),
                            selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    )
                }
            }
            Slider(
                value = playbackSpeed,
                onValueChange = { newSpeed ->
                    val snapped = if (abs(newSpeed - 1.0f) < 0.03f) 1.0f else newSpeed
                    if (snapped == 1.0f && abs(playbackSpeed - 1.0f) >= 0.03f) {
                        haptics.detent()
                    }
                    onSpeedChange(snapped)
                },
                valueRange = UserSettings.MIN_SPEED..UserSettings.MAX_SPEED,
                modifier = Modifier.semantics {
                    contentDescription = "Kecepatan putar"
                    stateDescription = formatSpeed(playbackSpeed)
                },
                colors = highContrastSliderColors,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Pitch Audio",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatSpeed(playbackPitch),
                        style = MaterialTheme.typography.labelLarge,
                        color = accentColor,
                    )
                    if (abs(playbackPitch - 1.0f) >= 0.02f) {
                        TextButton(onClick = { onPitchChange(1.0f) }) {
                            Text("1.0x", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Slider(
                value = playbackPitch,
                onValueChange = { newPitch ->
                    val snapped = if (abs(newPitch - 1.0f) < 0.03f) 1.0f else newPitch
                    if (snapped == 1.0f && abs(playbackPitch - 1.0f) >= 0.03f) {
                        haptics.detent()
                    }
                    onPitchChange(snapped)
                },
                valueRange = UserSettings.MIN_PITCH..UserSettings.MAX_PITCH,
                modifier = Modifier.semantics {
                    contentDescription = "Pitch audio"
                    stateDescription = formatSpeed(playbackPitch)
                },
                colors = highContrastSliderColors,
            )

            if (onToggleBluetoothAutoSwitch != null || onSelectBluetoothDevicePreset != null) {
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                Spacer(modifier = Modifier.height(14.dp))

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bluetooth,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Auto-EQ Bluetooth",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Otomatis ganti preset saat Bluetooth tersambung",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                            )
                            MoodSwitch(
                                checked = bluetoothEqAutoSwitchEnabled,
                                onCheckedChange = { enabled -> onToggleBluetoothAutoSwitch?.invoke(enabled) },
                                accentColor = accentColor,
                            )
                        }

                        if (activeBluetoothDevice != null) {
                            val assignedPreset = bluetoothEqPresets[activeBluetoothDevice.deviceKey]
                            Text(
                                text = "Tersambung: ${activeBluetoothDevice.displayName}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = accentColor,
                            )
                            val bluetoothPresetChoices = remember {
                                listOf(
                                    EqualizerPreset.FLAT,
                                    EqualizerPreset.BASS_BOOST,
                                    EqualizerPreset.VOCAL,
                                    EqualizerPreset.NIGHT_CHILL,
                                    EqualizerPreset.ROCK,
                                )
                            }
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(vertical = 2.dp),
                            ) {
                                item(key = "bt_preset_default", contentType = "bt_eq_preset") {
                                    FilterChip(
                                        selected = assignedPreset == null,
                                        onClick = {
                                            onSelectBluetoothDevicePreset?.invoke(activeBluetoothDevice.deviceKey, null)
                                        },
                                        label = { Text("Default") },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = accentColor.copy(alpha = 0.24f),
                                            selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                        ),
                                    )
                                }
                                items(
                                    items = bluetoothPresetChoices,
                                    key = { preset -> "bt_${preset.name}" },
                                    contentType = { "bt_eq_preset" },
                                ) { preset ->
                                    FilterChip(
                                        selected = assignedPreset == preset,
                                        onClick = {
                                            onSelectBluetoothDevicePreset?.invoke(activeBluetoothDevice.deviceKey, preset)
                                        },
                                        label = { Text(preset.displayTitle) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = accentColor.copy(alpha = 0.24f),
                                            selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                        ),
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Sambungkan TWS/headset Bluetooth untuk menyimpan preset khusus perangkat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (bluetoothEqPresets.isNotEmpty()) {
                                Text(
                                    text = "${bluetoothEqPresets.size} profil perangkat tersimpan",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accentColor,
                                )
                            }
                        }
                    }
                }
            }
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
