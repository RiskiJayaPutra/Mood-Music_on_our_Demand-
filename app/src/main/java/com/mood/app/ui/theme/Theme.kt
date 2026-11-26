package com.mood.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Dark-first Material 3 theme for MOOD supporting mood-adaptive accent colors.
 */
@Composable
fun MoodTheme(
    activeMoodAccent: Color = MoodColors.DefaultAccent,
    content: @Composable () -> Unit,
) {
    val colorScheme = darkColorScheme(
        primary = activeMoodAccent,
        onPrimary = MoodColors.OnAccent,
        primaryContainer = MoodColors.SurfaceVariant,
        onPrimaryContainer = MoodColors.TextPrimary,
        secondary = activeMoodAccent.copy(alpha = 0.85f),
        onSecondary = MoodColors.OnAccent,
        background = MoodColors.Background,
        onBackground = MoodColors.TextPrimary,
        surface = MoodColors.ElevatedSurface,
        onSurface = MoodColors.TextPrimary,
        surfaceVariant = MoodColors.SurfaceVariant,
        onSurfaceVariant = MoodColors.TextSecondary,
        outline = MoodColors.OutlineSubtle,
        error = MoodColors.Error,
        onError = MoodColors.OnError,
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = MoodTypography,
        content = content,
    )
}
