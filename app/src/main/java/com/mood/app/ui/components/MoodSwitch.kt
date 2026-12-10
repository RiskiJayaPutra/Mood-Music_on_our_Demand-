package com.mood.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * High-contrast Material 3 [Switch] wrapper for MOOD that guarantees crisp thumb, track, and
 * border visibility in both ON and OFF states across dark, light, and artwork-tinted surfaces.
 */
@Composable
fun MoodSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val isDarkSurface = perceivedLuminance(MaterialTheme.colorScheme.surface) < 0.5f
    val checkedThumbColor = if (perceivedLuminance(accentColor) > 0.54f) {
        Color(0xFF0A0D12)
    } else {
        Color.White
    }

    val uncheckedTrackColor = if (isDarkSurface) Color(0xFF2D3545) else Color(0xFFD5DCE6)
    val uncheckedBorderColor = if (isDarkSurface) Color(0xFF7B879E) else Color(0xFF6B7280)
    val uncheckedThumbColor = if (isDarkSurface) Color(0xFFE8EDF5) else Color.White

    val disabledUncheckedTrackColor = if (isDarkSurface) Color(0xFF202633) else Color(0xFFE5E9F0)
    val disabledUncheckedBorderColor = if (isDarkSurface) Color(0xFF475166) else Color(0xFFB4BDCB)
    val disabledUncheckedThumbColor = if (isDarkSurface) Color(0xFF8C97AB) else Color(0xFFF5F7FA)

    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = checkedThumbColor,
            checkedTrackColor = accentColor,
            checkedBorderColor = accentColor,
            uncheckedThumbColor = uncheckedThumbColor,
            uncheckedTrackColor = uncheckedTrackColor,
            uncheckedBorderColor = uncheckedBorderColor,
            disabledCheckedThumbColor = checkedThumbColor.copy(alpha = 0.65f),
            disabledCheckedTrackColor = accentColor.copy(alpha = 0.38f),
            disabledCheckedBorderColor = accentColor.copy(alpha = 0.38f),
            disabledUncheckedThumbColor = disabledUncheckedThumbColor,
            disabledUncheckedTrackColor = disabledUncheckedTrackColor,
            disabledUncheckedBorderColor = disabledUncheckedBorderColor,
        ),
    )
}

private fun perceivedLuminance(color: Color): Float =
    (0.299f * color.red) + (0.587f * color.green) + (0.114f * color.blue)
